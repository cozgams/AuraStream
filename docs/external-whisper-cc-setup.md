# AuraStream External Open-Source CC Generator & Cloud CC Upload Setup

This App Created by AAA. All rights reserved.

Use this document on a machine with a GPU (free Google Colab T4, Kaggle GPU, or your local PC) or hand it directly to another AI coding agent to build and run a free batch English Closed Caption (CC) generator for AuraStream using **open-source `faster-whisper`**.

---

## 1. Architecture & Edition Rules

- **Personal Edition (`com.aurastream.app`, Ad-Free):**
  - Checks **Cloudflare R2 Cloud CC CDN** (`https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/cc/{videoId}_{epNum}.vtt`) first (zero Firebase reads, works for Guest and Signed-In Personal users), falling back to legacy Firestore `/shared_subtitles/{videoId}_{epNum}` if missing on R2.
  - Backs up completed captions to Cloudflare R2 (`https://aurastream-cc-store.aaateam2.workers.dev/v1/cc/{videoId}_{epNum}`, create-only) so Firebase Spark write quotas are preserved.
  - Supports both **Cloud CC** (automatic download/backup) and **manual `.vtt` / `.srt` / bulk `.zip` pack import**.
- **Public Edition (`com.aurastream.publicapp`, Ads Enabled):**
  - Does **NOT** read from or write to Cloudflare R2 Cloud CC or `/shared_subtitles`.
  - Supports **manual `.vtt` / `.srt` import** inside the player `More` sheet only (plus user-provided Gemini/Groq API keys).
- **Cloudflare R2 Offline Archive (Free Tier):**
  - Individual tracks: `https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/cc/{videoId}_{epNum}.vtt`
  - Consolidated offline archive: `https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/cc/packs/aurastream-cc-pack-all.zip`
  - Catalog index: `https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/cc/index.json`
- **Automated 1-Click Colab Pipeline:**
  - Notebook: [`tools/AuraStream_OpenSource_CC_Colab.ipynb`](../tools/AuraStream_OpenSource_CC_Colab.ipynb)
  - Batch script (crawls catalog sorted by `hot`, skips existing R2/local episodes, filters BGM hallucinations, builds offline `.zip` packs, uploads via `CC_UPLOAD_TOKEN`): [`scripts/cc_batch_generator.py`](../scripts/cc_batch_generator.py)
- **Important Security Rule:**
  - Never commit, hardcode, paste, or share API keys, GitHub tokens, `CC_UPLOAD_TOKEN`, `google-services.json`, or Firebase service account JSON files in public repositories or logs.
  - Supply `CC_UPLOAD_TOKEN` via Colab Secrets or environment variable, and `GOOGLE_APPLICATION_CREDENTIALS` strictly via environment variable if using legacy Firestore uploads.

---

## 2. Exact Firestore Target & Schema (`firestore.rules`)

- **Firestore Database ID:** `ai-studio-android-aurastre-c6ec83e6-762d-46e2-b3a3-57cc9083f6ca`
  - **CRITICAL:** Do NOT write to `(default)`. Always pass this exact database ID when initializing the Firestore client.
- **Collection Path:** `/shared_subtitles/{subId}`
- **Document ID (`subId`) Format:** `{videoId}_{epNum}`
  - Must match regex: `^[1-9][0-9]{0,11}_[1-9][0-9]{0,4}$`
  - Example: video ID `12345`, episode `1` -> document ID `12345_1`
- **Required Fields (strict allowlist — no extra fields allowed):**

| Field | Type | Constraint |
| --- | --- | --- |
| `videoId` | `int` | `> 0`, must match prefix of `subId` |
| `epNum` | `int` | `> 0`, must match suffix of `subId` |
| `detectedLanguage` | `string` | `<= 64` UTF-8 bytes, single line (no `\r` or `\n`) |
| `vtt` | `string` | Non-empty, must start with `WEBVTT`, `<= 120,000` UTF-8 bytes |
| `cueCount` | `int` | `1..2000` (must match number of WebVTT cues) |
| `createdBy` | `string` | Non-empty UID string (`<= 128` bytes; e.g. your Google Auth UID or `"whisper-batch"`) |
| `createdAt` | `timestamp` | Firestore `SERVER_TIMESTAMP` (`<= request.time`) |
| `updatedAt` | `timestamp` | Firestore `SERVER_TIMESTAMP` (`<= request.time`) |

