#!/usr/bin/env python3
"""
Chapter-level TTS synthesis client talking to the persistent Qwen3-TTS-12Hz-1.7B-Base daemon.
Produces ch_out.ogg (-16 LUFS, 28kbps Opus) + ch_out.cues.json (exact sentence timestamps + model metadata).
"""

import hashlib
import json
import os
import re
import socket
import subprocess
import sys
import time

import numpy as np
import soundfile as sf

SOCK_PATH = "/tmp/qwen3_tts_daemon.sock"
DAEMON_SCRIPT = "/content/_qwen3_daemon.py"
DAEMON_LOG = "/content/_qwen3_daemon.log"

inp = json.load(open("/content/ch_in.json", "r", encoding="utf-8"))
ch_title = inp.get("chapterTitle", "")
ch_body = inp.get("content", "")
voice_label = inp.get("voiceLabel") or "甜美桃子 2.0 (Qwen3-TTS 1.7B)"
tts_model = inp.get("ttsModel") or "qwen3_tts"
tts_model_label = inp.get("ttsModelLabel") or "Qwen3-TTS 1.7B"
batch_size = int(inp.get("batchSize") or os.environ.get("QWEN3_BATCH_SIZE", "16"))

full_text = f"{ch_title}\n{ch_body}".strip() if ch_title else ch_body.strip()


def normalize_for_match(text: str) -> str:
    t = re.sub(r"[\s\u3000\r\n]+", "", text)
    t = re.sub(r'[，。！？、；：“”‘’「」『』（）()【】\[\]《》〈〉—…\-,.!?;:\x27"`~·•]', "", t)
    return t.lower()


def split_into_chunks(body: str, max_chars: int = 80):
    text = body.replace("\r\n", "\n").replace("\r", "\n").replace("……", "…").replace("...", "…")
    paragraphs = [p.strip() for p in text.split("\n") if p.strip()]
    chunks = []
    pat = re.compile(r'([^。！？!?；;…]+[。！？!?；;…]*[”」』"\x27]?)')
    for para in paragraphs:
        sents = [s.strip() for s in pat.findall(para) if s.strip()] or [para]
        buf, pc = "", []
        for s in sents:
            if len(s) > max_chars:
                subs = re.split(r"([，,、：:])", s)
                cur = ""
                for part in subs:
                    if len(cur) + len(part) <= max_chars:
                        cur += part
                    else:
                        if cur.strip():
                            pc.append(cur.strip())
                        cur = part
                if cur.strip():
                    pc.append(cur.strip())
            elif len(buf) + len(s) <= max_chars:
                buf += s
            else:
                if buf:
                    pc.append(buf)
                buf = s
        if buf:
            pc.append(buf)
        for i, c in enumerate(pc):
            chunks.append((c, 450 if i == len(pc) - 1 else 220))
    return chunks


def daemon_rpc(payload: dict, timeout: float = 1500.0) -> dict:
    s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    s.settimeout(timeout)
    s.connect(SOCK_PATH)
    try:
        s.sendall((json.dumps(payload, ensure_ascii=False) + "\n").encode("utf-8"))
        buf = b""
        while not buf.endswith(b"\n"):
            d = s.recv(65536)
            if not d:
                break
            buf += d
        return json.loads(buf.decode("utf-8"))
    finally:
        s.close()


def ensure_daemon_alive():
    if os.path.exists(SOCK_PATH):
        try:
            if daemon_rpc({"ping": True}, timeout=5.0).get("ok"):
                return
        except Exception:
            try:
                os.remove(SOCK_PATH)
            except OSError:
                pass
    if not os.path.exists(DAEMON_SCRIPT):
        raise RuntimeError(f"Qwen3 daemon not running and {DAEMON_SCRIPT} missing")
    log_fp = open(DAEMON_LOG, "a", encoding="utf-8")
    proc = subprocess.Popen(
        [sys.executable, "-u", DAEMON_SCRIPT],
        start_new_session=True,
        stdin=subprocess.DEVNULL,
        stdout=log_fp,
        stderr=subprocess.STDOUT,
    )
    t_wait = time.time()
    while time.time() - t_wait < 240:
        if proc.poll() is not None:
            tail = open(DAEMON_LOG, "r", encoding="utf-8", errors="replace").read()[-800:]
            raise RuntimeError(f"Qwen3 daemon restart failed (rc={proc.returncode}): {tail}")
        if os.path.exists(SOCK_PATH):
            try:
                if daemon_rpc({"ping": True}, timeout=4.0).get("ok"):
                    return
            except Exception:
                pass
        time.sleep(1.5)
    raise RuntimeError("Qwen3 daemon restart timed out")


