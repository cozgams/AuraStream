#!/usr/bin/env python3
"""Verify every AuraStream closed caption VTT against its real upstream video/audio stream.

Uses Silero VAD (via faster_whisper.vad) and 100ms timeline cross-correlation to detect:
- Missing/uncovered human speech segments and head/tail cutoffs
- Orphan cues placed over non-speech silence
- Duration overflow past actual video/audio duration
- Global sync drift (sync_lag_ms: positive means VTT cues are early and should shift +ms later;
  negative means VTT cues are late and should shift ms earlier)
- Wrong language tags and low word density
"""

from __future__ import annotations

import argparse
from collections import Counter
from concurrent.futures import ThreadPoolExecutor, as_completed
import json
import os
from pathlib import Path
import re
import sys
import tempfile
import threading
import time
from typing import Dict, List, Optional, Set, Tuple
import zipfile

SCRIPT_DIR = Path(__file__).resolve().parent
if str(SCRIPT_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPT_DIR))

import cc_batch_generator as cbg  # noqa: E402
from faster_whisper.vad import VadOptions, get_speech_timestamps  # noqa: E402
import numpy as np  # noqa: E402

TIME_RE = re.compile(
    r"^(?:(\d{2,}):)?(\d{2}):(\d{2})\.(\d{3})\s*-->\s*(?:(\d{2,}):)?(\d{2}):(\d{2})\.(\d{3})"
)
VTT_NAME_RE = re.compile(r"(?:.*/)?(\d+)_ep(\d+)_en\.vtt$")
VTT_ALT_RE = re.compile(r"(?:.*/)?(\d+_\d+)\.vtt$")
DOC_ID_RE = re.compile(r"^(\d+)_(\d+)$")

ALLOWED_LANGS = {"Mandarin", "Japanese", "Korean", "English"}
SEVERE_FLAGS = {
    "ORPHAN_ON_SILENT_VIDEO",
    "LOW_COVERAGE",
    "LARGE_MISSING_SPEECH",
    "HEAD_OR_TAIL_CUTOFF",
    "HIGH_ORPHAN_IN_SILENCE",
    "DURATION_OVERFLOW_SEVERE",
    "WRONG_LANG_TAG",
    "LOW_WORD_DENSITY",
}

VAD_OPTS = VadOptions(
    threshold=0.30,
    min_speech_duration_ms=200,
    min_silence_duration_ms=350,
    speech_pad_ms=200,
)
DILATE_KERNEL_31 = np.ones(31, dtype=np.float32)


def _to_sec(h: Optional[str], m: str, s: str, ms: str) -> float:
    return int(h or 0) * 3600 + int(m) * 60 + int(s) + int(ms) / 1000.0


def parse_vtt_metrics(vtt_text: str) -> Tuple[str, List[Tuple[float, float, str]], int, float, float, float]:
    lang = "Unknown"
    cues: List[Tuple[float, float, str]] = []
    lines = vtt_text.replace("\r\n", "\n").replace("\r", "\n").split("\n")
    i = 0
    while i < len(lines):
        ln = lines[i].strip()
        if ln.startswith("NOTE Language:"):
            lang = ln.split(":", 1)[1].strip() or "Unknown"
            i += 1
            continue
        m = TIME_RE.match(ln)
        if m:
            st = _to_sec(*m.groups()[:4])
            en = _to_sec(*m.groups()[4:])
            i += 1
            body_lines: List[str] = []
            while i < len(lines) and lines[i].strip():
                body_lines.append(lines[i].strip())
                i += 1
            body = " ".join(body_lines).strip()
            if en > st and body:
                cues.append((st, en, body))
        else:
            i += 1
    words = sum(len(c[2].split()) for c in cues)
    first_sec = cues[0][0] if cues else 0.0
    last_sec = cues[-1][1] if cues else 0.0
    speech_sec = sum(en - st for st, en, _ in cues)
    return lang, cues, words, round(first_sec, 2), round(last_sec, 2), round(speech_sec, 2)