- **Security Rules Summary:**
  - `get`: allowed for any signed-in user with a valid `subId`
  - `list`: **disabled (`false`)**
  - `create`: allowed for signed-in users where `createdBy == request.auth.uid`
  - `update` / `delete`: owner-only (`existing.createdBy == request.auth.uid`)
  - When uploading from a backend script using **Firebase Admin SDK** with a service account JSON, writes bypass client rules — still follow the exact schema above so the Android app parses every document cleanly.

---

## 3. Exact WebVTT Format Expected by AuraStream

AuraStream's `VoiceSubtitleEngine.parseLocalCachedWebVtt` uses a fast-path reader when `NOTE EngineVersion: 3` is present and cues are monotonic, clean, and free of HTML/ASS tags:

```vtt
WEBVTT
NOTE EngineVersion: 3
NOTE Language: Mandarin

1
00:00:00.800 --> 00:00:03.200
Wait, don't open that door yet.

2
00:00:03.500 --> 00:00:05.900
We need to leave right now.
```

Formatting rules:
- Always start with `WEBVTT\n`.
- Include `NOTE EngineVersion: 3\n` and `NOTE Language: <LanguageName>\n` (normalize names like `Mandarin`, `Cantonese`, `Korean`, `Japanese`, `Thai`, `Spanish`, `Vietnamese`, `English`).
- Use dot milliseconds: `HH:MM:SS.mmm --> HH:MM:SS.mmm`.
- Strip HTML tags (`<i>`, `<b>`) and ASS override tags (`{\an8}`).
- Ensure `endMs > startMs`, cues are strictly sorted chronologically, and avoid overlaps (`next.startMs >= prev.endMs`).
- Total UTF-8 byte length MUST be `<= 120,000` bytes.
- Total cue count MUST be between `1` and `2,000`.
- Keep lines concise for mobile reading (~34 chars per line, max ~54 chars per cue).

---

## 4. Upstream Video API Reference (Port 443 / HTTPS)

Standard HTTPS (`port 443`), no custom streaming port:

- **Primary nodes:** `https://huangguoai.com`, `https://huangguoai.ai`, `https://huangguoai.io`
- **Catalog / detail:**
  - `GET /api/videos/category/{category}?page={page}&size=24&sort=hot`
  - `GET /api/videos/{videoId}`
- **Episode playback URL:**
  - Modern: `POST /api/videos/{videoId}/episodes/{epNum}/playback`
  - Legacy fallback: `GET /api/videos/{videoId}/play?ep={epNum}`

---

## 5. Free GPU Setup (Google Colab or Kaggle or Local PC)

### Option A: Google Colab / Kaggle (Recommended — Free T4 GPU)

Run in the first notebook cell:

```bash
pip install -q faster-whisper firebase-admin requests
sudo apt-get -qq install -y ffmpeg
```

Verify GPU is available:

```bash
nvidia-smi
```

### Option B: Local PC (NVIDIA GPU or Multi-Core CPU)

```bash
pip install faster-whisper firebase-admin requests
# Install ffmpeg using your OS package manager (winget / brew / apt)
```

- With an NVIDIA GPU (`>= 6 GB` VRAM): use `model_size="large-v3"`, `device="cuda"`, `compute_type="float16"` for `task="translate"`.
  - **Important:** `large-v3-turbo` is a distilled transcribe-only model; do NOT pair `large-v3-turbo` with `task="translate"` (it may output source-language text instead of English). Use `scripts/cc_batch_generator.py --mode turbo-nllb` if you want `large-v3-turbo` ASR paired with `facebook/nllb-200-distilled-600M` translation.
- CPU-only fallback: use `model_size="small"` or `"medium"`, `device="cpu"`, `compute_type="int8"`.

---

## 6. Ready-to-Run Batch Script (`generate_and_upload_cc.py`)

Save the script below as `generate_and_upload_cc.py`. It:
1. Extracts 16 kHz mono WAV audio from a local video file or remote HTTP/HLS URL using `ffmpeg`.
2. Runs open-source **`faster-whisper`** with `task="translate"` (detects spoken language automatically and outputs English-translated timestamped cues in one pass).
3. Cleans cues, prevents overlaps, formats schema-compliant WebVTT (`NOTE EngineVersion: 3`).
4. Saves `{videoId}_ep{epNum}_en.vtt` locally (usable in **More > Import .vtt / .srt** on both editions).
5. Optionally uploads to Firestore `/shared_subtitles/{videoId}_{epNum}` in database `ai-studio-android-aurastre-c6ec83e6-762d-46e2-b3a3-57cc9083f6ca` (Personal Edition Cloud CC), skipping docs that already exist.

