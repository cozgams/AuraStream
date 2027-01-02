#!/usr/bin/env python3
"""
AuraStream open-source batch English CC generator & offline ZIP pack builder.

Crawls the AuraStream catalog sorted by popularity (hot descending), skips episodes
already present locally or in Cloudflare R2, extracts 16 kHz mono WAV via ffmpeg,
transcribes/translates on GPU using open-source faster-whisper, filters BGM/outro
hallucinations, saves offline WebVTT files, builds consolidated offline ZIP packs,
and optionally uploads individual .vtt files, index.json, and ZIP packs to the
Cloudflare R2 CC store (`aurastream-cc-store`).

Environment variables:
  CC_UPLOAD_TOKEN   Bearer token for aurastream-cc-store /admin/* routes (required for --upload-r2).
                    Never commit or hardcode this token in source code or notebooks.

This App Created by AAA. All rights reserved.
"""

from __future__ import annotations

import argparse
from concurrent.futures import ThreadPoolExecutor, as_completed
import ctypes
import datetime
import hashlib
import heapq
import json
import os
import re
import shutil
import signal
import site
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request
import wave
import zipfile
from pathlib import Path
from typing import Dict, Iterator, List, Optional, Set, Tuple
from urllib.parse import urlparse

_FFMPEG_BIN: Optional[str] = None
_FFPROBE_BIN: Optional[str] = None


def resolve_ffmpeg_bin() -> str:
    """Resolve a working ffmpeg binary even under minimal non-interactive SSH PATH."""
    global _FFMPEG_BIN
    if _FFMPEG_BIN and os.path.isfile(_FFMPEG_BIN) and os.access(_FFMPEG_BIN, os.X_OK):
        return _FFMPEG_BIN
    candidates: List[str] = []
    env_bin = os.environ.get("FFMPEG_BIN", "").strip()
    if env_bin:
        candidates.append(env_bin)
    which_bin = shutil.which("ffmpeg")
    if which_bin:
        candidates.append(which_bin)
    candidates.extend([
        str(Path.home() / ".local" / "bin" / "ffmpeg"),
        "/usr/local/bin/ffmpeg",
        "/usr/bin/ffmpeg",
    ])
    for cand in candidates:
        if cand and os.path.isfile(cand) and os.access(cand, os.X_OK):
            _FFMPEG_BIN = cand
            return cand
    try:
        import imageio_ffmpeg

        img_bin = imageio_ffmpeg.get_ffmpeg_exe()
        if img_bin and os.path.isfile(img_bin) and os.access(img_bin, os.X_OK):
            _FFMPEG_BIN = img_bin
            return img_bin
    except Exception:
        pass
    return ""


def resolve_ffprobe_bin() -> str:
    """Resolve a working ffprobe binary even under minimal non-interactive PATH."""
    global _FFPROBE_BIN
    if _FFPROBE_BIN and os.path.isfile(_FFPROBE_BIN) and os.access(_FFPROBE_BIN, os.X_OK):
        return _FFPROBE_BIN
    ffmpeg_bin = resolve_ffmpeg_bin()
    candidates: List[str] = []
    if ffmpeg_bin:
        sibling = str(Path(ffmpeg_bin).with_name("ffprobe"))
        candidates.append(sibling)
    which_bin = shutil.which("ffprobe")
    if which_bin:
        candidates.append(which_bin)
    candidates.extend([
        str(Path.home() / ".local" / "bin" / "ffprobe"),
        "/usr/local/bin/ffprobe",
        "/usr/bin/ffprobe",
    ])
    for cand in candidates:
        if cand and os.path.isfile(cand) and os.access(cand, os.X_OK):
            _FFPROBE_BIN = cand
            return cand
    return "ffprobe"

_CDN_HOST_LOCK = threading.Lock()
_CDN_HOST_FAILURES: Dict[str, Tuple[int, float]] = {}  # host -> (consecutive_fails, cooldown_until)
_CDN_FAIL_THRESHOLD = 4
_CDN_COOLDOWN_SEC = 120.0


def _cdn_host_in_cooldown(url: str) -> Optional[str]:
    host = (urlparse(url).netloc or "").lower()
    if not host:
        return None
    now = time.time()
    with _CDN_HOST_LOCK:
        entry = _CDN_HOST_FAILURES.get(host)
        if entry and entry[0] >= _CDN_FAIL_THRESHOLD and now < entry[1]:
            return host
    return None


def _record_cdn_result(url: str, ok: bool) -> None:
    host = (urlparse(url).netloc or "").lower()
    if not host:
        return
    now = time.time()
    with _CDN_HOST_LOCK:
        if ok:
            _CDN_HOST_FAILURES.pop(host, None)
        else:
            prev_cnt, prev_until = _CDN_HOST_FAILURES.get(host, (0, 0.0))
            if prev_cnt >= _CDN_FAIL_THRESHOLD and now >= prev_until:
                # Reset failure count after cooldown window expires so 1 failed probe doesn't re-lock immediately.
                new_cnt = 1
            else:
                new_cnt = prev_cnt + 1
            until = (now + _CDN_COOLDOWN_SEC) if new_cnt >= _CDN_FAIL_THRESHOLD else 0.0
            _CDN_HOST_FAILURES[host] = (new_cnt, until)

UPSTREAM_BASES = [
    "https://huangguoai.com",
    "https://huangguoai.ai",
    "https://huangguoai.io",
]
DEFAULT_R2_ADMIN_BASE = "https://aurastream-cc-store.aaateam2.workers.dev"
DEFAULT_R2_PUBLIC_BASE = "https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev"
PACK_FILENAME = "aurastream-cc-pack-all.zip"
USER_AGENT = "AuraStream-BatchCC/0.1.304"

MAX_VTT_BYTES = 120_000
MAX_CUE_COUNT = 2_000
BATCH_UPLOAD_SIZE = 5

DOC_ID_RE = re.compile(r"^[1-9][0-9]{0,11}_[1-9][0-9]{0,4}$")
LOCAL_VTT_RE = re.compile(r"^([1-9][0-9]{0,11})(?:_ep|_)([1-9][0-9]{0,4})(?:_en)?\.vtt$", re.IGNORECASE)
TAG_RE = re.compile(r"</?[a-zA-Z][^>]{0,28}>|\{\\[^}]{1,80}\}")
SPACE_RE = re.compile(r"\s+")
EMOJI_RE = re.compile(r"[\U0001F000-\U0001FAFF\u2600-\u27BF\uFE0F]")
CJK_RE = re.compile(r"[\u3400-\u4DBF\u4E00-\u9FFF\uF900-\uFAFF\u3040-\u30FF\uAC00-\uD7AF]")
FOREIGN_SCRIPT_RE = re.compile(
    r"[\u0400-\u04FF\u0600-\u06FF\u0900-\u097F\u0E00-\u0E7F\u3400-\u4DBF\u4E00-\u9FFF\uF900-\uFAFF\u3040-\u30FF\uAC00-\uD7AF]"
)

WHISPER_HALLUCINATION_PHRASES = {
    "thank you for watching",
    "thanks for watching",
    "please subscribe",
    "don't forget to like",
    "dont forget to like",
    "subscribe and share",
    "like and subscribe",
    "like subscribe share",
    "subtitles by",
    "amara.org",
}

WHISPER_OUTRO_IF_LOW_SPEECH = {
    "thank you",
    "thanks",
    "bye",
    "bye bye",
    "goodbye",
    "you",
}

WHISPER_HALLUCINATION_REGEXES = [
    re.compile(r"请不吝点赞|点赞.*订阅|订阅.*转发|打赏支持|谢谢观看|感谢收看|欢迎订阅|字幕由"),
    re.compile(r"中剧独播|中文字幕小组|字幕组|译制"),
    re.compile(
        r"don'?t forget to like.*subscribe|like,\s*subscribe,?\s*(and\s*)?share|subscribe to (my|the|our) channel",
        re.IGNORECASE,
    ),
    re.compile(r"^(thank you|thanks)( very much)?\s+for\s+watching[.!~,\s]*$", re.IGNORECASE),
    re.compile(r"(?:thank\s+you|thanks)(?:\s+very\s+much)?\s+for\s+watching\b", re.IGNORECASE),
    re.compile(
        r"^(?:good\s*bye,?\s*)?see\s+you\s+(?:in\s+the\s+)?next\s+(?:video|episode)[.!~,\s]*$",
        re.IGNORECASE,
    ),
    re.compile(
        r"welcome\s+back\s+to\s+my\s+channel|be\s+sure\s+to\s+subscribe|thanks?\s+for\s+subscribing",
        re.IGNORECASE,
    ),
    re.compile(
        r"^(?:please\s+)?(?:like|subscribe|comment)(?:\s*(?:,|and)\s*(?:like|subscribe|comment|share))+",
        re.IGNORECASE,
    ),
    re.compile(
        r"(?:english\s+)?(?:subtitles?|captions?|translations?)\s+(?:and\s+(?:subtitles?|timing)\s+)?(?:by|brought\s+to\s+you|provided\s+by|courtesy|are\s+available\s+in)\b",
        re.IGNORECASE,
    ),
    re.compile(
        r"(?:translated|transcribed|subtitled|captioned|timing|synced?)(?:\s+and\s+\w+)?\s+by\b",
        re.IGNORECASE,
    ),
    re.compile(
        r"(?:please\s+)?do\s+not\s+(?:re-?upload|repost|redistribute)\b",
        re.IGNORECASE,
    ),
    re.compile(
        r"\b(?:viki(?:\.com)?|amara\.org|figaro\s+cuisine|hua\s+chenyu|cdramabase|tomb\s+riders\s+team|king'?s\s+beloved\s+volunteer|xiaozhanlovejianguo|nougat1005|shilomo\s+media|mbc\s+news|kbs\s+news|sbs\s+news)\b",
        re.IGNORECASE,
    ),
    re.compile(
        r"please\s+follow\s+my\s+patreon|send\s+an\s+e-?mail\s+to\s+amazon\.com",
        re.IGNORECASE,
    ),
    re.compile(
        r"(?:natural,?\s*idiomatic\s*)?(?:english\s*)?(?:closed\s*)?captions?\s+for\s+(?:modern\s+)?(?:mandarin\s+)?short\s+drama\s+dialogue",
        re.IGNORECASE,
    ),
    re.compile(
        r"^(?:natural,\s+idiomatic\s+)?english\s+(?:closed\s+)?(?:captions?|subtitles?|subs?)(?:\s+for\b.*)?$",
        re.IGNORECASE,
    ),
    re.compile(
        r"\bsoso\d+\b|latest\s+(?:free\s+transfer\s+)?address\s+of\s+huangguo|huangguo\s*(?:short\s*(?:drama|tv)|短剧)",
        re.IGNORECASE,
    ),
    re.compile(r"^(?:\d+[.,:;!?\s]*)+$"),
    re.compile(
        r"\b(?:hddj50|91crdji|g4g6gskins|gskins|g-sync|g-synth|huangguoai|huangguoi|huangguo)\.com\b",
        re.IGNORECASE,
    ),
    re.compile(r"\byoyo\s+english\s+channel\s+youtube\b", re.IGNORECASE),
    re.compile(
        r"(?:if\s+you\s+enjoy(?:ed)?\s+it,?\s*)?please\s+subscribe(?:\s+and\s+like\s+it|\s+if\s+you\s+enjoy\s+the\s+content)[.!~,\s]*$",
        re.IGNORECASE,
    ),
    re.compile(r"why\s+don'?t\s+you\s+like\s+it\s+and\s+subscribe\s+to\s+it", re.IGNORECASE),
    re.compile(
        r"those\s+who\s+haven'?t\s+clicked\s+the\s+subscribe\s+button|please\s+click\s+the\s+subscribe\s+button",
        re.IGNORECASE,
    ),
    re.compile(r"^translator'?s\s+note[.!:\s]*$", re.IGNORECASE),
    # Pirate-site ad-bumper / mirror-address watermark leaks (0% false positives on character/company names)
    re.compile(r"\bhuang\s*guo\s*duan\s*ju\b|\bhuangguoduanju\b|\bhuang\s*guo\s*duan\b", re.IGNORECASE),
    re.compile(
        r"\bhuan[g]?\s*guo(?:'s|\s+ai)?\s*(?:short\s*(?:drama|film|tv|play|video|term|clip)s?|duanju|official\s*(?:site|website|address)|secret\s*edition|version|edition)\b",
        re.IGNORECASE,
    ),
    re.compile(r"\b(?:latest|newest)\s+(?:version|edition|three-?storied\s+secret)\s+of\s+huan[g]?\s*guo\b", re.IGNORECASE),
    re.compile(r"\b(?:sos|soso)\d{3,6}\b", re.IGNORECASE),
    re.compile(
        r"\b(?:get|donate|access|check|obtain|find|visit|follow|collect|acquire|scan|add)\s+(?:the\s+)?(?:latest|newest)\s+(?:(?:and|free|fan|online|internet|transfer|translation|anti-?block|year-over-the-wall|\d+-wall|wall|no-?wall|unbreakable|cross-?border|three-?channel|three-?stor(?:ey|y|ied)|most\s+powerful|permanent|backup|official|mirror|direct|working|new|real)\b[\s,/-]*){0,5}address\b",
        re.IGNORECASE,
    ),
    re.compile(
        r"\b(?:the\s+)?(?:latest|newest)[\s,]+(?:(?:and|free|fan|online|internet|transfer|translation|anti-?block|year-over-the-wall|\d+-wall|wall|no-?wall|unbreakable|cross-?border|three-?channel|three-?stor(?:ey|y|ied)|most\s+powerful|permanent|backup)\b[\s,/-]*){1,5}address\b",
        re.IGNORECASE,
    ),
    re.compile(
        r"\b(?:free|online|internet|transfer|translation|latest|newest)\s+address\s+(?:of|for|to|without)\s+(?:the\s+)?(?:latest\s+)?(?:huan[g]?\s*guo|chinese\s+short|korean\s+short|modern\s+mandarin|short\s+drama|kingdom|imperial\s+college|turning\s+over|yellow\s+fire)",
        re.IGNORECASE,
    ),
    re.compile(
        r"\b(?:get|obtain|find|acquire)\s+(?:the\s+)?address\s+of\s+(?:huan[g]?\s*guo|the\s+short\s+drama|the\s+kingdom)",
        re.IGNORECASE,
    ),
    re.compile(
        r"\b(?:without\s+(?:turning\s+over|climbing|crossing|bypassing|jumping)\s+the\s+wall|latest\s+(?:place|way|link|site|address)\s+to\s+turn(?:\s+over)?\s+the\s+wall)\b",
        re.IGNORECASE,
    ),
    re.compile(
        r"\bshort\s+(?:drama|film)s?\s+of\s+(?:the\s+)?(?:huan[g]?\s*guo|kingdom|yellow\s+(?:fruit|fire))\b",
        re.IGNORECASE,
    ),
    re.compile(r"\b(?:latest|newest)\s+huan[g]?\s*guo\s+short\s+(?:drama|film)\b", re.IGNORECASE),
]

FULLWIDTH_CJK_PUNCT_RE = re.compile(r"[\u3000-\u303F\uFF01-\uFF60]")
PURE_FILLER_REPEAT_RE = re.compile(
    r"^(?:ah|oh|uh|um|hmm|mm|ha|eh|aah|ooh)(?:[,.!?\s]+(?:ah|oh|uh|um|hmm|mm|ha|eh|aah|ooh)){3,}[.!?,~]*$",
    re.IGNORECASE,
)
INTRA_CUE_REPEAT_RE = re.compile(
    r"(\b[\w']+(?:\s+[\w']+){0,3}?\b)(?:[,.!?\s]+\1){3,}",
    re.IGNORECASE,
)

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

NLLB_LANG_CODES = {
    "zh": "zho_Hans",
    "yue": "yue_Hant",
    "ko": "kor_Hang",
    "ja": "jpn_Jpan",
    "th": "tha_Thai",
    "es": "spa_Latn",
    "vi": "vie_Latn",
    "hi": "hin_Deva",
    "id": "ind_Latn",
    "ms": "zsm_Latn",
    "fr": "fra_Latn",
    "pt": "por_Latn",
    "tl": "tgl_Latn",
    "ru": "rus_Cyrl",
    "ar": "arb_Arab",
}


