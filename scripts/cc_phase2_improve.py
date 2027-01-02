#!/usr/bin/env python3
"""Phase 2 self-verifying closed-caption improver for AuraStream.

Supports:
  1. Mode A (--apply-sync-fixes): Apply exact global timestamp shift + duration clamp
     for SYNC_FIX episodes, re-verify against real video/audio via Silero VAD, and
     upload only strictly verified improvements.
  2. Mode B (default, --targets-json): 3-pass VAD-windowed Whisper regeneration
     (Pass 1: natural <=28s VAD windows + longest-window language detection;
      Pass 2: targeted gap-fill on remaining uncovered speech windows;
      Pass 3: auto sync shift + clamp) with a strict monotonic video-verified
     quality gate so an existing R2 VTT is never overwritten unless strictly better
     and clean of structural/hallucination/CJK/emoji defects.
"""

from __future__ import annotations

import argparse
from collections import defaultdict
import datetime
import json
import os
from pathlib import Path
import re
import signal
import sys
import tempfile
import threading
import time
from typing import Dict, List, Optional, Set, Tuple
import urllib.error
import urllib.request

SCRIPT_DIR = Path(__file__).resolve().parent
if str(SCRIPT_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPT_DIR))

import cc_audit_repair as car  # noqa: E402
import cc_batch_generator as cbg  # noqa: E402
import cc_video_verify as ccv  # noqa: E402
from faster_whisper.vad import VadOptions, get_speech_timestamps  # noqa: E402

TIME_MS_RE = re.compile(
    r"^(?:(\d{2}):)?(\d{2}):(\d{2})\.(\d{3})\s*-->\s*(?:(\d{2}):)?(\d{2}):(\d{2})\.(\d{3})"
)
DOC_ID_RE = re.compile(r"^(\d+)_(\d+)$")
MIN_CUE_MS = 120
VERIFIED_TAG = "NOTE VerifiedV2: 1"
R2_UA = {"User-Agent": "AuraStream-BatchCC/0.1.304"}

VAD_WINDOW_OPTS = VadOptions(
    threshold=0.22,
    min_speech_duration_ms=150,
    min_silence_duration_ms=300,
    speech_pad_ms=250,
)


def _now_iso() -> str:
    return datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def _to_ms(h: Optional[str], m: str, s: str, ms: str) -> int:
    return ((int(h or 0) * 60 + int(m)) * 60 + int(s)) * 1000 + int(ms)


def parse_vtt_cues_ms(vtt_text: str) -> Tuple[str, List[Tuple[int, int, str]]]:
    lang = "Mandarin"
    cues: List[Tuple[int, int, str]] = []
    lines = vtt_text.replace("\r\n", "\n").replace("\r", "\n").split("\n")
    i = 0
    while i < len(lines):
        ln = lines[i].strip()
        if ln.startswith("NOTE Language:"):
            lang = ln.split(":", 1)[1].strip() or "Mandarin"
            i += 1
            continue
        m = TIME_MS_RE.match(ln)
        if m:
            st = _to_ms(m.group(1), m.group(2), m.group(3), m.group(4))
            en = _to_ms(m.group(5), m.group(6), m.group(7), m.group(8))
            i += 1
            body: List[str] = []
            while i < len(lines) and lines[i].strip():
                body.append(lines[i].strip())
                i += 1
            txt = " ".join(body).strip()
            if en > st and txt:
                cues.append((st, en, txt))
        else:
            i += 1
    return lang, cues


def format_verified_vtt(language: str, cues: List[Tuple[int, int, str]]) -> str:
    base_vtt = cbg.format_webvtt(language, cues)
    lines = base_vtt.split("\n")
    out: List[str] = []
    inserted = False
    for ln in lines:
        out.append(ln)
        if not inserted and ln.startswith("NOTE Language:"):
            out.append(VERIFIED_TAG)
            inserted = True
    if not inserted:
        out.insert(1 if out and out[0].startswith("WEBVTT") else 0, VERIFIED_TAG)
    return "\n".join(out)


def shift_and_clamp_cues(
    cues: List[Tuple[int, int, str]],
    shift_ms: int,
    dur_ms: int,
) -> List[Tuple[int, int, str]]:
    if not cues or dur_ms <= MIN_CUE_MS:
        return []
    out: List[Tuple[int, int, str]] = []
    prev_end = 0
    for st, en, txt in cues:
        if en + shift_ms <= 40:
            continue
        n_st = max(0, st + shift_ms)
        n_en = min(dur_ms, en + shift_ms)
        if n_st < prev_end:
            n_st = prev_end
        if n_st >= dur_ms - 40:
            break
        if n_en < n_st + MIN_CUE_MS:
            n_en = min(dur_ms, n_st + MIN_CUE_MS)
        if n_en <= n_st:
            continue
        out.append((n_st, n_en, txt))
        prev_end = n_en
    return out


def quality_score(rec: dict) -> float:
    severe_n = sum(1 for f in (rec.get("flags") or []) if f in ccv.SEVERE_FLAGS)
    return (
        100.0 * float(rec.get("speech_cov", 0.0))
        - 35.0 * float(rec.get("orphan_cc_ratio", 0.0))
        - 0.12 * float(rec.get("uncov_speech_sec", 0.0))
        - 8.0 * severe_n
    )


