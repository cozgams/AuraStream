#!/usr/bin/env python3
"""Lossless HLS-to-MP4 archiver for the AuraStream catalog into Google Drive (AAA/).

Folder layout under --drive-root (default: /content/drive/MyDrive/AAA):
  _index/catalog.json
  _index/upload_manifest.jsonl
  _index/aurastream-cc-pack-all.zip
  00001-05000/
    [00012] Series Title/
      meta.json
      cover.jpg
      E01.mp4
      E01.en.vtt
"""

from __future__ import annotations

import argparse
from concurrent.futures import FIRST_COMPLETED, ThreadPoolExecutor, as_completed, wait
import datetime
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import threading
import time
from typing import Dict, List, Optional, Set, Tuple
import urllib.error
from urllib.parse import urlencode, urljoin, urlparse
import urllib.request
import zipfile

SCRIPT_DIR = Path(__file__).resolve().parent
if str(SCRIPT_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPT_DIR))

import cc_batch_generator as cbg  # noqa: E402

DEFAULT_DRIVE_ROOT = "/content/drive/MyDrive/AAA"
DEFAULT_CC_PACK_URL = f"{cbg.DEFAULT_R2_PUBLIC_BASE}/cc/packs/{cbg.PACK_FILENAME}"
DEFAULT_MANIFEST_URL = f"{cbg.DEFAULT_R2_PUBLIC_BASE}/cc/manifest.json"
VTT_NAME_RE = re.compile(r"(?:.*/)?(\d+)_ep(\d+)_en\.vtt$")
VTT_ALT_RE = re.compile(r"(?:.*/)?(\d+_\d+)\.vtt$")
SERIES_DIR_PREFIX_RE = re.compile(r"^\[(\d+)\]\s+")
BAD_NAME_CHARS_RE = re.compile(r'[/\\:*?"<>|\r\n\t]+')
WS_RE = re.compile(r"\s+")
HLS_URI_ATTR_RE = re.compile(r'URI=(?:"([^"]+)"|\'([^\']+)\'|([^\s,]+))')
MIN_VALID_MP4_BYTES = 20_000

# XOR-obfuscated cover cipher parameters matching AuraSecurityGuard.kt (no plaintext literals).
_COVER_MASK_A = (
    0x5A, 0xA3, 0x1F, 0xC8, 0x73, 0x2E, 0x91, 0x4B,
    0xE4, 0xB8, 0x62, 0xD1, 0x3A, 0x8F, 0xC5, 0x17,
)
_COVER_MASK_B = (
    0x00, 0x19, 0x1D, 0x56, 0x21, 0x1F, 0x32, 0x17,
    0x97, 0x1F, 0x79, 0xBD, 0x71, 0xEC, 0x9F, 0x46,
)
_OBF_COVER_KEY = (
    0x3C, 0x90, 0x58, 0xFA, 0x18, 0x9F, 0x7D, 0xE3,
    0xBC, 0x85, 0x1E, 0x0A, 0x09, 0xC2, 0xDF, 0xB0,
)
_OBF_COVER_IV = (
    0x63, 0x92, 0x5E, 0xF5, 0x1E, 0x99, 0x20, 0xB1,
    0xEA, 0xD2, 0x4E, 0x0B, 0x59, 0x92, 0x8D, 0xB1,
)
_COVER_KEY_IV_HEX_CACHE: Optional[Tuple[str, str]] = None


def _cover_key_iv_hex() -> Tuple[str, str]:
    global _COVER_KEY_IV_HEX_CACHE
    if _COVER_KEY_IV_HEX_CACHE is not None:
        return _COVER_KEY_IV_HEX_CACHE

    def _decode(obf: Tuple[int, ...]) -> str:
        out = bytearray(len(obf))
        for i, b in enumerate(obf):
            k = (_COVER_MASK_A[i % len(_COVER_MASK_A)] ^ _COVER_MASK_B[i % len(_COVER_MASK_B)] ^ ((i * 31) & 0xFF)) & 0xFF
            out[i] = (b ^ k) & 0xFF
        return out.hex()

    _COVER_KEY_IV_HEX_CACHE = (_decode(_OBF_COVER_KEY), _decode(_OBF_COVER_IV))
    return _COVER_KEY_IV_HEX_CACHE


def is_standard_image_header(raw: bytes) -> bool:
    if len(raw) < 12:
        return False
    if raw[:3] == b"\xff\xd8\xff":
        return True  # JPEG
    if raw[:8] == b"\x89PNG\r\n\x1a\n":
        return True  # PNG
    if raw[:4] == b"GIF8":
        return True  # GIF
    if raw[:4] == b"RIFF" and raw[8:12] == b"WEBP":
        return True  # WebP
    if raw[:2] == b"BM":
        return True  # BMP
    if raw[4:12] in (b"ftypavif", b"ftypavis", b"ftypmif1", b"ftypheic"):
        return True  # AVIF / HEIF
    return False


def _strip_pkcs7_padding(data: bytes) -> bytes:
    if not data:
        return data
    pad = data[-1]
    if 1 <= pad <= 16 and len(data) >= pad and all(b == pad for b in data[-pad:]):
        return data[:-pad]
    return data


def decrypt_cover_bytes(raw: bytes) -> Optional[bytes]:
    if not raw or len(raw) < 32:
        return None
    if is_standard_image_header(raw):
        return raw
    if len(raw) % 16 != 0:
        return None
    key_hex, iv_hex = _cover_key_iv_hex()
    try:
        proc = subprocess.run(
            ["openssl", "enc", "-d", "-aes-128-cbc", "-K", key_hex, "-iv", iv_hex, "-nopad"],
            input=raw,
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
            timeout=10,
            check=False,
        )
        if proc.returncode != 0 or not proc.stdout:
            return None
        decrypted = _strip_pkcs7_padding(proc.stdout)
        if is_standard_image_header(decrypted):
            return decrypted
    except Exception:
        return None
    return None


def _now_iso() -> str:
    return datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def load_r2_existing_ids() -> Set[str]:
    return set()


def _rclone_env(rclone_config: str = "") -> dict:
    env = dict(os.environ)
    if rclone_config.strip():
        env["RCLONE_CONFIG"] = rclone_config.strip()
    return env


def _rclone_run(
    args: List[str],
    rclone_config: str = "",
    timeout: int = 300,
    check: bool = True,
) -> subprocess.CompletedProcess:
    cmd = ["rclone", *args]
    res = subprocess.run(
        cmd,
        env=_rclone_env(rclone_config),
        capture_output=True,
        text=True,
        timeout=timeout,
    )
    if check and res.returncode != 0:
        err_msg = (res.stderr or res.stdout or f"exit {res.returncode}").strip()
        raise RuntimeError(f"rclone {' '.join(args[:2])} failed: {err_msg[:220]}")
    return res


def rclone_sync_index_from_remote(
    remote_root: str,
    local_index_dir: Path,
    rclone_config: str = "",
) -> None:
    remote_base = remote_root.rstrip("/")
    local_index_dir.mkdir(parents=True, exist_ok=True)
    for fname in ("upload_manifest.jsonl", "title_translations.json"):
        local_dst = local_index_dir / fname
        res = _rclone_run(
            ["copyto", f"{remote_base}/_index/{fname}", str(local_dst)],
            rclone_config=rclone_config,
            timeout=120,
            check=False,
        )
        if res.returncode != 0:
            err_blob = f"{res.stderr or ''}\n{res.stdout or ''}".lower()
            is_missing = any(tok in err_blob for tok in ("object not found", "file not found", "doesn't exist", "not found"))
            if local_dst.is_file() and local_dst.stat().st_size == 0:
                local_dst.unlink(missing_ok=True)
            if not is_missing:
                raise RuntimeError(f"rclone failed syncing _index/{fname}: {(res.stderr or res.stdout or '').strip()[:240]}")