def format_ts(ms: int) -> str:
    ms = max(0, int(ms))
    h, rem = divmod(ms, 3_600_000)
    m, rem = divmod(rem, 60_000)
    s, milli = divmod(rem, 1_000)
    return f"{h:02d}:{m:02d}:{s:02d}.{milli:03d}"


def clean_text(raw: str) -> str:
    text = TAG_RE.sub("", str(raw or "")).replace("\r", " ").replace("\n", " ")
    text = EMOJI_RE.sub("", text)
    return SPACE_RE.sub(" ", text).strip()


def is_likely_hallucination(text: str, no_speech_prob: Optional[float] = None) -> bool:
    if no_speech_prob is not None and no_speech_prob >= 0.88:
        return True
    cleaned = clean_text(text)
    if not cleaned:
        return True
    if any(regex.search(cleaned) for regex in WHISPER_HALLUCINATION_REGEXES):
        return True
    normalized = re.sub(r"[.!?,~\"'`]", "", cleaned.lower()).strip()
    if not normalized:
        return True
    if normalized in WHISPER_HALLUCINATION_PHRASES or "like subscribe share" in normalized:
        return True
    if no_speech_prob is not None and no_speech_prob >= 0.55 and normalized in WHISPER_OUTRO_IF_LOW_SPEECH:
        return True
    return False


def split_segment_by_words(
    seg,
    is_cjk: bool = False,
    max_gap_s: float = 0.85,
    max_dur_s: float = 5.5,
    max_chars: int = 84,
) -> List[Tuple[int, int, str, Optional[float]]]:
    """Split a Whisper segment into crisp cues using word-level timestamps."""
    nsp = getattr(seg, "no_speech_prob", None)
    words = [w for w in (getattr(seg, "words", None) or []) if getattr(w, "word", "")]
    if not words:
        return [(int(seg.start * 1000), int(seg.end * 1000), str(seg.text or ""), nsp)]

    char_limit = 36 if is_cjk else max_chars
    break_punct = (".", "?", "!", ",", ";", "。", "？", "！", "，", "；")
    out: List[Tuple[int, int, str, Optional[float]]] = []
    grp = []

    def flush() -> None:
        if not grp:
            return
        txt = "".join(w.word for w in grp).strip()
        if txt:
            start_ms = max(0, int(grp[0].start * 1000))
            end_ms = max(start_ms + 200, int(grp[-1].end * 1000) + 150)
            out.append((start_ms, end_ms, txt, nsp))
        grp.clear()

    for w in words:
        if grp:
            prev_w = grp[-1]
            cur_text = "".join(x.word for x in grp).strip()
            gap = float(w.start) - float(prev_w.end)
            dur = float(w.end) - float(grp[0].start)
            prev_txt = str(prev_w.word or "").rstrip()
            after_punct = bool(prev_txt) and prev_txt.endswith(break_punct)
            soft_punct_break = after_punct and (
                len(cur_text) >= int(char_limit * 0.65) or gap >= 0.35 or dur >= max_dur_s * 0.70
            )
            if (
                gap >= max_gap_s
                or dur >= max_dur_s
                or len(cur_text) >= char_limit
                or soft_punct_break
            ):
                flush()
        grp.append(w)
    flush()
    return out


def align_translated_segment(seg) -> List[Tuple[int, int, str, Optional[float]]]:
    """Align Whisper task='translate' segments without mid-word splits.

    Whisper's DTW alignment sometimes pins the first word or subword of a sentence
    at the end of the preceding silence window while keeping the spoken cluster and
    segment end timestamp accurate. We keep translated sentences intact, split only
    at genuine punctuated sentence boundaries, and pull any leading outlier start
    timestamp forward to the main spoken cluster (never pulling end_s backward).
    """
    nsp = getattr(seg, "no_speech_prob", None)
    words = [w for w in (getattr(seg, "words", None) or []) if getattr(w, "word", "")]
    if not words:
        return [(int(seg.start * 1000), int(seg.end * 1000), str(seg.text or ""), nsp)]

    sent_punct = (".", "?", "!")
    groups = []
    cur = []
    for w in words:
        if cur:
            prev_w = cur[-1]
            gap = float(w.start) - float(prev_w.end)
            prev_txt = str(prev_w.word or "").rstrip()
            w_raw = str(w.word or "")
            cur_len = sum(len(str(x.word or "")) for x in cur)
            if (
                len(cur) >= 3
                and bool(prev_txt)
                and prev_txt.endswith(sent_punct)
                and bool(w_raw)
                and w_raw[0].isspace()
                and (gap >= 1.1 or cur_len >= 160)
            ):
                groups.append(cur)
                cur = []
        cur.append(w)
    if cur:
        groups.append(cur)

    out: List[Tuple[int, int, str, Optional[float]]] = []
    for grp in groups:
        txt = "".join(str(w.word or "") for w in grp).strip()
        if not txt:
            continue
        anchor_idx = 0
        for i in range(1, len(grp)):
            gap = float(grp[i].start) - float(grp[i - 1].end)
            w_raw = str(grp[i].word or "")
            if gap >= 1.1 and (i <= 3 or (bool(w_raw) and not w_raw[0].isspace())):
                anchor_idx = i

        end_s = float(grp[-1].end) + 0.15
        if anchor_idx > 0:
            start_s = max(float(grp[0].start), float(grp[anchor_idx].start) - min(0.35 * anchor_idx, 0.85))
        else:
            start_s = float(grp[0].start)

        max_dur_s = max(3.5, min(7.0, len(txt) * 0.13))
        if end_s - start_s > max_dur_s:
            start_s = max(start_s, end_s - max_dur_s)

        start_ms = max(0, int(start_s * 1000))
        end_ms = max(start_ms + 250, int(end_s * 1000))
        out.append((start_ms, end_ms, txt, nsp))
    return out


def split_long_cue(
    start_ms: int,
    end_ms: int,
    text: str,
    max_chars: int = 160,
) -> List[Tuple[int, int, str]]:
    """Split overly long cues cleanly at sentence/clause/word boundaries with proportional timing."""
    s = SPACE_RE.sub(" ", str(text or "")).strip()
    if not s or len(s) <= max_chars or end_ms <= start_ms:
        return [(start_ms, end_ms, s)] if s else []

    parts: List[str] = []

    def _split_rec(chunk: str) -> None:
        chunk = chunk.strip()
        if not chunk:
            return
        if len(chunk) <= max_chars:
            parts.append(chunk)
            return
        mid = len(chunk) // 2
        best_cut: Optional[int] = None
        for pat in (r"[.!?]\s+", r"[,;:]\s+", r"\s+"):
            candidates = [m.end() for m in re.finditer(pat, chunk)]
            viable = [c for c in candidates if 15 <= c <= len(chunk) - 15]
            if not viable and pat == r"\s+":
                viable = [c for c in candidates if 1 <= c < len(chunk)]
            if viable:
                best_cut = min(viable, key=lambda c: abs(c - mid))
                break
        if best_cut is None:
            best_cut = max_chars
        left = chunk[:best_cut].strip()
        right = chunk[best_cut:].strip()
        if not left or not right:
            parts.append(chunk)
            return
        _split_rec(left)
        _split_rec(right)

    _split_rec(s)
    if len(parts) <= 1:
        return [(start_ms, end_ms, s)]

    total_chars = sum(max(1, len(p)) for p in parts)
    total_dur = max(len(parts), end_ms - start_ms)
    out: List[Tuple[int, int, str]] = []
    cur_start = int(start_ms)
    consumed_chars = 0
    for idx, p in enumerate(parts):
        consumed_chars += max(1, len(p))
        if idx == len(parts) - 1:
            cur_end = max(cur_start + 1, int(end_ms))
        else:
            raw_end = int(start_ms) + int(round(total_dur * (consumed_chars / total_chars)))
            min_end = cur_start + (350 if total_dur >= len(parts) * 350 else 1)
            max_end = int(end_ms) - (len(parts) - 1 - idx) * (350 if total_dur >= len(parts) * 350 else 1)
            cur_end = max(min_end, min(raw_end, max_end)) if max_end >= min_end else max(cur_start + 1, raw_end)
        out.append((cur_start, cur_end, p))
        cur_start = cur_end
    return out


def clean_bilingual_cjk_and_repeats(text: str) -> str:
    t = clean_text(text)
    if not t:
        return ""
    if FOREIGN_SCRIPT_RE.search(t):
        foreign_chars = len(FOREIGN_SCRIPT_RE.findall(t))
        ascii_letters = len(re.findall(r"[A-Za-z]", t))
        if ascii_letters < 4 or foreign_chars >= ascii_letters * 1.2:
            return ""
        t = FOREIGN_SCRIPT_RE.sub(" ", t)
        t = FULLWIDTH_CJK_PUNCT_RE.sub(" ", t)
        t = re.sub(r"\s+([,.;:!?])", r"\1", t)
        t = re.sub(r"([,.;:!?])\s*([,.;:!?])+", r"\1", t)
        t = SPACE_RE.sub(" ", t).strip(" ,;:-–—!?.") if not re.search(r"[.!?]$", t) else SPACE_RE.sub(" ", t).strip(" ,;:-–—")
        t = t.strip()
        if not t or len(re.findall(r"[A-Za-z]", t)) < 2:
            return ""
        if is_likely_hallucination(t):
            return ""
    if PURE_FILLER_REPEAT_RE.match(t):
        return ""
    if INTRA_CUE_REPEAT_RE.search(t):
        fillers = {"ah", "oh", "uh", "um", "hmm", "mm", "ha", "eh", "aah", "ooh"}
        def _collapse_repeat(m: re.Match) -> str:
            phrase = m.group(1)
            full = m.group(0)
            sep = "," if "," in full else ""
            if all(w in fillers for w in phrase.lower().split()):
                return ""
            return f"{phrase}{sep} {phrase}" if sep else f"{phrase} {phrase}"
        for _ in range(6):
            if not INTRA_CUE_REPEAT_RE.search(t):
                break
            nxt = INTRA_CUE_REPEAT_RE.sub(_collapse_repeat, t)
            if nxt == t:
                break
            t = nxt
        t = re.sub(r"\s+([,.;:!?])", r"\1", t)
        t = SPACE_RE.sub(" ", t).strip(" ,;:-–—")
        if not t or len(re.findall(r"[A-Za-z]", t)) < 2:
            return ""
    return t


def sanitize_cues(raw_cues: List[Tuple[int, int, str, Optional[float]]]) -> List[Tuple[int, int, str]]:
    cleaned: List[Tuple[int, int, str]] = []
    for start_ms, end_ms, text, no_speech_prob in raw_cues:
        if is_likely_hallucination(text, no_speech_prob):
            continue
        t = clean_bilingual_cjk_and_repeats(text)
        if not t or end_ms <= start_ms:
            continue
        if is_likely_hallucination(t, no_speech_prob):
            continue
        max_allowed_ms = max(4500, min(7500, len(t) * 160))
        start_clamped = max(0, int(start_ms))
        end_clamped = int(end_ms)
        if end_clamped - start_clamped > max_allowed_ms:
            start_clamped = max(start_clamped, end_clamped - max_allowed_ms)
        if end_clamped <= start_clamped:
            continue
        for sp_st, sp_en, sp_txt in split_long_cue(start_clamped, end_clamped, t, max_chars=160):
            if not sp_txt or sp_en <= sp_st or is_likely_hallucination(sp_txt, no_speech_prob):
                continue
            cleaned.append((sp_st, sp_en, sp_txt))
    cleaned.sort(key=lambda c: (c[0], c[1]))

    out: List[Tuple[int, int, str]] = []
    prev_end = -1
    last_norm = ""
    repeat_run = 0
    for start_ms, end_ms, t in cleaned:
        if start_ms < prev_end:
            start_ms = prev_end
        if end_ms <= start_ms:
            continue
        norm = re.sub(r"[^\w]+", " ", t.lower(), flags=re.UNICODE).strip()
        if out and norm and norm == last_norm and (end_ms - start_ms) < 150 and (start_ms - out[-1][1]) <= 300:
            prev_st, prev_en, prev_txt = out[-1]
            out[-1] = (prev_st, max(prev_en, end_ms), prev_txt)
            prev_end = out[-1][1]
            continue
        max_repeat = 2 if (norm and len(norm) <= 6) else 3
        if norm and norm == last_norm:
            repeat_run += 1
            if repeat_run >= max_repeat:
                continue
        else:
            last_norm = norm
            repeat_run = 1
        out.append((start_ms, end_ms, t))
        prev_end = end_ms
        if len(out) >= MAX_CUE_COUNT:
            break

    # Idempotent readability pass: rescue genuinely flashing micro-cues (<250ms) into silence gaps only.
    for i in range(len(out)):
        st, en, txt = out[i]
        dur = en - st
        if dur >= 250:
            continue
        if i > 0:
            prev_cue_end = out[i - 1][1]
            lead_gap = st - prev_cue_end
            if lead_gap >= 120:
                shift = min(250 - dur, lead_gap - 40)
                if shift > 0:
                    st = max(0, st - shift)
                    dur = en - st
        target_dur = 550
        if dur < target_dur:
            if i + 1 < len(out):
                max_end = out[i + 1][0] - 40
            else:
                max_end = st + target_dur
            new_end = min(st + target_dur, max_end)
            if new_end > en:
                en = new_end
        out[i] = (st, en, txt)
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


def http_json(
    url: str,
    method: str = "GET",
    body: Optional[bytes] = None,
    headers: Optional[Dict[str, str]] = None,
    timeout: int = 20,
) -> dict:
    hdrs = {"User-Agent": USER_AGENT, **(headers or {})}
    req = urllib.request.Request(url, data=body, method=method, headers=hdrs)
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode("utf-8"))


def find_working_base() -> str:
    for base in UPSTREAM_BASES:
        try:
            data = http_json(f"{base}/api/videos?page=1&size=1", timeout=10)
            if isinstance(data.get("data", {}).get("items"), list):
                return base
        except Exception:
            continue
    return UPSTREAM_BASES[0]


def crawl_catalog(base: str, max_dramas: int = 0, min_hot: int = 0) -> List[dict]:
    by_id: Dict[int, dict] = {}
    cur_base = base
    base_candidates = [cur_base] + [b for b in UPSTREAM_BASES if b != cur_base]
    for page in range(1, 250):
        payload = None
        last_exc: Optional[Exception] = None
        for b_cand in [cur_base] + [b for b in base_candidates if b != cur_base]:
            for attempt in range(3):
                try:
                    payload = http_json(f"{b_cand}/api/videos?page={page}&size=100", timeout=20)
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
            if ep_count <= 0 or hot < min_hot:
                continue
            prev = by_id.get(vid)
            if prev is None or hot > int(prev.get("hot") or 0):
                by_id[vid] = {
                    "id": vid,
                    "hot": hot,
                    "episode_count": ep_count,
                    "title": str(item.get("title") or ""),
                }
        total = int(data.get("total") or 0)
        if not data.get("has_more") and total > 0 and len(by_id) >= total:
            break

    dramas = sorted(by_id.values(), key=lambda d: d["hot"], reverse=True)
    if max_dramas > 0:
        dramas = dramas[:max_dramas]
    return dramas


def _resolve_media_url(raw: str, base: str) -> str:
    val = str(raw or "").strip()
    if not val or val.lower() in ("null", "undefined"):
        return ""
    if val.startswith(("http://", "https://")):
        return val
    if val.startswith("//"):
        return f"https:{val}"
    if val.startswith("/"):
        return f"{base.rstrip('/')}{val}"
    return ""


def _extract_stream_headers(data: dict, obj: dict) -> Dict[str, str]:
    headers: Dict[str, str] = {}
    cdn = obj.get("cdn") if isinstance(obj.get("cdn"), dict) else data.get("cdn")
    if isinstance(cdn, dict):
        auth_key = str(cdn.get("authKey") or cdn.get("auth_key") or "").strip()
        auth_value = str(cdn.get("authValue") or cdn.get("auth_value") or cdn.get("token") or "").strip()
        if auth_key and auth_value:
            headers[auth_key] = auth_value

    for container in (cdn, obj, data):
        if not isinstance(container, dict):
            continue
        hdr_dict = container.get("headers")
        if isinstance(hdr_dict, dict):
            for k, v in hdr_dict.items():
                ks = str(k or "").strip()
                vs = str(v or "").strip()
                if ks and vs:
                    headers[ks] = vs
    return headers