def vtt_passes_content_audit(doc_id: str, vtt_text: str) -> Tuple[bool, str]:
    r = car.analyze_vtt(doc_id, vtt_text)
    if r["struct_errors"] or r["non_pos"] or r["non_mono"]:
        return False, f"struct:{r['struct_errors']}"
    if r["has_emoji"]:
        return False, "emoji"
    if r["halluc_cues"] > 0:
        return False, f"halluc:{r['halluc_cues']}"
    if r["cjk_cues"] > 0 or r["non_latin_cues"] > 0:
        return False, f"foreign:cjk={r['cjk_cues']},nl={r['non_latin_cues']}"
    if r["intra_repeat_cues"] > 0:
        return False, f"intra_repeat:{r['intra_repeat_cues']}"
    if r["mega_cues"] > 0:
        return False, f"mega_cues:{r['mega_cues']}"
    if r["max_consec_repeat"] >= 4:
        return False, f"consec_repeat:{r['max_consec_repeat']}"
    if r["cleaned_cues"] <= 0:
        return False, "empty_after_clean"
    return True, "ok"


def fetch_live_r2_vtt(public_base: str, doc_id: str) -> str:
    url = f"{public_base.rstrip('/')}/cc/{doc_id}.vtt?t={int(time.time())}"
    req = urllib.request.Request(url, headers=R2_UA)
    try:
        with urllib.request.urlopen(req, timeout=20) as resp:
            return resp.read().decode("utf-8", errors="replace")
    except urllib.error.HTTPError as exc:
        if exc.code == 404:
            return ""
        raise


def extract_episode_audio(base: str, doc_id: str) -> Tuple[Optional[object], Optional[str]]:
    vid_s, ep_s = doc_id.split("_", 1)
    vid, ep = int(vid_s), int(ep_s)
    cands, hdrs = cbg.resolve_stream_candidates(base, vid, ep)
    if not cands:
        time.sleep(1.5)
        cands, hdrs = cbg.resolve_stream_candidates(base, vid, ep)
    if not cands:
        return None, "no_stream_candidates"
    ordered = cbg._order_candidates_distinct_hosts(cands)[:3]
    wav_path = ""
    last_err = "extract_failed"
    try:
        fd, wav_path = tempfile.mkstemp(prefix=f"p2_{doc_id}_", suffix=".wav")
        os.close(fd)
        for cand_url in ordered:
            try:
                if os.path.exists(wav_path):
                    os.unlink(wav_path)
                cbg.extract_wav(cand_url, wav_path, headers=hdrs)
                if os.path.isfile(wav_path) and os.path.getsize(wav_path) > 4096:
                    return cbg.load_wav_float32(wav_path), None
            except Exception as exc:
                last_err = f"{type(exc).__name__}: {str(exc)[:140]}"
        return None, last_err
    finally:
        if wav_path and os.path.exists(wav_path):
            try:
                os.unlink(wav_path)
            except OSError:
                pass


def flush_r2_updates(
    admin_base: str,
    token: str,
    worker_id: str,
    pending_batch: List[dict],
    series_updates: Dict[int, Dict[str, str]],
    new_ids: Set[str],
) -> Tuple[Set[str], Set[str]]:
    if not pending_batch:
        return set(), set()
    all_ids = {x["docId"] for x in pending_batch if x.get("docId")}
    res = cbg.upload_vtt_batch_tolerant(admin_base, token, pending_batch, worker_id)
    print(f"[R2_BATCH] {res}")
    uploaded_ok: Set[str] = set(res.get("uploaded_ids") or [])
    failed_ids: Set[str] = set(res.get("failed_ids") or (all_ids - uploaded_ok))

    def _post_with_retry(url: str, payload: dict) -> dict:
        body = json.dumps(payload).encode("utf-8")
        last_exc: Optional[Exception] = None
        for attempt in range(3):
            try:
                return cbg.http_json(
                    url,
                    method="POST",
                    body=body,
                    headers={"Authorization": f"Bearer {token}", "Content-Type": "application/json"},
                    timeout=60,
                )
            except Exception as exc:
                last_exc = exc
                if attempt < 2:
                    time.sleep(1.0 * (attempt + 1))
        raise last_exc if last_exc is not None else RuntimeError(f"POST failed: {url}")

    ok_manifest_map: Dict[str, List[int]] = defaultdict(list)
    ok_new_ids: List[str] = []
    for vid in sorted(series_updates.keys()):
        ep_map = {
            ep_s: vtt_txt
            for ep_s, vtt_txt in series_updates[vid].items()
            if f"{vid}_{ep_s}" in uploaded_ok
        }
        if not ep_map:
            continue
        try:
            resp = _post_with_retry(
                f"{admin_base}/admin/cc-series/{vid}",
                {"v": 2, "videoId": vid, "engineVersion": 3, "episodes": ep_map},
            )
            if resp.get("ok"):
                for ep_s in ep_map.keys():
                    did = f"{vid}_{ep_s}"
                    if did in new_ids:
                        ok_manifest_map[str(vid)].append(int(ep_s))
                        ok_new_ids.append(did)
            else:
                print(f"[WARN] cc-series/{vid} response: {resp}")
                for ep_s in ep_map.keys():
                    did = f"{vid}_{ep_s}"
                    uploaded_ok.discard(did)
                    failed_ids.add(did)
        except Exception as exc:
            print(f"[WARN] cc-series/{vid} failed: {exc}")
            for ep_s in ep_map.keys():
                did = f"{vid}_{ep_s}"
                uploaded_ok.discard(did)
                failed_ids.add(did)

    if ok_new_ids:
        now_iso = _now_iso()
        try:
            _post_with_retry(
                f"{admin_base}/admin/cc-manifest",
                {"v": 2, "series": {k: sorted(set(v)) for k, v in ok_manifest_map.items()}},
            )
            _post_with_retry(
                f"{admin_base}/admin/cc-index",
                {"updatedAt": now_iso, "ids": sorted(set(ok_new_ids))},
            )
            print(f"[R2_META] additive synced new_ids={len(ok_new_ids)}")
        except Exception as exc:
            print(f"[WARN] additive manifest/index sync failed: {exc}")
            for did in ok_new_ids:
                uploaded_ok.discard(did)
                failed_ids.add(did)

    series_updates.clear()
    new_ids.clear()
    return uploaded_ok, failed_ids