chunks = split_into_chunks(full_text, max_chars=80)
print(f"[Qwen3Synth] Chapter '{ch_title}' -> {len(chunks)} chunks | model={tts_model} batch={batch_size}", flush=True)
if not chunks:
    raise RuntimeError("Chapter text produced 0 chunks")

ts = time.time()
ensure_daemon_alive()
resp = daemon_rpc(
    {
        "tasks": [(i, chunks[i][0]) for i in range(len(chunks))],
        "batch_size": batch_size,
    },
    timeout=1500.0,
)
if not resp.get("ok"):
    raise RuntimeError(f"Qwen3 daemon synthesis error: {resp.get('error', 'unknown')}")

sr = int(resp.get("sr") or 24000)
pure_synth_sec = float(resp.get("synth_sec") or 0.0)
cold_load_sec = float(resp.get("cold_load_sec") or 0.0)

segs, cues = [], []
cur = 0
for idx, (chunk_text, pause_ms) in enumerate(chunks):
    np_path = f"/content/_qwen3_chunk_{idx}.npy"
    if not os.path.exists(np_path):
        continue
    w = np.load(np_path)
    try:
        os.remove(np_path)
    except OSError:
        pass
    if len(w) == 0:
        continue
    s_ms = int(round(cur * 1000.0 / sr))
    segs.append(w)
    cur += len(w)
    e_ms = int(round(cur * 1000.0 / sr))
    cues.append({"startMs": s_ms, "endMs": max(s_ms + 50, e_ms), "text": chunk_text})
    if pause_ms > 0:
        sil = np.zeros(int(sr * pause_ms / 1000.0), dtype=np.float32)
        segs.append(sil)
        cur += len(sil)

if not segs:
    raise RuntimeError("Empty synthesis output from Qwen3 daemon")

full_wav = np.concatenate(segs, axis=0)
sf.write("/content/_ch_tmp.wav", full_wav, sr)
res = subprocess.run(
    [
        "ffmpeg", "-y", "-i", "/content/_ch_tmp.wav",
        "-af", "loudnorm=I=-16:TP=-1.5:LRA=11",
        "-c:a", "libopus", "-b:a", "28k", "-vbr", "on", "-compression_level", "10", "-application", "voip", "-ac", "1",
        "/content/ch_out.ogg",
    ],
    capture_output=True,
    text=True,
)
if res.returncode != 0:
    raise RuntimeError(res.stderr)

elapsed_sec = round(time.time() - ts, 2)
synth_sec_val = round(pure_synth_sec, 2) if pure_synth_sec > 0 else elapsed_sec
dur_ms = int(round(len(full_wav) * 1000.0 / sr))
meta = {
    "bookId": inp.get("bookId"),
    "chapterIndex": inp.get("chapterIndex"),
    "chapterTitle": ch_title,
    "voiceLabel": voice_label,
    "ttsModel": tts_model,
    "ttsModelLabel": tts_model_label,
    "engine": "qwen3_t4",
    "mimeType": "audio/ogg",
    "durationMs": dur_ms,
    "fileSizeBytes": os.path.getsize("/content/ch_out.ogg"),
    "spokenTextHash": hashlib.sha256(normalize_for_match(ch_body).encode("utf-8")).hexdigest()[:16],
    "cues": cues,
}
with open("/content/ch_out.cues.json", "w", encoding="utf-8") as f:
    json.dump(meta, f, ensure_ascii=False)

metric = {
    "requested": "qwen3_t4",
    "engine": "qwen3_t4",
    "model": tts_model,
    "elapsedSec": elapsed_sec,
    "synthSec": synth_sec_val,
    "loadSec": round(cold_load_sec, 2),
    "durationMs": dur_ms,
    "rtf": round(synth_sec_val / max(0.1, dur_ms / 1000.0), 4),
    "fallbackReason": "",
}
print(f"[ColabSynthMetric] {json.dumps(metric, ensure_ascii=False)}", flush=True)
print(
    f"[Qwen3Synth] DONE (qwen3_t4) dur={dur_ms/1000:.1f}s size={meta['fileSizeBytes']/1024:.1f}KB elapsed={elapsed_sec:.1f}s rtf={metric['rtf']:.3f}",
    flush=True,
)