def load_zip_vtts(zip_path: Path) -> Dict[str, str]:
    out: Dict[str, str] = {}
    with zipfile.ZipFile(zip_path, "r") as zf:
        for name in zf.namelist():
            if not name.endswith(".vtt"):
                continue
            m = VTT_NAME_RE.match(name)
            if m:
                doc_id = f"{m.group(1)}_{m.group(2)}"
            else:
                m2 = VTT_ALT_RE.match(name)
                if not m2:
                    continue
                doc_id = m2.group(1)
            out[doc_id] = zf.read(name).decode("utf-8", errors="replace")
    return out


def compute_alignment_record(
    doc_id: str,
    vtt_text: str,
    audio: np.ndarray,
    vad_lock: threading.Lock,
) -> dict:
    vtt_lang, cues, vtt_words, vtt_first_sec, vtt_last_sec, vtt_speech_sec = parse_vtt_metrics(vtt_text)
    vtt_cues = len(cues)
    dur_sec = round(len(audio) / 16000.0, 2)

    with vad_lock:
        segs = get_speech_timestamps(audio, VAD_OPTS, sampling_rate=16000)

    nb = max(1, int(dur_sec * 10) + 1)
    vad_mask = np.zeros(nb, dtype=np.float32)
    for s in segs:
        a = max(0, int(s["start"] / 1600))
        b = min(nb, int(s["end"] / 1600) + 1)
        if b > a:
            vad_mask[a:b] = 1.0

    vad_sum = float(vad_mask.sum())
    vad_speech_sec = round(vad_sum / 10.0, 2)
    vad_seg_count = len(segs)
    first_vad_sec = round(segs[0]["start"] / 16000.0, 2) if segs else 0.0
    last_vad_sec = round(segs[-1]["end"] / 16000.0, 2) if segs else 0.0
    overflow_sec = round(max(0.0, vtt_last_sec - dur_sec), 2)

    cc_mask = np.zeros(nb, dtype=np.float32)
    cc_tol = np.zeros(nb, dtype=np.float32)
    for st, en, _ in cues:
        a = max(0, int(st * 10))
        b = min(nb, int(en * 10) + 1)
        if b > a:
            cc_mask[a:b] = 1.0
        ta = max(0, a - 15)
        tb = min(nb, b + 15)
        if tb > ta:
            cc_tol[ta:tb] = 1.0

    cc_sum = float(cc_mask.sum())
    vad_tol = np.convolve(vad_mask, DILATE_KERNEL_31, mode="full")[15 : 15 + nb].clip(0.0, 1.0)

    speech_cov = round(float((vad_mask * cc_tol).sum()) / max(1.0, vad_sum), 4) if vad_sum > 0 else 1.0
    uncov_speech_sec = round(float((vad_mask * (1.0 - cc_tol)).sum()) / 10.0, 2)

    uncov_candidates: List[Tuple[float, float, float]] = []
    uncov_seg_count = 0
    for s in segs:
        a = max(0, int(s["start"] / 1600))
        b = min(nb, int(s["end"] / 1600) + 1)
        if b <= a:
            continue
        seg_bins = float(b - a)
        cov_bins = float(cc_tol[a:b].sum())
        uncov_bins = seg_bins - cov_bins
        if cov_bins < 0.2 * seg_bins:
            uncov_seg_count += 1
        if uncov_bins >= 10.0:
            uncov_candidates.append((uncov_bins / 10.0, s["start"] / 16000.0, s["end"] / 16000.0))

    uncov_candidates.sort(key=lambda x: -x[0])
    max_uncov_seg_sec = round(uncov_candidates[0][0], 2) if uncov_candidates else 0.0
    uncov_windows = [[round(a, 1), round(b, 1)] for _, a, b in uncov_candidates[:25]]

    if vtt_cues > 0:
        head_end = max(0, int((vtt_first_sec - 1.5) * 10))
        tail_start = min(nb, int((vtt_last_sec + 1.5) * 10))
        head_uncov_sec = round(float(vad_mask[:head_end].sum()) / 10.0, 2)
        tail_uncov_sec = round(float(vad_mask[tail_start:].sum()) / 10.0, 2)
    else:
        head_uncov_sec = vad_speech_sec
        tail_uncov_sec = vad_speech_sec

    orphan_cc_ratio = round(float((cc_mask * (1.0 - vad_tol)).sum()) / max(1.0, cc_sum), 4) if cc_sum > 0 else 0.0

    # Cross-correlation sync lag across -40..+40 bins (-4000ms..+4000ms, 100ms step).
    # Positive lag means cc_mask is early relative to vad_mask (shift VTT cues +sync_lag_ms).
    if vad_sum > 0 and cc_sum > 0:
        denom = float(np.sqrt(vad_sum * cc_sum)) + 1e-6
        zero_corr = float((vad_mask * cc_mask).sum()) / denom
        best_corr = zero_corr
        best_lag_bins = 0
        max_lag = min(40, nb - 1)
        for lag in range(-max_lag, max_lag + 1):
            if lag == 0:
                continue
            if lag > 0:
                c = float((vad_mask[lag:] * cc_mask[:-lag]).sum()) / denom
            else:
                c = float((vad_mask[:lag] * cc_mask[-lag:]).sum()) / denom
            if c > best_corr:
                best_corr = c
                best_lag_bins = lag
        sync_lag_ms = best_lag_bins * 100
        sync_r0 = round(zero_corr, 4)
        sync_best_r = round(best_corr, 4)
        sync_gain = round(best_corr - zero_corr, 4)
    else:
        sync_lag_ms = 0
        sync_r0 = 0.0
        sync_best_r = 0.0
        sync_gain = 0.0

    words_per_vad_sec = round(vtt_words / max(1.0, vad_speech_sec), 3)

    flags: List[str] = []
    if vad_speech_sec < 2.0:
        flags.append("NO_SPEECH_VIDEO")
    if vad_speech_sec < 2.0 and vtt_cues > 3:
        flags.append("ORPHAN_ON_SILENT_VIDEO")
    if vad_speech_sec >= 10.0 and speech_cov < 0.65:
        flags.append("LOW_COVERAGE")
    if uncov_speech_sec >= 20.0 or max_uncov_seg_sec >= 10.0:
        flags.append("LARGE_MISSING_SPEECH")
    if head_uncov_sec >= 12.0 or tail_uncov_sec >= 12.0:
        flags.append("HEAD_OR_TAIL_CUTOFF")
    if vtt_cues >= 3 and orphan_cc_ratio > 0.35:
        flags.append("HIGH_ORPHAN_IN_SILENCE")
    if overflow_sec > 5.0:
        flags.append("DURATION_OVERFLOW_SEVERE")
    elif 1.5 < overflow_sec <= 5.0:
        flags.append("DURATION_OVERFLOW_MINOR")
    if abs(sync_lag_ms) >= 500 and sync_gain >= 0.08 and sync_best_r >= 0.45:
        flags.append("SYNC_DRIFT")
    if vtt_lang not in ALLOWED_LANGS and vad_speech_sec >= 5.0:
        flags.append("WRONG_LANG_TAG")
    if vad_speech_sec >= 20.0 and words_per_vad_sec < 0.45:
        flags.append("LOW_WORD_DENSITY")

    if any(f in SEVERE_FLAGS for f in flags):
        status = "NEEDS_REGEN"
    elif "NO_SPEECH_VIDEO" in flags:
        status = "SILENT_OK"
    elif "SYNC_DRIFT" in flags or "DURATION_OVERFLOW_MINOR" in flags:
        status = "SYNC_FIX"
    else:
        status = "PASS"

    return {
        "doc_id": doc_id,
        "status": status,
        "flags": flags,
        "dur_sec": dur_sec,
        "vtt_lang": vtt_lang,
        "vtt_cues": vtt_cues,
        "vtt_words": vtt_words,
        "vtt_first_sec": vtt_first_sec,
        "vtt_last_sec": vtt_last_sec,
        "vtt_speech_sec": vtt_speech_sec,
        "vad_speech_sec": vad_speech_sec,
        "vad_seg_count": vad_seg_count,
        "first_vad_sec": first_vad_sec,
        "last_vad_sec": last_vad_sec,
        "overflow_sec": overflow_sec,
        "speech_cov": speech_cov,
        "uncov_speech_sec": uncov_speech_sec,
        "uncov_seg_count": uncov_seg_count,
        "max_uncov_seg_sec": max_uncov_seg_sec,
        "uncov_windows": uncov_windows,
        "head_uncov_sec": head_uncov_sec,
        "tail_uncov_sec": tail_uncov_sec,
        "orphan_cc_ratio": orphan_cc_ratio,
        "sync_lag_ms": sync_lag_ms,
        "sync_r0": sync_r0,
        "sync_best_r": sync_best_r,
        "sync_gain": sync_gain,
        "words_per_vad_sec": words_per_vad_sec,
    }