def run_apply_sync_fixes(args: argparse.Namespace, token: str) -> int:
    verified_path = Path(args.verified_jsonl)
    zip_path = Path(args.zip_path)
    if not verified_path.is_file() or not zip_path.is_file():
        print("[ERR] --verified-jsonl and --zip-path are required and must exist.", file=sys.stderr)
        return 2
    vtts = ccv.load_zip_vtts(zip_path)
    sync_rows = []
    for ln in verified_path.open(encoding="utf-8"):
        s = ln.strip()
        if not s:
            continue
        r = json.loads(s)
        if r.get("status") == "SYNC_FIX":
            sync_rows.append(r)

    print(f"[SYNC_FIX] Found {len(sync_rows)} SYNC_FIX episode(s).")
    base = cbg.find_working_base()
    vad_lock = threading.Lock()
    pending_batch: List[dict] = []
    series_updates: Dict[int, Dict[str, str]] = defaultdict(dict)
    fallback_ids: List[str] = []
    fixed_count = 0
    flush_every = max(1, int(args.flush_every or 10))

    def _flush_pending() -> None:
        nonlocal fixed_count
        if not args.upload_r2 or not pending_batch:
            return
        uploaded_ok, failed_ids = flush_r2_updates(
            args.r2_admin_base.rstrip("/"), token, "sync-fix-v2", pending_batch, series_updates, set()
        )
        fixed_count += len(uploaded_ok)
        if failed_ids:
            fallback_ids.extend(sorted(failed_ids))
        pending_batch.clear()
        series_updates.clear()

    try:
        for old_r in sync_rows:
            doc_id = old_r["doc_id"]
            old_vtt = vtts.get(doc_id, "")
            if not old_vtt:
                fallback_ids.append(doc_id)
                continue
            audio, err = extract_episode_audio(base, doc_id)
            if audio is None:
                print(f"[SYNC_ERR] {doc_id}: {err}")
                fallback_ids.append(doc_id)
                continue
            dur_ms = int(round(len(audio) / 16.0))
            lang, cues = parse_vtt_cues_ms(old_vtt)
            lag_ms = int(old_r.get("sync_lag_ms") or 0)
            shift_ms = lag_ms if "SYNC_DRIFT" in (old_r.get("flags") or []) else 0
            shifted = shift_and_clamp_cues(cues, shift_ms, dur_ms)
            if not shifted:
                fallback_ids.append(doc_id)
                continue
            cand_vtt = format_verified_vtt(lang, shifted)
            audit_ok, audit_msg = vtt_passes_content_audit(doc_id, cand_vtt)
            if not audit_ok:
                print(f"[SYNC_REJECT_AUDIT] {doc_id}: {audit_msg}")
                fallback_ids.append(doc_id)
                continue
            new_r = ccv.compute_alignment_record(doc_id, cand_vtt, audio, vad_lock)
            old_r0 = float(old_r.get("sync_r0") or 0.0)
            new_r0 = float(new_r.get("sync_r0") or 0.0)
            old_ov = float(old_r.get("overflow_sec") or 0.0)
            new_ov = float(new_r.get("overflow_sec") or 0.0)
            improved_sync = (shift_ms != 0 and new_r0 > old_r0 + 0.05) or (old_ov > 1.5 and new_ov == 0.0)
            if new_r["status"] == "PASS" and improved_sync and len(cand_vtt.encode("utf-8")) <= cbg.MAX_VTT_BYTES:
                vid_s, ep_s = doc_id.split("_", 1)
                pending_batch.append({"docId": doc_id, "vtt": cand_vtt, "claimedHere": False})
                series_updates[int(vid_s)][ep_s] = cand_vtt
                print(f"[SYNC_OK] {doc_id} shift={shift_ms}ms r0:{old_r0:.3f}->{new_r0:.3f} ov:{old_ov:.1f}->{new_ov:.1f}")
                if not args.upload_r2:
                    fixed_count += 1
                elif len(pending_batch) >= flush_every:
                    _flush_pending()
            else:
                print(f"[SYNC_ROLLBACK] {doc_id} new_status={new_r['status']} r0:{old_r0:.3f}->{new_r0:.3f} flags={new_r['flags']}")
                fallback_ids.append(doc_id)
    finally:
        _flush_pending()

    fb_path = Path(tempfile.gettempdir()) / f"sync_fix_fallback_{os.getpid()}.txt"
    fb_path.write_text("\n".join(fallback_ids) + ("\n" if fallback_ids else ""), encoding="utf-8")
    print(f"[SYNC_DONE] fixed_uploaded={fixed_count} rolled_to_regen={len(fallback_ids)} fallback={fb_path}")
    return 0


