#!/usr/bin/env python3
"""
AuraStream R2 Closed-Caption Auditor & Repair Utility.
Reuses cc_batch_generator's unified hallucination, bilingual-CJK, and repetition filters.
Zero hardcoded secrets: reads CC_UPLOAD_TOKEN from the environment or --r2-token.
"""
from __future__ import annotations

import argparse
import json
import os
import re
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
from collections import Counter, defaultdict
from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path
from typing import Dict, List, Optional, Set, Tuple

SCRIPT_DIR = Path(__file__).resolve().parent
if str(SCRIPT_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPT_DIR))

from cc_batch_generator import (
    CJK_RE,
    DEFAULT_R2_ADMIN_BASE,
    DEFAULT_R2_PUBLIC_BASE,
    DOC_ID_RE,
    EMOJI_RE,
    INTRA_CUE_REPEAT_RE,
    MAX_VTT_BYTES,
    build_and_upload_pack,
    clean_bilingual_cjk_and_repeats,
    format_webvtt,
    is_likely_hallucination,
    sanitize_cues,
    upload_vtt_batch_tolerant,
)

USER_AGENT = "AuraStream-CC-Audit/1.0"
TIME_RE = re.compile(
    r"^(?:(\d{2}):)?(\d{2}):(\d{2})\.(\d{3})\s*-->\s*(?:(\d{2}):)?(\d{2}):(\d{2})\.(\d{3})(?:\s.*)?$"
)
NON_LATIN_RE = re.compile(
    r"[\u0400-\u04ff\u0600-\u06ff\u0900-\u097f\u0e00-\u0e7f\u3400-\u4dbf\u4e00-\u9fff\u3040-\u30ff\uac00-\ud7af\uf900-\ufaff]"
)
INTRA_REPEAT_AUDIT_RE = INTRA_CUE_REPEAT_RE


def _to_ms(h: Optional[str], m: str, s: str, ms: str) -> int:
    return ((int(h or 0) * 60 + int(m)) * 60 + int(s)) * 1000 + int(ms)


def http_get_bytes(url: str, token: str = "", timeout: int = 25) -> bytes:
    headers = {"User-Agent": USER_AGENT}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(url, headers=headers)
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return resp.read()


def http_post_json(url: str, payload: dict, token: str, timeout: int = 45) -> dict:
    raw = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(
        url,
        data=raw,
        method="POST",
        headers={
            "Authorization": f"Bearer {token}",
            "Content-Type": "application/json; charset=utf-8",
            "User-Agent": USER_AGENT,
        },
    )
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode("utf-8", errors="replace"))


def parse_vtt_full(vtt_text: str) -> Tuple[str, List[Tuple[int, int, str]], List[str]]:
    """Parse VTT text into (language, cues[(start_ms, end_ms, text)], structural_errors)."""
    errors: List[str] = []
    if not isinstance(vtt_text, str) or not vtt_text.strip():
        return "English", [], ["empty_or_non_string"]
    if "\ufffd" in vtt_text:
        errors.append("utf8_replacement_char")
    cleaned = vtt_text.lstrip("\ufeff").strip()
    if not cleaned.startswith("WEBVTT"):
        errors.append("missing_webvtt_header")

    language = "English"
    cues: List[Tuple[int, int, str]] = []
    lines = cleaned.replace("\r\n", "\n").replace("\r", "\n").splitlines()
    i = 0
    bad_ts = 0
    while i < len(lines):
        line = lines[i].strip()
        if line.lower().startswith("note language:"):
            lang_val = line.split(":", 1)[1].strip()
            if lang_val:
                language = lang_val
            i += 1
            continue
        if "-->" in line:
            m = TIME_RE.match(line)
            if not m:
                bad_ts += 1
                i += 1
                continue
            st = _to_ms(*m.groups()[:4])
            en = _to_ms(*m.groups()[4:])
            i += 1
            txt_lines: List[str] = []
            while i < len(lines) and lines[i].strip() != "":
                txt_lines.append(lines[i].strip())
                i += 1
            cues.append((st, en, " ".join(txt_lines).strip()))
        else:
            i += 1
    if bad_ts:
        errors.append(f"malformed_timestamp:{bad_ts}")
    if not cues:
        errors.append("zero_cues")
    return language, cues, errors