def _parse_playback_payload_candidates(res: dict, base: str) -> Tuple[List[str], Dict[str, str]]:
    data = res.get("data") if isinstance(res.get("data"), dict) else res
    if not isinstance(data, dict):
        return [], {}
    obj = data.get("playback") if isinstance(data.get("playback"), dict) else None
    if obj is None:
        obj = data.get("episode") if isinstance(data.get("episode"), dict) else data

    stream_keys = (
        "main",
        "hls",
        "m3u8",
        "default",
        "hd",
        "sd",
        "play_url",
        "video_url",
        "url",
        "mp4",
        "hevc",
        "hls_hevc",
        "h265",
        "video_url_hevc",
    )
    flat_keys = (
        "video_url",
        "play_url",
        "hls",
        "m3u8",
        "m3u8_url",
        "hls_url",
        "url",
        "src",
        "mp4",
        "video_url_hevc",
        "hevc_url",
        "hevc",
        "h265",
    )

    urls: List[str] = []
    seen: Set[str] = set()

    def _add(raw_val) -> None:
        resolved = _resolve_media_url(raw_val, base)
        if resolved and resolved not in seen:
            seen.add(resolved)
            urls.append(resolved)

    streams = obj.get("streams")
    if isinstance(streams, dict):
        for key in stream_keys:
            _add(streams.get(key))

    for key in flat_keys:
        _add(obj.get(key))

    for arr_key in ("streams", "sources", "urls"):
        arr = obj.get(arr_key)
        if not isinstance(arr, list):
            continue
        for entry in arr:
            if isinstance(entry, str):
                _add(entry)
            elif isinstance(entry, dict):
                for ek in ("url", "src", "play_url", "hls", "video_url"):
                    _add(entry.get(ek))

    if not urls:
        return [], {}
    return urls, _extract_stream_headers(data, obj)


def _parse_playback_payload(res: dict, base: str) -> Tuple[Optional[str], Dict[str, str]]:
    urls, headers = _parse_playback_payload_candidates(res, base)
    if not urls:
        return None, {}
    return urls[0], headers


def _candidate_upstream_bases(primary_base: str) -> List[str]:
    p = (primary_base or "").rstrip("/")
    return ([p] if p else []) + [b for b in UPSTREAM_BASES if b != p]


def resolve_stream_candidates(base: str, video_id: int, ep_num: int) -> Tuple[List[str], Dict[str, str]]:
    fallback_cooled: Optional[Tuple[List[str], Dict[str, str]]] = None
    for b_cand in _candidate_upstream_bases(base):
        for ep_mode in ("playback", "play"):
            try:
                if ep_mode == "playback":
                    res = http_json(
                        f"{b_cand}/api/videos/{video_id}/episodes/{ep_num}/playback",
                        method="POST",
                        body=b"{}",
                        headers={"Content-Type": "application/json"},
                        timeout=15,
                    )
                else:
                    res = http_json(f"{b_cand}/api/videos/{video_id}/play?ep={ep_num}", timeout=15)
                urls, headers = _parse_playback_payload_candidates(res, b_cand)
                if urls:
                    if any(not _cdn_host_in_cooldown(u) for u in urls):
                        return urls, headers
                    if fallback_cooled is None:
                        fallback_cooled = (urls, headers)
            except Exception:
                pass

    if fallback_cooled is not None:
        return fallback_cooled
    print(f"[WARN] {video_id}_{ep_num}: stream URL unavailable")
    return [], {}


def resolve_stream_info(base: str, video_id: int, ep_num: int) -> Tuple[Optional[str], Dict[str, str]]:
    urls, headers = resolve_stream_candidates(base, video_id, ep_num)
    if not urls:
        return None, {}
    return urls[0], headers


SUB_URL_OR_HANDLE_RE = re.compile(r"(?:https?://|www\.|\.[a-z]{2,5}\b|@[a-z0-9_]{2,})", re.IGNORECASE)
SUB_EP_LABEL_RE = re.compile(r"^(?:ep|episode|part|season|ch|chapter)\s*\d+(?:\s*/\s*\d+)?$", re.IGNORECASE)
SUB_WATERMARK_NOISE = {
    "huangguo",
    "huangguoac",
    "huangguoai",
    "hgai21",
    "watermark",
    "copyright",
    "official",
    "subscribe",
    "telegram",
    "discord",
    "domain",
    "backup",
    "permanent",
}
SUB_ASCII_WORD_RE = re.compile(r"[A-Za-z][A-Za-z']*")


def has_tesseract_binary() -> bool:
    return shutil.which("tesseract") is not None


def is_likely_english_sub_line(raw: str) -> bool:
    cleaned = SPACE_RE.sub(" ", str(raw or "")).strip()
    if len(cleaned) < 6 or SUB_URL_OR_HANDLE_RE.search(cleaned) or SUB_EP_LABEL_RE.match(cleaned):
        return False
    tokens = [w.strip(".,!?:;\"'").lower() for w in cleaned.split() if w]
    if any(tok in SUB_WATERMARK_NOISE for tok in tokens):
        return False
    ascii_letters = sum(1 for ch in cleaned if ("A" <= ch <= "Z" or "a" <= ch <= "z"))
    other_letters = sum(1 for ch in cleaned if ch.isalpha() and not ("A" <= ch <= "Z" or "a" <= ch <= "z"))
    total_letters = ascii_letters + other_letters
    if ascii_letters < 5 or total_letters == 0 or (ascii_letters / total_letters) < 0.72:
        return False
    return len(SUB_ASCII_WORD_RE.findall(cleaned)) >= 2


def evaluate_ocr_frames(frame_texts: List[List[str]]) -> bool:
    matching_frames = 0
    distinct_lines: Set[str] = set()
    for lines in frame_texts:
        valid = [ln.strip() for ln in lines if is_likely_english_sub_line(ln)]
        if valid:
            matching_frames += 1
            joined = re.sub(r"[^a-z0-9 ]+", " ", " ".join(valid).lower()).strip()
            joined = SPACE_RE.sub(" ", joined)
            if len(joined) >= 5:
                distinct_lines.add(joined)
    return matching_frames >= 2 and len(distinct_lines) >= 2


def _has_soft_english_sub_in_payload(pb_res: dict) -> bool:
    data = pb_res.get("data") if isinstance(pb_res.get("data"), dict) else pb_res
    if not isinstance(data, dict):
        return False
    for container in (data, data.get("playback"), data.get("episode")):
        if not isinstance(container, dict):
            continue
        for key in ("subtitles", "captions", "tracks", "cc"):
            val = container.get(key)
            if isinstance(val, list):
                for entry in val:
                    if isinstance(entry, dict):
                        lang = str(entry.get("lang") or entry.get("language") or entry.get("srclang") or "").lower()
                        url = str(entry.get("url") or entry.get("src") or "").strip()
                        if url and (not lang or lang.startswith("en")):
                            return True
                    elif isinstance(entry, str) and entry.strip():
                        return True
    return False


def probe_drama_has_english_sub(
    base: str,
    video_id: int,
    ep_nums: List[int],
    stop_event: Optional[threading.Event] = None,
) -> Optional[bool]:
    if stop_event is not None and stop_event.is_set():
        return None
    probe_ep = ep_nums[0] if ep_nums else 1
    duration_s = 120
    try:
        det = http_json(f"{base}/api/videos/{video_id}", timeout=10)
        dobj = det.get("data") or det
        eps = dobj.get("episodes") or []
        if eps and isinstance(eps[0], dict):
            duration_s = max(24, int(eps[0].get("duration") or 120))
    except Exception:
        pass

    pb_payload: Optional[dict] = None
    stream_url: Optional[str] = None
    stream_headers: Dict[str, str] = {}
    try:
        pb_payload = http_json(
            f"{base}/api/videos/{video_id}/episodes/{probe_ep}/playback",
            method="POST",
            body=b"{}",
            headers={"Content-Type": "application/json"},
            timeout=10,
        )
        if _has_soft_english_sub_in_payload(pb_payload):
            return True
        stream_url, stream_headers = _parse_playback_payload(pb_payload, base)
    except Exception:
        pass
    if not stream_url:
        stream_url, stream_headers = resolve_stream_info(base, video_id, probe_ep)
    if not stream_url:
        return None

    header_blob = "".join(f"{k}: {v}\r\n" for k, v in stream_headers.items() if k and v)

    # Check embedded soft subtitle streams first via ffprobe
    try:
        probe_cmd = [resolve_ffprobe_bin(), "-v", "quiet", "-print_format", "json", "-show_streams", "-rw_timeout", "6000000"]
        if header_blob:
            probe_cmd.extend(["-headers", header_blob])
        probe_cmd.append(stream_url)
        p_probe = subprocess.run(probe_cmd, capture_output=True, text=True, timeout=8)
        if p_probe.returncode == 0 and p_probe.stdout:
            streams = json.loads(p_probe.stdout).get("streams") or []
            if any(str(s.get("codec_type") or "").lower() == "subtitle" for s in streams):
                return True
    except Exception:
        pass

    if not has_tesseract_binary():
        return None

    sample_secs = [max(4, min(duration_s - 2, int(duration_s * frac))) for frac in (0.20, 0.42, 0.64, 0.82)]
    frame_lines: List[List[str]] = []
    frames_extracted = 0
    ocr_env = {**os.environ, "OMP_THREAD_LIMIT": "1"}

    with tempfile.TemporaryDirectory() as tmp:
        for idx, sec in enumerate(sample_secs):
            if stop_event is not None and stop_event.is_set():
                return None
            img_path = os.path.join(tmp, f"p{idx}.png")
            ffmpeg_bin = resolve_ffmpeg_bin()
            if not ffmpeg_bin:
                return None
            ff_cmd = [
                ffmpeg_bin,
                "-y",
                "-hide_banner",
                "-loglevel",
                "error",
                "-user_agent",
                USER_AGENT,
                "-rw_timeout",
                "6000000",
            ]
            if header_blob:
                ff_cmd.extend(["-headers", header_blob])
            ff_cmd.extend([
                "-ss",
                str(sec),
                "-i",
                stream_url,
                "-frames:v",
                "1",
                "-vf",
                "crop=iw*0.88:ih*0.38:iw*0.06:ih*0.58,scale=min(640\\,iw):-2",
                img_path,
            ])
            try:
                subprocess.run(ff_cmd, capture_output=True, timeout=10)
            except Exception:
                continue
            if not os.path.isfile(img_path):
                continue
            frames_extracted += 1
            try:
                ocr = subprocess.run(
                    ["tesseract", img_path, "stdout", "-l", "eng", "--psm", "6"],
                    capture_output=True,
                    text=True,
                    env=ocr_env,
                    timeout=6,
                )
                lines = [ln.strip() for ln in (ocr.stdout or "").splitlines() if ln.strip()]
                frame_lines.append(lines)
                if evaluate_ocr_frames(frame_lines):
                    return True
            except Exception:
                continue

    if frames_extracted == 0:
        return None
    return evaluate_ocr_frames(frame_lines)


def load_probe_cache(pack_dir: Path, upload_r2: bool, public_base: str) -> Dict[str, bool]:
    cache_path = pack_dir / "sub_probe_cache.json"
    merged: Dict[str, bool] = {}
    if upload_r2:
        try:
            req = urllib.request.Request(
                f"{public_base.rstrip('/')}/cc/probe-cache.json?t={int(time.time())}",
                headers={"User-Agent": USER_AGENT, "Cache-Control": "no-cache"},
            )
            with urllib.request.urlopen(req, timeout=10) as resp:
                remote = json.loads(resp.read().decode("utf-8"))
            if isinstance(remote, dict):
                for k, v in remote.items():
                    if str(k).isdigit() and isinstance(v, bool):
                        merged[str(k)] = v
        except Exception:
            pass
    if cache_path.is_file():
        try:
            local = json.loads(cache_path.read_text(encoding="utf-8"))
            if isinstance(local, dict):
                for k, v in local.items():
                    if str(k).isdigit() and isinstance(v, bool):
                        merged[str(k)] = v
        except Exception:
            pass
    return merged


def save_probe_cache(
    pack_dir: Path,
    cache: Dict[str, bool],
    upload_r2: bool,
    admin_base: str,
    token: str,
    public_base: str = DEFAULT_R2_PUBLIC_BASE,
) -> None:
    cache_path = pack_dir / "sub_probe_cache.json"
    merged: Dict[str, bool] = {}
    if upload_r2:
        try:
            req = urllib.request.Request(
                f"{public_base.rstrip('/')}/cc/probe-cache.json?t={int(time.time())}",
                headers={"User-Agent": USER_AGENT, "Cache-Control": "no-cache"},
            )
            with urllib.request.urlopen(req, timeout=10) as resp:
                remote = json.loads(resp.read().decode("utf-8"))
            if isinstance(remote, dict):
                for k, v in remote.items():
                    if str(k).isdigit() and isinstance(v, bool):
                        merged[str(k)] = v
        except Exception:
            pass
    merged.update({str(k): bool(v) for k, v in cache.items() if str(k).isdigit() and isinstance(v, bool)})
    try:
        payload = json.dumps(merged, separators=(",", ":"), sort_keys=True)
        cache_path.write_text(payload, encoding="utf-8")
    except Exception:
        return
    if upload_r2 and token:
        try:
            http_json(
                f"{admin_base}/admin/cc-probe-cache",
                method="POST",
                body=payload.encode("utf-8"),
                headers={
                    "Authorization": f"Bearer {token}",
                    "Content-Type": "application/json; charset=utf-8",
                },
                timeout=20,
            )
        except Exception:
            pass