def _merge_non_overlapping_cues(
    primary: List[Tuple[int, int, str, Optional[float]]],
    extra: List[Tuple[int, int, str, Optional[float]]],
) -> List[Tuple[int, int, str, Optional[float]]]:
    kept = list(primary)
    for st, en, txt, nsp in extra:
        # Only insert if it does not meaningfully overlap an existing cue (>250ms)
        overlaps = False
        for pst, pen, _, _ in kept:
            if min(en, pen) - max(st, pst) > 250:
                overlaps = True
                break
        if not overlaps:
            kept.append((st, en, txt, nsp))
    kept.sort(key=lambda x: (x[0], x[1]))
    return kept


def transcribe_pass1_and_gapfill(
    model,
    doc_id: str,
    audio,
    vad_lock: threading.Lock,
    whisper_task: str = "translate",
) -> Tuple[str, str, dict, int]:
    """Run Pass 1 (VAD-windowed), Pass 2 (targeted gap-fill), and Pass 3 (auto sync shift)."""
    dur_ms = int(round(len(audio) / 16.0))
    with vad_lock:
        vad_segs = get_speech_timestamps(audio, VAD_WINDOW_OPTS, sampling_rate=16000)

    if not vad_segs:
        return "Mandarin", "", {"status": "SILENT_OK", "speech_cov": 1.0, "uncov_speech_sec": 0.0, "orphan_cc_ratio": 0.0, "flags": ["NO_SPEECH_VIDEO"], "vtt_cues": 0}, 0

    windows: List[List[int]] = []
    max_win_samples = 28 * 16000
    max_gap_samples = 4 * 16000
    split_vad_segs: List[Tuple[int, int]] = []
    for vs in vad_segs:
        st_i, en_i = int(vs["start"]), int(vs["end"])
        while en_i - st_i > max_win_samples:
            split_vad_segs.append((st_i, st_i + max_win_samples))
            st_i += max_win_samples
        if en_i > st_i:
            split_vad_segs.append((st_i, en_i))
    for st_i, en_i in split_vad_segs:
        if windows and (en_i - windows[-1][0]) <= max_win_samples and (st_i - windows[-1][1]) <= max_gap_samples:
            windows[-1][1] = en_i
        else:
            windows.append([st_i, en_i])

    longest_wst, longest_wen = max(windows, key=lambda w: w[1] - w[0])
    longest_slice = audio[longest_wst : min(longest_wen, longest_wst + 30 * 16000)]
    detected_lang = "zh"
    detected_prob = 0.0
    if hasattr(model, "detect_language"):
        try:
            dl_res = model.detect_language(longest_slice)
            if isinstance(dl_res, tuple) and len(dl_res) >= 2:
                cand_lang = str(dl_res[0] or "").lower()
                detected_prob = float(dl_res[1] or 0.0)
                if (cand_lang in ("zh", "ja", "ko", "en") and detected_prob >= 0.70) or detected_prob >= 0.75:
                    detected_lang = cand_lang
        except Exception:
            pass
    else:
        try:
            _, d_info = model.transcribe(
                longest_slice,
                task=whisper_task,
                vad_filter=False,
                beam_size=1,
                without_timestamps=True,
            )
            cand_lang = str(getattr(d_info, "language", "") or "").lower()
            detected_prob = float(getattr(d_info, "language_probability", 0.0) or 0.0)
            if (cand_lang in ("zh", "ja", "ko", "en") and detected_prob >= 0.70) or detected_prob >= 0.75:
                detected_lang = cand_lang
        except Exception:
            pass

    def _run_window(chunk, off_ms: int, lang_hint: str, nsp_th: float, lp_th: float, temps):
        kwargs = {
            "task": whisper_task,
            "language": lang_hint,
            "word_timestamps": True,
            "vad_filter": False,
            "no_speech_threshold": nsp_th,
            "log_prob_threshold": lp_th,
            "compression_ratio_threshold": 2.8,
            "beam_size": 5,
            "temperature": temps,
            "condition_on_previous_text": False,
        }
        w_iter, _ = model.transcribe(chunk, **kwargs)
        w_segs = list(w_iter)
        w_cjk = sum(len(cbg.FOREIGN_SCRIPT_RE.findall(str(getattr(s, "text", "") or ""))) for s in w_segs)
        if whisper_task == "translate" and lang_hint != "zh" and w_cjk >= 15:
            r_iter, _ = model.transcribe(chunk, **{**kwargs, "language": "zh"})
            r_segs = list(r_iter)
            r_cjk = sum(len(cbg.FOREIGN_SCRIPT_RE.findall(str(getattr(s, "text", "") or ""))) for s in r_segs)
            if r_cjk < w_cjk:
                w_segs = r_segs
        chunk_ms = int(round(len(chunk) / 16.0))
        out = []
        for s in w_segs:
            for a_ms, b_ms, txt, nsp in cbg.align_translated_segment(s):
                if a_ms >= chunk_ms:
                    continue
                b_clamped = min(b_ms, chunk_ms + 250)
                if b_clamped > a_ms:
                    out.append((a_ms + off_ms, b_clamped + off_ms, txt, nsp))
        return out

    # Pass 1: VAD-windowed transcription
    raw_p1: List[Tuple[int, int, str, Optional[float]]] = []
    for wst, wen in windows:
        chunk = audio[wst:wen]
        if len(chunk) < 1600:
            continue
        raw_p1.extend(_run_window(chunk, int(round(wst / 16.0)), detected_lang, 0.95, -2.0, (0.0, 0.2, 0.4)))

    lang_name = cbg.LANG_MAP.get(detected_lang, detected_lang[:24].capitalize() or "Mandarin")
    cues_p1 = cbg.sanitize_cues(raw_p1)
    if cues_p1:
        cues_p1 = shift_and_clamp_cues(cues_p1, 0, dur_ms)
    best_vtt = format_verified_vtt(lang_name, cues_p1) if cues_p1 else ""
    best_rec = ccv.compute_alignment_record(doc_id, best_vtt, audio, vad_lock)
    best_cues = cues_p1
    best_score = quality_score(best_rec) if cues_p1 else -9999.0

    # Pass 2: Targeted gap-fill on remaining uncovered speech windows
    need_gapfill = (
        float(best_rec.get("uncov_speech_sec", 0.0)) >= 12.0
        or (float(best_rec.get("vad_speech_sec", 0.0)) >= 15.0 and float(best_rec.get("speech_cov", 1.0)) < 0.78)
    )
    if need_gapfill and best_rec.get("uncov_windows"):
        raw_extra: List[Tuple[int, int, str, Optional[float]]] = []
        for s_sec, e_sec in best_rec["uncov_windows"]:
            gst = max(0, int((float(s_sec) - 0.4) * 16000))
            gen = min(len(audio), int((float(e_sec) + 0.4) * 16000))
            # Split very long gaps (>28s) cleanly into chunks
            pos = gst
            while pos < gen:
                end_pos = min(gen, pos + max_win_samples)
                chunk = audio[pos:end_pos]
                if len(chunk) >= 1600:
                    raw_extra.extend(
                        _run_window(chunk, int(round(pos / 16.0)), detected_lang, 0.98, -2.5, (0.0, 0.2, 0.4, 0.6))
                    )
                pos = end_pos
        if raw_extra:
            cues_extra = cbg.sanitize_cues(raw_extra)
            merged_raw = _merge_non_overlapping_cues(
                [(st, en, txt, None) for st, en, txt in cues_p1],
                [(st, en, txt, None) for st, en, txt in cues_extra],
            )
            cues_p2 = cbg.sanitize_cues(merged_raw)
            if cues_p2:
                cues_p2 = shift_and_clamp_cues(cues_p2, 0, dur_ms)
            if cues_p2:
                vtt_p2 = format_verified_vtt(lang_name, cues_p2)
                rec_p2 = ccv.compute_alignment_record(doc_id, vtt_p2, audio, vad_lock)
                score_p2 = quality_score(rec_p2)
                if score_p2 > best_score:
                    best_vtt, best_rec, best_cues, best_score = vtt_p2, rec_p2, cues_p2, score_p2

    # Pass 3: Auto sync shift + clamp
    lag_ms = int(best_rec.get("sync_lag_ms") or 0)
    if (
        best_cues
        and abs(lag_ms) >= 500
        and float(best_rec.get("sync_gain") or 0.0) >= 0.08
        and float(best_rec.get("sync_best_r") or 0.0) >= 0.45
    ):
        shifted_cues = shift_and_clamp_cues(best_cues, lag_ms, dur_ms)
        if shifted_cues:
            s_vtt = format_verified_vtt(lang_name, shifted_cues)
            s_rec = ccv.compute_alignment_record(doc_id, s_vtt, audio, vad_lock)
            if float(s_rec.get("sync_r0") or 0.0) > float(best_rec.get("sync_r0") or 0.0) + 0.03:
                best_vtt, best_rec, best_cues = s_vtt, s_rec, shifted_cues

    return lang_name, best_vtt, best_rec, len(best_cues)