def list_all_r2_keys(admin_base: str, token: str) -> Tuple[Set[str], Set[int]]:
    vtt_ids: Set[str] = set()
    series_bundle_ids: Set[int] = set()
    cursor: Optional[str] = None
    while True:
        qs = f"?cursor={urllib.parse.quote(cursor)}" if cursor else ""
        data = None
        last_exc: Optional[Exception] = None
        for attempt in range(3):
            try:
                data = json.loads(http_get_bytes(f"{admin_base.rstrip('/')}/admin/cc-list{qs}", token=token))
                break
            except Exception as exc:
                last_exc = exc
                if attempt < 2:
                    time.sleep(1.0 * (attempt + 1))
        if data is None:
            raise last_exc if last_exc is not None else RuntimeError("list_all_r2_keys failed")
        for k in data.get("keys") or []:
            m_vtt = re.match(r"^cc/(\d+_\d+)\.vtt$", k)
            if m_vtt:
                vtt_ids.add(m_vtt.group(1))
                continue
            m_ser = re.match(r"^cc/series/(\d+)\.json$", k)
            if m_ser:
                series_bundle_ids.add(int(m_ser.group(1)))
        if not data.get("truncated") or not data.get("cursor"):
            break
        cursor = data["cursor"]
    return vtt_ids, series_bundle_ids


def analyze_vtt(doc_id: str, vtt_text: str) -> dict:
    lang, cues, struct_errors = parse_vtt_full(vtt_text)
    halluc_cues = 0
    cjk_cues = 0
    non_latin_cues = 0
    mega_cues = 0
    intra_repeat_cues = 0
    has_emoji = False
    max_consec = 0
    last_norm = ""
    cur_consec = 0
    prev_st = -1
    non_mono = 0
    non_pos = 0
    for st, en, txt in cues:
        if en <= st:
            non_pos += 1
        if st < prev_st:
            non_mono += 1
        prev_st = st
        if is_likely_hallucination(txt):
            halluc_cues += 1
        if CJK_RE.search(txt):
            cjk_cues += 1
        if NON_LATIN_RE.search(txt):
            non_latin_cues += 1
        if len(txt) > 180:
            mega_cues += 1
        if INTRA_REPEAT_AUDIT_RE.search(txt):
            intra_repeat_cues += 1
        if EMOJI_RE.search(txt):
            has_emoji = True
        norm = re.sub(r"[^\w]+", " ", txt.lower(), flags=re.UNICODE).strip()
        if norm and norm == last_norm:
            cur_consec += 1
        else:
            last_norm = norm
            cur_consec = 1
        if cur_consec > max_consec:
            max_consec = cur_consec

    raw_for_sanitize = [(st, en, txt, None) for st, en, txt in cues]
    cleaned_cues = sanitize_cues(raw_for_sanitize)
    quality_changed = bool(struct_errors or non_pos or non_mono)
    if not quality_changed:
        if len(cleaned_cues) != len(cues):
            quality_changed = True
        else:
            for (o_st, o_en, o_txt), (c_st, c_en, c_txt) in zip(cues, cleaned_cues):
                if o_st != c_st or o_en != c_en or o_txt != c_txt:
                    quality_changed = True
                    break
    cleaned_vtt = format_webvtt(lang, cleaned_cues) if cleaned_cues else ""
    if cleaned_vtt:
        header_lines = vtt_text.lstrip("\ufeff").replace("\r\n", "\n").replace("\r", "\n").splitlines()[:10]
        has_verified_v2 = False
        for hln in header_lines:
            hs = hln.strip()
            if "-->" in hs:
                break
            if hs == "NOTE VerifiedV2: 1":
                has_verified_v2 = True
                break
        if has_verified_v2 and "NOTE VerifiedV2: 1" not in cleaned_vtt.splitlines()[:10]:
            out_lines = cleaned_vtt.splitlines()
            insert_at = 1
            for hi, hln in enumerate(out_lines[:6]):
                if hln.strip().lower().startswith("note language:"):
                    insert_at = hi + 1
                    break
            out_lines.insert(insert_at, "NOTE VerifiedV2: 1")
            cleaned_vtt = "\n".join(out_lines) + ("\n" if cleaned_vtt.endswith("\n") else "")
    return {
        "doc_id": doc_id,
        "lang": lang,
        "struct_errors": struct_errors,
        "non_pos": non_pos,
        "non_mono": non_mono,
        "has_emoji": has_emoji,
        "orig_cues": len(cues),
        "cleaned_cues": len(cleaned_cues),
        "halluc_cues": halluc_cues,
        "cjk_cues": cjk_cues,
        "non_latin_cues": non_latin_cues,
        "mega_cues": mega_cues,
        "intra_repeat_cues": intra_repeat_cues,
        "max_consec_repeat": max_consec,
        "quality_changed": quality_changed,
        "cleaned_vtt": cleaned_vtt,
    }


