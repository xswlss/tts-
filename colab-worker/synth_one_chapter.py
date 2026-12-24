import asyncio
import hashlib
import json
import os
import re
import subprocess
import sys
import time

import numpy as np
import soundfile as sf
import torch

for p in ["/content/env_pkgs", "/content/CosyVoice", "/content/CosyVoice/third_party/Matcha-TTS"]:
    if os.path.isdir(p) and p not in sys.path:
        sys.path.insert(0, p)

MODE_MAP = {
    "fast_1x": "t4_1x",
    "fast_2x": "t4_2x",
    "fast": "t4_2x",
    "vllm": "t4_vllm",
    "l4": "l4_4x",
}

REF_TEXT = "微风轻轻吹过树梢，阳光洒在青石板路上，她回过头浅浅一笑，声音清脆又温柔。"
REF_WAV = "/content/ref_16k.wav"
VLLM_PYTHON = "/content/vllm_py311/bin/python"

if not os.path.exists(REF_WAV):
    import edge_tts

    tmp_mp3 = "/content/_tmp_ref.mp3"

    async def _gen():
        await edge_tts.Communicate(REF_TEXT, voice="zh-CN-XiaoyiNeural", rate="+0%").save(tmp_mp3)

    try:
        loop = asyncio.get_running_loop()
        import nest_asyncio

        nest_asyncio.apply()
        loop.run_until_complete(_gen())
    except RuntimeError:
        asyncio.run(_gen())
    subprocess.run(
        ["ffmpeg", "-y", "-i", tmp_mp3, "-ar", "16000", "-ac", "1", REF_WAV],
        check=True,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )

inp = json.load(open("/content/ch_in.json", "r", encoding="utf-8"))
ch_title = inp.get("chapterTitle", "")
ch_body = inp.get("content", "")
voice_label = inp.get("voiceLabel", "甜美少女音(CosyVoice2)")
raw_mode = (inp.get("engineMode") or os.environ.get("COLAB_ENGINE_MODE", "t4_2x")).strip().lower()
engine_mode = MODE_MAP.get(raw_mode, raw_mode)
if engine_mode not in ("t4_1x", "t4_2x", "t4_vllm", "l4_4x"):
    engine_mode = "t4_2x"
requested_mode = engine_mode
fallback_reason = ""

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


chunks = split_into_chunks(full_text, max_chars=80)
print(f"[ColabSynth] Chapter '{ch_title}' -> {len(chunks)} chunks | requested={requested_mode}", flush=True)

ts = time.time()
sr = 24000
wav_by_idx = {}
cold_load_sec = 0.0
pure_synth_sec = 0.0
VLLM_SOCK = "/tmp/vllm_tts_daemon.sock"
VLLM_DAEMON_LOG = "/content/_vllm_daemon.log"


def pick_worker_python() -> str:
    """Use system python when CosyVoice deps exist; otherwise reuse VLLM_PYTHON so runtime fallback never crashes."""
    try:
        import hyperpyyaml  # noqa: F401
        return sys.executable
    except Exception:
        if os.path.exists(VLLM_PYTHON):
            return VLLM_PYTHON
        return sys.executable