def load_prev_failed_ids(out_jsonl: Path) -> Set[str]:
    latest_action: Dict[str, str] = {}
    if not out_jsonl.is_file():
        return set()
    for ln in out_jsonl.open(encoding="utf-8"):
        s = ln.strip()
        if not s:
            continue
        try:
            obj = json.loads(s)
            if isinstance(obj.get("doc_id"), str):
                latest_action[obj["doc_id"]] = str(obj.get("action") or "")
        except json.JSONDecodeError:
            continue
    return {did for did, act in latest_action.items() if act == "UPLOAD_FAILED"}


def load_done_ids(out_jsonl: Path) -> Set[str]:
    done: Set[str] = set()
    if not out_jsonl.is_file():
        return done
    for ln in out_jsonl.open(encoding="utf-8"):
        s = ln.strip()
        if not s:
            continue
        try:
            obj = json.loads(s)
            act = str(obj.get("action") or "")
            if isinstance(obj.get("doc_id"), str) and act not in {"ERROR", "STREAM_ERROR", "UPLOAD_FAILED"} and not act.startswith("DRYRUN_"):
                done.add(obj["doc_id"])
        except json.JSONDecodeError:
            continue
    return done


def run_phase2_regen(args: argparse.Namespace, token: str) -> int:
    targets_path = Path(args.targets_json)
    if not targets_path.is_file():
        print(f"[ERR] --targets-json not found: {targets_path}", file=sys.stderr)
        return 2
    all_targets = json.loads(targets_path.read_text(encoding="utf-8"))
    if args.episode_ids_file.strip():
        wanted = {
            ln.strip().split()[0]
            for ln in Path(args.episode_ids_file.strip()).read_text(encoding="utf-8").splitlines()
            if ln.strip() and DOC_ID_RE.match(ln.strip().split()[0])
        }
        all_targets = [t for t in all_targets if t["doc_id"] in wanted]
        missing_w = wanted - {t["doc_id"] for t in all_targets}
        if args.mode_filter in ("all", "regen"):
            for d in sorted(missing_w):
                all_targets.append({"doc_id": d, "mode": "regen", "old_flags": []})
    if args.mode_filter != "all":
        all_targets = [
            t for t in all_targets if str(t.get("mode") or "regen") == args.mode_filter
        ]

    if args.shard_count <= 0 or not (0 <= args.shard_index < args.shard_count):
        raise ValueError(f"Invalid shard args: shard_index={args.shard_index} shard_count={args.shard_count}")
    shard_targets = [t for i, t in enumerate(all_targets) if i % args.shard_count == args.shard_index]
    out_jsonl = Path(args.out_jsonl)
    out_jsonl.parent.mkdir(parents=True, exist_ok=True)
    done_ids = set() if args.force else load_done_ids(out_jsonl)
    prev_failed_ids = set() if args.force else load_prev_failed_ids(out_jsonl)
    todo = [t for t in shard_targets if t["doc_id"] not in done_ids]
    if args.limit > 0:
        todo = todo[: args.limit]

    device = cbg.detect_device(args.device)
    if device == "cuda":
        cbg._preload_cuda12_libs()
    compute_type = args.compute_type
    if compute_type == "auto":
        compute_type = "float16" if device == "cuda" else "int8"

    model_name = "large-v3" if args.mode == "large-v3-translate" else "medium"
    worker_id = args.worker_id.strip() or f"p2-s{args.shard_index}of{args.shard_count}-{os.getpid()}"
    admin_base = args.r2_admin_base.rstrip("/")
    public_base = args.r2_public_base.rstrip("/")

    print(
        f"[INIT] mode={args.mode} model={model_name} device={device} compute={compute_type} "
        f"shard={args.shard_index}/{args.shard_count} shard_total={len(shard_targets)} "
        f"done={len(done_ids)} todo={len(todo)} worker_id={worker_id}"
    )
    if not todo:
        print("[DONE] Nothing to process in this shard.")
        return 0

    from faster_whisper import WhisperModel

    model = WhisperModel(model_name, device=device, compute_type=compute_type)
    base = cbg.find_working_base()
    vad_lock = threading.Lock()
    stop_event = threading.Event()

    def _on_sig(signum, _frame):
        if not stop_event.is_set():
            print(f"[SIGNAL] {signum}: flushing pending R2 uploads and exiting cleanly...")
        stop_event.set()

    for sig in (signal.SIGINT, signal.SIGTERM):
        try:
            signal.signal(sig, _on_sig)
        except Exception:
            pass

    pending_batch: List[dict] = []
    pending_logs: Dict[str, dict] = {}
    series_updates: Dict[int, Dict[str, str]] = defaultdict(dict)
    new_ids_pending: Set[str] = set()
    counts: Dict[str, int] = defaultdict(int)
    t_start = time.time()

    with out_jsonl.open("a", encoding="utf-8") as log_fp:
        def _flush_and_log() -> None:
            if not pending_batch:
                return
            uploaded_ok, failed_ids = flush_r2_updates(
                admin_base, token, worker_id, pending_batch, series_updates, new_ids_pending
            )
            for did, rec_l in list(pending_logs.items()):
                if did in uploaded_ok:
                    counts[rec_l["action"]] += 1
                    log_fp.write(json.dumps(rec_l, ensure_ascii=False) + "\n")
                else:
                    counts["UPLOAD_FAILED"] += 1
                    log_fp.write(json.dumps({"doc_id": did, "action": "UPLOAD_FAILED"}) + "\n")
            pending_logs.clear()
            log_fp.flush()

        try:
            for idx, item in enumerate(todo, start=1):
                if stop_event.is_set():
                    break
                if args.max_minutes > 0 and (time.time() - t_start) >= args.max_minutes * 60:
                    print(
                        f"[TIMEOUT] Reached max_minutes={args.max_minutes}; flushing pending R2 updates."
                    )
                    break
                doc_id = item["doc_id"]
                mode = str(item.get("mode") or "regen")
                t0 = time.time()
                claimed = False
                try:
                    old_vtt = ""
                    if not args.force:
                        old_vtt = fetch_live_r2_vtt(public_base, doc_id)
                        if VERIFIED_TAG in old_vtt:
                            if args.upload_r2 and doc_id in prev_failed_ids:
                                vid_s, ep_s = doc_id.split("_", 1)
                                try:
                                    cbg.http_json(
                                        f"{admin_base}/admin/cc-series/{int(vid_s)}",
                                        method="POST",
                                        body=json.dumps({
                                            "v": 2,
                                            "videoId": int(vid_s),
                                            "engineVersion": 3,
                                            "episodes": {ep_s: old_vtt},
                                        }).encode("utf-8"),
                                        headers={"Authorization": f"Bearer {token}", "Content-Type": "application/json"},
                                        timeout=60,
                                    )
                                    if mode == "new":
                                        cbg.http_json(
                                            f"{admin_base}/admin/cc-manifest",
                                            method="POST",
                                            body=json.dumps({"v": 2, "series": {vid_s: [int(ep_s)]}}).encode("utf-8"),
                                            headers={"Authorization": f"Bearer {token}", "Content-Type": "application/json"},
                                            timeout=60,
                                        )
                                        cbg.http_json(
                                            f"{admin_base}/admin/cc-index",
                                            method="POST",
                                            body=json.dumps({"updatedAt": _now_iso(), "ids": [doc_id]}).encode("utf-8"),
                                            headers={"Authorization": f"Bearer {token}", "Content-Type": "application/json"},
                                            timeout=60,
                                        )
                                    prev_failed_ids.discard(doc_id)
                                except Exception as ser_exc:
                                    counts["UPLOAD_FAILED"] += 1
                                    log_fp.write(json.dumps({"doc_id": doc_id, "action": "UPLOAD_FAILED", "err": str(ser_exc)[:160]}) + "\n")
                                    log_fp.flush()
                                    continue
                            rec_log = {"doc_id": doc_id, "action": "ALREADY_VERIFIED_V2", "elapsed_sec": round(time.time() - t0, 2)}
                            log_fp.write(json.dumps(rec_log, ensure_ascii=False) + "\n")
                            log_fp.flush()
                            counts["ALREADY_VERIFIED_V2"] += 1
                            continue
                    elif mode == "regen":
                        old_vtt = fetch_live_r2_vtt(public_base, doc_id)

                    if args.upload_r2 and not args.no_claim_r2 and mode == "new":
                        ok_claim, claim_reason = cbg.claim_r2_episode(admin_base, token, doc_id, worker_id)
                        if not ok_claim:
                            counts["ALREADY_EXISTS" if claim_reason == "exists" else "LEASE_BUSY"] += 1
                            continue
                        claimed = True

                    audio, err = extract_episode_audio(base, doc_id)
                    if audio is None:
                        counts["STREAM_ERROR"] += 1
                        log_fp.write(json.dumps({"doc_id": doc_id, "action": "STREAM_ERROR", "err": err, "elapsed_sec": round(time.time() - t0, 2)}) + "\n")
                        log_fp.flush()
                        print(f"[ERR] {doc_id}: {err}")
                        continue

                    old_rec = None
                    old_score = -9999.0
                    if mode == "regen" and old_vtt:
                        old_rec = ccv.compute_alignment_record(doc_id, old_vtt, audio, vad_lock)
                        old_score = quality_score(old_rec)
                        if old_rec["status"] == "PASS" and not args.force:
                            counts["ALREADY_PASS"] += 1
                            rec_log = {
                                "doc_id": doc_id,
                                "action": "ALREADY_PASS",
                                "old_cov": old_rec["speech_cov"],
                                "old_uncov": old_rec["uncov_speech_sec"],
                                "old_status": old_rec["status"],
                                "elapsed_sec": round(time.time() - t0, 2),
                            }
                            log_fp.write(json.dumps(rec_log, ensure_ascii=False) + "\n")
                            log_fp.flush()
                            continue

                    lang_name, new_vtt, new_rec, new_cue_count = transcribe_pass1_and_gapfill(
                        model, doc_id, audio, vad_lock, whisper_task="translate"
                    )
                    new_score = quality_score(new_rec) if new_cue_count > 0 else -9999.0

                    accept = False
                    action = "KEPT_EXISTING"
                    audit_reason = "ok"

                    if new_cue_count <= 0:
                        action = "CONFIRMED_EMPTY" if mode == "new" else "KEPT_EXISTING_EMPTY_NEW"
                    else:
                        audit_ok, audit_reason = vtt_passes_content_audit(doc_id, new_vtt)
                        if not audit_ok:
                            action = f"REJECT_AUDIT"
                        elif len(new_vtt.encode("utf-8")) > cbg.MAX_VTT_BYTES:
                            action = "REJECT_SIZE"
                        elif mode == "new" or not old_rec:
                            accept = True
                            action = "UPLOADED_NEW"
                        else:
                            old_flags = set(old_rec.get("flags") or [])
                            new_flags = set(new_rec.get("flags") or [])
                            old_sev = len(old_flags & ccv.SEVERE_FLAGS)
                            new_sev = len(new_flags & ccv.SEVERE_FLAGS)
                            if (
                                new_score > old_score + 1.0
                                or (
                                    float(new_rec.get("speech_cov", 0.0)) > float(old_rec.get("speech_cov", 0.0)) + 0.02
                                    and new_sev <= old_sev
                                    and new_score >= old_score - 1.0
                                )
                                or (new_sev < old_sev and new_score >= old_score - 3.0)
                                or ("WRONG_LANG_TAG" in old_flags and "WRONG_LANG_TAG" not in new_flags and new_sev <= old_sev)
                                or ("DURATION_OVERFLOW_SEVERE" in old_flags and "DURATION_OVERFLOW_SEVERE" not in new_flags and new_sev <= old_sev)
                            ):
                                accept = True
                                action = "IMPROVED"
                            else:
                                action = "KEPT_EXISTING"

                    if accept and not args.upload_r2:
                        action = f"DRYRUN_{action}"

                    rec_log = {
                        "doc_id": doc_id,
                        "mode": mode,
                        "action": action,
                        "audit": audit_reason,
                        "lang": lang_name,
                        "old_cov": old_rec.get("speech_cov") if old_rec else None,
                        "new_cov": new_rec.get("speech_cov"),
                        "old_uncov": old_rec.get("uncov_speech_sec") if old_rec else None,
                        "new_uncov": new_rec.get("uncov_speech_sec"),
                        "old_status": old_rec.get("status") if old_rec else None,
                        "new_status": new_rec.get("status"),
                        "old_cues": old_rec.get("vtt_cues") if old_rec else 0,
                        "new_cues": new_cue_count,
                        "elapsed_sec": round(time.time() - t0, 2),
                    }
                    if accept and args.upload_r2:
                        vid_s, ep_s = doc_id.split("_", 1)
                        pending_batch.append({"docId": doc_id, "vtt": new_vtt, "claimedHere": claimed})
                        pending_logs[doc_id] = rec_log
                        series_updates[int(vid_s)][ep_s] = new_vtt
                        if mode == "new" or not old_rec:
                            new_ids_pending.add(doc_id)
                        claimed = False  # upload_vtt_batch_tolerant releases on upload/failure
                        if len(pending_batch) >= args.flush_every:
                            _flush_and_log()
                    else:
                        counts[action] += 1
                        log_fp.write(json.dumps(rec_log, ensure_ascii=False) + "\n")
                        log_fp.flush()
                    print(
                        f"[IMP] {idx}/{len(todo)} {doc_id} {action} "
                        f"cov:{rec_log['old_cov']}->{rec_log['new_cov']} "
                        f"uncov:{rec_log['old_uncov']}->{rec_log['new_uncov']} "
                        f"cues:{rec_log['old_cues']}->{rec_log['new_cues']} "
                        f"status:{rec_log['old_status']}->{rec_log['new_status']} "
                        f"t={rec_log['elapsed_sec']}s"
                    )
                except Exception as exc:
                    counts["ERROR"] += 1
                    print(f"[ERR] {doc_id}: {type(exc).__name__}: {exc}")
                    log_fp.write(json.dumps({"doc_id": doc_id, "action": "ERROR", "err": str(exc)[:180]}) + "\n")
                    log_fp.flush()
                finally:
                    if claimed and args.upload_r2:
                        cbg.release_r2_episode(admin_base, token, doc_id, worker_id)

        except BaseException:
            if args.upload_r2 and pending_batch:
                try:
                    _flush_and_log()
                except Exception:
                    pass
            raise
        if args.upload_r2 and pending_batch:
            _flush_and_log()

    print(f"[DONE] elapsed={time.time()-t_start:.1f}s counts={dict(counts)}")
    return 0