def rclone_push_index_file(
    local_src: Path,
    remote_root: str,
    rclone_config: str = "",
) -> None:
    if not local_src.is_file():
        return
    remote_base = remote_root.rstrip("/")
    _rclone_run(
        ["copyto", str(local_src), f"{remote_base}/_index/{local_src.name}", "--retries", "3"],
        rclone_config=rclone_config,
        timeout=240,
        check=True,
    )


def rclone_list_remote_inventory(
    remote_root: str,
    rclone_config: str = "",
) -> Tuple[Dict[int, str], Dict[str, int]]:
    """Return (vid -> remote_rel_series_dir, remote_rel_file -> size_bytes)."""
    remote_base = remote_root.rstrip("/")
    series_rel_by_vid: Dict[int, str] = {}
    files_by_rel: Dict[str, int] = {}
    res = _rclone_run(
        ["lsf", "-R", "--files-only", "--format", "ps", "--separator", "\t", remote_base],
        rclone_config=rclone_config,
        timeout=240,
        check=False,
    )
    if res.returncode != 0:
        raise RuntimeError(f"rclone inventory listing failed: {(res.stderr or res.stdout or '').strip()[:240]}")
    for ln in res.stdout.splitlines():
        if "\t" not in ln:
            continue
        rel_path, size_str = ln.rsplit("\t", 1)
        rel_path = rel_path.strip().lstrip("/")
        if not rel_path or rel_path.startswith("_index/"):
            continue
        try:
            sz = int(size_str.strip())
        except ValueError:
            sz = 0
        files_by_rel[rel_path] = sz
        parts = rel_path.split("/", 2)
        if len(parts) >= 2:
            m = SERIES_DIR_PREFIX_RE.match(parts[1])
            if m:
                series_rel_by_vid.setdefault(int(m.group(1)), f"{parts[0]}/{parts[1]}")
    return series_rel_by_vid, files_by_rel


def _today_utc() -> str:
    return datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%d")


def resolve_ffprobe_bin() -> str:
    found = shutil.which("ffprobe")
    if found:
        return found
    ffmpeg_bin = cbg.resolve_ffmpeg_bin()
    if ffmpeg_bin:
        cand = Path(ffmpeg_bin).with_name("ffprobe")
        if cand.is_file():
            return str(cand)
    return ""


