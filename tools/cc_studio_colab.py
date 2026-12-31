#!/usr/bin/env python3
"""
Interactive Google Colab / Jupyter Studio UI for AuraStream Open-Source GPU CC Generation.

Zero emojis. Never stores, logs, or prints any secret token values.
This App Created by AAA. All rights reserved.
"""

from __future__ import annotations

import html
import json
import os
import re
import signal
import subprocess
import sys
import threading
import time
import urllib.request
from pathlib import Path
from typing import Optional

PUBLIC_R2_BASE = "https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev"
USER_AGENT = "AuraStream-ColabStudio/0.1.304"

OK_LINE_RE = re.compile(
    r"\[OK\]\s+(\S+)\s+cues=(\d+)\s+lang=([^\s]+)\s+bytes=(\d+)\s+time=([0-9.]+)s.*done=(\d+)\s+skipped=(\d+)"
)
INIT_SKIP_RE = re.compile(r"\[INIT\]\s+existing_r2=(\d+)\s+total_skip=(\d+)")
PROBE_LINE_RE = re.compile(r"\[PROBE\]\s+scanned=(\d+)/(\d+)\s+no_en=(\d+)\s+has_en=(\d+)")
DONE_SUMMARY_RE = re.compile(r"\[DONE\]\s+done=(\d+)\s+skipped=(\d+)\s+errors=(\d+)")


def _http_get_text(url: str, timeout: int = 12) -> Optional[str]:
    try:
        req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return resp.read().decode("utf-8", errors="replace")
    except Exception:
        return None


def _detect_gpu_label() -> str:
    try:
        out = subprocess.check_output(
            ["nvidia-smi", "--query-gpu=name,memory.total", "--format=csv,noheader"],
            text=True,
            timeout=5,
        ).strip()
        return out or "NVIDIA GPU Ready"
    except Exception:
        return "CPU Mode (Switch Colab Runtime to T4 GPU for best speed)"


def _resolve_colab_secret(name: str) -> str:
    val = os.environ.get(name, "").strip()
    if val:
        return val
    try:
        from google.colab import userdata

        val = (userdata.get(name) or "").strip()
        if val:
            return val
    except Exception:
        pass
    try:
        from kaggle_secrets import UserSecretsClient

        return (UserSecretsClient().get_secret(name) or "").strip()
    except Exception:
        return ""


def _fetch_r2_stats() -> dict:
    ts = int(time.time())
    manifest_raw = _http_get_text(f"{PUBLIC_R2_BASE}/cc/manifest.json?t={ts}")
    index_raw = _http_get_text(f"{PUBLIC_R2_BASE}/cc/index.json?t={ts}")
    stats = {
        "series": 0,
        "episodes": 0,
        "index_episodes": 0,
        "pack_kb": 0.0,
        "updated": "Not synced yet",
        "drift": False,
    }
    if manifest_raw:
        try:
            m = json.loads(manifest_raw)
            stats["series"] = int(m.get("totalSeries") or len(m.get("series") or {}))
            stats["episodes"] = int(m.get("totalEpisodes") or 0)
            stats["updated"] = str(m.get("updatedAt") or stats["updated"])
        except Exception:
            pass
    if index_raw:
        try:
            idx = json.loads(index_raw)
            idx_eps = int(idx.get("totalEpisodes") or len(idx.get("ids") or []))
            stats["index_episodes"] = idx_eps
            if stats["episodes"] == 0:
                stats["episodes"] = idx_eps
            elif idx_eps > 0 and idx_eps != stats["episodes"]:
                stats["drift"] = True
            stats["pack_kb"] = round(int(idx.get("packBytes") or 0) / 1024.0, 1)
            if stats["updated"] == "Not synced yet":
                stats["updated"] = str(idx.get("updatedAt") or stats["updated"])
        except Exception:
            pass
    return stats