def iter_prioritized_dramas(
    dramas: List[dict],
    known_ids: Set[str],
    args,
    base: str,
    pack_dir: Path,
    token: str,
    stop_event: threading.Event,
) -> Iterator[dict]:
    if args.priority_mode == "hot-all" or args.series_id.strip() or args.episode_ids_file.strip():
        for d in dramas:
            yield d
        return

    probe_cache = load_probe_cache(pack_dir, args.upload_r2, args.r2_public_base)
    can_ocr_probe = has_tesseract_binary()
    if not can_ocr_probe:
        print("[WARN] tesseract OCR binary not found; using shared R2 probe-cache order for missing-EN-sub priority.")
    cache_lock = threading.Lock()
    dirty_probes = [0]

    # Filter out dramas that already have every episode generated locally or in R2
    pending_dramas: List[dict] = []
    for d in dramas:
        ep_list = d.get("ep_nums") or list(range(1, int(d.get("episode_count") or 0) + 1))
        if args.max_eps_per_drama > 0:
            ep_list = ep_list[: args.max_eps_per_drama]
        if not args.force and ep_list and all(f"{d['id']}_{ep}" in known_ids for ep in ep_list):
            continue
        pending_dramas.append(d)

    tier1_heap: List[Tuple[int, dict]] = []
    tier2_heap: List[Tuple[int, dict]] = []
    unprobed: List[Tuple[int, dict]] = []
    counts = {"scanned": 0, "total": len(pending_dramas), "no_en": 0, "has_en": 0}

    for rank_idx, d in enumerate(pending_dramas):
        cached_val = probe_cache.get(str(d["id"]))
        if cached_val is False:
            heapq.heappush(tier1_heap, (rank_idx, d))
            counts["scanned"] += 1
            counts["no_en"] += 1
        elif cached_val is True:
            heapq.heappush(tier2_heap, (rank_idx, d))
            counts["scanned"] += 1
            counts["has_en"] += 1
        elif not can_ocr_probe:
            # When OCR binary is unavailable, treat unprobed dramas as tier1 after known no_en entries
            heapq.heappush(tier1_heap, (rank_idx + len(pending_dramas), d))
        else:
            unprobed.append((rank_idx, d))

    print(
        f"[PROBE] cached_tier1(no_en)={counts['no_en']} cached_tier2(has_en)={counts['has_en']} "
        f"unprobed={len(unprobed)} mode={args.priority_mode}"
    )

    cond = threading.Condition()
    probing_done = [len(unprobed) == 0]

    def _probe_worker() -> None:
        from concurrent.futures import FIRST_COMPLETED, wait as cf_wait
        workers = max(1, min(12, int(args.probe_workers or 6)))
        pool = ThreadPoolExecutor(max_workers=workers)
        try:
            idx = 0
            futs = {}
            max_in_flight = workers * 2
            while (idx < len(unprobed) or futs) and not stop_event.is_set():
                while idx < len(unprobed) and len(futs) < max_in_flight and not stop_event.is_set():
                    r_idx, d_obj = unprobed[idx]
                    idx += 1
                    ep_list = d_obj.get("ep_nums") or list(range(1, int(d_obj.get("episode_count") or 0) + 1))
                    futs[pool.submit(probe_drama_has_english_sub, base, d_obj["id"], ep_list, stop_event)] = (r_idx, d_obj)
                if not futs:
                    break
                done_futs, _ = cf_wait(list(futs.keys()), timeout=1.0, return_when=FIRST_COMPLETED)
                for fut in done_futs:
                    r_idx, d_obj = futs.pop(fut)
                    try:
                        has_en = fut.result()
                    except Exception:
                        has_en = None
                    with cond:
                        counts["scanned"] += 1
                        if has_en is True:
                            counts["has_en"] += 1
                            heapq.heappush(tier2_heap, (r_idx, d_obj))
                        else:
                            counts["no_en"] += 1
                            heapq.heappush(tier1_heap, (r_idx, d_obj))
                        should_flush_cache = False
                        if has_en is not None:
                            with cache_lock:
                                probe_cache[str(d_obj["id"])] = has_en
                                dirty_probes[0] += 1
                                if dirty_probes[0] >= 25:
                                    snapshot = dict(probe_cache)
                                    dirty_probes[0] = 0
                                    should_flush_cache = True
                        if counts["scanned"] % 15 == 0 or counts["scanned"] == counts["total"]:
                            print(
                                f"[PROBE] scanned={counts['scanned']}/{counts['total']} "
                                f"no_en={counts['no_en']} has_en={counts['has_en']}"
                            )
                        cond.notify_all()
                    if should_flush_cache:
                        save_probe_cache(pack_dir, snapshot, args.upload_r2, args.r2_admin_base, token, args.r2_public_base)
        finally:
            pool.shutdown(wait=False, cancel_futures=True)
            with cache_lock:
                snapshot = dict(probe_cache)
                dirty_probes[0] = 0
            if snapshot:
                save_probe_cache(pack_dir, snapshot, args.upload_r2, args.r2_admin_base, token, args.r2_public_base)
            with cond:
                probing_done[0] = True
                cond.notify_all()

    probe_thread: Optional[threading.Thread] = None
    if unprobed:
        probe_thread = threading.Thread(target=_probe_worker, daemon=True)
        probe_thread.start()

    try:
        while not stop_event.is_set():
            next_item: Optional[dict] = None
            with cond:
                while not tier1_heap and not probing_done[0] and not stop_event.is_set():
                    cond.wait(timeout=1.0)
                if tier1_heap:
                    _, next_item = heapq.heappop(tier1_heap)
            if next_item is not None:
                yield next_item
                continue
            if probing_done[0] and not tier1_heap:
                break

        if args.priority_mode == "missing-first" and not stop_event.is_set():
            with cond:
                tier2_count = len(tier2_heap)
            if tier2_count > 0:
                print(
                    f"[PRIORITY] Tier 1 (No English Sub) complete! "
                    f"Proceeding to Tier 2 (all remaining {tier2_count} dramas with built-in EN sub)..."
                )
            while not stop_event.is_set():
                with cond:
                    if not tier2_heap:
                        break
                    _, next_item = heapq.heappop(tier2_heap)
                yield next_item
    finally:
        stop_event.set()
        if probe_thread is not None:
            probe_thread.join(timeout=3.0)


def _build_ffmpeg_wav_cmd(
    media_url: str,
    wav_path: str,
    headers: Optional[Dict[str, str]] = None,
    fast_hls: bool = True,
) -> List[str]:
    is_hls = ".m3u8" in media_url.lower()
    ffmpeg_bin = resolve_ffmpeg_bin() or "ffmpeg"
    cmd = [
        ffmpeg_bin,
        "-y",
        "-hide_banner",
        "-loglevel",
        "error",
        "-user_agent",
        USER_AGENT,
        "-rw_timeout",
        "8000000",
        "-reconnect",
        "1",
        "-reconnect_delay_max",
        "2",
    ]
    if not is_hls:
        cmd.extend(["-reconnect_streamed", "1"])
    if fast_hls and is_hls:
        cmd.extend(["-http_persistent", "1", "-http_multiple", "1"])
    if headers:
        header_blob = "".join(f"{k}: {v}\r\n" for k, v in headers.items() if k and v)
        if header_blob:
            cmd.extend(["-headers", header_blob])
    cmd.extend([
        "-analyzeduration",
        "15000000",
        "-probesize",
        "15000000",
        "-i",
        media_url,
        "-map",
        "0:a:0",
        "-sn",
        "-dn",
        "-t",
        "7200",
        "-vn",
        "-ac",
        "1",
        "-ar",
        "16000",
        "-c:a",
        "pcm_s16le",
        "-f",
        "wav",
        wav_path,
    ])
    return cmd


def _fetch_binary_with_url(
    url: str,
    headers: Optional[Dict[str, str]] = None,
    timeout: int = 12,
) -> Tuple[bytes, str]:
    hdrs = {"User-Agent": USER_AGENT, **(headers or {})}
    last_exc: Optional[Exception] = None
    for attempt in range(2):
        try:
            req = urllib.request.Request(url, headers=hdrs)
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                return resp.read(), (resp.geturl() or url)
        except Exception as exc:
            last_exc = exc
            if attempt == 0:
                time.sleep(0.3)
    raise last_exc if last_exc is not None else RuntimeError("Binary fetch failed")


def _fetch_binary(url: str, headers: Optional[Dict[str, str]] = None, timeout: int = 12) -> bytes:
    data, _ = _fetch_binary_with_url(url, headers=headers, timeout=timeout)
    return data


def _select_hls_variant_uri(master_text: str) -> Tuple[Optional[str], bool]:
    """Select the best audio-friendly playlist URI from an HLS master playlist.

    Returns (uri, handled_ok). When demuxed #EXT-X-MEDIA:TYPE=AUDIO exists without a
    usable URI, returns (None, False) so callers fall back to streaming ffmpeg.
    """
    audio_uris: List[Tuple[bool, str]] = []
    has_demuxed_audio = False
    for raw_ln in master_text.splitlines():
        s = raw_ln.strip()
        if s.startswith("#EXT-X-MEDIA:") and "TYPE=AUDIO" in s.upper():
            has_demuxed_audio = True
            m_uri = re.search(r'URI=(?:"([^"]+)"|\'([^\']+)\'|([^\s,]+))', s, re.IGNORECASE)
            if m_uri:
                uri_val = m_uri.group(1) or m_uri.group(2) or m_uri.group(3)
                is_default = bool(re.search(r"\bDEFAULT=YES\b", s, re.IGNORECASE))
                audio_uris.append((is_default, uri_val))
    if has_demuxed_audio:
        if not audio_uris:
            return None, False
        audio_uris.sort(key=lambda item: (not item[0],))
        return audio_uris[0][1], True

    best_bw: Optional[int] = None
    best_uri: Optional[str] = None
    pending_bw = 0
    for raw_ln in master_text.splitlines():
        s = raw_ln.strip()
        if s.startswith("#EXT-X-STREAM-INF"):
            m_bw = re.search(r"BANDWIDTH=(\d+)", s)
            pending_bw = int(m_bw.group(1)) if m_bw else 0
        elif s and not s.startswith("#"):
            # Pick lowest positive bandwidth variant since we extract audio-only (-vn).
            if best_uri is None or (pending_bw > 0 and (best_bw is None or best_bw <= 0 or pending_bw < best_bw)):
                best_bw = pending_bw
                best_uri = s
            pending_bw = 0
    return best_uri, best_uri is not None


def _order_candidates_distinct_hosts(candidates: List[str]) -> List[str]:
    """Order URLs so distinct CDN hosts are attempted before secondary variants on the same host."""
    seen_hosts: Set[str] = set()
    primary: List[str] = []
    secondary: List[str] = []
    for u in candidates:
        host = (urlparse(u).hostname or "").lower()
        if host and host not in seen_hosts:
            seen_hosts.add(host)
            primary.append(u)
        else:
            secondary.append(u)
    return primary + secondary


def _extract_wav_parallel_hls(
    media_url: str,
    wav_path: str,
    headers: Optional[Dict[str, str]] = None,
    max_workers: int = 10,
) -> bool:
    """Download HLS segments & AES keys concurrently, then decode audio locally via ffmpeg.

    Returns True on success, False if the playlist is not suitable for parallel rewrite
    (e.g. non-HLS, SAMPLE-AES, or byte-range), or raises on hard network/CDN failure.
    """
    from urllib.parse import urljoin

    if ".m3u8" not in media_url.lower():
        return False

    playlist_url = media_url
    playlist_text = ""
    for _depth in range(3):
        raw_bytes, final_url = _fetch_binary_with_url(playlist_url, headers=headers, timeout=12)
        playlist_url = final_url
        raw = raw_bytes.decode("utf-8", errors="replace")
        if "#EXTM3U" not in raw:
            return False
        if "#EXT-X-STREAM-INF" in raw:
            next_uri, ok = _select_hls_variant_uri(raw)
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

    with tempfile.TemporaryDirectory(prefix="hls_par_") as dl_dir:
        tasks: Dict[str, str] = {}
        out_lines: List[str] = []
        seg_idx = 0
        key_idx = 0
        for raw_ln in playlist_text.splitlines():
            s = raw_ln.strip()
            if not s:
                continue
            if s.startswith("#EXT-X-KEY:") or s.startswith("#EXT-X-MAP:"):
                m_uri = re.search(r'URI=(?:"([^"]+)"|\'([^\']+)\'|([^\s,]+))', s, re.IGNORECASE)
                if m_uri:
                    orig_uri = m_uri.group(1) or m_uri.group(2) or m_uri.group(3)
                    if not orig_uri.lower().startswith("data:"):
                        abs_uri = urljoin(playlist_url, orig_uri)
                        ext = os.path.splitext(urlparse(abs_uri).path)[1] or ".bin"
                        if len(ext) > 8:
                            ext = ".bin"
                        fname = f"k_{key_idx}{ext}"
                        key_idx += 1
                        tasks[fname] = abs_uri
                        s = s[: m_uri.start()] + f'URI="{fname}"' + s[m_uri.end() :]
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

        def _fetch_seg(url: str) -> bytes:
            if seg_abort.is_set():
                raise RuntimeError("hls_download_aborted")
            return _fetch_binary(url, headers, 12)

        pool = ThreadPoolExecutor(max_workers=workers)
        aborted = False
        try:
            fut_map = {
                pool.submit(_fetch_seg, seg_url): os.path.join(dl_dir, fname)
                for fname, seg_url in tasks.items()
            }
            for fut in as_completed(fut_map):
                dest = fut_map[fut]
                data = fut.result()
                if seg_abort.is_set():
                    raise RuntimeError("hls_download_aborted")
                with open(dest, "wb") as fp:
                    fp.write(data)
        except Exception:
            aborted = True
            seg_abort.set()
            pool.shutdown(wait=False, cancel_futures=True)
            raise
        finally:
            if not aborted:
                pool.shutdown(wait=True)

        local_m3u8 = os.path.join(dl_dir, "local.m3u8")
        with open(local_m3u8, "w", encoding="utf-8") as fp:
            fp.write("\n".join(out_lines) + "\n")

        ffmpeg_bin = resolve_ffmpeg_bin()
        if not ffmpeg_bin:
            raise FileNotFoundError("ffmpeg binary not found (install ffmpeg or imageio-ffmpeg)")
        res_ff = subprocess.run(
            [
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
                "15000000",
                "-probesize",
                "15000000",
                "-i",
                local_m3u8,
                "-map",
                "0:a:0",
                "-sn",
                "-dn",
                "-t",
                "7200",
                "-vn",
                "-ac",
                "1",
                "-ar",
                "16000",
                "-c:a",
                "pcm_s16le",
                "-f",
                "wav",
                wav_path,
            ],
            capture_output=True,
            text=True,
            timeout=120,
        )
        if res_ff.returncode != 0:
            raise subprocess.CalledProcessError(
                res_ff.returncode, "ffmpeg-local-hls", output=res_ff.stdout, stderr=(res_ff.stderr or "")[-250:]
            )
    return os.path.isfile(wav_path) and os.path.getsize(wav_path) > 4096


def extract_wav(media_url: str, wav_path: str, headers: Optional[Dict[str, str]] = None) -> None:
    parallel_local_decode_failed = False
    try:
        if _extract_wav_parallel_hls(media_url, wav_path, headers=headers):
            _record_cdn_result(media_url, True)
            return
    except (FileNotFoundError, PermissionError):
        raise
    except subprocess.CalledProcessError as exc:
        parallel_local_decode_failed = True
        tail = (exc.stderr or "").strip() if isinstance(exc.stderr, str) else ""
        print(
            f"[WARN] Parallel HLS decode fallback to ffmpeg for {urlparse(media_url).hostname or 'cdn'}: "
            f"rc={exc.returncode} {tail[:200]}"
        )
    except Exception as exc:
        parallel_local_decode_failed = True
        print(
            f"[WARN] Parallel HLS fetch fallback to ffmpeg for {urlparse(media_url).hostname or 'cdn'}: "
            f"{type(exc).__name__}: {str(exc)[:180]}"
        )

    last_exc: Optional[Exception] = None
    last_rc: Optional[int] = None
    for attempt in range(2):
        cmd = _build_ffmpeg_wav_cmd(media_url, wav_path, headers, fast_hls=(attempt == 0))
        t0 = time.time()
        try:
            res_ff = subprocess.run(cmd, capture_output=True, text=True, timeout=120)
            if res_ff.returncode != 0:
                last_rc = res_ff.returncode
                tail = (res_ff.stderr or "").strip()[-250:]
                raise RuntimeError(f"ffmpeg failed (rc={res_ff.returncode}): {tail}")
            if os.path.isfile(wav_path) and os.path.getsize(wav_path) > 4096:
                _record_cdn_result(media_url, True)
                return
            raise RuntimeError("Extracted audio WAV is empty or too short")
        except (FileNotFoundError, PermissionError):
            raise
        except subprocess.TimeoutExpired as exc:
            _record_cdn_result(media_url, False)
            # Do not burn another timeout on a stalled/dead CDN stream
            raise exc
        except Exception as exc:
            last_exc = exc
            if attempt == 0 and (time.time() - t0) < 20.0:
                time.sleep(1.0)
                continue
            break
    if not (parallel_local_decode_failed and last_rc == 234):
        _record_cdn_result(media_url, False)
    raise last_exc if last_exc is not None else RuntimeError("Audio extraction failed")


def _prepare_episode_audio(
    base: str,
    vid: int,
    ep_num: int,
    doc_id: str,
    upload_r2: bool,
    force: bool,
    no_claim_r2: bool,
    admin_base: str,
    token: str,
    worker_id: str,
) -> Tuple[str, str, Optional[object], bool, float]:
    """Claim episode on R2 (if enabled), download stream, and decode 16kHz PCM."""
    ep_t0 = time.time()
    claimed_here = False
    if upload_r2 and not force and not no_claim_r2:
        claimed, claim_reason = claim_r2_episode(admin_base, token, doc_id, worker_id)
        if not claimed:
            return ("skip", claim_reason, None, False, ep_t0)
        claimed_here = True

    try:
        candidates, stream_headers = resolve_stream_candidates(base, vid, ep_num)
        if not candidates:
            if claimed_here:
                release_r2_episode(admin_base, token, doc_id, worker_id)
            return ("unavail", "no stream URL", None, False, ep_t0)

        active_candidates = [u for u in candidates if not _cdn_host_in_cooldown(u)]
        if not active_candidates:
            cool_host = _cdn_host_in_cooldown(candidates[0]) or "cdn"
            if claimed_here:
                release_r2_episode(admin_base, token, doc_id, worker_id)
            return ("cooldown", f"CDN host {cool_host} in cooldown", None, False, ep_t0)

        ordered_candidates = _order_candidates_distinct_hosts(active_candidates)
        last_exc: Optional[Exception] = None
        for cand_url in ordered_candidates[:3]:
            if _cdn_host_in_cooldown(cand_url):
                continue
            try:
                with tempfile.TemporaryDirectory() as tmp:
                    wav_path = os.path.join(tmp, "audio.wav")
                    extract_wav(cand_url, wav_path, stream_headers)
                    audio_pcm = load_wav_float32(wav_path)
                return ("ok", "", audio_pcm, claimed_here, ep_t0)
            except Exception as exc:
                last_exc = exc
        raise last_exc if last_exc is not None else RuntimeError("Audio extraction failed (all candidate CDNs in cooldown)")
    except Exception as exc:
        if claimed_here:
            release_r2_episode(admin_base, token, doc_id, worker_id)
        return ("error", str(exc), None, False, ep_t0)