def bucket_name(vid: int) -> str:
    b0 = ((max(1, vid) - 1) // 5000) * 5000 + 1
    return f"{b0:05d}-{b0 + 4999:05d}"


def sanitize_title(raw: str, vid: int, max_len: int = 70) -> str:
    cleaned = BAD_NAME_CHARS_RE.sub(" ", str(raw or ""))
    cleaned = WS_RE.sub(" ", cleaned).strip(" .")
    if len(cleaned) > max_len:
        cleaned = cleaned[:max_len].rstrip(" .")
    return cleaned or f"Series_{vid}"


def has_non_ascii(s: str) -> bool:
    return any(ord(ch) > 127 for ch in str(s or ""))


def format_series_folder_name(vid: int, orig_title: str, title_en: str = "") -> str:
    safe_orig = sanitize_title(orig_title, vid, max_len=35)
    safe_en = sanitize_title(title_en, vid, max_len=55) if str(title_en or "").strip() else ""
    if safe_en and has_non_ascii(orig_title) and safe_en.lower() != safe_orig.lower():
        return f"[{vid:05d}] {safe_en} ({safe_orig})"
    return f"[{vid:05d}] {sanitize_title(orig_title, vid, max_len=70)}"


def _google_translate_en(text: str, timeout: int = 20) -> str:
    endpoint = "https://translate.googleapis.com/translate_a/single?client=gtx&dt=t&sl=auto&tl=en"
    data = urlencode({"q": text}).encode("utf-8")
    req = urllib.request.Request(
        endpoint,
        data=data,
        headers={
            "User-Agent": "Mozilla/5.0",
            "Content-Type": "application/x-www-form-urlencoded; charset=utf-8",
        },
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        payload = json.loads(resp.read().decode("utf-8", errors="replace"))
    parts = payload[0] if isinstance(payload, list) and payload and isinstance(payload[0], list) else []
    return "".join(str(p[0]) for p in parts if isinstance(p, list) and p and p[0])


def translate_titles_to_english(catalog: List[dict], cache_path: Path) -> Dict[str, str]:
    cache: Dict[str, str] = {}
    if cache_path.is_file():
        try:
            loaded = json.loads(cache_path.read_text(encoding="utf-8"))
            if isinstance(loaded, dict):
                cache = {str(k): str(v) for k, v in loaded.items() if v}
        except Exception:
            cache = {}

    todo: List[Tuple[str, str]] = []
    for s in catalog:
        vid_s = str(int(s["id"]))
        orig = str(s.get("title") or "").strip()
        if not has_non_ascii(orig):
            s["title_en"] = orig
            continue
        if cache.get(vid_s):
            s["title_en"] = cache[vid_s]
            continue
        todo.append((vid_s, orig))

    translated_new = 0
    if todo:
        batch_size = 25
        for b_idx in range(0, len(todo), batch_size):
            batch = todo[b_idx : b_idx + batch_size]
            clean_inputs = [t.replace("\n", " ").replace("\r", " ").strip() for _, t in batch]
            joined = "\n".join(clean_inputs)
            ok_batch = False
            for attempt in range(2):
                try:
                    out = _google_translate_en(joined)
                    out_lines = [ln.strip() for ln in out.replace("\r\n", "\n").split("\n")]
                    if len(out_lines) == len(batch) and all(out_lines):
                        for (vid_s, _), en_val in zip(batch, out_lines):
                            cache[vid_s] = en_val
                            translated_new += 1
                        ok_batch = True
                        break
                    break
                except urllib.error.HTTPError as exc:
                    if exc.code in (429, 500, 502, 503, 504) and attempt == 0:
                        time.sleep(1.5)
                        continue
                    break
                except Exception:
                    if attempt == 0:
                        time.sleep(1.0)
                        continue
                    break

            if not ok_batch:
                for (vid_s, _), clean_in in zip(batch, clean_inputs):
                    for attempt in range(2):
                        try:
                            en_val = _google_translate_en(clean_in).strip()
                            if en_val:
                                cache[vid_s] = en_val
                                translated_new += 1
                            break
                        except urllib.error.HTTPError as exc:
                            if exc.code in (429, 500, 502, 503, 504) and attempt == 0:
                                time.sleep(1.5)
                                continue
                            break
                        except Exception:
                            break

            if ((b_idx // batch_size) + 1) % 10 == 0:
                atomic_write_text(json.dumps(cache, ensure_ascii=False, indent=2), cache_path)
            time.sleep(0.15)

        atomic_write_text(json.dumps(cache, ensure_ascii=False, indent=2), cache_path)

    for s in catalog:
        vid_s = str(int(s["id"]))
        orig = str(s.get("title") or "").strip()
        if has_non_ascii(orig):
            s["title_en"] = cache.get(vid_s, "")
        else:
            s["title_en"] = orig

    print(f"[TITLES] cached={len(cache)} newly_translated={translated_new} missing={len(todo) - translated_new}")
    return cache


_SERIES_DIR_LOCK = threading.Lock()
_SERIES_DIR_CACHE: Dict[Tuple[str, int], Optional[Path]] = {}
_SERIES_ROOT_SCANNED: Set[str] = set()


def _scan_existing_series_dirs(drive_root: Path) -> Dict[int, Path]:
    found: Dict[int, Path] = {}
    if not drive_root.is_dir():
        return found
    try:
        buckets = list(os.scandir(drive_root))
    except OSError:
        return found
    for bucket in buckets:
        if bucket.name.startswith("_"):
            continue
        try:
            if not bucket.is_dir(follow_symlinks=False):
                continue
            children = list(os.scandir(bucket.path))
        except OSError:
            continue
        for child in children:
            try:
                if not child.is_dir(follow_symlinks=False):
                    continue
            except OSError:
                continue
            m = SERIES_DIR_PREFIX_RE.match(child.name)
            if m:
                vid = int(m.group(1))
                found.setdefault(vid, Path(child.path))
    return found


def rename_existing_series_dirs(
    drive_root: Path,
    catalog: List[dict],
    manifest_series_ids: Optional[Set[int]] = None,
    repair_existing: bool = False,
) -> int:
    renamed = 0
    covers_repaired = 0
    existing_map = _scan_existing_series_dirs(drive_root)
    root_key = str(drive_root)
    with _SERIES_DIR_LOCK:
        for vid, path in existing_map.items():
            _SERIES_DIR_CACHE[(root_key, vid)] = path
        _SERIES_ROOT_SCANNED.add(root_key)
    known_series = manifest_series_ids or set()
    for s in catalog:
        vid = int(s["id"])
        orig_title = str(s.get("title") or "")
        title_en = str(s.get("title_en") or "")
        existing_dir = existing_map.get(vid)
        if existing_dir is None:
            continue
        desired_name = format_series_folder_name(vid, orig_title, title_en)
        # Fast path: skip expensive Drive FUSE listdir/read RPCs for series already recorded in upload_manifest.jsonl
        if not repair_existing and vid in known_series:
            continue
        bucket_dir = existing_dir.parent

        # Clean stale temp .part files on single-process startup before workers launch
        try:
            for entry in os.scandir(existing_dir):
                if entry.name.startswith(".") and ".part." in entry.name:
                    try:
                        os.unlink(entry.path)
                    except OSError:
                        pass
        except OSError:
            pass

        target_dir = bucket_dir / desired_name
        if existing_dir.name != desired_name and vid not in known_series and not target_dir.exists():
            try:
                os.rename(existing_dir, target_dir)
                existing_dir = target_dir
                existing_map[vid] = target_dir
                with _SERIES_DIR_LOCK:
                    _SERIES_DIR_CACHE[(root_key, vid)] = target_dir
                renamed += 1
            except OSError as exc:
                print(f"[WARN] rename failed {existing_dir.name} -> {desired_name}: {exc}")

        meta_path = existing_dir / "meta.json"
        if meta_path.is_file() and title_en:
            try:
                meta = json.loads(meta_path.read_text(encoding="utf-8"))
                if isinstance(meta, dict) and meta.get("title_en") != title_en:
                    meta["title_en"] = title_en
                    atomic_write_text(json.dumps(meta, ensure_ascii=False, indent=2), meta_path)
            except Exception:
                pass

        cover_path = existing_dir / "cover.jpg"
        if cover_path.is_file():
            try:
                with open(cover_path, "rb") as cf:
                    head = cf.read(16)
                if head and not is_standard_image_header(head):
                    raw_cover = cover_path.read_bytes()
                    dec_cover = decrypt_cover_bytes(raw_cover)
                    if dec_cover is not None:
                        atomic_write_bytes(dec_cover, cover_path)
                        covers_repaired += 1
            except Exception:
                pass

    print(
        f"[RENAME] renamed={renamed} existing series folder(s) to include English titles; "
        f"covers_repaired={covers_repaired} skipped_verified={len(known_series) if not repair_existing else 0}"
    )
    return renamed


def get_or_create_series_dir(
    drive_root: Path,
    vid: int,
    title: str,
    title_en: str = "",
    create: bool = True,
) -> Optional[Path]:
    root_key = str(drive_root)
    cache_key = (root_key, vid)
    with _SERIES_DIR_LOCK:
        if root_key not in _SERIES_ROOT_SCANNED:
            scanned = _scan_existing_series_dirs(drive_root)
            for s_vid, s_path in scanned.items():
                _SERIES_DIR_CACHE[(root_key, s_vid)] = s_path
            _SERIES_ROOT_SCANNED.add(root_key)
        if cache_key in _SERIES_DIR_CACHE:
            cached = _SERIES_DIR_CACHE[cache_key]
            if cached is not None and cached.is_dir():
                return cached
            if cached is None and not create:
                return None
        if not create:
            _SERIES_DIR_CACHE[cache_key] = None
            return None
        bucket_dir = drive_root / bucket_name(vid)
        bucket_dir.mkdir(parents=True, exist_ok=True)
        target = bucket_dir / format_series_folder_name(vid, title, title_en)
        target.mkdir(parents=True, exist_ok=True)
        _SERIES_DIR_CACHE[cache_key] = target
        return target


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fp:
        while True:
            chunk = fp.read(1024 * 1024)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


def probe_mp4_duration(path: Path, ffprobe_bin: str) -> float:
    if not path.is_file() or path.stat().st_size <= MIN_VALID_MP4_BYTES:
        return 0.0
    if not ffprobe_bin:
        return -1.0
    try:
        out = subprocess.check_output(
            [
                ffprobe_bin,
                "-v",
                "error",
                "-show_entries",
                "stream=codec_type:format=duration",
                "-of",
                "json",
                str(path),
            ],
            stderr=subprocess.DEVNULL,
            text=True,
            timeout=30,
        )
        info = json.loads(out)
        streams = info.get("streams") or []
        if not any(s.get("codec_type") == "video" for s in streams):
            return 0.0
        dur = float((info.get("format") or {}).get("duration") or 0.0)
        return dur if dur > 0 else 0.0
    except Exception:
        return 0.0


def atomic_copy_file(src: Path, dst: Path) -> None:
    dst.parent.mkdir(parents=True, exist_ok=True)
    tmp = dst.with_name(f".{dst.name}.part.{os.getpid()}.{threading.get_ident()}")
    try:
        shutil.copyfile(src, tmp)
        os.replace(tmp, dst)
    finally:
        if tmp.exists():
            try:
                tmp.unlink()
            except OSError:
                pass


def atomic_write_bytes(data: bytes, dst: Path) -> None:
    dst.parent.mkdir(parents=True, exist_ok=True)
    tmp = dst.with_name(f".{dst.name}.part.{os.getpid()}.{threading.get_ident()}")
    try:
        tmp.write_bytes(data)
        os.replace(tmp, dst)
    finally:
        if tmp.exists():
            try:
                tmp.unlink()
            except OSError:
                pass


def atomic_write_text(text: str, dst: Path) -> None:
    atomic_write_bytes(text.encode("utf-8"), dst)


def download_cc_pack_if_needed(drive_root: Path, zip_path_arg: str) -> Path:
    index_dir = drive_root / "_index"
    index_dir.mkdir(parents=True, exist_ok=True)
    drive_zip = index_dir / cbg.PACK_FILENAME
    if zip_path_arg.strip():
        cand = Path(zip_path_arg.strip())
        if cand.is_file() and cand.stat().st_size > 1000:
            if cand.resolve() != drive_zip.resolve():
                atomic_copy_file(cand, drive_zip)
            return cand
    tmp_zip = Path(tempfile.gettempdir()) / cbg.PACK_FILENAME
    pack_url = f"{DEFAULT_CC_PACK_URL}?t={int(time.time())}"
    print(f"[CC] Downloading latest pack from {pack_url} ...")
    raw = cbg._fetch_binary(pack_url, timeout=180)
    if len(raw) < 1000:
        raise RuntimeError(f"Downloaded CC pack too small ({len(raw)} bytes)")
    atomic_write_bytes(raw, tmp_zip)
    atomic_copy_file(tmp_zip, drive_zip)
    print(f"[CC] Saved pack ({len(raw):,} bytes) -> {drive_zip}")
    return tmp_zip


def load_zip_vtts(zip_path: Path) -> Dict[str, str]:
    out: Dict[str, str] = {}
    with zipfile.ZipFile(zip_path, "r") as zf:
        for name in zf.namelist():
            if not name.endswith(".vtt"):
                continue
            m = VTT_NAME_RE.match(name)
            if m:
                did = f"{m.group(1)}_{m.group(2)}"
            else:
                m2 = VTT_ALT_RE.match(name)
                if not m2:
                    continue
                did = m2.group(1)
            out[did] = zf.read(name).decode("utf-8", errors="replace")
    return out


def fetch_r2_manifest_series() -> Dict[int, List[int]]:
    out: Dict[int, List[int]] = {}
    try:
        raw = cbg._fetch_binary(f"{DEFAULT_MANIFEST_URL}?t={int(time.time())}", timeout=30)
        obj = json.loads(raw.decode("utf-8"))
        for sid_s, eps in (obj.get("series") or {}).items():
            if str(sid_s).isdigit():
                out[int(sid_s)] = sorted({int(e) for e in eps if str(e).isdigit() and int(e) > 0})
    except Exception as exc:
        print(f"[WARN] Could not fetch R2 manifest.json: {exc}")
    return out


def crawl_full_catalog(base: str, r2_manifest: Dict[int, List[int]]) -> List[dict]:
    by_id: Dict[int, dict] = {}
    cur_base = base
    base_candidates = [cur_base] + [b for b in cbg.UPSTREAM_BASES if b != cur_base]
    for page in range(1, 250):
        payload = None
        last_exc: Optional[Exception] = None
        for b_cand in [cur_base] + [b for b in base_candidates if b != cur_base]:
            for attempt in range(3):
                try:
                    payload = cbg.http_json(f"{b_cand}/api/videos?page={page}&size=100", timeout=20)
                    cur_base = b_cand
                    break
                except Exception as exc:
                    last_exc = exc
                    time.sleep(1.0 * (attempt + 1))
            if payload is not None:
                break
        if payload is None:
            print(f"[CATALOG] page {page} failed across upstream hosts: {last_exc}")
            break
        data = payload.get("data") or {}
        items = data.get("items") or []
        if not items:
            break
        for item in items:
            try:
                vid = int(item.get("id") or 0)
            except (TypeError, ValueError):
                continue
            if vid <= 0:
                continue
            hot = int(item.get("hot") or 0)
            ep_count = int(item.get("episode_count") or 0)
            if ep_count <= 0:
                continue
            cover_raw = (
                item.get("cover")
                or item.get("cover_url")
                or item.get("poster")
                or item.get("image")
                or item.get("thumb")
                or ""
            )
            cover_url = cbg._resolve_media_url(str(cover_raw), cur_base) if cover_raw else ""
            prev = by_id.get(vid)
            if prev is None or hot > int(prev.get("hot") or 0):
                by_id[vid] = {
                    "id": vid,
                    "hot": hot,
                    "episode_count": ep_count,
                    "title": str(item.get("title") or ""),
                    "cover_url": cover_url,
                }
        total = int(data.get("total") or 0)
        if not data.get("has_more") and total > 0 and len(by_id) >= total:
            break

    # Merge any series or extra episode numbers known to R2 manifest.json
    for vid, m_eps in r2_manifest.items():
        if not m_eps:
            continue
        max_ep = max(m_eps)
        if vid not in by_id:
            by_id[vid] = {
                "id": vid,
                "hot": 0,
                "episode_count": max_ep,
                "title": f"Series_{vid}",
                "cover_url": "",
                "episodes": m_eps,
            }
        else:
            merged_eps = sorted(set(range(1, int(by_id[vid]["episode_count"]) + 1)) | set(m_eps))
            by_id[vid]["episodes"] = merged_eps
            by_id[vid]["episode_count"] = max(int(by_id[vid]["episode_count"]), max_ep)

    for info in by_id.values():
        if "episodes" not in info:
            info["episodes"] = list(range(1, int(info["episode_count"]) + 1))

    return sorted(by_id.values(), key=lambda d: (-int(d.get("hot") or 0), int(d["id"])))


def load_manifest_records(manifest_path: Path) -> Tuple[Dict[str, dict], int]:
    ok_by_doc: Dict[str, dict] = {}
    today = _today_utc()
    today_bytes = 0
    if not manifest_path.is_file():
        return ok_by_doc, today_bytes
    with manifest_path.open("r", encoding="utf-8") as fp:
        for ln in fp:
            s = ln.strip()
            if not s:
                continue
            try:
                rec = json.loads(s)
            except json.JSONDecodeError:
                continue
            if rec.get("status") == "ok" and isinstance(rec.get("doc_id"), str):
                did = rec["doc_id"]
                ok_by_doc[did] = rec
                if str(rec.get("ts") or "").startswith(today) and not rec.get("adopted_existing"):
                    today_bytes += int(rec.get("bytes") or 0)
    return ok_by_doc, today_bytes


def _select_best_video_hls_variant(master_text: str) -> Tuple[Optional[str], bool]:
    """Select the highest-bandwidth video variant; return (None, False) for demuxed audio tracks."""
    lines = [ln.strip() for ln in master_text.splitlines() if ln.strip()]
    if any(ln.startswith("#EXT-X-MEDIA:") and "TYPE=AUDIO" in ln.upper() for ln in lines):
        return None, False
    best_bw = -1
    best_uri: Optional[str] = None
    pending_bw: Optional[int] = None
    for ln in lines:
        if ln.startswith("#EXT-X-STREAM-INF"):
            m_bw = re.search(r"BANDWIDTH=(\d+)", ln, re.IGNORECASE)
            pending_bw = int(m_bw.group(1)) if m_bw else 0
        elif not ln.startswith("#") and pending_bw is not None:
            if pending_bw > best_bw or best_uri is None:
                best_bw = pending_bw
                best_uri = ln
            pending_bw = None
    return (best_uri, best_uri is not None)


def remux_hls_parallel_to_mp4(
    media_url: str,
    out_mp4: Path,
    work_dir: Path,
    headers: Optional[Dict[str, str]] = None,
    max_workers: int = 8,
) -> bool:
    if ".m3u8" not in media_url.lower():
        return False
    playlist_url = media_url
    playlist_text = ""
    for _ in range(3):
        raw_bytes, final_url = cbg._fetch_binary_with_url(playlist_url, headers=headers, timeout=15)
        playlist_url = final_url
        raw = raw_bytes.decode("utf-8", errors="replace")
        if "#EXTM3U" not in raw:
            return False
        if "#EXT-X-STREAM-INF" in raw:
            next_uri, ok = _select_best_video_hls_variant(raw)
            if not ok or not next_uri:
                return False
            playlist_url = urljoin(playlist_url, next_uri)
            continue
        playlist_text = raw
        break

    if not playlist_text or "SAMPLE-AES" in playlist_text or "#EXT-X-BYTERANGE" in playlist_text:
        return False
    if any(ln.strip().startswith("#EXT-X-MAP:") and "BYTERANGE=" in ln.upper() for ln in playlist_text.splitlines()):
        return False

    dl_dir = work_dir / "hls"
    dl_dir.mkdir(parents=True, exist_ok=True)
    tasks: Dict[str, str] = {}
    out_lines: List[str] = []
    seg_idx = 0
    key_idx = 0
    for raw_ln in playlist_text.splitlines():
        s = raw_ln.strip()
        if not s:
            continue
        if s.startswith("#EXT-X-KEY:") or s.startswith("#EXT-X-MAP:"):
            m_uri = HLS_URI_ATTR_RE.search(s)
            if m_uri:
                orig_uri = m_uri.group(1) or m_uri.group(2) or m_uri.group(3)
                if orig_uri and not orig_uri.lower().startswith("data:"):
                    abs_uri = urljoin(playlist_url, orig_uri)
                    ext = os.path.splitext(urlparse(abs_uri).path)[1] or ".bin"
                    if len(ext) > 8:
                        ext = ".bin"
                    fname = f"k_{key_idx}{ext}"
                    key_idx += 1
                    tasks[fname] = abs_uri
                    s = s[:m_uri.start()] + f'URI="{fname}"' + s[m_uri.end():]
            out_lines.append(s)
        elif s.startswith("#"):
            out_lines.append(s)
        else:
            seg_url = urljoin(playlist_url, s)
            ext = os.path.splitext(urlparse(seg_url).path)[1] or ".ts"
            if len(ext) > 8:
                ext = ".ts"
            fname = f"s_{seg_idx:05d}{ext}"
            seg_idx += 1
            tasks[fname] = seg_url
            out_lines.append(fname)

    if seg_idx == 0:
        return False

    workers = min(max_workers, max(2, len(tasks)))
    seg_abort = threading.Event()

    def _fetch_seg_retry(url: str) -> bytes:
        last_exc: Optional[Exception] = None
        for attempt in range(4):
            if seg_abort.is_set():
                raise RuntimeError("hls_download_aborted")
            try:
                return cbg._fetch_binary(url, headers, 18)
            except Exception as exc:
                last_exc = exc
                if attempt >= 3 or seg_abort.is_set():
                    break
                msg = str(exc).lower()
                is_transient = any(
                    tok in msg for tok in ("429", "500", "502", "503", "504", "timed out", "timeout", "reset", "eof", "connection")
                )
                if not is_transient and attempt >= 1:
                    break
                time.sleep(min(6.0, 0.7 * (2 ** attempt)))
        assert last_exc is not None
        raise last_exc

    pool = ThreadPoolExecutor(max_workers=workers)
    aborted = False
    try:
        fut_map = {
            pool.submit(_fetch_seg_retry, seg_url): dl_dir / fname
            for fname, seg_url in tasks.items()
        }
        for fut in as_completed(fut_map):
            dest = fut_map[fut]
            data = fut.result()
            if seg_abort.is_set():
                raise RuntimeError("hls_download_aborted")
            dest.write_bytes(data)
    except Exception:
        aborted = True
        seg_abort.set()
        pool.shutdown(wait=False, cancel_futures=True)
        raise
    finally:
        if not aborted:
            pool.shutdown(wait=True)

    local_m3u8 = dl_dir / "local.m3u8"
    local_m3u8.write_text("\n".join(out_lines) + "\n", encoding="utf-8")

    ffmpeg_bin = cbg.resolve_ffmpeg_bin()
    if not ffmpeg_bin:
        raise FileNotFoundError("ffmpeg binary not found")

    base_cmd = [
        ffmpeg_bin,
        "-y",
        "-hide_banner",
        "-loglevel",
        "error",
        "-allowed_extensions",
        "ALL",
        "-protocol_whitelist",
        "file,crypto,data",
        "-analyzeduration",
        "100000000",
        "-probesize",
        "100000000",
        "-i",
        str(local_m3u8),
        "-map",
        "0:v:0",
        "-map",
        "0:a:0?",
        "-c",
        "copy",
    ]
    for extra in (["-bsf:a", "aac_adtstoasc"], []):
        if out_mp4.exists():
            out_mp4.unlink()
        res = subprocess.run(
            base_cmd + extra + ["-movflags", "+faststart", str(out_mp4)],
            capture_output=True,
            text=True,
            timeout=240,
        )
        if res.returncode == 0 and out_mp4.is_file() and out_mp4.stat().st_size > MIN_VALID_MP4_BYTES:
            return True
    return False


def remux_direct_to_mp4(
    media_url: str,
    out_mp4: Path,
    headers: Optional[Dict[str, str]] = None,
) -> bool:
    ffmpeg_bin = cbg.resolve_ffmpeg_bin()
    if not ffmpeg_bin:
        raise FileNotFoundError("ffmpeg binary not found")
    hdr_args: List[str] = []
    if headers:
        blob = "".join(f"{k}: {v}\r\n" for k, v in headers.items() if k and v)
        if blob:
            hdr_args = ["-headers", blob]
    for extra in (["-bsf:a", "aac_adtstoasc"], []):
        if out_mp4.exists():
            out_mp4.unlink()
        cmd = [
            ffmpeg_bin,
            "-y",
            "-hide_banner",
            "-loglevel",
            "error",
            "-user_agent",
            cbg.USER_AGENT,
            "-reconnect",
            "1",
            "-reconnect_streamed",
            "1",
            "-reconnect_delay_max",
            "3",
            "-http_persistent",
            "1",
            "-rw_timeout",
            "15000000",
            *hdr_args,
            "-analyzeduration",
            "100000000",
            "-probesize",
            "100000000",
            "-i",
            media_url,
            "-map",
            "0:v:0",
            "-map",
            "0:a:0?",
            "-c",
            "copy",
            *extra,
            "-movflags",
            "+faststart",
            str(out_mp4),
        ]
        res = subprocess.run(cmd, capture_output=True, text=True, timeout=360)
        if res.returncode == 0 and out_mp4.is_file() and out_mp4.stat().st_size > MIN_VALID_MP4_BYTES:
            return True
    return False


def sync_vtts_only(drive_root: Path, vtts: Dict[str, str]) -> int:
    updated = 0
    matched_series = 0
    for bucket in sorted(drive_root.iterdir()):
        if not bucket.is_dir() or bucket.name.startswith("_"):
            continue
        for sdir in sorted(bucket.iterdir()):
            if not sdir.is_dir():
                continue
            m = SERIES_DIR_PREFIX_RE.match(sdir.name)
            if not m:
                continue
            vid = int(m.group(1))
            matched_series += 1
            for mp4 in sorted(sdir.glob("E*.mp4")):
                em = re.match(r"^E(\d+)\.mp4$", mp4.name)
                if not em:
                    continue
                ep = int(em.group(1))
                doc_id = f"{vid}_{ep}"
                vtt_txt = vtts.get(doc_id)
                if not vtt_txt:
                    continue
                dst = sdir / f"E{ep:02d}.en.vtt"
                new_bytes = vtt_txt.encode("utf-8")
                try:
                    if dst.is_file() and dst.stat().st_size == len(new_bytes):
                        continue
                except OSError:
                    pass
                atomic_write_bytes(new_bytes, dst)
                updated += 1
    print(f"[SYNC_VTTS] scanned_series={matched_series} updated_vtts={updated}")
    return 0


def ensure_series_meta_and_cover(
    sdir: Path,
    series_info: dict,
    drive_write_sem: threading.Semaphore,
    series_init_done: Set[int],
    series_init_lock: threading.Lock,
) -> None:
    vid = int(series_info["id"])
    with series_init_lock:
        if vid in series_init_done:
            return
    meta_ok = False
    meta_path = sdir / "meta.json"
    if meta_path.is_file():
        meta_ok = True
    else:
        try:
            meta_bytes = json.dumps(series_info, ensure_ascii=False, indent=2).encode("utf-8")
            with drive_write_sem:
                atomic_write_bytes(meta_bytes, meta_path)
            meta_ok = True
        except Exception:
            meta_ok = False

    cover_url = str(series_info.get("cover_url") or "").strip()
    cover_path = sdir / "cover.jpg"
    cover_ok = not cover_url
    if cover_url:
        if cover_path.is_file():
            try:
                existing_cover = cover_path.read_bytes()
                if is_standard_image_header(existing_cover):
                    cover_ok = True
                else:
                    dec_existing = decrypt_cover_bytes(existing_cover)
                    if dec_existing is not None:
                        with drive_write_sem:
                            atomic_write_bytes(dec_existing, cover_path)
                        cover_ok = True
            except Exception:
                pass
        if not cover_ok:
            try:
                img_bytes = cbg._fetch_binary(cover_url, timeout=15)
                if len(img_bytes) > 1000:
                    dec_bytes = decrypt_cover_bytes(img_bytes)
                    if dec_bytes is not None:
                        with drive_write_sem:
                            atomic_write_bytes(dec_bytes, cover_path)
                        cover_ok = True
            except Exception:
                pass

    if meta_ok and cover_ok:
        with series_init_lock:
            series_init_done.add(vid)


def _seconds_until_next_utc_reset(now: Optional[datetime.datetime] = None) -> float:
    cur = now or datetime.datetime.now(datetime.timezone.utc)
    next_day = (cur + datetime.timedelta(days=1)).replace(hour=0, minute=5, second=0, microsecond=0)
    return max(60.0, (next_day - cur).total_seconds())


def _run_archiver_pass(args: argparse.Namespace) -> Tuple[int, bool, bool]:
    """Run one catalog/upload pass. Returns (exit_code, quota_hit, work_remaining)."""
    rclone_remote = args.rclone_remote.strip().rstrip("/")
    rclone_cfg = args.rclone_config.strip()
    if rclone_remote:
        if shutil.which("rclone") is None:
            print("[ERR] rclone binary not found for --rclone-remote", file=sys.stderr)
            return 2, False, False
        if rclone_cfg and not Path(rclone_cfg).is_file():
            print(f"[ERR] rclone config not found: {rclone_cfg}", file=sys.stderr)
            return 2, False, False

    drive_root = Path(args.drive_root)
    index_dir = drive_root / "_index"
    index_dir.mkdir(parents=True, exist_ok=True)
    manifest_path = index_dir / "upload_manifest.jsonl"
    catalog_path = index_dir / "catalog.json"

    if rclone_remote:
        print(f"[RCLONE] Syncing index from {rclone_remote}/_index ...")
        rclone_sync_index_from_remote(rclone_remote, index_dir, rclone_cfg)

    zip_path = download_cc_pack_if_needed(drive_root, args.zip_path)
    vtts = load_zip_vtts(zip_path)
    print(f"[INIT] drive_root={drive_root} rclone_remote={rclone_remote or 'none'} loaded_vtts={len(vtts)}")
    if rclone_remote:
        rclone_push_index_file(zip_path if zip_path.name == cbg.PACK_FILENAME else (index_dir / cbg.PACK_FILENAME), rclone_remote, rclone_cfg)

    if args.sync_vtts_only:
        if rclone_remote:
            remote_series_by_vid, remote_files = rclone_list_remote_inventory(rclone_remote, rclone_cfg)
            stage_root = drive_root / "_vtt_stage"
            shutil.rmtree(stage_root, ignore_errors=True)
            stage_root.mkdir(parents=True, exist_ok=True)
            updated = 0
            for rel_path, _sz in sorted(remote_files.items()):
                parts = rel_path.split("/", 2)
                if len(parts) != 3:
                    continue
                m = SERIES_DIR_PREFIX_RE.match(parts[1])
                em = re.match(r"^E(\d+)\.mp4$", parts[2])
                if not m or not em:
                    continue
                vid, ep = int(m.group(1)), int(em.group(1))
                vtt_txt = vtts.get(f"{vid}_{ep}")
                if not vtt_txt:
                    continue
                dst_rel = f"{parts[0]}/{parts[1]}/E{ep:02d}.en.vtt"
                vtt_bytes = vtt_txt.encode("utf-8")
                if remote_files.get(dst_rel) == len(vtt_bytes):
                    continue
                atomic_write_bytes(vtt_bytes, stage_root / dst_rel)
                updated += 1
            if updated > 0:
                _rclone_run(["copy", str(stage_root), rclone_remote, "--transfers", "6"], rclone_config=rclone_cfg, timeout=600, check=True)
            shutil.rmtree(stage_root, ignore_errors=True)
            print(f"[SYNC_VTTS_RCLONE] scanned_series={len(remote_series_by_vid)} uploaded_vtts={updated}")
            return 0, False, False
        return sync_vtts_only(drive_root, vtts), False, False

    ffmpeg_bin = cbg.resolve_ffmpeg_bin()
    ffprobe_bin = resolve_ffprobe_bin()
    if not ffmpeg_bin:
        print("[ERR] ffmpeg not found", file=sys.stderr)
        return 2, False, False
    print(f"[INIT] ffmpeg={ffmpeg_bin} ffprobe={ffprobe_bin or 'missing'}")

    ok_by_doc, today_bytes = load_manifest_records(manifest_path)
    max_bytes_today = int(max(0.0, args.max_gb_per_run) * (1024 ** 3))

    base = cbg.find_working_base()
    r2_manifest = fetch_r2_manifest_series()
    catalog = crawl_full_catalog(base, r2_manifest)
    title_cache_path = index_dir / "title_translations.json"
    translate_titles_to_english(catalog, title_cache_path)
    remote_series_by_vid: Dict[int, str] = {}
    remote_files: Dict[str, int] = {}
    if rclone_remote:
        remote_series_by_vid, remote_files = rclone_list_remote_inventory(rclone_remote, rclone_cfg)
        print(f"[RCLONE] Existing remote inventory: series={len(remote_series_by_vid)} files={len(remote_files)}")
        rclone_push_index_file(title_cache_path, rclone_remote, rclone_cfg)
    else:
        known_manifest_series = {int(r["series_id"]) for r in ok_by_doc.values() if r.get("series_id") is not None}
        rename_existing_series_dirs(
            drive_root,
            catalog,
            manifest_series_ids=known_manifest_series,
            repair_existing=bool(getattr(args, "repair_existing", False)),
        )
    atomic_write_text(json.dumps(catalog, ensure_ascii=False, indent=2), catalog_path)
    if rclone_remote:
        rclone_push_index_file(catalog_path, rclone_remote, rclone_cfg)
    print(f"[CATALOG] base={base} series={len(catalog)} r2_manifest_series={len(r2_manifest)}")

    filter_sids: Optional[Set[int]] = None
    if args.series_id.strip():
        filter_sids = {int(x.strip()) for x in args.series_id.split(",") if x.strip().isdigit()}

    print(
        f"[INIT] manifest_ok={len(ok_by_doc)} gb_today={today_bytes / (1024 ** 3):.2f}/{args.max_gb_per_run:.1f}GB"
    )

    series_by_id: Dict[int, dict] = {int(s["id"]): s for s in catalog}
    work_items: List[Tuple[int, int, str]] = []
    skipped_existing = 0
    with manifest_path.open("a", encoding="utf-8") as adopt_mf:
        for s in catalog:
            vid = int(s["id"])
            if filter_sids is not None and vid not in filter_sids:
                continue
            title = str(s.get("title") or "")
            title_en = str(s.get("title_en") or "")
            for ep in s.get("episodes") or []:
                doc_id = f"{vid}_{ep}"
                if doc_id in ok_by_doc:
                    skipped_existing += 1
                    continue
                if rclone_remote:
                    rel_sdir = remote_series_by_vid.get(vid)
                    if rel_sdir:
                        mp4_rel = f"{rel_sdir}/E{ep:02d}.mp4"
                        rsz = remote_files.get(mp4_rel, 0)
                        if rsz > MIN_VALID_MP4_BYTES:
                            vtt_rel = f"{rel_sdir}/E{ep:02d}.en.vtt"
                            rec = {
                                "doc_id": doc_id,
                                "series_id": vid,
                                "ep_num": ep,
                                "mp4_rel": mp4_rel,
                                "vtt_rel": vtt_rel if vtt_rel in remote_files else "",
                                "bytes": rsz,
                                "sha256": "",
                                "dur_sec": 0.0,
                                "status": "ok",
                                "ts": _now_iso(),
                                "adopted_existing": True,
                            }
                            adopt_mf.write(json.dumps(rec, ensure_ascii=False) + "\n")
                            ok_by_doc[doc_id] = rec
                            skipped_existing += 1
                            continue
                else:
                    existing_sdir = get_or_create_series_dir(
                        drive_root, vid, title, title_en=title_en, create=False
                    )
                    if existing_sdir is not None:
                        mp4_cand = existing_sdir / f"E{ep:02d}.mp4"
                        if mp4_cand.is_file() and mp4_cand.stat().st_size > MIN_VALID_MP4_BYTES:
                            sz = mp4_cand.stat().st_size
                            dst_vtt = existing_sdir / f"E{ep:02d}.en.vtt"
                            vtt_txt = vtts.get(doc_id, "")
                            if vtt_txt and not dst_vtt.is_file():
                                try:
                                    atomic_write_text(vtt_txt, dst_vtt)
                                except Exception:
                                    pass
                            vtt_rel = str(dst_vtt.relative_to(drive_root)) if dst_vtt.is_file() else ""
                            rec = {
                                "doc_id": doc_id,
                                "series_id": vid,
                                "ep_num": ep,
                                "mp4_rel": str(mp4_cand.relative_to(drive_root)),
                                "vtt_rel": vtt_rel,
                                "bytes": sz,
                                "sha256": "",
                                "dur_sec": 0.0,
                                "status": "ok",
                                "ts": _now_iso(),
                                "adopted_existing": True,
                            }
                            adopt_mf.write(json.dumps(rec, ensure_ascii=False) + "\n")
                            ok_by_doc[doc_id] = rec
                            skipped_existing += 1
                            continue
                work_items.append((vid, ep, doc_id))

    if rclone_remote and work_items:
        rclone_push_index_file(manifest_path, rclone_remote, rclone_cfg)

    if args.max_episodes > 0:
        work_items = work_items[: args.max_episodes]
    print(f"[QUEUE] skipped_existing={skipped_existing} todo={len(work_items)}")
    if not work_items:
        if not rclone_remote:
            sync_vtts_only(drive_root, vtts)
        print("[DONE] Nothing left to archive.")
        return 0, False, False
    if max_bytes_today > 0 and today_bytes >= max_bytes_today:
        print(f"[QUOTA] Daily cap already reached ({today_bytes / (1024 ** 3):.2f} GB >= {args.max_gb_per_run:.1f} GB). Exiting cleanly.")
        return 0, True, True

    work_root = Path(tempfile.gettempdir()) / "aaa_work"
    work_root.mkdir(parents=True, exist_ok=True)
    drive_write_sem = threading.Semaphore(max(1, args.drive_write_concurrency))
    state_lock = threading.Lock()
    series_init_lock = threading.Lock()
    series_init_done: Set[int] = set()
    series_init_in_flight: Set[int] = set()
    stop_event = threading.Event()
    user_stop_event = threading.Event()
    timeout_event = threading.Event()
    quota_event = threading.Event()

    uploaded_count = 0
    error_count = 0
    run_bytes = 0
    t_start = time.time()
    deadline_ts = (t_start + args.max_minutes * 60.0) if args.max_minutes > 0 else 0.0

    def _archive_one(item: Tuple[int, int, str]) -> dict:
        nonlocal today_bytes, run_bytes
        if stop_event.is_set() or (deadline_ts > 0.0 and time.time() >= deadline_ts):
            if deadline_ts > 0.0 and time.time() >= deadline_ts:
                timeout_event.set()
            stop_event.set()
            return {"status": "stopped", "doc_id": item[2]}
        vid, ep, doc_id = item
        s_info = series_by_id[vid]
        ep_dir = work_root / doc_id
        try:
            cands, hdrs = cbg.resolve_stream_candidates(base, vid, ep)
            if not cands:
                return {"status": "error", "doc_id": doc_id, "err": "no_stream_candidates"}
            ordered = cbg._order_candidates_distinct_hosts(cands)[:3]

            ep_dir.mkdir(parents=True, exist_ok=True)
            out_mp4 = ep_dir / f"E{ep:02d}.mp4"
            remux_ok = False
            last_err = "remux_failed"
            for cand_url in ordered:
                try:
                    shutil.rmtree(ep_dir / "hls", ignore_errors=True)
                    if out_mp4.exists():
                        out_mp4.unlink()
                    cand_err: Optional[str] = None
                    if ".m3u8" in cand_url.lower():
                        try:
                            if remux_hls_parallel_to_mp4(cand_url, out_mp4, ep_dir, headers=hdrs):
                                remux_ok = True
                                break
                        except Exception as exc:
                            cand_err = f"{type(exc).__name__}: {str(exc)[:140]}"
                    if remux_direct_to_mp4(cand_url, out_mp4, headers=hdrs):
                        remux_ok = True
                        break
                    last_err = cand_err or "ffmpeg_direct_failed"
                except Exception as exc:
                    last_err = f"{type(exc).__name__}: {str(exc)[:140]}"

            if not remux_ok or not out_mp4.is_file():
                return {"status": "error", "doc_id": doc_id, "err": last_err}

            sz = out_mp4.stat().st_size
            dur = probe_mp4_duration(out_mp4, ffprobe_bin)
            if sz <= MIN_VALID_MP4_BYTES or dur == 0.0:
                return {"status": "error", "doc_id": doc_id, "err": f"invalid_mp4 bytes={sz} dur={dur}"}
            digest = sha256_file(out_mp4)

            vtt_txt = vtts.get(doc_id, "")
            if rclone_remote:
                with series_init_lock:
                    rel_sdir = remote_series_by_vid.get(vid)
                    if not rel_sdir:
                        rel_sdir = f"{bucket_name(vid)}/{format_series_folder_name(vid, str(s_info.get('title') or ''), str(s_info.get('title_en') or ''))}"
                        remote_series_by_vid[vid] = rel_sdir
                    if vid not in series_init_done and vid not in series_init_in_flight:
                        series_init_in_flight.add(vid)
                        need_series_meta = True
                    else:
                        need_series_meta = False
                stage_sdir = ep_dir / "stage" / rel_sdir
                stage_sdir.mkdir(parents=True, exist_ok=True)
                shutil.move(str(out_mp4), str(stage_sdir / f"E{ep:02d}.mp4"))
                if vtt_txt:
                    atomic_write_text(vtt_txt, stage_sdir / f"E{ep:02d}.en.vtt")
                meta_uploaded = False
                try:
                    if need_series_meta:
                        if f"{rel_sdir}/meta.json" not in remote_files:
                            atomic_write_text(json.dumps(s_info, ensure_ascii=False, indent=2), stage_sdir / "meta.json")
                        if f"{rel_sdir}/cover.jpg" not in remote_files:
                            cover_url = str(s_info.get("cover_url") or "").strip()
                            if cover_url:
                                try:
                                    img_bytes = cbg._fetch_binary(cover_url, timeout=15)
                                    dec = decrypt_cover_bytes(img_bytes) if len(img_bytes) > 1000 else None
                                    if dec is not None:
                                        atomic_write_bytes(dec, stage_sdir / "cover.jpg")
                                except Exception:
                                    pass
                    _rclone_run(
                        ["copy", str(stage_sdir), f"{rclone_remote}/{rel_sdir}", "--transfers", "4", "--drive-chunk-size", "64M", "--retries", "3"],
                        rclone_config=rclone_cfg,
                        timeout=360,
                        check=True,
                    )
                    meta_uploaded = True
                finally:
                    if need_series_meta:
                        with series_init_lock:
                            series_init_in_flight.discard(vid)
                            if meta_uploaded:
                                series_init_done.add(vid)
                mp4_rel_str = f"{rel_sdir}/E{ep:02d}.mp4"
                vtt_rel_str = f"{rel_sdir}/E{ep:02d}.en.vtt" if vtt_txt else ""
            else:
                sdir = get_or_create_series_dir(
                    drive_root,
                    vid,
                    str(s_info.get("title") or ""),
                    title_en=str(s_info.get("title_en") or ""),
                    create=True,
                )
                assert sdir is not None
                ensure_series_meta_and_cover(sdir, s_info, drive_write_sem, series_init_done, series_init_lock)

                dst_mp4 = sdir / f"E{ep:02d}.mp4"
                dst_vtt = sdir / f"E{ep:02d}.en.vtt"
                with drive_write_sem:
                    atomic_copy_file(out_mp4, dst_mp4)
                    if vtt_txt:
                        atomic_write_text(vtt_txt, dst_vtt)
                mp4_rel_str = str(dst_mp4.relative_to(drive_root))
                vtt_rel_str = str(dst_vtt.relative_to(drive_root)) if vtt_txt else ""

            rec = {
                "doc_id": doc_id,
                "series_id": vid,
                "ep_num": ep,
                "mp4_rel": mp4_rel_str,
                "vtt_rel": vtt_rel_str,
                "bytes": sz,
                "sha256": digest,
                "dur_sec": round(max(0.0, dur), 2),
                "status": "ok",
                "ts": _now_iso(),
            }
            with state_lock:
                today_bytes += sz
                run_bytes += sz
                if max_bytes_today > 0 and today_bytes >= max_bytes_today:
                    quota_event.set()
                    stop_event.set()
            return rec
        except Exception as exc:
            return {"status": "error", "doc_id": doc_id, "err": f"{type(exc).__name__}: {str(exc)[:160]}"}
        finally:
            shutil.rmtree(ep_dir, ignore_errors=True)

    def _handle_stop_signal(_signum, _frame):
        user_stop_event.set()
        stop_event.set()

    prev_sigint = None
    prev_sigterm = None
    try:
        prev_sigint = signal.signal(signal.SIGINT, _handle_stop_signal)
        prev_sigterm = signal.signal(signal.SIGTERM, _handle_stop_signal)
    except Exception:
        pass

    max_in_flight = max(2, max(1, args.workers) * 3)
    try:
        with manifest_path.open("a", encoding="utf-8") as mf:
            with ThreadPoolExecutor(max_workers=max(1, args.workers)) as pool:
                pending_iter = iter(work_items)
                in_flight = set()
                exhausted = False
                processed = 0

                def _fill_queue():
                    nonlocal exhausted
                    while not exhausted and not stop_event.is_set() and len(in_flight) < max_in_flight:
                        if deadline_ts > 0.0 and time.time() >= deadline_ts:
                            timeout_event.set()
                            stop_event.set()
                            break
                        try:
                            nxt = next(pending_iter)
                        except StopIteration:
                            exhausted = True
                            break
                        in_flight.add(pool.submit(_archive_one, nxt))

                _fill_queue()
                while in_flight:
                    done, in_flight = wait(in_flight, return_when=FIRST_COMPLETED)
                    for fut in done:
                        rec = fut.result()
                        st = rec.get("status")
                        if st == "stopped":
                            continue
                        processed += 1
                        if st == "ok":
                            uploaded_count += 1
                            with state_lock:
                                mf.write(json.dumps(rec, ensure_ascii=False) + "\n")
                                mf.flush()
                        else:
                            error_count += 1
                            print(f"[ERR] {rec.get('doc_id')}: {rec.get('err')}")
                        if processed % 10 == 0 or (exhausted and not in_flight) or stop_event.is_set():
                            elapsed = max(0.001, time.time() - t_start)
                            mb_rate = (run_bytes / (1024 * 1024)) / elapsed
                            print(
                                f"[PROG] {uploaded_count}/{len(work_items)} skipped={skipped_existing} err={error_count} "
                                f"gb_today={today_bytes / (1024 ** 3):.2f}/{args.max_gb_per_run:.1f}GB rate={mb_rate:.2f}MB/s"
                            )
                            if rclone_remote and uploaded_count > 0:
                                try:
                                    rclone_push_index_file(manifest_path, rclone_remote, rclone_cfg)
                                except Exception as exc:
                                    print(f"[WARN] manifest sync failed: {exc}")
                    _fill_queue()
    finally:
        if rclone_remote:
            try:
                rclone_push_index_file(manifest_path, rclone_remote, rclone_cfg)
            except Exception as exc:
                print(f"[WARN] final manifest sync failed: {exc}")
        try:
            if prev_sigint is not None:
                signal.signal(signal.SIGINT, prev_sigint)
            if prev_sigterm is not None:
                signal.signal(signal.SIGTERM, prev_sigterm)
        except Exception:
            pass

    try:
        if work_root.is_dir() and not any(work_root.iterdir()):
            work_root.rmdir()
    except OSError:
        pass

    print(
        f"[DONE] uploaded={uploaded_count} skipped={skipped_existing} err={error_count} "
        f"run_gb={run_bytes / (1024 ** 3):.2f} gb_today={today_bytes / (1024 ** 3):.2f} "
        f"quota_hit={quota_event.is_set()} stopped={user_stop_event.is_set()} timeout={timeout_event.is_set()}"
    )
    if not stop_event.is_set() and not rclone_remote:
        sync_vtts_only(drive_root, vtts)
    if user_stop_event.is_set() or timeout_event.is_set():
        return 0, False, True
    return 0, quota_event.is_set(), (quota_event.is_set() or error_count > 0)


def main() -> int:
    try:
        sys.stdout.reconfigure(line_buffering=True)
    except Exception:
        pass
    parser = argparse.ArgumentParser(description="Archive AuraStream catalog videos and VTTs neatly into Google Drive (AAA/).")
    parser.add_argument("--drive-root", default=DEFAULT_DRIVE_ROOT)
    parser.add_argument("--rclone-remote", default="", help="Optional rclone remote destination, e.g. gdrive:AAA (uses --drive-root as lightweight local staging)")
    parser.add_argument("--rclone-config", default="", help="Optional path to rclone.conf")
    parser.add_argument("--zip-path", default="")
    parser.add_argument("--workers", type=int, default=4)
    parser.add_argument("--drive-write-concurrency", type=int, default=2)
    parser.add_argument("--max-gb-per-run", type=float, default=680.0)
    parser.add_argument("--max-minutes", type=int, default=0, help="Graceful wall-clock stop limit in minutes (0 = unlimited; e.g. 660 for Kaggle 12h sessions)")
    parser.add_argument("--max-episodes", type=int, default=0, help="0 = unlimited")
    parser.add_argument("--series-id", default="", help="Optional comma-separated series IDs")
    parser.add_argument("--sync-vtts-only", action="store_true")
    parser.add_argument("--repair-existing", action="store_true", help="Re-scan existing Drive series folders for rename/meta/cover repair.")
    parser.add_argument("--auto-loop", action="store_true", help="Continuously wait for UTC cap reset or new catalog videos/CCs.")
    parser.add_argument("--poll-hours", type=float, default=6.0, help="Hours between new-video/CC polls when caught up with --auto-loop.")
    args = parser.parse_args()

    while True:
        try:
            rc, quota_hit, work_remaining = _run_archiver_pass(args)
        except Exception as exc:
            if not args.auto_loop or args.sync_vtts_only:
                raise
            print(f"[AUTO_LOOP] Transient pass error: {type(exc).__name__}: {exc}", flush=True)
            rc, quota_hit, work_remaining = 0, False, True
        if rc != 0 or not args.auto_loop or args.sync_vtts_only:
            return rc
        try:
            if quota_hit:
                wait_sec = _seconds_until_next_utc_reset()
                reason = "UTC quota reset"
            else:
                wait_sec = max(300.0, float(args.poll_hours) * 3600.0)
                reason = "next catalog/CC poll" if not work_remaining else "retry remaining items"
            end_ts = time.time() + wait_sec
            while True:
                rem = end_ts - time.time()
                if rem <= 0:
                    break
                hrs = int(rem // 3600)
                mins = int((rem % 3600) // 60)
                print(f"[AUTO_LOOP] Waiting for {reason} ({hrs}h {mins}m remaining)...", flush=True)
                time.sleep(min(900.0, rem))
        except KeyboardInterrupt:
            print("[AUTO_LOOP] Interrupted cleanly.", flush=True)
            return 0


if __name__ == "__main__":
    raise SystemExit(main())