def run_multi_workers(num_workers: int, use_bf16: bool, tag: str):
    worker_py = pick_worker_python()
    worker_lines = [
        "import os, sys, json, numpy as np, torch",
        "for p in ['/content/env_pkgs', '/content/CosyVoice', '/content/CosyVoice/third_party/Matcha-TTS']:",
        "    if os.path.isdir(p) and p not in sys.path: sys.path.insert(0, p)",
        "from cosyvoice.cli.cosyvoice import CosyVoice2",
        "wid = int(sys.argv[1])",
        "tasks = json.load(open(sys.argv[2], 'r', encoding='utf-8'))",
        "ref_text, ref_wav = sys.argv[3], sys.argv[4]",
        "use_bf16 = sys.argv[5] == '1'",
        "model = CosyVoice2('/content/pretrained_models/CosyVoice2-0.5B', load_jit=False, load_trt=False, fp16=(not use_bf16))",
        "for idx, text in tasks:",
        "    torch.manual_seed(42); torch.cuda.manual_seed_all(42)",
        "    if use_bf16 and torch.cuda.is_bf16_supported():",
        "        with torch.autocast(device_type='cuda', dtype=torch.bfloat16):",
        "            gen = model.inference_zero_shot(text, ref_text, ref_wav, stream=False, speed=1.0)",
        "            pieces = [x['tts_speech'].squeeze(0).float().cpu().numpy() for x in gen]",
        "    else:",
        "        gen = model.inference_zero_shot(text, ref_text, ref_wav, stream=False, speed=1.0)",
        "        pieces = [x['tts_speech'].squeeze(0).float().cpu().numpy() for x in gen]",
        "    if pieces: np.save(f'/content/_chunk_{idx}.npy', np.concatenate(pieces, axis=0).astype(np.float32))",
        "    print(f'[Worker-{wid}] done chunk {idx}', flush=True)",
    ]
    with open("/content/_multi_worker.py", "w", encoding="utf-8") as f:
        f.write("\n".join(worker_lines) + "\n")

    if "COSYVOICE_MODEL" in globals():
        del globals()["COSYVOICE_MODEL"]
        torch.cuda.empty_cache()

    n_eff = max(1, min(num_workers, len(chunks)))
    buckets = [[] for _ in range(n_eff)]
    for i in range(len(chunks)):
        buckets[i % n_eff].append((i, chunks[i][0]))

    procs = []
    for wid in range(n_eff):
        task_path = f"/content/_tasks_{wid}.json"
        json.dump(buckets[wid], open(task_path, "w", encoding="utf-8"), ensure_ascii=False)
        procs.append(
            subprocess.Popen([
                worker_py, "-u", "/content/_multi_worker.py",
                str(wid), task_path, REF_TEXT, REF_WAV, "1" if use_bf16 else "0"
            ])
        )
    print(f"[ColabSynth:{tag}] Launching {n_eff} parallel GPU worker(s) (bf16={use_bf16}, py={worker_py}) for {len(chunks)} chunks...", flush=True)
    codes = [p.wait() for p in procs]
    if any(c != 0 for c in codes):
        raise RuntimeError(f"Workers exited with codes {codes}")
    for i in range(len(chunks)):
        np_path = f"/content/_chunk_{i}.npy"
        if os.path.exists(np_path):
            wav_by_idx[i] = np.load(np_path)
            os.remove(np_path)