def fetch_series_bundle(public_base: str, sid: int, ts: int) -> Tuple[int, Optional[dict], str]:
    url = f"{public_base.rstrip('/')}/cc/series/{sid}.json?t={ts}"
    try:
        obj = json.loads(http_get_bytes(url, timeout=20))
        eps = obj.get("episodes") if isinstance(obj, dict) else None
        if not isinstance(eps, dict):
            return sid, None, "bad_shape"
        return sid, eps, "ok"
    except urllib.error.HTTPError as exc:
        return sid, None, f"http_{exc.code}"
    except Exception as exc:
        return sid, None, f"err_{type(exc).__name__}"


def fetch_single_vtt(public_base: str, doc_id: str, ts: int) -> Tuple[str, Optional[str], str]:
    url = f"{public_base.rstrip('/')}/cc/{doc_id}.vtt?t={ts}"
    try:
        text = http_get_bytes(url, timeout=20).decode("utf-8", errors="replace")
        return doc_id, text, "ok"
    except urllib.error.HTTPError as exc:
        return doc_id, None, f"http_{exc.code}"
    except Exception as exc:
        return doc_id, None, f"err_{type(exc).__name__}"


def main() -> int:
    parser = argparse.ArgumentParser(description="Audit and repair AuraStream R2 closed captions.")
    parser.add_argument("--r2-admin-base", default=DEFAULT_R2_ADMIN_BASE)
    parser.add_argument("--r2-public-base", default=DEFAULT_R2_PUBLIC_BASE)
    parser.add_argument("--r2-token", default=os.environ.get("CC_UPLOAD_TOKEN", ""))
    parser.add_argument("--repair", action="store_true", help="Upload cleaned VTTs and update affected series bundles.")
    parser.add_argument("--audit-only", action="store_true", help="Read-only audit (default when --repair not set).")
    parser.add_argument("--sync-pack", action="store_true", help="Rebuild and upload full ZIP/index/manifest from R2.")
    parser.add_argument("--delete-ids-file", default="", help="Optional newline-separated docIds file to delete from R2 via /admin/cc-delete.")
    parser.add_argument("--report-json", default="/tmp/cc_audit_report.json")
    parser.add_argument("--workers", type=int, default=24)
    args = parser.parse_args()

    do_repair = bool(args.repair and not args.audit_only)
    token = (args.r2_token or "").strip()
    if (do_repair or args.sync_pack or args.delete_ids_file.strip()) and not token:
        print("[ERR] --repair, --sync-pack, and --delete-ids-file require CC_UPLOAD_TOKEN env var or --r2-token.", file=sys.stderr)
        return 2

    admin_base = args.r2_admin_base.rstrip("/")
    if args.delete_ids_file.strip():
        del_path = Path(args.delete_ids_file.strip())
        if not del_path.is_file():
            print(f"[ERR] --delete-ids-file not found: {del_path}", file=sys.stderr)
            return 2
        del_ids = sorted({
            ln.strip().split()[0]
            for ln in del_path.read_text(encoding="utf-8").splitlines()
            if ln.strip() and DOC_ID_RE.match(ln.strip().split()[0])
        })
        if not del_ids:
            print("[DELETE] No valid docIds found in file.")
            return 0
        total_deleted = 0
        all_ok = True
        for i in range(0, len(del_ids), 100):
            chunk = del_ids[i : i + 100]
            try:
                resp = http_post_json(f"{admin_base}/admin/cc-delete", {"docIds": chunk}, token=token, timeout=120)
            except urllib.error.HTTPError as exc:
                if exc.code == 502:
                    raw_body = exc.read().decode("utf-8", errors="replace")
                    try:
                        resp = json.loads(raw_body)
                    except Exception:
                        resp = {"ok": False, "deleted": 0, "failedSeries": [], "raw": raw_body[:200]}
                    all_ok = False
                else:
                    raise
            ok = bool(resp.get("ok"))
            total_deleted += int(resp.get("deleted") or 0)
            if not ok:
                all_ok = False
            print(f"[DELETE_BATCH] {i // 100 + 1}: ok={ok} deleted={resp.get('deleted')} failedSeries={len(resp.get('failedSeries') or [])}")
        print(f"[DELETE_DONE] requested={len(del_ids)} deleted={total_deleted} ok={all_ok}")
        if not do_repair and not args.sync_pack:
            return 0 if all_ok else 1

    ts = int(time.time())
    t0 = time.time()
    public_base = args.r2_public_base.rstrip("/")

    manifest = json.loads(http_get_bytes(f"{public_base}/cc/manifest.json?t={ts}"))
    index_data = json.loads(http_get_bytes(f"{public_base}/cc/index.json?t={ts}"))
    manifest_ids: Set[str] = {
        f"{sid}_{ep}" for sid, eps in (manifest.get("series") or {}).items() for ep in eps
    }
    index_ids: Set[str] = set(index_data.get("ids") or [])

    r2_vtt_ids: Set[str] = set()
    r2_series_ids: Set[int] = set()
    if token:
        r2_vtt_ids, r2_series_ids = list_all_r2_keys(admin_base, token)
    else:
        r2_series_ids = {int(s) for s in (manifest.get("series") or {}).keys() if str(s).isdigit()}

    all_series_ids = sorted(
        {int(s) for s in (manifest.get("series") or {}).keys() if str(s).isdigit()} | r2_series_ids
    )

    vtts: Dict[str, str] = {}
    bundle_errors: List[Tuple[int, str]] = []
    with ThreadPoolExecutor(max_workers=args.workers) as ex:
        futs = [ex.submit(fetch_series_bundle, public_base, sid, ts) for sid in all_series_ids]
        for fut in as_completed(futs):
            sid, eps, st = fut.result()
            if st != "ok" or eps is None:
                bundle_errors.append((sid, st))
                continue
            for ep_k, vtt_val in eps.items():
                doc_id = f"{sid}_{ep_k}"
                if r2_vtt_ids and doc_id not in r2_vtt_ids:
                    continue
                if DOC_ID_RE.match(doc_id) and isinstance(vtt_val, str):
                    vtts[doc_id] = vtt_val

    # Fetch any individual VTTs present in R2 cc/*.vtt that aren't inside fetched series bundles yet
    missing_from_bundles = sorted(r2_vtt_ids - set(vtts.keys())) if r2_vtt_ids else []
    single_fetch_errors: List[Tuple[str, str]] = []
    if missing_from_bundles:
        with ThreadPoolExecutor(max_workers=min(args.workers, 16)) as ex:
            futs = [ex.submit(fetch_single_vtt, public_base, d, ts) for d in missing_from_bundles]
            for fut in as_completed(futs):
                doc_id, text, st = fut.result()
                if st == "ok" and text is not None:
                    vtts[doc_id] = text
                else:
                    single_fetch_errors.append((doc_id, st))

    results: List[dict] = []
    for doc_id in sorted(vtts.keys()):
        results.append(analyze_vtt(doc_id, vtts[doc_id]))

    counts = Counter()
    salvageable: List[dict] = []
    unsalvageable_pure_hallucination: List[str] = []
    heavy_untranslated_cjk_ids: List[str] = []
    unsalvageable_other: List[str] = []
    struct_error_ids: List[Tuple[str, List[str]]] = []
    drift_in_r2_not_manifest = sorted(r2_vtt_ids - manifest_ids) if r2_vtt_ids else []
    drift_in_manifest_not_r2 = sorted(manifest_ids - r2_vtt_ids) if r2_vtt_ids else []

    for r in results:
        doc_id = r["doc_id"]
        if r["struct_errors"] or r["non_pos"] or r["non_mono"]:
            counts["structural_errors"] += 1
            struct_error_ids.append((doc_id, r["struct_errors"]))
        if r["has_emoji"]:
            counts["contains_emoji"] += 1
        if r["halluc_cues"] > 0:
            counts["with_hallucination_cues"] += 1
        if r["cjk_cues"] > 0:
            counts["with_cjk_cues"] += 1
        if r["non_latin_cues"] > 0:
            counts["with_non_latin_cues"] += 1
        if r["mega_cues"] > 0:
            counts["with_mega_cues"] += 1
        if r["intra_repeat_cues"] > 0:
            counts["with_intra_cue_repeat"] += 1
        if r["max_consec_repeat"] >= 4:
            counts["with_consec_repeat_ge_4"] += 1

        if r["cleaned_cues"] == 0:
            counts["unsalvageable_zero_after_clean"] += 1
            if r["halluc_cues"] > 0 and r["halluc_cues"] >= r["orig_cues"]:
                unsalvageable_pure_hallucination.append(doc_id)
            elif r["cjk_cues"] > 0:
                heavy_untranslated_cjk_ids.append(doc_id)
            else:
                unsalvageable_other.append(doc_id)
        elif r["quality_changed"]:
            vtt_bytes = len(r["cleaned_vtt"].encode("utf-8"))
            if 12 < vtt_bytes <= MAX_VTT_BYTES:
                counts["salvageable_repairable"] += 1
                salvageable.append(r)

    report = {
        "timestamp": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "mode": "repair" if do_repair else "audit",
        "elapsedSec": round(time.time() - t0, 2),
        "r2VttCount": len(r2_vtt_ids),
        "r2SeriesBundleCount": len(r2_series_ids),
        "manifestSeriesCount": manifest.get("totalSeries"),
        "manifestEpisodeCount": len(manifest_ids),
        "indexEpisodeCount": len(index_ids),
        "auditedUniqueEpisodes": len(results),
        "bundleFetchErrors": bundle_errors[:20],
        "singleFetchErrors": single_fetch_errors[:20],
        "manifestVsIndexDiff": len(manifest_ids ^ index_ids),
        "inR2NotManifestCount": len(drift_in_r2_not_manifest),
        "inManifestNotR2Count": len(drift_in_manifest_not_r2),
        "inR2NotManifestSample": drift_in_r2_not_manifest[:30],
        "counts": dict(counts),
        "structuralErrors": struct_error_ids[:20],
        "unsalvageable_pure_hallucination": sorted(unsalvageable_pure_hallucination),
        "heavy_untranslated_cjk_ids": sorted(heavy_untranslated_cjk_ids),
        "unsalvageable_other": sorted(unsalvageable_other),
    }

    repaired_uploaded = 0
    repaired_dropped = 0
    series_bundles_updated = 0
    series_bundles_failed = 0
    manifest_synced = 0
    dirty_for_pack: Set[int] = set()

    if do_repair:
        result_by_id = {r["doc_id"]: r for r in results}
        # 1. Upload cleaned VTTs for all salvageable episodes (batches of 50)
        pending_items: List[dict] = []
        series_updates: Dict[int, Dict[str, str]] = defaultdict(dict)
        repaired_ok_ids: Set[str] = set()
        for r in salvageable:
            doc_id = r["doc_id"]
            vtt_clean = r["cleaned_vtt"]
            pending_items.append({"docId": doc_id, "vtt": vtt_clean, "claimedHere": False})

        for i in range(0, len(pending_items), 50):
            chunk = list(pending_items[i : i + 50])
            res = upload_vtt_batch_tolerant(admin_base, token, chunk, worker_id="cc-audit-repair")
            repaired_uploaded += int(res.get("uploaded") or 0)
            repaired_dropped += int(res.get("dropped") or 0)
            repaired_ok_ids.update(res.get("uploaded_ids") or [])
            print(f"[REPAIR_BATCH] {i // 50 + 1}: {res}")

        for r in salvageable:
            doc_id = r["doc_id"]
            if doc_id not in repaired_ok_ids:
                continue
            vtt_clean = r["cleaned_vtt"]
            vid_str, ep_str = doc_id.split("_", 1)
            series_updates[int(vid_str)][ep_str] = vtt_clean
            vtts[doc_id] = vtt_clean

        # 2. Only promote valid, non-empty in_r2_not_manifest episodes into series bundles & manifest/index
        additive_series_map: Dict[str, List[int]] = defaultdict(list)
        additive_ids: List[str] = []
        for doc_id in drift_in_r2_not_manifest:
            rec = result_by_id.get(doc_id)
            if not rec or not DOC_ID_RE.match(doc_id):
                continue
            if rec["cleaned_cues"] <= 0:
                continue
            if rec["quality_changed"] and doc_id not in repaired_ok_ids:
                continue
            candidate_vtt = rec["cleaned_vtt"] if rec["quality_changed"] else vtts.get(doc_id, "")
            cand_bytes = len(candidate_vtt.encode("utf-8"))
            if cand_bytes <= 12 or cand_bytes > MAX_VTT_BYTES:
                continue
            vtts[doc_id] = candidate_vtt
            vid_str, ep_str = doc_id.split("_", 1)
            series_updates[int(vid_str)][ep_str] = candidate_vtt
            additive_series_map[vid_str].append(int(ep_str))
            additive_ids.append(doc_id)

        # 3. Update affected cc/series/{vid}.json bundles (additive merge per episode key on Worker)
        failed_series_vids: Set[int] = set()
        for vid in sorted(series_updates.keys()):
            ep_map = series_updates[vid]
            resp = None
            last_ser_exc: Optional[Exception] = None
            for attempt in range(3):
                try:
                    resp = http_post_json(
                        f"{admin_base}/admin/cc-series/{vid}",
                        {"v": 2, "videoId": vid, "engineVersion": 3, "episodes": ep_map},
                        token=token,
                    )
                    break
                except Exception as exc:
                    last_ser_exc = exc
                    if attempt < 2:
                        time.sleep(1.0 * (attempt + 1))
            if resp is None:
                series_bundles_failed += 1
                failed_series_vids.add(vid)
                print(f"[WARN] cc-series/{vid} failed: {last_ser_exc}")
            elif resp.get("ok"):
                series_bundles_updated += 1
                dirty_for_pack.add(vid)
            else:
                series_bundles_failed += 1
                failed_series_vids.add(vid)
                print(f"[WARN] cc-series/{vid} response: {resp}")

        # 4. Additive manifest/index merge ONLY for episodes whose series bundle succeeded
        ok_additive_series_map = {
            vid_s: sorted(set(eps))
            for vid_s, eps in additive_series_map.items()
            if int(vid_s) not in failed_series_vids
        }
        ok_additive_ids = sorted(
            doc_id for doc_id in additive_ids if int(doc_id.split("_", 1)[0]) not in failed_series_vids
        )
        if ok_additive_ids:
            try:
                now_iso = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())
                http_post_json(
                    f"{admin_base}/admin/cc-manifest",
                    {"v": 2, "series": ok_additive_series_map},
                    token=token,
                )
                http_post_json(
                    f"{admin_base}/admin/cc-index",
                    {"updatedAt": now_iso, "ids": ok_additive_ids},
                    token=token,
                )
                manifest_synced = len(ok_additive_ids)
            except Exception as exc:
                print(f"[WARN] Additive manifest/index sync failed: {exc}")

        report["repairSummary"] = {
            "salvageableTargeted": len(salvageable),
            "repairedUploaded": repaired_uploaded,
            "repairedDropped": repaired_dropped,
            "seriesBundlesUpdated": series_bundles_updated,
            "seriesBundlesFailed": series_bundles_failed,
            "manifestAdditiveSynced": manifest_synced,
        }

    # 5. Optional full ZIP/index/manifest rebuild (works standalone with --sync-pack or after --repair)
    if args.sync_pack:
        rejected_ids: Set[str] = (
            set(unsalvageable_pure_hallucination)
            | set(heavy_untranslated_cjk_ids)
            | set(unsalvageable_other)
        )
        if rejected_ids and token:
            print(
                f"[WARN] {len(rejected_ids)} rejected ID(s) excluded from ZIP pack; run --delete-ids-file first so R2 index.json/manifest.json/packBytes stay aligned."
            )
        with tempfile.TemporaryDirectory(prefix="aurastream_repair_pack_") as tmp_dir:
            out_dir = Path(tmp_dir) / "vtts"
            pack_dir = Path(tmp_dir) / "pack"
            out_dir.mkdir(parents=True, exist_ok=True)
            for doc_id, vtt_txt in vtts.items():
                if doc_id in rejected_ids:
                    continue
                vid_str, ep_str = doc_id.split("_", 1)
                (out_dir / f"{vid_str}_ep{ep_str}_en.vtt").write_text(vtt_txt, encoding="utf-8")
            pack_ok = build_and_upload_pack(
                out_dir=out_dir,
                pack_dir=pack_dir,
                upload_r2=True,
                admin_base=admin_base,
                public_base=public_base,
                token=token,
                dirty_series_ids=None,
                skip_global_sync=False,
                exclude_ids=rejected_ids if rejected_ids else None,
            )
            report["sync_pack_ok"] = bool(pack_ok)

    report_path = Path(args.report_json)
    report_path.parent.mkdir(parents=True, exist_ok=True)
    report_path.write_text(json.dumps(report, indent=2, ensure_ascii=False), encoding="utf-8")

    summary = {k: v for k, v in report.items() if not isinstance(v, list) or len(v) <= 20}
    summary["unsalvageable_pure_hallucination_count"] = len(unsalvageable_pure_hallucination)
    summary["heavy_untranslated_cjk_count"] = len(heavy_untranslated_cjk_ids)
    summary["unsalvageable_other_count"] = len(unsalvageable_other)
    print(json.dumps(summary, indent=2, ensure_ascii=False))
    repair_summary = report.get("repairSummary") or {}
    if (
        report.get("sync_pack_ok") is False
        or int(repair_summary.get("seriesBundlesFailed") or 0) > 0
        or int(repair_summary.get("repairedDropped") or 0) > 0
    ):
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
