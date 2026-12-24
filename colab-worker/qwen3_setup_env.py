#!/usr/bin/env python3
"""
Bootstrap & warm-check launcher for the persistent Qwen3-TTS-12Hz-1.7B-Base daemon on Colab T4.
Expects /content/_qwen3_daemon.py and /content/taozi_prompt.pt uploaded beforehand.
"""

import json
import os
import socket
import subprocess
import sys
import time

SOCK_PATH = "/tmp/qwen3_tts_daemon.sock"
DAEMON_SCRIPT = "/content/_qwen3_daemon.py"
DAEMON_LOG = "/content/_qwen3_daemon.log"


def ping_daemon(timeout: float = 4.0):
    s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    s.settimeout(timeout)
    try:
        s.connect(SOCK_PATH)
        s.sendall(b'{"ping":true}\n')
        buf = b""
        while not buf.endswith(b"\n"):
            d = s.recv(4096)
            if not d:
                break
            buf += d
        return json.loads(buf.decode("utf-8"))
    finally:
        s.close()


def main():
    t0 = time.time()
    # 1) Fast path: daemon already alive on warm T4 -> 0s cold boot!
    if os.path.exists(SOCK_PATH):
        try:
            resp = ping_daemon(timeout=4.0)
            if resp.get("ok"):
                print("[Qwen3Setup] Reusing warm Qwen3-TTS daemon (0.0s cold boot)!", flush=True)
                metric = {
                    "requested": "qwen3_t4",
                    "effectiveMode": "qwen3_t4",
                    "model": "qwen3_tts",
                    "reused": True,
                    "elapsedSec": round(time.time() - t0, 2),
                }
                print(f"[ColabSetupMetric] {json.dumps(metric, ensure_ascii=False)}", flush=True)
                return
        except Exception:
            try:
                os.remove(SOCK_PATH)
            except OSError:
                pass

    # 2) Free VRAM if a CosyVoice2 vLLM daemon was running on the same T4
    subprocess.run(["pkill", "-f", "_vllm_daemon.py"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    if os.path.exists("/tmp/vllm_tts_daemon.sock"):
        try:
            os.remove("/tmp/vllm_tts_daemon.sock")
        except OSError:
            pass

    if not os.path.exists(DAEMON_SCRIPT):
        raise RuntimeError(f"Missing {DAEMON_SCRIPT} on Colab runtime")
    if not os.path.exists("/content/taozi_prompt.pt"):
        raise RuntimeError("Missing /content/taozi_prompt.pt on Colab runtime")

    # 3) Launch persistent daemon in a detached session (performs 44s 3-line cold boot once!)
    log_fp = open(DAEMON_LOG, "w", encoding="utf-8")
    proc = subprocess.Popen(
        [sys.executable, "-u", DAEMON_SCRIPT],
        start_new_session=True,
        stdin=subprocess.DEVNULL,
        stdout=log_fp,
        stderr=subprocess.STDOUT,
    )
    print(f"[Qwen3Setup] Booting persistent Qwen3-TTS 1.7B daemon (pid={proc.pid}, ~44s cold start)...", flush=True)

    last_log_ts = 0.0
    while time.time() - t0 < 300:
        if proc.poll() is not None:
            tail = open(DAEMON_LOG, "r", encoding="utf-8", errors="replace").read()[-1200:]
            raise RuntimeError(f"Qwen3 daemon exited early (rc={proc.returncode}):\n{tail}")
        if os.path.exists(SOCK_PATH):
            try:
                resp = ping_daemon(timeout=4.0)
                if resp.get("ok"):
                    el = round(time.time() - t0, 2)
                    print(f"[Qwen3Setup] Qwen3-TTS 1.7B daemon READY in {el:.2f}s!", flush=True)
                    metric = {
                        "requested": "qwen3_t4",
                        "effectiveMode": "qwen3_t4",
                        "model": "qwen3_tts",
                        "reused": False,
                        "elapsedSec": el,
                        "daemonBootSec": resp.get("boot_sec", el),
                    }
                    print(f"[ColabSetupMetric] {json.dumps(metric, ensure_ascii=False)}", flush=True)
                    return
            except Exception:
                pass
        if time.time() - last_log_ts >= 10.0:
            last_log_ts = time.time()
            print(f"[Qwen3Setup] Waiting for Qwen3-TTS daemon... ({time.time()-t0:.0f}s)", flush=True)
        time.sleep(1.5)

    tail = open(DAEMON_LOG, "r", encoding="utf-8", errors="replace").read()[-1200:]
    raise RuntimeError(f"Qwen3 daemon did not become ready within 300s:\n{tail}")


if __name__ == "__main__":
    main()