def main() -> int:
    try:
        sys.stdout.reconfigure(line_buffering=True)
    except Exception:
        pass
    parser = argparse.ArgumentParser(description="AuraStream Phase 2 self-verifying CC improver.")
    parser.add_argument("--apply-sync-fixes", action="store_true")
    parser.add_argument("--verified-jsonl", default="")
    parser.add_argument("--zip-path", default="")
    parser.add_argument("--targets-json", default="")
    parser.add_argument("--episode-ids-file", default="")
    parser.add_argument("--out-jsonl", default="/tmp/phase2_out.jsonl")
    parser.add_argument("--shard-index", type=int, default=0)
    parser.add_argument("--shard-count", type=int, default=1)
    parser.add_argument("--mode-filter", choices=["all", "regen", "new"], default="all")
    parser.add_argument("--max-minutes", type=int, default=0)
    parser.add_argument("--limit", type=int, default=0)
    parser.add_argument("--flush-every", type=int, default=10)
    parser.add_argument("--mode", choices=["large-v3-translate", "medium-translate"], default="large-v3-translate")
    parser.add_argument("--device", choices=["auto", "cuda", "cpu"], default="auto")
    parser.add_argument("--compute-type", default="auto")
    parser.add_argument("--worker-id", default="")
    parser.add_argument("--no-claim-r2", action="store_true")
    parser.add_argument("--force", action="store_true")
    parser.add_argument("--upload-r2", action="store_true")
    parser.add_argument("--r2-admin-base", default=cbg.DEFAULT_R2_ADMIN_BASE)
    parser.add_argument("--r2-public-base", default=cbg.DEFAULT_R2_PUBLIC_BASE)
    args = parser.parse_args()

    token = os.environ.get("CC_UPLOAD_TOKEN", "").strip()
    if args.upload_r2 and not token:
        print("[ERR] CC_UPLOAD_TOKEN env var required for --upload-r2.", file=sys.stderr)
        return 2

    if args.apply_sync_fixes:
        return run_apply_sync_fixes(args, token)
    return run_phase2_regen(args, token)


if __name__ == "__main__":
    raise SystemExit(main())