def try_run_vllm_isolated():
    import socket

    if not os.path.exists(VLLM_PYTHON):
        return False, "未找到 /content/vllm_py311 隔离环境"

    daemon_lines = [
        "import os, sys, json, time, socket, traceback, numpy as np, torch",
        "for p in ['/content/CosyVoice', '/content/CosyVoice/third_party/Matcha-TTS']:",
        "    if os.path.isdir(p) and p not in sys.path: sys.path.insert(0, p)",
        "from vllm import ModelRegistry",
        "from cosyvoice.vllm.cosyvoice2 import CosyVoice2ForCausalLM",
        "ModelRegistry.register_model('CosyVoice2ForCausalLM', CosyVoice2ForCausalLM)",
        "from cosyvoice.cli.cosyvoice import CosyVoice2",
        f"SOCK = {VLLM_SOCK!r}",
        "if os.path.exists(SOCK): os.remove(SOCK)",
        "t_load = time.time()",
        "model = CosyVoice2('/content/pretrained_models/CosyVoice2-0.5B', load_jit=False, load_trt=False, load_vllm=True, fp16=True)",
        "load_s = round(time.time() - t_load, 2)",
        "print(f'[vLLM-Daemon] READY in {load_s:.1f}s (sr={model.sample_rate})', flush=True)",
        "srv = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)",
        "srv.bind(SOCK)",
        "srv.listen(4)",
        "first_req = True",
        "while True:",
        "    conn, _ = srv.accept()",
        "    try:",
        "        buf = b''",
        "        while not buf.endswith(b'\\n'):",
        "            d = conn.recv(65536)",
        "            if not d: break",
        "            buf += d",
        "        req = json.loads(buf.decode('utf-8'))",
        "        if req.get('ping'):",
        "            conn.sendall((json.dumps({'ok': True, 'sr': model.sample_rate}) + '\\n').encode('utf-8'))",
        "            continue",
        "        tasks = req['tasks']",
        "        ref_text, ref_wav = req['ref_text'], req['ref_wav']",
        "        t_syn = time.time()",
        "        for idx, text in tasks:",
        "            torch.manual_seed(42); torch.cuda.manual_seed_all(42)",
        "            gen = model.inference_zero_shot(text, ref_text, ref_wav, stream=False, speed=1.0)",
        "            pieces = [x['tts_speech'].squeeze(0).float().cpu().numpy() for x in gen]",
        "            if pieces: np.save(f'/content/_chunk_{idx}.npy', np.concatenate(pieces, axis=0).astype(np.float32))",
        "        syn_s = round(time.time() - t_syn, 2)",
        "        resp = {'ok': True, 'sr': model.sample_rate, 'synth_sec': syn_s, 'cold_load_sec': load_s if first_req else 0.0}",
        "        first_req = False",
        "        conn.sendall((json.dumps(resp) + '\\n').encode('utf-8'))",
        "    except Exception as e:",
        "        traceback.print_exc()",
        "        try: conn.sendall((json.dumps({'ok': False, 'error': str(e)[:300]}) + '\\n').encode('utf-8'))",
        "        except Exception: pass",
        "    finally:",
        "        conn.close()",
    ]

    def _rpc(payload, timeout=1500):
        s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        s.settimeout(timeout)
        s.connect(VLLM_SOCK)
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

    daemon_ready = False
    if os.path.exists(VLLM_SOCK):
        try:
            if _rpc({"ping": True}, timeout=5).get("ok"):
                daemon_ready = True
                print("[ColabSynth:t4_vllm] Reusing warm persistent vLLM daemon (0.0s model load)!", flush=True)
        except Exception:
            try:
                os.remove(VLLM_SOCK)
            except OSError:
                pass

    if not daemon_ready:
        with open("/content/_vllm_daemon.py", "w", encoding="utf-8") as f:
            f.write("\n".join(daemon_lines) + "\n")
        log_fp = open(VLLM_DAEMON_LOG, "w", encoding="utf-8")
        proc = subprocess.Popen(
            [VLLM_PYTHON, "-u", "/content/_vllm_daemon.py"],
            start_new_session=True,
            stdin=subprocess.DEVNULL,
            stdout=log_fp,
            stderr=subprocess.STDOUT,
        )
        print(f"[ColabSynth:t4_vllm] Booting persistent vLLM daemon (pid={proc.pid}, one-time load ~100s)...", flush=True)
        t_wait = time.time()
        while time.time() - t_wait < 240:
            if proc.poll() is not None:
                tail = open(VLLM_DAEMON_LOG, "r", encoding="utf-8", errors="replace").read()[-400:].strip()
                return False, f"vLLM 守护进程启动失败 (rc={proc.returncode}): {tail}"
            if os.path.exists(VLLM_SOCK):
                try:
                    if _rpc({"ping": True}, timeout=5).get("ok"):
                        daemon_ready = True
                        break
                except Exception:
                    pass
            time.sleep(3)
            if int(time.time() - t_wait) % 15 < 3:
                print(f"[ColabSynth:t4_vllm] Waiting for vLLM daemon... ({time.time()-t_wait:.0f}s)", flush=True)
        if not daemon_ready:
            return False, "vLLM 守护进程 240s 未就绪"

    try:
        resp = _rpc({"tasks": [(i, chunks[i][0]) for i in range(len(chunks))], "ref_text": REF_TEXT, "ref_wav": REF_WAV})
    except Exception as e:
        return False, f"vLLM RPC 异常: {str(e)[:200]}"
    if not resp.get("ok"):
        return False, f"vLLM 推理报错: {resp.get('error', 'unknown')}"

    global sr, cold_load_sec, pure_synth_sec
    sr = int(resp.get("sr") or 24000)
    cold_load_sec = float(resp.get("cold_load_sec") or 0.0)
    pure_synth_sec = float(resp.get("synth_sec") or 0.0)
    for i in range(len(chunks)):
        np_path = f"/content/_chunk_{i}.npy"
        if os.path.exists(np_path):
            wav_by_idx[i] = np.load(np_path)
            os.remove(np_path)
    return True, ""