def load_wav_float32(wav_path: str):
    """Load 16 kHz mono pcm_s16le WAV directly as float32 numpy array, bypassing PyAV."""
    import numpy as np

    with wave.open(wav_path, "rb") as wf:
        if wf.getsampwidth() != 2:
            raise ValueError(f"Unsupported WAV sample width: {wf.getsampwidth()}")
        channels = wf.getnchannels()
        raw = wf.readframes(wf.getnframes())
    pcm = np.frombuffer(raw, dtype=np.int16).astype(np.float32) / 32768.0
    if channels > 1:
        pcm = pcm.reshape(-1, channels).mean(axis=1)
    return pcm


def claim_r2_episode(
    admin_base: str,
    token: str,
    doc_id: str,
    worker_id: str,
    ttl_sec: int = 2700,
) -> Tuple[bool, str]:
    """Acquire a short-lived R2 lease so multiple workers never duplicate an episode."""
    last_err = ""
    for attempt in range(3):
        try:
            res = http_json(
                f"{admin_base}/admin/cc-claim",
                method="POST",
                body=json.dumps({
                    "docId": doc_id,
                    "workerId": worker_id,
                    "ttlSec": ttl_sec,
                }).encode("utf-8"),
                headers={
                    "Authorization": f"Bearer {token}",
                    "Content-Type": "application/json; charset=utf-8",
                },
                timeout=10,
            )
            return bool(res.get("claimed", False)), str(res.get("reason") or "")
        except Exception as exc:
            last_err = str(exc)
            if attempt < 2:
                time.sleep(0.6 * (attempt + 1))
    print(f"[WARN] claim_r2_episode failed for {doc_id}: {last_err}")
    return False, "claim_error"


def release_r2_episode(admin_base: str, token: str, doc_id: str, worker_id: str) -> bool:
    """Release an R2 episode lease after a local failure so other workers are not blocked."""
    if not token:
        return True
    last_err = ""
    for attempt in range(3):
        try:
            http_json(
                f"{admin_base}/admin/cc-release",
                method="POST",
                body=json.dumps({"docId": doc_id, "workerId": worker_id}).encode("utf-8"),
                headers={
                    "Authorization": f"Bearer {token}",
                    "Content-Type": "application/json; charset=utf-8",
                },
                timeout=8,
            )
            return True
        except Exception as exc:
            last_err = str(exc)
            if attempt < 2:
                time.sleep(0.5 * (attempt + 1))
    print(f"[WARN] release_r2_episode failed for {doc_id}: {last_err}")
    return False


def fetch_existing_r2_keys(admin_base: str, token: str) -> Tuple[Set[str], Set[int]]:
    existing_vtts: Set[str] = set()
    existing_series: Set[int] = set()
    cursor: Optional[str] = None
    while True:
        url = f"{admin_base}/admin/cc-list"
        if cursor:
            url += f"?cursor={urllib.request.quote(cursor)}"
        res: Optional[dict] = None
        last_exc: Optional[Exception] = None
        for attempt in range(3):
            try:
                res = http_json(
                    url,
                    headers={"Authorization": f"Bearer {token}"},
                    timeout=20,
                )
                break
            except Exception as exc:
                last_exc = exc
                if attempt < 2:
                    time.sleep(1.0 * (attempt + 1))
        if res is None:
            raise last_exc if last_exc is not None else RuntimeError("Failed to list R2 keys")
        for key in res.get("keys") or []:
            if not isinstance(key, str):
                continue
            if key.startswith("cc/") and key.endswith(".vtt"):
                doc_id = key[3:-4]
                if DOC_ID_RE.match(doc_id):
                    existing_vtts.add(doc_id)
            elif key.startswith("cc/series/") and key.endswith(".json"):
                vid_s = key[10:-5]
                if vid_s.isdigit():
                    existing_series.add(int(vid_s))
        if not res.get("truncated"):
            break
        cursor = res.get("cursor")
        if not cursor:
            break
    return existing_vtts, existing_series


def fetch_existing_r2_ids(admin_base: str, token: str) -> Set[str]:
    vtts, _ = fetch_existing_r2_keys(admin_base, token)
    return vtts


def scan_local_existing_ids(out_dir: Path) -> Set[str]:
    existing: Set[str] = set()
    if not out_dir.is_dir():
        return existing
    for f in out_dir.iterdir():
        if not f.is_file() or f.stat().st_size <= 16:
            continue
        m = LOCAL_VTT_RE.match(f.name)
        if m:
            existing.add(f"{m.group(1)}_{m.group(2)}")
    return existing


def upload_vtt_batch(admin_base: str, token: str, items: List[dict]) -> dict:
    if not items:
        return {"ok": True, "uploaded": 0, "skipped": 0}
    total_uploaded = 0
    total_skipped = 0
    # Process strictly in <= BATCH_UPLOAD_SIZE slices and remove each slice once uploaded so
    # transient blips never poison pending_uploads above Worker MAX_BATCH_ITEMS (200).
    idx = 0
    while idx < len(items):
        chunk = items[idx : idx + BATCH_UPLOAD_SIZE]
        body = json.dumps({"items": chunk}).encode("utf-8")
        last_exc: Optional[Exception] = None
        resp_obj: Optional[dict] = None
        for attempt in range(3):
            try:
                resp_obj = http_json(
                    f"{admin_base}/admin/cc-batch",
                    method="POST",
                    body=body,
                    headers={
                        "Authorization": f"Bearer {token}",
                        "Content-Type": "application/json; charset=utf-8",
                    },
                    timeout=60,
                )
                break
            except Exception as exc:
                last_exc = exc
                time.sleep(1.5 * (attempt + 1))
        if resp_obj is None:
            del items[:idx]
            raise last_exc if last_exc is not None else RuntimeError("Batch upload failed")
        chunk_uploaded = int(resp_obj.get("uploaded") or 0)
        chunk_skipped = int(resp_obj.get("skipped") or 0)
        chunk_failed = int(resp_obj.get("failed") or 0)
        total_uploaded += chunk_uploaded
        total_skipped += chunk_skipped
        if chunk_failed > 0 or chunk_skipped > 0 or resp_obj.get("ok") is False:
            del items[:idx]
            raise RuntimeError(
                f"Batch upload partial failure (failed={chunk_failed}, skipped={chunk_skipped}, uploaded={chunk_uploaded})"
            )
        idx += len(chunk)
    items.clear()
    return {"ok": True, "uploaded": total_uploaded, "skipped": total_skipped}


def upload_vtt_batch_tolerant(
    admin_base: str,
    token: str,
    pending_items: List[dict],
    worker_id: str,
) -> dict:
    """Upload queued items; isolate bad single items on partial failures without wedging future batches."""
    if not pending_items:
        return {"ok": True, "uploaded": 0, "skipped": 0, "dropped": 0, "uploaded_ids": [], "failed_ids": []}
    snapshot = list(pending_items)
    payload_list = [{"docId": x["docId"], "vtt": x["vtt"]} for x in snapshot]
    try:
        res = upload_vtt_batch(admin_base, token, payload_list)
        pending_items.clear()
        return {
            **res,
            "dropped": 0,
            "uploaded_ids": [x["docId"] for x in snapshot if x.get("docId")],
            "failed_ids": [],
        }
    except Exception:
        total_uploaded = 0
        total_skipped = 0
        dropped = 0
        uploaded_ids: List[str] = []
        failed_ids: List[str] = []
        for item in snapshot:
            did = item.get("docId")
            try:
                one = upload_vtt_batch(admin_base, token, [{"docId": did, "vtt": item["vtt"]}])
                total_uploaded += int(one.get("uploaded") or 0)
                total_skipped += int(one.get("skipped") or 0)
                if did:
                    uploaded_ids.append(did)
            except Exception as item_exc:
                dropped += 1
                if did:
                    failed_ids.append(did)
                print(f"[WARN] Dropping failed upload {did}: {item_exc}")
                if item.get("claimedHere") and did:
                    release_r2_episode(admin_base, token, did, worker_id)
        pending_items.clear()
        return {
            "ok": dropped == 0,
            "uploaded": total_uploaded,
            "skipped": total_skipped,
            "dropped": dropped,
            "uploaded_ids": uploaded_ids,
            "failed_ids": failed_ids,
        }


def sync_remote_vtts_to_local(
    out_dir: Path,
    admin_base: str,
    public_base: str,
    token: str,
    exclude_ids: Optional[Set[str]] = None,
    seed_from_pack: bool = True,
    refresh_from_series: bool = False,
    prelisted_keys: Optional[Tuple[Set[str], Set[int]]] = None,
) -> Tuple[int, int, Set[str], Set[int]]:
    synced = 0
    failed = 0
    freshly_fetched_ids: Set[str] = set()
    try:
        if prelisted_keys is not None:
            remote_ids, r2_series_ids = set(prelisted_keys[0]), set(prelisted_keys[1])
        else:
            remote_ids, r2_series_ids = fetch_existing_r2_keys(admin_base, token)
    except Exception as exc:
        print(f"[WARN] Could not list R2 IDs for pack sync: {exc}")
        return 0, 1, freshly_fetched_ids, set()
    if exclude_ids:
        remote_ids -= exclude_ids
    sync_ts = int(time.time())

    if refresh_from_series and r2_series_ids:
        def _dl_series(vid: int) -> Tuple[int, int]:
            url = f"{public_base.rstrip('/')}/cc/series/{vid}.json?t={sync_ts}"
            for attempt in range(5):
                try:
                    data = http_json(url, timeout=25)
                    eps_map = data.get("episodes") if isinstance(data, dict) else None
                    if not isinstance(eps_map, dict):
                        return 0, 0
                    wrote = 0
                    for ep_k, v_txt in eps_map.items():
                        if not str(ep_k).isdigit() or not isinstance(v_txt, str):
                            continue
                        doc_id = f"{vid}_{int(ep_k)}"
                        if doc_id not in remote_ids:
                            continue
                        raw = v_txt.encode("utf-8")
                        if 16 < len(raw) <= MAX_VTT_BYTES and raw.lstrip().startswith(b"WEBVTT"):
                            (out_dir / f"{vid}_ep{int(ep_k)}_en.vtt").write_bytes(raw)
                            wrote += 1
                    return wrote, 0
                except urllib.error.HTTPError as he:
                    if he.code == 404:
                        return 0, 0
                    if attempt < 4:
                        wait_s = min(15.0, (1.5 * (2 ** attempt))) if he.code in (429, 502, 503, 504) else (0.5 * (attempt + 1))
                        time.sleep(wait_s)
                except Exception:
                    if attempt < 4:
                        time.sleep(0.5 * (attempt + 1))
            return 0, 1

        series_ok = 0
        series_err = 0
        with ThreadPoolExecutor(max_workers=6) as pool:
            futs = [pool.submit(_dl_series, vid) for vid in sorted(r2_series_ids)]
            for fut in as_completed(futs):
                try:
                    w, e = fut.result()
                    series_ok += w
                    series_err += e
                except Exception:
                    series_err += 1
        print(f"[PACK] Refreshed {series_ok} VTTs from {len(r2_series_ids)} series bundles (series_err={series_err})")

    local_ids = scan_local_existing_ids(out_dir)
    missing_ids = sorted(remote_ids - local_ids)

    if seed_from_pack and len(missing_ids) > 100:
        import io
        pack_url = f"{public_base.rstrip('/')}/cc/packs/{PACK_FILENAME}?t={sync_ts}"
        try:
            req = urllib.request.Request(pack_url, headers={"User-Agent": USER_AGENT})
            with urllib.request.urlopen(req, timeout=90) as resp:
                zip_bytes = resp.read()
            seeded = 0
            with zipfile.ZipFile(io.BytesIO(zip_bytes), "r") as zf:
                for zname in zf.namelist():
                    bn = zname.rsplit("/", 1)[-1]
                    m = LOCAL_VTT_RE.match(bn)
                    if not m:
                        continue
                    vid_s, ep_s = m.group(1), m.group(2)
                    doc_id = f"{vid_s}_{ep_s}"
                    if doc_id not in remote_ids or doc_id in local_ids:
                        continue
                    raw = zf.read(zname)
                    if 16 < len(raw) <= MAX_VTT_BYTES and raw.lstrip().startswith(b"WEBVTT"):
                        (out_dir / f"{vid_s}_ep{ep_s}_en.vtt").write_bytes(raw)
                        local_ids.add(doc_id)
                        seeded += 1
            print(f"[PACK] Seeded {seeded} VTTs from live ZIP ({len(zip_bytes)} bytes)")
            missing_ids = sorted(remote_ids - local_ids)
        except Exception as exc:
            print(f"[WARN] Live ZIP seed skipped, falling back to per-VTT sync: {exc}")

    def _download_one(doc_id: str) -> bool:
        parts = doc_id.split("_", 1)
        if len(parts) != 2:
            return False
        vid, ep = parts
        url = f"{public_base.rstrip('/')}/cc/{doc_id}.vtt?t={sync_ts}"
        for attempt in range(5):
            try:
                req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
                with urllib.request.urlopen(req, timeout=15) as resp:
                    raw = resp.read()
                if 16 < len(raw) <= MAX_VTT_BYTES and raw.lstrip().startswith(b"WEBVTT"):
                    (out_dir / f"{vid}_ep{ep}_en.vtt").write_bytes(raw)
                    return True
                return False
            except urllib.error.HTTPError as he:
                if he.code == 404:
                    return False
                if attempt < 4:
                    wait_s = min(15.0, (1.5 * (2 ** attempt))) if he.code in (429, 502, 503, 504) else (0.5 * (attempt + 1))
                    time.sleep(wait_s)
            except Exception:
                if attempt < 4:
                    time.sleep(0.5 * (attempt + 1))
        return False

    if missing_ids:
        with ThreadPoolExecutor(max_workers=8) as pool:
            futs = {pool.submit(_download_one, doc_id): doc_id for doc_id in missing_ids}
            for fut in as_completed(futs):
                did = futs[fut]
                try:
                    if fut.result():
                        synced += 1
                        freshly_fetched_ids.add(did)
                    else:
                        failed += 1
                except Exception:
                    failed += 1
    if synced > 0 or failed > 0:
        print(f"[PACK] Synced {synced} delta R2 VTTs into {out_dir} (failed={failed})")
    return synced, failed, freshly_fetched_ids, r2_series_ids