def verify_one_episode(
    base: str,
    doc_id: str,
    vtt_text: str,
    vad_lock: threading.Lock,
) -> dict:
    vid_s, ep_s = doc_id.split("_", 1)
    vid, ep = int(vid_s), int(ep_s)
    t0 = time.time()

    cands, hdrs = cbg.resolve_stream_candidates(base, vid, ep)
    if not cands:
        time.sleep(2.0)
        cands, hdrs = cbg.resolve_stream_candidates(base, vid, ep)
    if not cands:
        return {
            "doc_id": doc_id,
            "status": "STREAM_ERROR",
            "flags": ["STREAM_UNAVAILABLE"],
            "err": "no_stream_candidates",
            "elapsed_sec": round(time.time() - t0, 2),
        }

    ordered = cbg._order_candidates_distinct_hosts(cands)[:3]
    last_err = "unknown"
    wav_path = ""
    try:
        fd, wav_path = tempfile.mkstemp(prefix=f"ccv_{doc_id}_", suffix=".wav")
        os.close(fd)
        extracted = False
        for cand_url in ordered:
            try:
                if os.path.exists(wav_path):
                    os.unlink(wav_path)
                cbg.extract_wav(cand_url, wav_path, headers=hdrs)
                if os.path.isfile(wav_path) and os.path.getsize(wav_path) > 4096:
                    extracted = True
                    break
                last_err = "wav_too_short"
            except Exception as exc:
                last_err = f"{type(exc).__name__}: {str(exc)[:180]}"
        if not extracted:
            return {
                "doc_id": doc_id,
                "status": "STREAM_ERROR",
                "flags": ["EXTRACT_FAILED"],
                "err": last_err,
                "elapsed_sec": round(time.time() - t0, 2),
            }
        audio = cbg.load_wav_float32(wav_path)
        rec = compute_alignment_record(doc_id, vtt_text, audio, vad_lock)
        rec["elapsed_sec"] = round(time.time() - t0, 2)
        return rec
    except Exception as exc:
        return {
            "doc_id": doc_id,
            "status": "STREAM_ERROR",
            "flags": ["VERIFY_EXCEPTION"],
            "err": f"{type(exc).__name__}: {str(exc)[:180]}",
            "elapsed_sec": round(time.time() - t0, 2),
        }
    finally:
        if wav_path and os.path.exists(wav_path):
            try:
                os.unlink(wav_path)
            except OSError:
                pass