```python
#!/usr/bin/env python3
"""
AuraStream open-source CC batch generator using faster-whisper.
Outputs schema-compliant WebVTT files and optionally uploads to Firestore /shared_subtitles.

Environment variables:
  GOOGLE_APPLICATION_CREDENTIALS=/path/to/serviceAccountKey.json  (required only for --upload)
  AURASTREAM_CREATED_BY=whisper-batch                              (optional UID string <= 128 chars)

Example (local file -> VTT only):
  python3 generate_and_upload_cc.py --video-id 12345 --ep 1 --input episode1.mp4

Example (URL -> VTT + Firestore upload, skipping if already in Cloud CC):
  export GOOGLE_APPLICATION_CREDENTIALS="/secure/path/serviceAccountKey.json"
  python3 generate_and_upload_cc.py --video-id 12345 --ep 1 --input "https://example.com/ep1.m3u8" --upload

Example (batch manifest JSON):
  # manifest.json: [{"videoId": 12345, "epNum": 1, "input": "https://..."}]
  python3 generate_and_upload_cc.py --manifest manifest.json --upload

This App Created by AAA. All rights reserved.
"""

import argparse
import json
import os
import re
import subprocess
import tempfile
from pathlib import Path
from typing import List, Tuple

DATABASE_ID = "ai-studio-android-aurastre-c6ec83e6-762d-46e2-b3a3-57cc9083f6ca"
COLLECTION = "shared_subtitles"
MAX_VTT_BYTES = 120_000
MAX_CUE_COUNT = 2_000
DOC_ID_RE = re.compile(r"^[1-9][0-9]{0,11}_[1-9][0-9]{0,4}$")
TAG_RE = re.compile(r"</?[a-zA-Z][^>]{0,28}>|\{\\[^}]{1,80}\}")
SPACE_RE = re.compile(r"\s+")

LANG_MAP = {
    "zh": "Mandarin",
    "yue": "Cantonese",
    "ko": "Korean",
    "ja": "Japanese",
    "th": "Thai",
    "en": "English",
    "es": "Spanish",
    "vi": "Vietnamese",
    "hi": "Hindi",
    "id": "Indonesian",
    "ms": "Malay",
    "fr": "French",
    "pt": "Portuguese",
    "tl": "Filipino",
    "ru": "Russian",
    "ar": "Arabic",
}


def format_ts(ms: int) -> str:
    ms = max(0, int(ms))
    h, rem = divmod(ms, 3_600_000)
    m, rem = divmod(rem, 60_000)
    s, milli = divmod(rem, 1_000)
    return f"{h:02d}:{m:02d}:{s:02d}.{milli:03d}"


def clean_text(raw: str) -> str:
    text = TAG_RE.sub("", raw).replace("\r", " ").replace("\n", " ")
    return SPACE_RE.sub(" ", text).strip()


def sanitize_cues(raw_cues: List[Tuple[int, int, str]]) -> List[Tuple[int, int, str]]:
    cleaned = []
    for start_ms, end_ms, text in raw_cues:
        t = clean_text(text)
        if not t or end_ms <= start_ms:
            continue
        cleaned.append((max(0, int(start_ms)), int(end_ms), t))
    cleaned.sort(key=lambda c: (c[0], c[1]))

    # Enforce strictly non-overlapping monotonic cues for fast-path Android parser.
    out: List[Tuple[int, int, str]] = []
    prev_end = -1
    for start_ms, end_ms, t in cleaned:
        if start_ms < prev_end:
            start_ms = prev_end
        if end_ms <= start_ms:
            continue
        out.append((start_ms, end_ms, t))
        prev_end = end_ms
        if len(out) >= MAX_CUE_COUNT:
            break
    return out


def format_webvtt(language: str, cues: List[Tuple[int, int, str]]) -> str:
    safe_lang = SPACE_RE.sub(" ", language.replace("\r", " ").replace("\n", " ")).strip()[:64] or "English"
    lines = ["WEBVTT", "NOTE EngineVersion: 3", f"NOTE Language: {safe_lang}", ""]
    for idx, (start_ms, end_ms, text) in enumerate(cues, start=1):
        lines.append(str(idx))
        lines.append(f"{format_ts(start_ms)} --> {format_ts(end_ms)}")
        lines.append(text)
        lines.append("")
    return "\n".join(lines)


def extract_wav(media_input: str, wav_path: str, headers: dict | None = None) -> None:
    cmd = ["ffmpeg", "-y", "-hide_banner", "-loglevel", "error"]
    if headers and media_input.startswith(("http://", "https://")):
        header_blob = "".join(f"{k}: {v}\r\n" for k, v in headers.items())
        cmd += ["-headers", header_blob]
    cmd += ["-i", media_input, "-vn", "-ac", "1", "-ar", "16000", "-f", "wav", wav_path]
    subprocess.run(cmd, check=True)


def init_firestore():
    import firebase_admin
    from firebase_admin import credentials, firestore

    cred_path = os.environ.get("GOOGLE_APPLICATION_CREDENTIALS", "").strip()
    if not cred_path or not os.path.isfile(cred_path):
        raise SystemExit(
            "GOOGLE_APPLICATION_CREDENTIALS must point to a valid Firebase service account JSON file."
        )
    if not firebase_admin._apps:
        firebase_admin.initialize_app(credentials.Certificate(cred_path))
    return firestore.client(database_id=DATABASE_ID), firestore.SERVER_TIMESTAMP


def upload_to_cloud_cc(db, server_ts, video_id: int, ep_num: int, lang: str, vtt: str, cue_count: int, force: bool) -> str:
    doc_id = f"{video_id}_{ep_num}"
    if not DOC_ID_RE.match(doc_id):
        raise ValueError(f"Invalid docId: {doc_id}")
    vtt_bytes = len(vtt.encode("utf-8"))
    if not vtt.startswith("WEBVTT") or vtt_bytes > MAX_VTT_BYTES:
        raise ValueError(f"VTT size {vtt_bytes} bytes exceeds Firestore limit ({MAX_VTT_BYTES})")
    if not (1 <= cue_count <= MAX_CUE_COUNT):
        raise ValueError(f"Cue count {cue_count} out of bounds (1..{MAX_CUE_COUNT})")

    doc_ref = db.collection(COLLECTION).document(doc_id)
    snap = doc_ref.get()
    if snap.exists and not force:
        return "skipped_existing"

    safe_lang = SPACE_RE.sub(" ", lang.replace("\r", " ").replace("\n", " ")).strip()[:64] or "English"
    created_by = os.environ.get("AURASTREAM_CREATED_BY", "whisper-batch").strip()[:128] or "whisper-batch"
    if snap.exists:
        doc_ref.update(
            {
                "detectedLanguage": safe_lang,
                "vtt": vtt,
                "cueCount": int(cue_count),
                "updatedAt": server_ts,
            }
        )
        return "updated"
    else:
        doc_ref.set(
            {
                "videoId": int(video_id),
                "epNum": int(ep_num),
                "detectedLanguage": safe_lang,
                "vtt": vtt,
                "cueCount": int(cue_count),
                "createdBy": created_by,
                "createdAt": server_ts,
                "updatedAt": server_ts,
            }
        )
        return "created"


def process_item(model, db, server_ts, item: dict, out_dir: Path, upload: bool, force: bool) -> None:
    video_id = int(item["videoId"])
    ep_num = int(item["epNum"])
    media_input = str(item["input"]).strip()
    headers = item.get("headers") or None
    doc_id = f"{video_id}_{ep_num}"

    if upload and not force and db is not None:
        if db.collection(COLLECTION).document(doc_id).get().exists:
            print(f"[SKIP] {doc_id} already exists in Cloud CC")
            return

    out_path = out_dir / f"{video_id}_ep{ep_num}_en.vtt"
    with tempfile.TemporaryDirectory() as tmp:
        wav_path = os.path.join(tmp, "audio.wav")
        extract_wav(media_input, wav_path, headers=headers)
        segments, info = model.transcribe(
            wav_path,
            task="translate",
            vad_filter=True,
            beam_size=5,
            condition_on_previous_text=False,
        )
        raw_cues = [(int(seg.start * 1000), int(seg.end * 1000), seg.text) for seg in segments]

    cues = sanitize_cues(raw_cues)
    if not cues:
        print(f"[EMPTY] {doc_id} produced 0 speech cues")
        return

    lang_code = getattr(info, "language", "") or ""
    lang = LANG_MAP.get(lang_code.lower(), lang_code[:24].capitalize() or "Unknown")
    vtt = format_webvtt(lang, cues)
    out_dir.mkdir(parents=True, exist_ok=True)
    out_path.write_text(vtt, encoding="utf-8")
    print(f"[SAVED] {out_path} ({len(cues)} cues, {len(vtt.encode('utf-8'))} bytes, lang={lang})")

    if upload and db is not None:
        status = upload_to_cloud_cc(db, server_ts, video_id, ep_num, lang, vtt, len(cues), force=force)
        print(f"[CLOUD] {doc_id} -> {status}")


def main() -> None:
    parser = argparse.ArgumentParser(description="AuraStream faster-whisper CC generator")
    parser.add_argument("--video-id", type=int)
    parser.add_argument("--ep", type=int)
    parser.add_argument("--input", type=str, help="Local video/audio path or HTTP/HLS URL")
    parser.add_argument("--manifest", type=str, help="Path to JSON list of {videoId, epNum, input, headers?}")
    parser.add_argument("--out-dir", type=str, default="out_vtt")
    parser.add_argument("--model", type=str, default="large-v3")
    parser.add_argument("--device", type=str, default="cuda", choices=["cuda", "cpu", "auto"])
    parser.add_argument("--compute-type", type=str, default="float16")
    parser.add_argument("--upload", action="store_true", help="Upload to Firestore /shared_subtitles")
    parser.add_argument("--force", action="store_true", help="Overwrite existing Cloud CC docs")
    args = parser.parse_args()

    items: List[dict] = []
    if args.manifest:
        items.extend(json.loads(Path(args.manifest).read_text(encoding="utf-8")))
    elif args.video_id and args.ep and args.input:
        items.append({"videoId": args.video_id, "epNum": args.ep, "input": args.input})
    else:
        raise SystemExit("Provide either --manifest <file.json> OR --video-id, --ep, and --input.")

    db, server_ts = init_firestore() if args.upload else (None, None)

    from faster_whisper import WhisperModel

    compute_type = args.compute_type
    if args.device == "cpu" and compute_type == "float16":
        compute_type = "int8"
    model = WhisperModel(args.model, device=args.device, compute_type=compute_type)
    out_dir = Path(args.out_dir)

    for item in items:
        try:
            process_item(model, db, server_ts, item, out_dir, upload=args.upload, force=args.force)
        except Exception as exc:
            print(f"[ERROR] {item.get('videoId')}_{item.get('epNum')}: {exc}")


if __name__ == "__main__":
    main()
```