def build_and_upload_pack(
    out_dir: Path,
    pack_dir: Path,
    upload_r2: bool,
    admin_base: str,
    public_base: str,
    token: str,
    uploaded_series_hashes: Optional[Dict[int, str]] = None,
    dirty_series_ids: Optional[Set[int]] = None,
    skip_global_sync: bool = False,
    exclude_ids: Optional[Set[str]] = None,
    refresh_from_series: bool = False,
    force_series_upload: bool = False,
) -> bool:
    pack_dir.mkdir(parents=True, exist_ok=True)
    sync_failed = 0
    freshly_fetched_ids: Set[str] = set()
    r2_series_ids: Set[int] = set()
    if upload_r2 and token and not skip_global_sync:
        _, sync_failed, freshly_fetched_ids, r2_series_ids = sync_remote_vtts_to_local(
            out_dir,
            admin_base,
            public_base,
            token,
            exclude_ids=exclude_ids,
            seed_from_pack=True,
            refresh_from_series=refresh_from_series,
        )
    zip_path = pack_dir / PACK_FILENAME
    index_path = pack_dir / "index.json"
    manifest_path = pack_dir / "manifest.json"
    series_dir = pack_dir / "series"
    series_dir.mkdir(parents=True, exist_ok=True)
    ids: List[str] = []
    series_episodes: Dict[int, Dict[int, str]] = {}
    seen_doc_files: Dict[Tuple[int, int], Path] = {}

    for vtt_file in sorted(out_dir.glob("*.vtt")):
        m = LOCAL_VTT_RE.match(vtt_file.name)
        if not m:
            continue
        size = vtt_file.stat().st_size
        if size <= 16 or size > MAX_VTT_BYTES:
            continue
        vid = int(m.group(1))
        ep_num = int(m.group(2))
        doc_id = f"{vid}_{ep_num}"
        if exclude_ids and doc_id in exclude_ids:
            continue
        if skip_global_sync and dirty_series_ids is not None and vid not in dirty_series_ids:
            continue
        vtt_text = vtt_file.read_text(encoding="utf-8", errors="replace")
        if not vtt_text.lstrip().startswith("WEBVTT"):
            continue
        key_tuple = (vid, ep_num)
        # Deduplicate {vid}_{ep}.vtt vs {vid}_ep{ep}_en.vtt keeping canonical _ep{ep}_en.vtt when present
        if key_tuple not in seen_doc_files or "_ep" in vtt_file.name.lower():
            seen_doc_files[key_tuple] = vtt_file
        ids.append(doc_id)
        series_episodes.setdefault(vid, {})[ep_num] = vtt_text

    # When sharded workers skip full R2 VTT sync, preserve any pre-existing episodes in dirty series from R2 JSON
    series_fetch_failed: Set[int] = set()
    if upload_r2 and token and skip_global_sync and dirty_series_ids:
        ts_bust = int(time.time())
        for vid in sorted(dirty_series_ids):
            try:
                existing_s = http_json(f"{public_base}/cc/series/{vid}.json?t={ts_bust}", timeout=15)
                eps_map = existing_s.get("episodes") if isinstance(existing_s, dict) else None
                if isinstance(eps_map, dict):
                    merged_ep = series_episodes.setdefault(vid, {})
                    for k_ep, v_vtt in eps_map.items():
                        if str(k_ep).isdigit() and isinstance(v_vtt, str) and int(k_ep) not in merged_ep:
                            merged_ep[int(k_ep)] = v_vtt
            except urllib.error.HTTPError as he:
                if he.code != 404:
                    series_fetch_failed.add(vid)
                    print(f"[WARN] Skipped merging cc/series/{vid}.json due to HTTP {he.code}")
            except Exception as exc:
                series_fetch_failed.add(vid)
                print(f"[WARN] Skipped merging cc/series/{vid}.json: {exc}")

    ids = sorted(set(ids))
    now_iso = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    zip_size = 0
    will_upload_zip = False
    if not skip_global_sync:
        with zipfile.ZipFile(zip_path, mode="w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as zf:
            for (_, _), vtt_file in sorted(seen_doc_files.items()):
                zf.write(vtt_file, arcname=vtt_file.name)
        zip_size = zip_path.stat().st_size if zip_path.exists() else 0
        will_upload_zip = bool(upload_r2 and token and sync_failed == 0 and 22 <= zip_size <= 95 * 1024 * 1024)
    index_bytes = b""

    failed_series_uploads: Set[int] = set(series_fetch_failed)
    uploaded_series_this_run: Set[int] = set()
    if upload_r2 and token:
        if sync_failed > 0:
            print(f"[WARN] {sync_failed} R2 VTT download(s) failed during sync; continuing merge-safe series upload and skipping monolithic ZIP/index overwrite.")
        live_manifest_series: Dict[str, List[int]] = {}
        freshly_dirty_vids: Set[int] = {
            int(d.split("_", 1)[0]) for d in freshly_fetched_ids if "_" in d and d.split("_", 1)[0].isdigit()
        }
        if dirty_series_ids is None and not force_series_upload:
            for m_attempt in range(4):
                try:
                    m_obj = http_json(f"{public_base}/cc/manifest.json?t={int(time.time())}", timeout=20)
                    if isinstance(m_obj, dict) and isinstance(m_obj.get("series"), dict):
                        live_manifest_series = {
                            str(k): sorted(int(x) for x in v if str(x).isdigit())
                            for k, v in m_obj["series"].items()
                            if isinstance(v, list)
                        }
                    break
                except Exception as exc:
                    if m_attempt < 3:
                        time.sleep(1.5 * (2 ** m_attempt))
                    else:
                        print(f"[WARN] Could not fetch live manifest for unchanged-series skip: {exc}")

        to_upload: List[Tuple[int, bytes, str]] = []
        skipped_unchanged = 0
        for vid, eps in sorted(series_episodes.items()):
            if vid in failed_series_uploads:
                continue
            if dirty_series_ids is not None and vid not in dirty_series_ids:
                continue
            sorted_eps = sorted(eps.keys())
            if (
                dirty_series_ids is None
                and not force_series_upload
                and vid in r2_series_ids
                and vid not in freshly_dirty_vids
                and live_manifest_series.get(str(vid)) == sorted_eps
            ):
                uploaded_series_this_run.add(vid)
                skipped_unchanged += 1
                continue
            payload_obj = {
                "v": 2,
                "videoId": vid,
                "updatedAt": now_iso,
                "engineVersion": 3,
                "episodeCount": len(eps),
                "episodes": {str(k): eps[k] for k in sorted_eps},
            }
            payload_bytes = json.dumps(payload_obj, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
            sig_src = "|".join(f"{k}:{hashlib.sha256(eps[k].encode('utf-8')).hexdigest()}" for k in sorted_eps)
            digest = hashlib.sha256(sig_src.encode("utf-8")).hexdigest()
            if uploaded_series_hashes is not None and uploaded_series_hashes.get(vid) == digest:
                uploaded_series_this_run.add(vid)
                continue
            (series_dir / f"{vid}.json").write_bytes(payload_bytes)
            to_upload.append((vid, payload_bytes, digest))

        def _post_one_series(item: Tuple[int, bytes, str]) -> Tuple[int, bool, str, Optional[Exception]]:
            v_id, p_bytes, dig = item
            last_exc: Optional[Exception] = None
            for attempt in range(3):
                try:
                    http_json(
                        f"{admin_base}/admin/cc-series/{v_id}",
                        method="POST",
                        body=p_bytes,
                        headers={
                            "Authorization": f"Bearer {token}",
                            "Content-Type": "application/json; charset=utf-8",
                        },
                        timeout=60,
                    )
                    return v_id, True, dig, None
                except Exception as exc:
                    last_exc = exc
                    if attempt < 2:
                        time.sleep(1.2 * (attempt + 1))
            return v_id, False, dig, last_exc

        series_uploaded = 0
        if to_upload:
            with ThreadPoolExecutor(max_workers=min(12, len(to_upload))) as pool:
                futs = [pool.submit(_post_one_series, it) for it in to_upload]
                for fut in as_completed(futs):
                    vid, ok_s, digest, s_exc = fut.result()
                    if ok_s:
                        if uploaded_series_hashes is not None:
                            uploaded_series_hashes[vid] = digest
                        uploaded_series_this_run.add(vid)
                        if dirty_series_ids is not None:
                            dirty_series_ids.discard(vid)
                        series_uploaded += 1
                    else:
                        failed_series_uploads.add(vid)
                        print(f"[WARN] cc-series/{vid} upload failed: {s_exc}")
        if series_uploaded > 0 or skipped_unchanged > 0:
            print(f"[PACK] Uploaded {series_uploaded} series bundle(s) (skipped_unchanged={skipped_unchanged})")

    # When performing a full global sync with no shard filter, include all valid series in manifest.json;
    # otherwise include only verified uploaded dirty series so other shards' unbundled episodes are not advertised early.
    include_all_global = (not upload_r2) or (not skip_global_sync and sync_failed == 0 and dirty_series_ids is None)
    manifest_series = {
        str(vid): sorted(eps.keys())
        for vid, eps in sorted(series_episodes.items())
        if eps and vid not in failed_series_uploads and (
            include_all_global
            or dirty_series_ids is None
            or vid in uploaded_series_this_run
            or (uploaded_series_hashes is not None and vid in uploaded_series_hashes)
        )
    }
    manifest_ep_total = sum(len(v) for v in manifest_series.values())
    manifest_obj = {
        "v": 2,
        "updatedAt": now_iso,
        "totalSeries": len(manifest_series),
        "totalEpisodes": manifest_ep_total,
        "series": manifest_series,
    }
    manifest_bytes = json.dumps(manifest_obj, separators=(",", ":")).encode("utf-8")
    manifest_path.write_bytes(manifest_bytes)
    if not skip_global_sync:
        print(
            f"[PACK] Built {zip_path} ({len(manifest_series)} series, {manifest_ep_total} manifest eps, "
            f"{zip_size if (not upload_r2 or will_upload_zip) else 0} bytes zip, {len(manifest_bytes)} bytes manifest)"
        )
    else:
        print(
            f"[PACK] Shard sync ({len(manifest_series)} dirty series, {manifest_ep_total} eps, "
            f"{len(manifest_bytes)} bytes incremental manifest)"
        )

    zip_uploaded_ok = False
    if upload_r2 and token:
        if not skip_global_sync and will_upload_zip:
            zip_bytes = zip_path.read_bytes()
            last_zip_exc: Optional[Exception] = None
            for attempt in range(3):
                try:
                    req = urllib.request.Request(
                        f"{admin_base}/admin/cc-pack/{PACK_FILENAME}",
                        data=zip_bytes,
                        method="POST",
                        headers={
                            "Authorization": f"Bearer {token}",
                            "Content-Type": "application/zip",
                            "User-Agent": USER_AGENT,
                        },
                    )
                    with urllib.request.urlopen(req, timeout=180) as resp:
                        print("[PACK] Uploaded ZIP:", resp.read().decode("utf-8"))
                        zip_uploaded_ok = True
                        break
                except Exception as exc:
                    last_zip_exc = exc
                    if attempt < 2:
                        time.sleep(1.5 * (attempt + 1))
            if not zip_uploaded_ok:
                print(f"[WARN] ZIP upload failed after retries (continuing to index/manifest): {last_zip_exc}")
        elif not skip_global_sync and zip_size > 95 * 1024 * 1024:
            print(f"[WARN] ZIP size ({zip_size} bytes) exceeds 95 MB Worker cap; skipping monolithic ZIP upload")

    if not skip_global_sync:
        index_obj = {
            "updatedAt": now_iso,
            "totalEpisodes": len(ids),
            "packUrl": f"{public_base}/cc/packs/{PACK_FILENAME}",
            "packBytes": zip_size if (not upload_r2 or zip_uploaded_ok) else 0,
            "ids": ids,
        }
        index_bytes = json.dumps(index_obj, indent=2).encode("utf-8")
        index_path.write_bytes(index_bytes)

    meta_all_ok = True
    if upload_r2 and token:
        abort_incomplete_global = (not skip_global_sync and sync_failed > 0 and dirty_series_ids is None)
        if abort_incomplete_global:
            meta_all_ok = False
        meta_routes = [] if abort_incomplete_global else [("cc-manifest", manifest_bytes, "manifest.json")]
        if not skip_global_sync and index_bytes and sync_failed == 0:
            meta_routes.insert(0, ("cc-index", index_bytes, "index.json"))
        for route, body_bytes, label in meta_routes:
            ok_up = False
            last_meta_exc: Optional[Exception] = None
            for attempt in range(3):
                try:
                    res_meta = http_json(
                        f"{admin_base}/admin/{route}",
                        method="POST",
                        body=body_bytes,
                        headers={
                            "Authorization": f"Bearer {token}",
                            "Content-Type": "application/json; charset=utf-8",
                        },
                        timeout=60,
                    )
                    print(f"[PACK] Uploaded {label}:", res_meta)
                    ok_up = True
                    break
                except Exception as exc:
                    last_meta_exc = exc
                    if attempt < 2:
                        time.sleep(1.5 * (attempt + 1))
            if not ok_up:
                meta_all_ok = False
                print(f"[WARN] {label} upload failed after retries: {last_meta_exc}")

    overall_ok = (
        sync_failed == 0
        and len(failed_series_uploads) == 0
        and meta_all_ok
        and (skip_global_sync or not will_upload_zip or zip_uploaded_ok)
    )
    return overall_ok


def load_nllb_translator(device: str, model_name: str = "facebook/nllb-200-distilled-1.3B"):
    import torch
    from transformers import AutoModelForSeq2SeqLM, AutoTokenizer

    tok = AutoTokenizer.from_pretrained(model_name)
    load_kwargs = {}
    if device == "cuda" and torch.cuda.is_available():
        load_kwargs["torch_dtype"] = torch.float16
    model = AutoModelForSeq2SeqLM.from_pretrained(model_name, **load_kwargs)
    if device == "cuda" and torch.cuda.is_available():
        model = model.to("cuda")
    return tok, model


def translate_lines_nllb(nllb_bundle, lines: List[str], src_lang_code: str, device: str) -> List[str]:
    if not lines:
        return []
    import torch

    tok, model = nllb_bundle
    nllb_src = NLLB_LANG_CODES.get(src_lang_code.lower())
    if not nllb_src:
        return list(lines)
    tok.src_lang = nllb_src
    eng_id = tok.convert_tokens_to_ids("eng_Latn")
    out: List[str] = []
    batch_size = 16
    for i in range(0, len(lines), batch_size):
        batch = lines[i : i + batch_size]
        enc = tok(batch, return_tensors="pt", padding=True, truncation=True, max_length=256)
        if device == "cuda" and torch.cuda.is_available():
            enc = {k: v.to("cuda") for k, v in enc.items()}
        with torch.no_grad():
            gen = model.generate(**enc, forced_bos_token_id=eng_id, max_new_tokens=160)
        out.extend(tok.batch_decode(gen, skip_special_tokens=True))
    return out


def detect_device(requested: str) -> str:
    if requested in ("cuda", "cpu"):
        return requested
    try:
        import torch

        return "cuda" if torch.cuda.is_available() else "cpu"
    except Exception:
        try:
            import ctranslate2

            return "cuda" if ctranslate2.get_cuda_device_count() > 0 else "cpu"
        except Exception:
            return "cpu"


def _preload_cuda12_libs() -> None:
    """Preload pip-installed CUDA 12 cuBLAS/cuDNN libraries on CUDA 13 hosts such as Colab."""
    candidate_dirs: List[Path] = []
    roots: List[Path] = []
    try:
        roots.extend(Path(p) for p in site.getsitepackages())
    except Exception:
        pass
    for sub_root in (
        Path(sys.prefix) / "lib",
        Path(sys.prefix) / "lib" / f"python{sys.version_info.major}.{sys.version_info.minor}" / "site-packages",
    ):
        roots.append(sub_root)

    for mod_name in ("nvidia.cublas", "nvidia.cudnn"):
        try:
            mod = __import__(mod_name, fromlist=["__path__"])
            for mp in getattr(mod, "__path__", []):
                candidate_dirs.append(Path(mp) / "lib")
        except Exception:
            pass

    for root in roots:
        for rel in ("nvidia/cublas/lib", "nvidia/cudnn/lib"):
            d = root / rel
            if d.is_dir():
                candidate_dirs.append(d)

    seen_dirs: Set[str] = set()
    unique_dirs: List[Path] = []
    for d in candidate_dirs:
        key = str(d.resolve()) if d.exists() else str(d)
        if key not in seen_dirs and d.is_dir():
            seen_dirs.add(key)
            unique_dirs.append(d)

    if unique_dirs:
        existing_ld = os.environ.get("LD_LIBRARY_PATH", "")
        parts = [str(d) for d in unique_dirs]
        if existing_ld:
            parts.append(existing_ld)
        os.environ["LD_LIBRARY_PATH"] = ":".join(parts)

    lib_order = (
        "libcublasLt.so.12",
        "libcublas.so.12",
        "libcudnn.so.9",
        "libcudnn_ops.so.9",
        "libcudnn_cnn.so.9",
    )
    loaded: List[str] = []
    for lib_name in lib_order:
        for d in unique_dirs:
            lib_path = d / lib_name
            if lib_path.is_file():
                try:
                    ctypes.CDLL(str(lib_path), mode=ctypes.RTLD_GLOBAL)
                    loaded.append(lib_name)
                    break
                except OSError:
                    continue
    if loaded:
        print(f"[INIT] preloaded_cuda12={','.join(loaded)}")


def main() -> None:
    try:
        sys.stdout.reconfigure(line_buffering=True)
    except Exception:
        pass
    parser = argparse.ArgumentParser(description="AuraStream open-source GPU CC batch generator")
    parser.add_argument(
        "--mode",
        choices=["large-v3-translate", "large-v3-nllb", "turbo-nllb", "medium-translate"],
        default="large-v3-translate",
    )
    parser.add_argument("--nllb-model", default="facebook/nllb-200-distilled-1.3B")
    parser.add_argument("--device", choices=["auto", "cuda", "cpu"], default="auto")
    parser.add_argument("--compute-type", default="auto")
    parser.add_argument("--out-dir", default="out_vtt")
    parser.add_argument("--pack-dir", default="out_packs")
    parser.add_argument("--max-dramas", type=int, default=0, help="0 = all dramas")
    parser.add_argument("--max-episodes", type=int, default=0, help="0 = unlimited")
    parser.add_argument("--max-minutes", type=float, default=0.0, help="0 = unlimited wall-clock cap before graceful flush")
    parser.add_argument("--max-eps-per-drama", type=int, default=0, help="0 = all episodes per drama")
    parser.add_argument("--series-id", default="", help="Optional comma-separated drama IDs to process first/only")
    parser.add_argument("--episode-ids-file", default="", help="Optional newline-separated videoId_epNum file to target exclusively")
    parser.add_argument("--min-cues-map-json", default="", help="Optional JSON map {docId: existingCleanCueCount}; skip upload unless new cues > existing")
    parser.add_argument("--confirm-empty-out", default="", help="Optional file path to append docIds confirmed empty after transcription")
    parser.add_argument("--start-rank", type=int, default=0, help="Skip top N dramas in hot order")
    parser.add_argument("--min-hot", type=int, default=0)
    parser.add_argument("--pack-every", type=int, default=25)
    parser.add_argument(
        "--priority-mode",
        choices=["missing-first", "missing-only", "hot-all"],
        default="missing-first",
        help="Priority 1: dramas missing built-in English subtitles, then remaining dramas (missing-first).",
    )
    parser.add_argument("--probe-workers", type=int, default=6, help="Parallel subtitle-probe workers")
    parser.add_argument("--worker-index", type=int, default=0, help="0-based worker shard index for multi-account runs")
    parser.add_argument("--worker-count", type=int, default=1, help="Total concurrent workers/accounts for sharding")
    parser.add_argument("--worker-id", default="", help="Optional unique worker identifier for R2 lease claims")
    parser.add_argument("--pack-interval-sec", type=int, default=600, help="Periodic R2 manifest/series/ZIP flush interval in seconds (0=off)")
    parser.add_argument("--no-claim-r2", action="store_true", help="Disable R2 episode lease claims before transcription")
    parser.add_argument("--vad-windowed", action="store_true", help="Chunk audio along natural Silero VAD pauses (<=28s windows) with vad_filter=False and longest-window language detection.")
    parser.add_argument("--skip-global-sync", action="store_true", help="Skip monolithic ZIP rebuild/upload on this worker (use standalone --sync-series-only job).")
    parser.add_argument("--refresh-from-series", action="store_true", help="With --sync-series-only, refresh local VTTs from R2 cc/series/*.json bundles instead of seeding from old ZIP.")
    parser.add_argument("--upload-r2", action="store_true")
    parser.add_argument("--force", action="store_true")
    parser.add_argument("--sync-series-only", action="store_true", help="Sync existing R2 VTTs into per-series JSON bundles, manifest.json, and ZIP without running GPU inference")
    parser.add_argument("--r2-admin-base", default=DEFAULT_R2_ADMIN_BASE)
    parser.add_argument("--r2-public-base", default=DEFAULT_R2_PUBLIC_BASE)
    args = parser.parse_args()

    token = os.environ.get("CC_UPLOAD_TOKEN", "").strip()
    if (args.upload_r2 or args.sync_series_only) and not token:
        raise SystemExit("CC_UPLOAD_TOKEN environment variable is required when using --upload-r2 or --sync-series-only.")

    out_dir = Path(args.out_dir)
    pack_dir = Path(args.pack_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    pack_dir.mkdir(parents=True, exist_ok=True)

    uploaded_series_hashes: Dict[int, str] = {}
    if args.sync_series_only:
        ok_sync = build_and_upload_pack(
            out_dir,
            pack_dir,
            True,
            args.r2_admin_base,
            args.r2_public_base,
            token,
            uploaded_series_hashes=uploaded_series_hashes,
            refresh_from_series=args.refresh_from_series,
        )
        if not ok_sync:
            raise SystemExit(1)
        return

    ffmpeg_bin = resolve_ffmpeg_bin()
    if not ffmpeg_bin:
        raise SystemExit("ffmpeg binary not found. Install ffmpeg or imageio-ffmpeg, or set FFMPEG_BIN.")
    print(f"[INIT] ffmpeg={ffmpeg_bin}")

    device = detect_device(args.device)
    if args.compute_type == "auto":
        compute_type = "float16" if device == "cuda" else "int8"
    else:
        compute_type = args.compute_type

    if device == "cuda":
        _preload_cuda12_libs()

    print(f"[INIT] mode={args.mode} device={device} compute_type={compute_type}")

    from faster_whisper import WhisperModel

    if args.mode == "turbo-nllb":
        whisper_model_name = "large-v3-turbo"
        whisper_task = "transcribe"
        nllb_bundle = load_nllb_translator(device, model_name=args.nllb_model)
    elif args.mode == "large-v3-nllb":
        whisper_model_name = "large-v3"
        whisper_task = "transcribe"
        nllb_bundle = load_nllb_translator(device, model_name=args.nllb_model)
    elif args.mode == "medium-translate":
        whisper_model_name = "medium"
        whisper_task = "translate"
        nllb_bundle = None
    else:
        # Note: large-v3-turbo is transcribe-only; large-v3 supports reliable task="translate".
        whisper_model_name = "large-v3"
        whisper_task = "translate"
        nllb_bundle = None

    whisper_kwargs = {"device": device, "compute_type": compute_type}
    if device == "cpu":
        whisper_kwargs["cpu_threads"] = max(1, min(4, os.cpu_count() or 2))
    model = WhisperModel(whisper_model_name, **whisper_kwargs)
    base = find_working_base()
    print(f"[INIT] upstream={base}")

    worker_count = max(1, int(args.worker_count or 1))
    worker_index = int(args.worker_index or 0)
    if worker_index < 0 or worker_index >= worker_count:
        raise SystemExit(f"Invalid --worker-index {worker_index} for --worker-count {worker_count} (must be 0..{worker_count - 1}).")

    min_cues_map: Dict[str, int] = {}
    if args.min_cues_map_json.strip():
        min_map_path = Path(args.min_cues_map_json.strip())
        if min_map_path.is_file():
            loaded_map = json.loads(min_map_path.read_text(encoding="utf-8"))
            if isinstance(loaded_map, dict):
                min_cues_map = {str(k).strip(): int(v) for k, v in loaded_map.items() if DOC_ID_RE.match(str(k).strip())}
            print(f"[INIT] loaded min_cues_map entries={len(min_cues_map)}")

    confirm_empty_path = Path(args.confirm_empty_out.strip()) if args.confirm_empty_out.strip() else None
    confirm_empty_lock = threading.Lock()

    if args.episode_ids_file.strip():
        ep_file = Path(args.episode_ids_file.strip())
        if not ep_file.is_file():
            raise SystemExit(f"--episode-ids-file not found: {ep_file}")
        all_ep_ids: List[str] = []
        seen_ep_ids: Set[str] = set()
        for raw_ln in ep_file.read_text(encoding="utf-8").splitlines():
            cand = raw_ln.strip().split()[0] if raw_ln.strip() else ""
            if DOC_ID_RE.match(cand) and cand not in seen_ep_ids:
                seen_ep_ids.add(cand)
                all_ep_ids.append(cand)
        if worker_count > 1:
            all_ep_ids = [eid for i, eid in enumerate(all_ep_ids) if (i % worker_count) == worker_index]
        grouped_eps: Dict[int, List[int]] = {}
        for eid in all_ep_ids:
            vid_s, ep_s = eid.split("_", 1)
            grouped_eps.setdefault(int(vid_s), []).append(int(ep_s))
        dramas = [
            {
                "id": vid,
                "hot": 0,
                "episode_count": max(eps),
                "ep_nums": sorted(set(eps)),
                "title": f"target_{vid}",
            }
            for vid, eps in sorted(grouped_eps.items())
        ]
        print(f"[INIT] targeted_episodes={len(all_ep_ids)} targeted_dramas={len(dramas)}")
    elif args.series_id.strip():
        dramas = []
        for raw_id in args.series_id.split(","):
            raw_id = raw_id.strip()
            if raw_id.isdigit() and int(raw_id) > 0:
                vid = int(raw_id)
                try:
                    det = http_json(f"{base}/api/videos/{vid}", timeout=15)
                    dobj = det.get("data") or det
                    ep_cnt = int(dobj.get("episode_count") or len(dobj.get("episodes") or []) or 1)
                    ep_nums = sorted({
                        int(ep.get("ep") or ep.get("episode_num") or ep.get("num") or (idx + 1))
                        for idx, ep in enumerate(dobj.get("episodes") or [])
                        if isinstance(ep, dict)
                    })
                    dramas.append({
                        "id": vid,
                        "hot": int(dobj.get("hot") or 0),
                        "episode_count": ep_cnt,
                        "ep_nums": ep_nums,
                        "title": str(dobj.get("title") or ""),
                    })
                except Exception as exc:
                    print(f"[WARN] Could not load drama {vid}: {exc}")
    else:
        dramas = crawl_catalog(base, max_dramas=args.max_dramas, min_hot=args.min_hot)
        if args.start_rank > 0:
            dramas = dramas[args.start_rank :]

    started_at = time.time()
    skip_global_sync = bool(args.skip_global_sync or (worker_count > 1 and worker_index > 0))
    worker_id = (args.worker_id or "").strip() or f"w{worker_index}of{worker_count}-{os.getpid()}-{int(started_at) % 100000}"
    if worker_count > 1 and not args.series_id.strip() and not args.episode_ids_file.strip():
        dramas = [d for d in dramas if (int(d["id"]) % worker_count) == worker_index]
    print(f"[INIT] dramas_queued={len(dramas)}")

    known_ids: Set[str] = set()
    session_failed_ids: Set[str] = set()
    if not args.force:
        known_ids.update(scan_local_existing_ids(out_dir))
        if args.upload_r2:
            try:
                remote_ids = fetch_existing_r2_ids(args.r2_admin_base, token)
                known_ids.update(remote_ids)
                print(f"[INIT] existing_r2={len(remote_ids)} total_skip={len(known_ids)}")
            except Exception as exc:
                print(f"[WARN] Could not list existing R2 keys: {exc}")

    pending_uploads: List[dict] = []
    dirty_series_ids: Set[int] = set()
    done_count = 0
    done_since_pack = 0
    error_count = 0
    skipped_count = 0
    last_batch_upload_at = started_at
    last_pack_at = started_at
    last_r2_refresh_at = started_at
    stop_probe_event = threading.Event()
    shutdown_event = threading.Event()

    def _on_signal(signum, _frame):
        if not shutdown_event.is_set():
            print(f"\n[SIGNAL] Received signal {signum}; finishing cleanly and flushing R2 state...")
        shutdown_event.set()
        stop_probe_event.set()

    for _sig in (signal.SIGINT, signal.SIGTERM):
        try:
            signal.signal(_sig, _on_signal)
        except Exception:
            pass

    total_dramas_queued = len(dramas)
    print(f"[INIT] worker_id={worker_id} shard={worker_index}/{worker_count} pack_interval={args.pack_interval_sec}s")
    max_duration_sec = (args.max_minutes * 60.0) if (args.max_minutes and args.max_minutes > 0) else 0.0

    def _run_transcribe(doc_id: str, d_idx: int, audio_pcm, ep_t0: float, claimed_here: bool) -> bool:
        nonlocal done_count, done_since_pack, error_count, last_batch_upload_at, last_pack_at
        try:
            transcribe_kwargs = {
                "task": whisper_task,
                "word_timestamps": True,
                "vad_filter": True,
                "vad_parameters": {
                    "threshold": 0.30,
                    "min_speech_duration_ms": 180,
                    "min_silence_duration_ms": 300,
                    "speech_pad_ms": 180,
                },
                "no_speech_threshold": 0.85,
                "log_prob_threshold": -1.2,
                "compression_ratio_threshold": 2.6,
                "beam_size": 5,
                "condition_on_previous_text": False,
            }
            def _segs_to_raw_cues(s_list, info_obj):
                l_code = (getattr(info_obj, "language", "") or "").lower()
                l_name = LANG_MAP.get(l_code, l_code[:24].capitalize() or "Unknown")
                if whisper_task == "transcribe" and nllb_bundle is not None and l_code != "en":
                    is_cjk_lang = l_code in ("zh", "yue", "ja")
                    phrase_cues: List[Tuple[int, int, str, Optional[float]]] = []
                    for s in s_list:
                        for st_ms, en_ms, txt, nsp in split_segment_by_words(s, is_cjk=is_cjk_lang):
                            if not is_likely_hallucination(txt, nsp):
                                phrase_cues.append((st_ms, en_ms, txt, nsp))
                    translated = translate_lines_nllb(
                        nllb_bundle, [c[2] for c in phrase_cues], l_code, device
                    )
                    return l_code, l_name, [
                        (st_ms, en_ms, tr_txt, None)
                        for (st_ms, en_ms, _, _), tr_txt in zip(phrase_cues, translated)
                    ]
                out_raw = []
                for s in s_list:
                    out_raw.extend(align_translated_segment(s))
                return l_code, l_name, out_raw

            def _transcribe_vad_windowed(pcm_arr):
                from faster_whisper.vad import VadOptions, get_speech_timestamps

                vad_opts = VadOptions(
                    threshold=0.22,
                    min_speech_duration_ms=150,
                    min_silence_duration_ms=300,
                    speech_pad_ms=250,
                )
                vad_segs = get_speech_timestamps(pcm_arr, vad_opts, sampling_rate=16000)
                if not vad_segs:
                    return "zh", "Mandarin", [], 0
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
                longest_slice = pcm_arr[longest_wst:min(longest_wen, longest_wst + 30 * 16000)]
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

                win_kwargs = {
                    "task": whisper_task,
                    "language": detected_lang,
                    "word_timestamps": True,
                    "vad_filter": False,
                    "no_speech_threshold": 0.95,
                    "log_prob_threshold": -2.0,
                    "compression_ratio_threshold": 2.8,
                    "beam_size": 5,
                    "temperature": (0.0, 0.2, 0.4),
                    "condition_on_previous_text": False,
                }
                all_raw: List[Tuple[int, int, str, Optional[float]]] = []
                total_raw_cjk = 0
                for wst, wen in windows:
                    chunk = pcm_arr[wst:wen]
                    if len(chunk) < 1600:
                        continue
                    chunk_ms = int(round(len(chunk) / 16.0))
                    off_ms = int(round(wst / 16.0))
                    w_iter, w_info = model.transcribe(chunk, **win_kwargs)
                    w_segs = list(w_iter)
                    w_cjk = sum(len(FOREIGN_SCRIPT_RE.findall(str(getattr(s, "text", "") or ""))) for s in w_segs)
                    if whisper_task == "translate" and detected_lang != "zh" and w_cjk >= 15:
                        r_iter, r_info = model.transcribe(chunk, **{**win_kwargs, "language": "zh"})
                        r_segs = list(r_iter)
                        r_cjk = sum(len(FOREIGN_SCRIPT_RE.findall(str(getattr(s, "text", "") or ""))) for s in r_segs)
                        if r_cjk < w_cjk:
                            w_segs, w_info, w_cjk = r_segs, r_info, r_cjk
                    total_raw_cjk += w_cjk
                    _, _, chunk_raw = _segs_to_raw_cues(w_segs, w_info)
                    for a_ms, b_ms, txt, nsp in chunk_raw:
                        if a_ms >= chunk_ms:
                            continue
                        b_clamped = min(b_ms, chunk_ms + 250)
                        if b_clamped > a_ms:
                            all_raw.append((a_ms + off_ms, b_clamped + off_ms, txt, nsp))
                l_name_out = LANG_MAP.get(detected_lang, detected_lang[:24].capitalize() or "Unknown")
                return detected_lang, l_name_out, all_raw, total_raw_cjk

            dur_ms = int(round(len(audio_pcm) / 16.0))
            if args.vad_windowed:
                lang_code, lang_name, raw_cues, raw_cjk_chars = _transcribe_vad_windowed(audio_pcm)
                cues = sanitize_cues(raw_cues)
                if cues and dur_ms > 120:
                    cues = [(st, min(en, dur_ms), txt) for st, en, txt in cues if st < dur_ms and min(en, dur_ms) > st]
            else:
                segments_iter, info = model.transcribe(audio_pcm, **transcribe_kwargs)
                seg_list = list(segments_iter)
                lang_code, lang_name, raw_cues = _segs_to_raw_cues(seg_list, info)
                cues = sanitize_cues(raw_cues)

                # Retry once with explicit Chinese hint + temperature fallback when task='translate' leaks heavy CJK.
                raw_cjk_chars = sum(len(FOREIGN_SCRIPT_RE.findall(str(getattr(s, "text", "") or ""))) for s in seg_list)
                if whisper_task == "translate" and raw_cjk_chars >= 15 and (not cues or len(cues) < len(raw_cues) * 0.75):
                    retry_kwargs = {
                        **transcribe_kwargs,
                        "language": "zh",
                        "temperature": (0.0, 0.2, 0.4),
                    }
                    r_iter, r_info = model.transcribe(audio_pcm, **retry_kwargs)
                    r_segs = list(r_iter)
                    r_lang_code, r_lang_name, r_raw = _segs_to_raw_cues(r_segs, r_info)
                    r_cues = sanitize_cues(r_raw)
                    if len(r_cues) > len(cues):
                        lang_code, lang_name, raw_cues, cues = r_lang_code, r_lang_name, r_raw, r_cues
                        print(f"[RETRY_ZH] {doc_id} recovered cues={len(cues)} (raw_cjk={raw_cjk_chars})")

            if not cues:
                if confirm_empty_path is not None:
                    with confirm_empty_lock:
                        confirm_empty_path.parent.mkdir(parents=True, exist_ok=True)
                        with confirm_empty_path.open("a", encoding="utf-8") as ef:
                            ef.write(f"{doc_id}\n")
                if claimed_here:
                    release_r2_episode(args.r2_admin_base, token, doc_id, worker_id)
                print(f"[EMPTY] {doc_id} (drama {d_idx}/{total_dramas_queued})")
                return False

            if doc_id in min_cues_map and len(cues) <= min_cues_map[doc_id]:
                if claimed_here:
                    release_r2_episode(args.r2_admin_base, token, doc_id, worker_id)
                print(f"[KEEP_EXISTING] {doc_id} new_cues={len(cues)} existing={min_cues_map[doc_id]}")
                return True

            vtt = format_webvtt(lang_name, cues)
            vtt_bytes = vtt.encode("utf-8")
            if len(vtt_bytes) > MAX_VTT_BYTES:
                if claimed_here:
                    release_r2_episode(args.r2_admin_base, token, doc_id, worker_id)
                print(f"[SKIP_SIZE] {doc_id} {len(vtt_bytes)} bytes")
                return False

            vid_part, ep_part = doc_id.split("_", 1)
            out_path = out_dir / f"{vid_part}_ep{ep_part}_en.vtt"
            out_path.write_bytes(vtt_bytes)
            known_ids.add(doc_id)
            dirty_series_ids.add(int(vid_part))
            done_count += 1
            done_since_pack += 1
            dt = time.time() - ep_t0
            cjk_count = sum(len(CJK_RE.findall(t)) for _, _, t in cues)
            cjk_note = f" cjk={cjk_count}" if cjk_count > 0 else ""
            print(
                f"[OK] {doc_id} cues={len(cues)} lang={lang_name} "
                f"bytes={len(vtt_bytes)} time={dt:.2f}s{cjk_note} done={done_count} skipped={skipped_count}"
            )

            def _handle_batch_upload_result(res: dict):
                for fid in (res.get("failed_ids") or []):
                    known_ids.discard(fid)
                    session_failed_ids.add(fid)
                    if "_" in fid:
                        fvid, fep = fid.split("_", 1)
                        fpath = out_dir / f"{fvid}_ep{fep}_en.vtt"
                        try:
                            if fpath.is_file():
                                fpath.unlink()
                        except Exception:
                            pass

            if args.upload_r2:
                pending_uploads.append({"docId": doc_id, "vtt": vtt, "claimedHere": claimed_here})
                now_up = time.time()
                if len(pending_uploads) >= BATCH_UPLOAD_SIZE or (now_up - last_batch_upload_at >= 60.0):
                    res = upload_vtt_batch_tolerant(args.r2_admin_base, token, pending_uploads, worker_id)
                    _handle_batch_upload_result(res)
                    print(f"[R2_BATCH] {res}")
                    last_batch_upload_at = now_up

            need_count_pack = args.pack_every > 0 and done_count % args.pack_every == 0
            need_time_pack = (
                done_since_pack > 0
                and args.pack_interval_sec > 0
                and (time.time() - last_pack_at) >= args.pack_interval_sec
            )
            if need_count_pack or need_time_pack:
                if args.upload_r2 and pending_uploads:
                    res = upload_vtt_batch_tolerant(args.r2_admin_base, token, pending_uploads, worker_id)
                    _handle_batch_upload_result(res)
                    print(f"[R2_BATCH] {res}")
                    last_batch_upload_at = time.time()
                build_and_upload_pack(
                    out_dir, pack_dir, args.upload_r2, args.r2_admin_base, args.r2_public_base, token,
                    uploaded_series_hashes=uploaded_series_hashes,
                    dirty_series_ids=dirty_series_ids,
                    skip_global_sync=skip_global_sync if args.upload_r2 else False,
                )
                done_since_pack = 0
                last_pack_at = time.time()
            return True
        except Exception as exc:
            error_count += 1
            session_failed_ids.add(doc_id)
            if claimed_here:
                release_r2_episode(args.r2_admin_base, token, doc_id, worker_id)
            print(f"[ERR] {doc_id}: {exc}")
            return False

    prefetch_pool = ThreadPoolExecutor(max_workers=1)
    pending_prefetch = None

    def _release_pending_prefetch(wait_timeout: float = 2.0):
        nonlocal pending_prefetch
        if pending_prefetch is None:
            return
        p_doc_id, _p_vid, _p_d_idx, _p_total_eps, fut = pending_prefetch
        pending_prefetch = None

        def _cleanup():
            try:
                st, _rsn, _pcm, p_claimed, _t0 = fut.result(timeout=70)
                if st == "ok" and p_claimed:
                    release_r2_episode(args.r2_admin_base, token, p_doc_id, worker_id)
            except Exception:
                pass

        if fut.done():
            _cleanup()
        else:
            t_clean = threading.Thread(target=_cleanup, daemon=True)
            t_clean.start()
            t_clean.join(timeout=wait_timeout)

    stuck_prefetch_fut = None

    def _await_prefetch(item, timeout: float = 120.0):
        nonlocal stuck_prefetch_fut
        p_doc_id, _p_vid, _p_d_idx, _p_total_eps, p_fut = item
        try:
            res = p_fut.result(timeout=timeout)
            if stuck_prefetch_fut is p_fut:
                stuck_prefetch_fut = None
            return res
        except Exception as exc:
            if not p_fut.done():
                stuck_prefetch_fut = p_fut

                def _release_late_claim(done_fut, late_doc_id=p_doc_id):
                    try:
                        st, _rsn, _pcm, p_claimed, _t0 = done_fut.result()
                        if st == "ok" and p_claimed:
                            release_r2_episode(args.r2_admin_base, token, late_doc_id, worker_id)
                    except Exception:
                        pass

                p_fut.add_done_callback(_release_late_claim)
            return ("error", f"prefetch timeout/err: {exc}", None, False, time.time())

    def _handle_prepared(d_idx: int, vid: int, ep_total: int, doc_id: str, prep) -> Tuple[bool, bool]:
        """Process one prepared episode; returns (succeeded, should_skip_drama)."""
        nonlocal skipped_count, error_count
        st, reason, audio_pcm, claimed_here, ep_t0 = prep
        if st == "skip":
            if reason == "exists":
                known_ids.add(doc_id)
            elif reason == "busy":
                print(f"[CLAIM_SKIP] {doc_id} busy on another worker")
            skipped_count += 1
            return (False, False)
        if st == "unavail":
            error_count += 1
            session_failed_ids.add(doc_id)
            return (False, ep_total > 2)
        if st == "cooldown":
            error_count += 1
            return (False, False)
        if st != "ok" or audio_pcm is None:
            error_count += 1
            session_failed_ids.add(doc_id)
            print(f"[ERR] {doc_id}: {reason}")
            is_cdn_stall = "timed out" in reason.lower() or "http" in reason.lower() or "connection" in reason.lower()
            return (False, bool(is_cdn_stall and ep_total > 2))
        ok = _run_transcribe(doc_id, d_idx, audio_pcm, ep_t0, claimed_here)
        return (ok, False)

    try:
        for d_idx, drama in enumerate(
            iter_prioritized_dramas(dramas, known_ids, args, base, pack_dir, token, stop_probe_event),
            start=1,
        ):
            if shutdown_event.is_set() or (max_duration_sec > 0 and (time.time() - started_at) >= max_duration_sec):
                raise StopIteration
            vid = drama["id"]
            if worker_count == 1 and args.upload_r2 and not args.force and (time.time() - last_r2_refresh_at >= 180.0):
                try:
                    known_ids.update(fetch_existing_r2_ids(args.r2_admin_base, token))
                    last_r2_refresh_at = time.time()
                except Exception:
                    pass
            ep_count = drama["episode_count"]
            ep_list = drama.get("ep_nums") or list(range(1, ep_count + 1))
            if args.max_eps_per_drama > 0:
                ep_list = ep_list[: args.max_eps_per_drama]
            drama_unavail = 0
            drama_succeeded = 0
            skip_drama = False
            for ep_num in ep_list:
                if skip_drama:
                    break
                if shutdown_event.is_set() or (max_duration_sec > 0 and (time.time() - started_at) >= max_duration_sec):
                    raise StopIteration
                if args.max_episodes > 0 and (done_count + (1 if pending_prefetch is not None else 0)) >= args.max_episodes:
                    if pending_prefetch is not None and done_count < args.max_episodes:
                        p_doc_id, p_vid, p_d_idx, p_total_eps, p_fut = pending_prefetch
                        pending_prefetch = None
                        prep_res = _await_prefetch((p_doc_id, p_vid, p_d_idx, p_total_eps, p_fut), timeout=120)
                        _handle_prepared(p_d_idx, p_vid, p_total_eps, p_doc_id, prep_res)
                    if done_count >= args.max_episodes:
                        raise StopIteration
                doc_id = f"{vid}_{ep_num}"
                if doc_id in session_failed_ids or (not args.force and doc_id in known_ids):
                    skipped_count += 1
                    continue

                if drama_unavail >= 1 and drama_succeeded == 0 and pending_prefetch is not None:
                    p_doc_id, p_vid, p_d_idx, p_total_eps, p_fut = pending_prefetch
                    pending_prefetch = None
                    prep_res = _await_prefetch((p_doc_id, p_vid, p_d_idx, p_total_eps, p_fut), timeout=120)
                    ok, maybe_unavail = _handle_prepared(p_d_idx, p_vid, p_total_eps, p_doc_id, prep_res)
                    if ok:
                        if p_vid == vid:
                            drama_succeeded += 1
                            drama_unavail = 0
                    elif maybe_unavail and p_vid == vid and drama_succeeded == 0:
                        drama_unavail += 1
                        if drama_unavail >= 2:
                            print(f"[SKIP_DRAMA] {vid} unavailable after {drama_unavail} consecutive episodes")
                            skip_drama = True
                            break

                prev_prefetch = pending_prefetch
                # Avoid piling futures onto the 1-worker pool if an earlier prefetch is still stuck.
                if stuck_prefetch_fut is not None and not stuck_prefetch_fut.done():
                    pending_prefetch = None
                    if prev_prefetch is not None:
                        p_doc_id, p_vid, p_d_idx, p_total_eps, p_fut = prev_prefetch
                        prep_res = _await_prefetch((p_doc_id, p_vid, p_d_idx, p_total_eps, p_fut), timeout=120)
                        _handle_prepared(p_d_idx, p_vid, p_total_eps, p_doc_id, prep_res)
                    prep_res = _prepare_episode_audio(
                        base,
                        vid,
                        ep_num,
                        doc_id,
                        args.upload_r2,
                        args.force,
                        args.no_claim_r2,
                        args.r2_admin_base,
                        token,
                        worker_id,
                    )
                    ok, maybe_unavail = _handle_prepared(d_idx, vid, len(ep_list), doc_id, prep_res)
                    if ok:
                        drama_succeeded += 1
                        drama_unavail = 0
                    elif maybe_unavail and drama_succeeded == 0:
                        drama_unavail += 1
                        if drama_unavail >= 2:
                            print(f"[SKIP_DRAMA] {vid} unavailable after {drama_unavail} consecutive episodes")
                            skip_drama = True
                    continue

                stuck_prefetch_fut = None
                pending_prefetch = (
                    doc_id,
                    vid,
                    d_idx,
                    len(ep_list),
                    prefetch_pool.submit(
                        _prepare_episode_audio,
                        base,
                        vid,
                        ep_num,
                        doc_id,
                        args.upload_r2,
                        args.force,
                        args.no_claim_r2,
                        args.r2_admin_base,
                        token,
                        worker_id,
                    ),
                )
                if prev_prefetch is None:
                    continue

                p_doc_id, p_vid, p_d_idx, p_total_eps, p_fut = prev_prefetch
                prep_res = _await_prefetch((p_doc_id, p_vid, p_d_idx, p_total_eps, p_fut), timeout=120)
                ok, maybe_unavail = _handle_prepared(p_d_idx, p_vid, p_total_eps, p_doc_id, prep_res)
                if ok:
                    if p_vid == vid:
                        drama_succeeded += 1
                        drama_unavail = 0
                elif maybe_unavail and p_vid == vid and drama_succeeded == 0:
                    drama_unavail += 1
                    if drama_unavail >= 2:
                        print(f"[SKIP_DRAMA] {vid} unavailable after {drama_unavail} consecutive episodes")
                        _release_pending_prefetch()
                        skip_drama = True

        if pending_prefetch is not None:
            if not shutdown_event.is_set() and (args.max_episodes <= 0 or done_count < args.max_episodes) and (
                max_duration_sec <= 0 or (time.time() - started_at) < max_duration_sec
            ):
                p_doc_id, p_vid, p_d_idx, p_total_eps, p_fut = pending_prefetch
                pending_prefetch = None
                prep_res = _await_prefetch((p_doc_id, p_vid, p_d_idx, p_total_eps, p_fut), timeout=120)
                _handle_prepared(p_d_idx, p_vid, p_total_eps, p_doc_id, prep_res)
            else:
                _release_pending_prefetch()
    except StopIteration:
        _release_pending_prefetch()
    finally:
        _release_pending_prefetch()
        prefetch_pool.shutdown(wait=False, cancel_futures=True)
        stop_probe_event.set()
        if args.upload_r2 and pending_uploads:
            res = upload_vtt_batch_tolerant(args.r2_admin_base, token, pending_uploads, worker_id)
            for fid in (res.get("failed_ids") or []):
                known_ids.discard(fid)
                session_failed_ids.add(fid)
                if "_" in fid:
                    fvid, fep = fid.split("_", 1)
                    fpath = out_dir / f"{fvid}_ep{fep}_en.vtt"
                    try:
                        if fpath.is_file():
                            fpath.unlink()
                    except Exception:
                        pass
            print(f"[R2_BATCH_FINAL] {res}")
        if done_since_pack > 0 or dirty_series_ids or (not args.upload_r2 and done_count > 0 and list(out_dir.glob("*.vtt"))):
            try:
                build_and_upload_pack(
                    out_dir, pack_dir, args.upload_r2, args.r2_admin_base, args.r2_public_base, token,
                    uploaded_series_hashes=uploaded_series_hashes,
                    dirty_series_ids=dirty_series_ids if args.upload_r2 else None,
                    skip_global_sync=skip_global_sync if args.upload_r2 else False,
                )
            except Exception as exc:
                print(f"[ERR] pack build/upload failed: {exc}")

    elapsed = time.time() - started_at
    print(f"[DONE] done={done_count} skipped={skipped_count} errors={error_count} elapsed={elapsed:.1f}s")


if __name__ == "__main__":
    main()