def load_existing_records(out_jsonl: Path) -> Dict[str, dict]:
    records: Dict[str, dict] = {}
    if not out_jsonl.is_file():
        return records
    with out_jsonl.open("r", encoding="utf-8") as fp:
        for ln in fp:
            s = ln.strip()
            if not s:
                continue
            try:
                obj = json.loads(s)
                did = obj.get("doc_id")
                if isinstance(did, str) and DOC_ID_RE.match(did):
                    records[did] = obj
            except json.JSONDecodeError:
                continue
    return records


def write_compacted_jsonl(out_jsonl: Path, records: Dict[str, dict]) -> None:
    tmp_path = out_jsonl.with_suffix(out_jsonl.suffix + ".tmp")
    with tmp_path.open("w", encoding="utf-8") as fp:
        for did in sorted(records.keys()):
            fp.write(json.dumps(records[did], ensure_ascii=False) + "\n")
    tmp_path.replace(out_jsonl)


def main() -> int:
    try:
        sys.stdout.reconfigure(line_buffering=True)
    except Exception:
        pass
    parser = argparse.ArgumentParser(description="1-by-1 video/audio verification of AuraStream VTT captions.")
    parser.add_argument("--zip-path", required=True, help="Path to aurastream-cc-pack-all.zip")
    parser.add_argument("--out-jsonl", required=True, help="Output JSONL checkpoint path")
    parser.add_argument("--shard-index", type=int, default=0)
    parser.add_argument("--shard-count", type=int, default=1)
    parser.add_argument("--workers", type=int, default=6)
    parser.add_argument("--limit", type=int, default=0)
    parser.add_argument("--episode-ids-file", default="")
    parser.add_argument("--retry-errors", action="store_true", help="Re-check only STREAM_ERROR entries and update JSONL cleanly.")
    args = parser.parse_args()

    zip_path = Path(args.zip_path)
    out_jsonl = Path(args.out_jsonl)
    out_jsonl.parent.mkdir(parents=True, exist_ok=True)
    if not zip_path.is_file():
        print(f"[ERR] zip not found: {zip_path}", file=sys.stderr)
        return 2

    vtts = load_zip_vtts(zip_path)
    sorted_ids = sorted(vtts.keys())
    if args.episode_ids_file.strip():
        ep_file = Path(args.episode_ids_file.strip())
        if not ep_file.is_file():
            print(f"[ERR] episode-ids-file not found: {ep_file}", file=sys.stderr)
            return 2
        wanted = [
            ln.strip().split()[0]
            for ln in ep_file.read_text(encoding="utf-8").splitlines()
            if ln.strip() and DOC_ID_RE.match(ln.strip().split()[0])
        ]
        seen: Set[str] = set()
        sorted_ids = [d for d in wanted if d in vtts and not (d in seen or seen.add(d))]

    shard_ids = [d for i, d in enumerate(sorted_ids) if i % args.shard_count == args.shard_index]
    existing = load_existing_records(out_jsonl)

    if args.retry_errors:
        todo = [
            d for d in shard_ids
            if d not in existing or existing[d].get("status") == "STREAM_ERROR"
        ]
    else:
        todo = [d for d in shard_ids if d not in existing]

    if args.limit > 0:
        todo = todo[: args.limit]

    base = cbg.find_working_base()
    print(
        f"[INIT] zip_vtts={len(vtts)} shard={args.shard_index}/{args.shard_count} "
        f"shard_total={len(shard_ids)} existing={len(existing)} todo={len(todo)} "
        f"workers={args.workers} base={base} retry_errors={args.retry_errors}"
    )
    if not todo:
        print("[DONE] Nothing to verify.")
        return 0

    vad_lock = threading.Lock()
    out_lock = threading.Lock()
    status_counts: Counter = Counter()
    t_start = time.time()
    completed = 0

    with out_jsonl.open("a", encoding="utf-8") as fp:
        with ThreadPoolExecutor(max_workers=max(1, args.workers)) as pool:
            futs = {
                pool.submit(verify_one_episode, base, did, vtts[did], vad_lock): did
                for did in todo
            }
            for fut in as_completed(futs):
                rec = fut.result()
                did = rec["doc_id"]
                st = rec.get("status", "STREAM_ERROR")
                with out_lock:
                    fp.write(json.dumps(rec, ensure_ascii=False) + "\n")
                    fp.flush()
                    existing[did] = rec
                    status_counts[st] += 1
                    completed += 1
                    if completed % 50 == 0 or completed == len(todo):
                        elapsed = max(0.001, time.time() - t_start)
                        rate = completed / elapsed
                        eta_s = (len(todo) - completed) / max(0.001, rate)
                        print(
                            f"[PROG] {completed}/{len(todo)} rate={rate:.2f}/s elapsed={elapsed:.1f}s "
                            f"eta={eta_s/60:.1f}m counts={dict(status_counts)}"
                        )

    if args.retry_errors:
        write_compacted_jsonl(out_jsonl, existing)
        print(f"[COMPACTED] wrote {len(existing)} deduplicated records to {out_jsonl}")

    print(f"[DONE] verified={completed} elapsed={time.time()-t_start:.1f}s counts={dict(status_counts)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