def launch_studio(
    repo_dir: str = "/content/AuraStream",
    default_out_dir: str = "/content/aurastream_cc/out_vtt",
    default_pack_dir: str = "/content/aurastream_cc/out_packs",
    auto_start: bool = False,
) -> None:
    """Render the interactive AuraStream CC Studio control panel inside Colab / Jupyter."""
    try:
        import ipywidgets as widgets
        from IPython.display import display
    except ImportError as exc:
        raise RuntimeError("Install ipywidgets (`pip install -q ipywidgets`) to use AuraStream CC Studio.") from exc

    gpu_label = _detect_gpu_label()
    has_secret = bool(_resolve_colab_secret("CC_UPLOAD_TOKEN"))

    banner_html = widgets.HTML(
        f"""
        <div style="background:linear-gradient(135deg,#0B1120 0%,#111C33 100%);
                    border:1px solid #24324D;border-radius:14px;padding:16px 20px;
                    color:#F1F5F9;font-family:system-ui,-apple-system,sans-serif;margin-bottom:10px;">
          <div style="display:flex;justify-content:space-between;align-items:center;flex-wrap:wrap;gap:10px;">
            <div>
              <div style="font-size:19px;font-weight:700;letter-spacing:0.2px;color:#FFFFFF;">
                AuraStream Open-Source CC Studio
              </div>
              <div style="font-size:12px;color:#94A3B8;margin-top:3px;">
                Cloudflare R2 Series DB + Offline ZIP Pack Pipeline · This App Created by AAA. All rights reserved.
              </div>
            </div>
            <div style="display:flex;gap:8px;flex-wrap:wrap;">
              <span style="background:#16243D;border:1px solid #2E4A7A;color:#38BDF8;padding:4px 10px;border-radius:999px;font-size:11px;font-weight:600;">
                {html.escape(gpu_label)}
              </span>
              <span style="background:#132A23;border:1px solid #225444;color:#34D399;padding:4px 10px;border-radius:999px;font-size:11px;font-weight:600;">
                R2 Secret: {"Connected" if has_secret else "Missing"}
              </span>
            </div>
          </div>
        </div>
        """
    )

    stats_html = widgets.HTML()
    live_metrics_html = widgets.HTML(
        value="<div style='background:#0E1525;border:1px solid #1E293B;border-radius:10px;padding:10px 14px;color:#CBD5E1;font-family:monospace;font-size:12px;'>Ready. Click Start / Resume GPU Studio to begin generating English WebVTT tracks.</div>"
    )

    has_gpu = "CPU Mode" not in gpu_label
    mode_dd = widgets.Dropdown(
        options=[
            ("Large-v3 Translate (Best on GPU)", "large-v3-translate"),
            ("Medium Translate (Fastest on CPU / Good GPU)", "medium-translate"),
            ("Large-v3 + NLLB-1.3B (2-Stage)", "large-v3-nllb"),
            ("Turbo + NLLB-1.3B (Fastest 2-Stage)", "turbo-nllb"),
        ],
        value="large-v3-translate" if has_gpu else "medium-translate",
        description="Engine:",
        style={"description_width": "120px"},
        layout=widgets.Layout(width="420px"),
    )
    priority_dd = widgets.Dropdown(
        options=[
            ("1st: Missing EN Sub -> Then All (Recommended)", "missing-first"),
            ("Only Dramas Without EN Sub", "missing-only"),
            ("All by Popularity (Hot Desc)", "hot-all"),
        ],
        value="missing-first",
        description="Priority:",
        style={"description_width": "120px"},
        layout=widgets.Layout(width="420px"),
    )
    out_dir_in = widgets.Text(
        value=default_out_dir,
        description="VTT Dir:",
        style={"description_width": "120px"},
        layout=widgets.Layout(width="420px"),
    )
    pack_dir_in = widgets.Text(
        value=default_pack_dir,
        description="Pack Dir:",
        style={"description_width": "120px"},
        layout=widgets.Layout(width="420px"),
    )
    series_id_in = widgets.Text(
        value="",
        placeholder="Optional drama IDs e.g. 12,2833",
        description="Series ID(s):",
        style={"description_width": "120px"},
        layout=widgets.Layout(width="420px"),
    )
    max_episodes_in = widgets.IntText(
        value=0,
        description="Max Episodes:",
        style={"description_width": "120px"},
        layout=widgets.Layout(width="205px"),
    )
    max_eps_drama_in = widgets.IntText(
        value=0,
        description="Eps/Drama:",
        style={"description_width": "100px"},
        layout=widgets.Layout(width="205px"),
    )
    start_rank_in = widgets.IntText(
        value=0,
        description="Start Rank:",
        style={"description_width": "120px"},
        layout=widgets.Layout(width="205px"),
    )
    pack_every_in = widgets.IntText(
        value=10 if "CPU Mode" in gpu_label else 25,
        description="Pack Every:",
        style={"description_width": "100px"},
        layout=widgets.Layout(width="205px"),
    )
    worker_index_in = widgets.IntText(
        value=0,
        description="Worker #:",
        style={"description_width": "120px"},
        layout=widgets.Layout(width="205px"),
    )
    worker_count_in = widgets.IntText(
        value=1,
        description="Workers:",
        style={"description_width": "100px"},
        layout=widgets.Layout(width="205px"),
    )
    pack_interval_in = widgets.IntText(
        value=600,
        description="Pack Secs:",
        style={"description_width": "100px"},
        layout=widgets.Layout(width="205px"),
    )
    upload_r2_chk = widgets.Checkbox(
        value=has_secret,
        description="Auto-upload VTTs, Series JSON, Manifest & ZIP to Cloudflare R2",
        indent=False,
    )
    keepalive_chk = widgets.Checkbox(
        value=True,
        description="Auto-keepalive Jupyter widget comms (reduces Colab idle disconnects)",
        indent=False,
    )
    token_in = widgets.Password(
        value="",
        placeholder="Using Colab Secret CC_UPLOAD_TOKEN" if has_secret else "Paste CC_UPLOAD_TOKEN here",
        description="Upload Token:",
        style={"description_width": "120px"},
        layout=widgets.Layout(width="420px"),
    )

    btn_start = widgets.Button(description="Start / Resume GPU Studio", button_style="success", layout=widgets.Layout(width="220px", height="38px"))
    btn_stop = widgets.Button(description="Stop & Flush to R2", button_style="danger", disabled=True, layout=widgets.Layout(width="170px", height="38px"))
    btn_sync = widgets.Button(description="Sync Series DB & ZIP", button_style="info", layout=widgets.Layout(width="180px", height="38px"))
    btn_refresh = widgets.Button(description="Refresh Stats & Logs", button_style="", layout=widgets.Layout(width="170px", height="38px"))

    inspect_id_in = widgets.Text(
        value="2833_1",
        description="Episode ID:",
        style={"description_width": "100px"},
        layout=widgets.Layout(width="220px"),
    )
    btn_inspect = widgets.Button(description="Inspect Live R2 VTT", button_style="primary", layout=widgets.Layout(width="170px"))
    inspect_out = widgets.HTML()

    log_area = widgets.HTML(
        value="<pre style='background:#050811;color:#94A3B8;padding:12px;border-radius:10px;border:1px solid #1E293B;height:280px;overflow-y:auto;font-size:11.5px;line-height:1.45;'>Studio console idle.</pre>"
    )

    state_lock = threading.Lock()
    state = {
        "proc": None,
        "starting": False,
        "lines": [],
        "done": 0,
        "skipped": 0,
        "total_sec": 0.0,
        "last_ep": "-",
        "probe_summary": "-",
        "status": "IDLE",
    }

    def on_token_change(change) -> None:
        if str(change.get("new") or "").strip():
            upload_r2_chk.value = True

    token_in.observe(on_token_change, names="value")

    def _apply_stats_html(markup: str) -> None:
        stats_html.value = markup

    def render_stats() -> None:
        st = _fetch_r2_stats()
        drift_badge = (
            f" &nbsp;<span style='color:#FBBF24;'>(index={st['index_episodes']})</span>"
            if st.get("drift")
            else ""
        )
        markup = f"""
        <div style="display:flex;gap:10px;flex-wrap:wrap;margin-bottom:10px;font-family:system-ui,-apple-system,sans-serif;">
          <div style="flex:1;min-width:140px;background:#0F172A;border:1px solid #1E293B;border-radius:10px;padding:10px 14px;">
            <div style="font-size:11px;color:#94A3B8;">Series Covered</div>
            <div style="font-size:20px;font-weight:700;color:#F8FAFC;">{st['series']}</div>
          </div>
          <div style="flex:1;min-width:140px;background:#0F172A;border:1px solid #1E293B;border-radius:10px;padding:10px 14px;">
            <div style="font-size:11px;color:#94A3B8;">Episodes in R2</div>
            <div style="font-size:20px;font-weight:700;color:#38BDF8;">{st['episodes']}{drift_badge}</div>
          </div>
          <div style="flex:1;min-width:140px;background:#0F172A;border:1px solid #1E293B;border-radius:10px;padding:10px 14px;">
            <div style="font-size:11px;color:#94A3B8;">Offline ZIP Pack</div>
            <div style="font-size:20px;font-weight:700;color:#34D399;">{st['pack_kb']} KB</div>
          </div>
          <div style="flex:2;min-width:220px;background:#0F172A;border:1px solid #1E293B;border-radius:10px;padding:10px 14px;">
            <div style="font-size:11px;color:#94A3B8;">R2 CDN Endpoints (Updated {html.escape(st['updated'])})</div>
            <div style="font-size:11.5px;margin-top:4px;">
              <a href="{PUBLIC_R2_BASE}/cc/manifest.json" target="_blank" style="color:#38BDF8;text-decoration:none;">manifest.json</a>
              &nbsp;|&nbsp;
              <a href="{PUBLIC_R2_BASE}/cc/packs/aurastream-cc-pack-all.zip" target="_blank" style="color:#34D399;text-decoration:none;">aurastream-cc-pack-all.zip</a>
            </div>
          </div>
        </div>
        """
        loop = main_loop_ref[0]
        if loop is not None and not loop.is_closed():
            try:
                loop.call_soon_threadsafe(_apply_stats_html, markup)
                return
            except Exception:
                pass
        _apply_stats_html(markup)

    def schedule_ui_refresh(
        include_stats: bool = False,
        force_emit: bool = False,
        stop_disabled: Optional[bool] = None,
        stop_desc: Optional[str] = None,
    ) -> None:
        # Colab drops ipywidget comms emitted from secondary Python threads lacking parent_header;
        # schedule on IPython/Tornado main loop when present, while also supporting Refresh click.
        def _ui_tick() -> None:
            if stop_disabled is not None:
                btn_stop.disabled = stop_disabled
            if stop_desc is not None:
                btn_stop.description = stop_desc
            render_console(force_emit=force_emit)

        try:
            loop = main_loop_ref[0]
            if loop is not None and not loop.is_closed():
                loop.call_soon_threadsafe(_ui_tick)
                if include_stats:
                    loop.call_soon_threadsafe(render_stats_async)
                return
        except Exception:
            pass
        _ui_tick()
        if include_stats:
            render_stats_async()

    try:
        import asyncio

        main_loop_ref = [asyncio.get_running_loop()]
    except Exception:
        main_loop_ref = [None]

    refresh_seq = [0]

    def render_console(force_emit: bool = False) -> None:
        with state_lock:
            done = state["done"]
            avg_s = (state["total_sec"] / done) if done > 0 else 0.0
            rate = (3600.0 / avg_s) if avg_s > 0 else 0.0
            status_val = state["status"]
            skipped_val = state["skipped"]
            last_ep_val = state["last_ep"]
            probe_val = state["probe_summary"]
            lines_tail = list(state["lines"][-120:])
        if force_emit:
            refresh_seq[0] += 1
        nonce_tag = f"<!-- r:{refresh_seq[0]} -->"
        live_metrics_html.value = (
            "<div style='background:#0E1525;border:1px solid #1E293B;border-radius:10px;padding:10px 14px;"
            "color:#E2E8F0;font-family:monospace;font-size:12px;'>"
            f"State: <b>{html.escape(status_val)}</b> &nbsp;|&nbsp; "
            f"Done: <b>{done}</b> &nbsp;|&nbsp; Skipped: <b>{skipped_val}</b> &nbsp;|&nbsp; "
            f"Sub Scan: <b>{html.escape(probe_val)}</b> &nbsp;|&nbsp; "
            f"Last: <b>{html.escape(last_ep_val)}</b> &nbsp;|&nbsp; "
            f"Avg: <b>{avg_s:.1f}s/ep</b> (~<b>{rate:.0f} eps/hr</b>)"
            f"</div>{nonce_tag}"
        )
        escaped = "\n".join(html.escape(ln) for ln in lines_tail)
        log_area.value = (
            "<pre style='background:#050811;color:#CBD5E1;padding:12px;border-radius:10px;"
            "border:1px solid #1E293B;height:280px;overflow-y:auto;font-size:11.5px;line-height:1.45;'>"
            f"{escaped}</pre>{nonce_tag}"
        )

    def render_stats_async() -> None:
        threading.Thread(target=render_stats, daemon=True).start()

    def spawn_runner(extra_flags: list) -> None:
        with state_lock:
            if state["starting"] or (state["proc"] is not None and state["proc"].poll() is None):
                state["lines"].append("[STUDIO] A job is already running or starting. Click Stop & Flush first.")
                render_needed = True
            else:
                state["starting"] = True
                render_needed = False
        if render_needed:
            render_console()
            return

        pid_file = Path(pack_dir_in.value.strip() or default_pack_dir) / "studio_runner.pid"
        try:
            script_path = Path(repo_dir) / "scripts" / "cc_batch_generator.py"
            if not script_path.is_file():
                with state_lock:
                    state["lines"].append(f"[STUDIO_ERR] Script not found: {script_path}")
                render_console()
                return

            w_idx = int(worker_index_in.value or 0)
            w_cnt = max(1, int(worker_count_in.value or 1))
            if w_idx < 0 or w_idx >= w_cnt:
                with state_lock:
                    state["lines"].append(f"[STUDIO_ERR] Invalid Worker # ({w_idx}) for Workers ({w_cnt}); must be 0..{w_cnt - 1}.")
                render_console()
                return

            os.makedirs(out_dir_in.value.strip() or default_out_dir, exist_ok=True)
            os.makedirs(pack_dir_in.value.strip() or default_pack_dir, exist_ok=True)

            env = dict(os.environ)
            env["PYTHONUNBUFFERED"] = "1"
            tok = token_in.value.strip() or _resolve_colab_secret("CC_UPLOAD_TOKEN")
            want_upload = bool(upload_r2_chk.value or "--sync-series-only" in extra_flags)
            if want_upload:
                if not tok:
                    with state_lock:
                        state["lines"].append("[STUDIO_ERR] CC_UPLOAD_TOKEN missing. Add it in Colab Secrets or the Upload Token box.")
                    render_console()
                    return
                env["CC_UPLOAD_TOKEN"] = tok

            cmd = [
                sys.executable,
                "-u",
                str(script_path),
                "--device",
                "auto" if "CPU" not in gpu_label else "cpu",
                "--mode",
                str(mode_dd.value),
                "--priority-mode",
                str(priority_dd.value),
                "--probe-workers",
                "2" if "CPU Mode" in gpu_label else "3",
                "--out-dir",
                out_dir_in.value.strip() or default_out_dir,
                "--pack-dir",
                pack_dir_in.value.strip() or default_pack_dir,
                "--pack-every",
                str(max(1, int(pack_every_in.value or 25))),
                "--max-episodes",
                str(max(0, int(max_episodes_in.value or 0))),
                "--max-eps-per-drama",
                str(max(0, int(max_eps_drama_in.value or 0))),
                "--start-rank",
                str(max(0, int(start_rank_in.value or 0))),
                "--worker-index",
                str(w_idx),
                "--worker-count",
                str(w_cnt),
                "--pack-interval-sec",
                str(max(0, int(pack_interval_in.value or 600))),
            ]
            if "--sync-series-only" not in extra_flags:
                cmd.append("--vad-windowed")
            if series_id_in.value.strip():
                cmd.extend(["--series-id", series_id_in.value.strip()])
            if want_upload and "--sync-series-only" not in extra_flags:
                cmd.append("--upload-r2")
            cmd.extend(extra_flags)

            # Stop only our prior recorded studio PID/PGID if it belongs to cc_batch_generator.py.
            if "--sync-series-only" not in extra_flags and pid_file.is_file():
                try:
                    old_pid = int(pid_file.read_text().strip())
                    cmdline_path = Path(f"/proc/{old_pid}/cmdline")
                    cmdline = cmdline_path.read_text(errors="ignore") if cmdline_path.is_file() else ""
                    if "cc_batch_generator.py" in cmdline:
                        os.killpg(old_pid, signal.SIGTERM)
                        for _ in range(10):
                            time.sleep(0.5)
                            os.killpg(old_pid, 0)
                        os.killpg(old_pid, signal.SIGKILL)
                except Exception:
                    pass
                try:
                    pid_file.unlink(missing_ok=True)
                except Exception:
                    pass

            with state_lock:
                state["lines"] = ["[STUDIO] Starting AuraStream GPU CC pipeline..."]
                state["done"] = 0
                state["skipped"] = 0
                state["total_sec"] = 0.0
                state["last_ep"] = "-"
                state["probe_summary"] = "-"
                state["status"] = "RUNNING"
            btn_stop.disabled = False
            btn_stop.description = "Stop & Flush to R2"
            render_console()

            proc = subprocess.Popen(
                cmd,
                env=env,
                stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT,
                text=True,
                encoding="utf-8",
                errors="replace",
                bufsize=1,
                start_new_session=True,
            )
            if "--sync-series-only" not in extra_flags:
                try:
                    pid_file.write_text(str(proc.pid))
                except Exception:
                    pass
            with state_lock:
                state["proc"] = proc
        finally:
            with state_lock:
                state["starting"] = False

        log_file_path = Path("/tmp/aurastream_studio.log")

        keepalive_stop = threading.Event()
        is_sync_only = "--sync-series-only" in extra_flags

        def reader() -> None:
            last_ui = 0.0
            try:
                assert proc.stdout is not None
                with log_file_path.open("w", encoding="utf-8", errors="replace") as lf:
                    for raw_line in proc.stdout:
                        line = raw_line.rstrip("\r\n")
                        lf.write(line + "\n")
                        lf.flush()
                        with state_lock:
                            state["lines"].append(line)
                            if len(state["lines"]) > 400:
                                state["lines"] = state["lines"][-400:]
                            m = OK_LINE_RE.search(line)
                            if m:
                                state["last_ep"] = f"{m.group(1)} ({m.group(2)} cues, {m.group(5)}s)"
                                state["done"] = int(m.group(6))
                                state["skipped"] = int(m.group(7))
                                state["total_sec"] += float(m.group(5))
                            else:
                                ms = INIT_SKIP_RE.search(line)
                                if ms:
                                    state["skipped"] = int(ms.group(2))
                                else:
                                    mp = PROBE_LINE_RE.search(line)
                                    if mp:
                                        state["probe_summary"] = f"{mp.group(1)}/{mp.group(2)} (noEN:{mp.group(3)} hasEN:{mp.group(4)})"
                                    else:
                                        md = DONE_SUMMARY_RE.search(line)
                                        if md:
                                            state["done"] = int(md.group(1))
                                            state["skipped"] = int(md.group(2))
                        now = time.time()
                        if now - last_ui >= 1.5 or "[PACK]" in line or "[DONE]" in line or "[ERR]" in line:
                            last_ui = now
                            schedule_ui_refresh(include_stats=("[PACK]" in line or "[DONE]" in line))
            finally:
                rc = proc.wait()
                keepalive_stop.set()
                if not is_sync_only:
                    try:
                        if pid_file.is_file() and pid_file.read_text().strip() == str(proc.pid):
                            pid_file.unlink(missing_ok=True)
                    except Exception:
                        pass
                with state_lock:
                    if state["proc"] is proc:
                        state["proc"] = None
                    state["status"] = "FINISHED" if rc == 0 else f"EXITED ({rc})"
                schedule_ui_refresh(include_stats=True, stop_disabled=True, stop_desc="Stop & Flush to R2")

        def keepalive_loop() -> None:
            while not keepalive_stop.wait(120):
                with state_lock:
                    running_here = state["proc"] is proc and proc.poll() is None
                if not running_here:
                    break
                if keepalive_chk.value:
                    schedule_ui_refresh(include_stats=False, force_emit=True)

        threading.Thread(target=reader, daemon=True).start()
        threading.Thread(target=keepalive_loop, daemon=True).start()

    btn_start.on_click(lambda _: spawn_runner([]))
    btn_sync.on_click(lambda _: spawn_runner(["--sync-series-only"]))

    def on_refresh(_btn) -> None:
        render_console(force_emit=True)
        render_stats_async()

    btn_refresh.on_click(on_refresh)

    def on_stop(_btn) -> None:
        with state_lock:
            proc = state["proc"]
            already_flushing = state["status"] == "FLUSHING"
        if proc is not None and proc.poll() is None:
            if already_flushing:
                with state_lock:
                    state["lines"].append("[STUDIO] Force killing stalled worker (SIGKILL)...")
                render_console()
                try:
                    os.killpg(os.getpgid(proc.pid), signal.SIGKILL)
                except Exception:
                    proc.kill()
                return
            btn_stop.description = "Force Kill (SIGKILL)"
            with state_lock:
                state["lines"].append("[STUDIO] Sending clean interrupt so pending uploads & ZIP pack flush to R2...")
                state["status"] = "FLUSHING"
            render_console()
            try:
                os.killpg(os.getpgid(proc.pid), signal.SIGINT)
            except Exception:
                proc.send_signal(signal.SIGINT)
        else:
            with state_lock:
                state["lines"].append("[STUDIO] No active job running.")
            render_console()

    btn_stop.on_click(on_stop)

    def on_inspect(_btn) -> None:
        doc_id = inspect_id_in.value.strip()
        if not re.match(r"^[1-9][0-9]{0,11}_[1-9][0-9]{0,4}$", doc_id):
            inspect_out.value = "<div style='color:#F87171;font-family:monospace;font-size:12px;'>Enter format videoId_epNum (e.g. 2833_1).</div>"
            return
        vtt = _http_get_text(f"{PUBLIC_R2_BASE}/cc/{doc_id}.vtt?t={int(time.time())}")
        if not vtt:
            inspect_out.value = f"<div style='color:#FBBF24;font-family:monospace;font-size:12px;'>cc/{html.escape(doc_id)}.vtt not found in R2 yet.</div>"
            return
        preview = "\n".join(vtt.splitlines()[:45])
        cue_count = len([ln for ln in vtt.splitlines() if "-->" in ln])
        inspect_out.value = (
            f"<div style='margin-top:6px;font-family:monospace;font-size:11.5px;color:#34D399;'>"
            f"Loaded cc/{html.escape(doc_id)}.vtt ({cue_count} cues, {len(vtt.encode('utf-8'))} bytes):</div>"
            f"<pre style='background:#050811;color:#E2E8F0;padding:10px;border-radius:8px;border:1px solid #1E293B;"
            f"max-height:220px;overflow-y:auto;font-size:11px;'>{html.escape(preview)}</pre>"
        )

    btn_inspect.on_click(on_inspect)

    _apply_stats_html(
        "<div style='background:#0F172A;border:1px solid #1E293B;border-radius:10px;padding:12px 16px;"
        "font-family:monospace;font-size:12.5px;color:#94A3B8;'>Loading Cloudflare R2 stats...</div>"
    )
    render_stats_async()

    controls_grid = widgets.VBox(
        [
            widgets.HBox([mode_dd, priority_dd], layout=widgets.Layout(gap="12px", flex_flow="row wrap")),
            widgets.HBox([series_id_in, out_dir_in], layout=widgets.Layout(gap="12px", flex_flow="row wrap")),
            widgets.HBox([pack_dir_in], layout=widgets.Layout(gap="12px", flex_flow="row wrap")),
            widgets.HBox(
                [max_episodes_in, max_eps_drama_in, start_rank_in, pack_every_in],
                layout=widgets.Layout(gap="8px", flex_flow="row wrap"),
            ),
            widgets.HBox(
                [worker_index_in, worker_count_in, pack_interval_in],
                layout=widgets.Layout(gap="8px", flex_flow="row wrap"),
            ),
            widgets.HBox([token_in, upload_r2_chk, keepalive_chk], layout=widgets.Layout(gap="14px", align_items="center", flex_flow="row wrap")),
            widgets.HBox([btn_start, btn_stop, btn_sync, btn_refresh], layout=widgets.Layout(gap="10px", margin="8px 0 4px 0", flex_flow="row wrap")),
        ],
        layout=widgets.Layout(padding="12px", border="1px solid #1E293B", border_radius="12px"),
    )
    inspector_box = widgets.VBox(
        [
            widgets.HBox([inspect_id_in, btn_inspect], layout=widgets.Layout(gap="10px", align_items="center")),
            inspect_out,
        ],
        layout=widgets.Layout(padding="10px 12px", border="1px solid #1E293B", border_radius="10px", margin="8px 0 0 0"),
    )

    display(banner_html, stats_html, controls_grid, live_metrics_html, log_area, inspector_box)
    if auto_start or os.environ.get("AURASTREAM_AUTO_START", "").strip() == "1":
        spawn_runner([])