if engine_mode == "t4_vllm":
    ok, reason = try_run_vllm_isolated()
    if not ok:
        print(f"[ColabSynth] t4_vllm failed ({reason}), degrading cleanly to t4_2x!", flush=True)
        engine_mode = "t4_2x"
        fallback_reason = reason

if engine_mode == "l4_4x" and torch.cuda.is_available():
    vram_gb = torch.cuda.get_device_properties(0).total_memory / (1024 ** 3)
    workers = 4 if vram_gb >= 20 else 2
    use_bf16 = torch.cuda.is_bf16_supported()
    print(f"[ColabSynth:l4_4x] VRAM={vram_gb:.1f}GB workers={workers} bf16={use_bf16}", flush=True)
    run_multi_workers(workers, use_bf16=use_bf16, tag="l4_4x")
elif engine_mode == "t4_2x" and len(chunks) >= 4 and torch.cuda.is_available():
    run_multi_workers(2, use_bf16=False, tag="t4_2x")
elif engine_mode != "t4_vllm":
    if pick_worker_python() != sys.executable:
        run_multi_workers(1, use_bf16=False, tag="t4_1x")
    else:
        from cosyvoice.cli.cosyvoice import CosyVoice2

        if "COSYVOICE_MODEL" not in globals():
            print("[ColabSynth:t4_1x] Loading CosyVoice2-0.5B (FP16)...", flush=True)
            COSYVOICE_MODEL = CosyVoice2(
                "/content/pretrained_models/CosyVoice2-0.5B",
                load_jit=False,
                load_trt=False,
                fp16=torch.cuda.is_available(),
            )
        sr = COSYVOICE_MODEL.sample_rate
        for idx, (chunk_text, _) in enumerate(chunks):
            torch.manual_seed(42)
            if torch.cuda.is_available():
                torch.cuda.manual_seed_all(42)
            gen = COSYVOICE_MODEL.inference_zero_shot(chunk_text, REF_TEXT, REF_WAV, stream=False, speed=1.0)
            pieces = [x["tts_speech"].squeeze(0).float().cpu().numpy() for x in gen]
            if pieces:
                wav_by_idx[idx] = np.concatenate(pieces, axis=0).astype(np.float32)
            if (idx + 1) % 3 == 0 or (idx + 1) == len(chunks):
                print(f"[ColabSynth:t4_1x] progress {idx+1}/{len(chunks)} ({time.time()-ts:.1f}s)", flush=True)

segs, cues = [], []
cur = 0
for idx, (chunk_text, pause_ms) in enumerate(chunks):
    w = wav_by_idx.get(idx)
    if w is None or len(w) == 0:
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
    raise RuntimeError("Empty synthesis output")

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
    "ttsModel": "cosyvoice2",
    "ttsModelLabel": "CosyVoice2-0.5B",
    "engine": engine_mode,
    "mimeType": "audio/ogg",
    "durationMs": dur_ms,
    "fileSizeBytes": os.path.getsize("/content/ch_out.ogg"),
    "spokenTextHash": hashlib.sha256(normalize_for_match(ch_body).encode("utf-8")).hexdigest()[:16],
    "cues": cues,
}
with open("/content/ch_out.cues.json", "w", encoding="utf-8") as f:
    json.dump(meta, f, ensure_ascii=False)

metric = {
    "requested": requested_mode,
    "engine": engine_mode,
    "elapsedSec": elapsed_sec,
    "synthSec": synth_sec_val,
    "loadSec": round(cold_load_sec, 2),
    "durationMs": dur_ms,
    "rtf": round(synth_sec_val / max(0.1, dur_ms / 1000.0), 4),
    "fallbackReason": fallback_reason,
}
print(f"[ColabSynthMetric] {json.dumps(metric, ensure_ascii=False)}", flush=True)
print(
    f"[ColabSynth] DONE ({engine_mode}) dur={dur_ms/1000:.1f}s size={meta['fileSizeBytes']/1024:.1f}KB elapsed={elapsed_sec:.1f}s rtf={metric['rtf']:.3f}",
    flush=True,
)