---

## 7. Prompt to Give Another AI Agent

Copy everything inside the box below along with this document:

```text
Follow docs/external-whisper-cc-setup.md to build and run a batch English CC generator using open-source faster-whisper on a GPU environment (Google Colab T4, Kaggle GPU, or local PC).

Requirements:
1. Extract 16 kHz mono WAV audio with ffmpeg and run faster-whisper with task="translate" and vad_filter=True to detect the spoken language and produce English-translated cues.
2. Output WebVTT strictly starting with:
   WEBVTT
   NOTE EngineVersion: 3
   NOTE Language: <NormalizedLanguage>
   with HH:MM:SS.mmm dot timestamps, monotonic non-overlapping cues, no HTML/ASS tags, <= 2000 cues, and <= 120000 UTF-8 bytes.
3. Upload completed tracks to Firestore database ID:
   ai-studio-android-aurastre-c6ec83e6-762d-46e2-b3a3-57cc9083f6ca
   at collection /shared_subtitles/{videoId}_{epNum} matching the exact schema in Section 2.
4. Skip episodes that already exist in /shared_subtitles unless --force is passed.
5. Read Firebase credentials strictly from the GOOGLE_APPLICATION_CREDENTIALS environment variable; never hardcode, print, or commit secrets.
6. Also save each .vtt file to out_vtt/{videoId}_ep{epNum}_en.vtt so they can be imported manually via More > Import .vtt / .srt in AuraStream.
```

---

## 8. Quick Verification Checklist

1. Confirm the uploaded document exists in Firebase Console under database `ai-studio-android-aurastre-c6ec83e6-762d-46e2-b3a3-57cc9083f6ca` -> `shared_subtitles` -> `{videoId}_{epNum}`.
2. Open **AuraStream Personal Edition (`com.aurastream.app`)**, sign in with Google, and play that episode — captions should load instantly with source label **Cloud CC** without calling Gemini AI.
3. On **AuraStream Public Edition (`com.aurastream.publicapp`)**, open the player `More` menu -> **Import .vtt / .srt** and pick `{videoId}_ep{epNum}_en.vtt` from `out_vtt/`.
4. Confirm you never committed `serviceAccountKey.json`, `.env`, or tokens to GitHub.
