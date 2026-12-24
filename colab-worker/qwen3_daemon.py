#!/usr/bin/env python3
"""
Persistent Unix-Socket Daemon for Qwen3-TTS-12Hz-1.7B-Base (Volcengine 甜美桃子 2.0) on Standard Colab T4.

Cold-start architecture (~44s total on fresh T4, 0s on warm reuse):
  - T+0.0s: Thread 1 installs 8 prebuilt wheels into /content/qwen_overlay (~3.8s, reuses system PyTorch!)
  - T+0.0s: Thread 2 spawns isolated subprocess running 12-connection Direct HTTP Range-GET (~25s, zero GIL contention!)
  - T+0.0s: Main thread immediately imports torch + initializes CUDA (USE_TF=0 skips TensorFlow bloat)
  - Loads Qwen3-TTS-12Hz-1.7B-Base (FP16 + SDPA) + pre-baked 28KB /content/taozi_prompt.pt (~15ms)
  - Serves Length-Bucketed Batch=16 synthesis over /tmp/qwen3_tts_daemon.sock with automatic OOM batch-size backoff.
"""

import importlib
import json
import os
import shutil
import socket
import subprocess
import sys
import threading
import time
import traceback
import types
from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path
from urllib.parse import urljoin

# Disable TensorFlow / Flax / JAX before any transformers import
os.environ["USE_TF"] = "0"
os.environ["USE_FLAX"] = "0"
os.environ["USE_JAX"] = "0"
os.environ["TRANSFORMERS_NO_TF"] = "1"
os.environ["TRANSFORMERS_NO_FLAX"] = "1"
os.environ["TF_CPP_MIN_LOG_LEVEL"] = "3"
os.environ["PYTORCH_CUDA_ALLOC_CONF"] = "expandable_segments:True"

import urllib3

SOCK_PATH = "/tmp/qwen3_tts_daemon.sock"
OVERLAY_DIR = Path("/content/qwen_overlay")
MODEL_ID = "Qwen/Qwen3-TTS-12Hz-1.7B-Base"
MODEL_DIR = Path("/content/models/Qwen3-TTS-12Hz-1.7B-Base")
PROMPT_PT = Path("/content/taozi_prompt.pt")
DEFAULT_BATCH_SIZE = int(os.environ.get("QWEN3_BATCH_SIZE", "16"))


def install_sox_stub():
    m = types.ModuleType("sox")

    class _DummyTransformer:
        def __getattr__(self, name):
            raise RuntimeError(f"sox stub invoked ({name}); using pre-baked prompt.pt")

    m.Transformer = _DummyTransformer
    sys.modules["sox"] = m


def weights_already_present() -> bool:
    main_w = MODEL_DIR / "model.safetensors"
    tok_w = MODEL_DIR / "speech_tokenizer" / "model.safetensors"
    cfg = MODEL_DIR / "config.json"
    return (
        cfg.is_file()
        and main_w.is_file()
        and main_w.stat().st_size > 1_000_000_000
        and tok_w.is_file()
        and tok_w.stat().st_size > 100_000_000
    )


def overlay_already_present() -> bool:
    return (OVERLAY_DIR / "qwen_tts" / "__init__.py").is_file() and (OVERLAY_DIR / "transformers" / "__init__.py").is_file()


def download_weights_fast_http(max_workers: int = 12, chunk_mb: int = 32) -> dict:
    t0 = time.perf_counter()
    if MODEL_DIR.exists():
        shutil.rmtree(MODEL_DIR)
    MODEL_DIR.mkdir(parents=True, exist_ok=True)

    http = urllib3.PoolManager(
        num_pools=8,
        maxsize=max_workers + 4,
        timeout=urllib3.Timeout(connect=15.0, read=60.0),
        retries=False,
    )

    def follow_redirects(method: str, start_url: str, headers: dict | None = None, preload: bool = True):
        cur = start_url
        hdrs = dict(headers or {})
        hdrs.setdefault("User-Agent", "qwen3-fast-dl/1.0")
        for _ in range(10):
            r = http.request(method, cur, headers=hdrs, redirect=False, preload_content=preload)
            if r.status in (301, 302, 303, 307, 308):
                loc = r.headers.get("Location")
                if not preload:
                    r.release_conn()
                if not loc:
                    raise RuntimeError(f"HTTP {r.status} without Location for {cur}")
                if loc.startswith("/"):
                    loc = urljoin(cur, loc)
                cur = loc
                continue
            return cur, r
        raise RuntimeError(f"Too many redirects for {start_url}")

    tree_url = f"https://huggingface.co/api/models/{MODEL_ID}/tree/main?recursive=true"
    _, resp = follow_redirects("GET", tree_url)
    if resp.status != 200:
        raise RuntimeError(f"HF tree API HTTP {resp.status}")
    items = json.loads(resp.data.decode("utf-8"))
    files = [
        {"path": it["path"], "size": int(it.get("size") or 0)}
        for it in items
        if it.get("type") == "file"
        and not it["path"].endswith((".md", ".gitattributes"))
        and it["path"] != "LICENSE"
    ]

    chunk_bytes = chunk_mb * 1024 * 1024
    tasks: list[tuple[str, Path, int, int]] = []
    small_files: list[tuple[str, Path, int]] = []
    open_fds: dict[Path, int] = {}

    def resolve_cdn(rel_path: str) -> tuple[str, int, bool]:
        url = f"https://huggingface.co/{MODEL_ID}/resolve/main/{rel_path}"
        cur_url, r = follow_redirects("HEAD", url)
        if r.status not in (200, 206):
            raise RuntimeError(f"HEAD {rel_path} HTTP {r.status}")
        clen = int(r.headers.get("Content-Length") or 0)
        accepts_range = "bytes" in (r.headers.get("Accept-Ranges") or "").lower()
        return cur_url, clen, accepts_range

    for f in files:
        dest = MODEL_DIR / f["path"]
        dest.parent.mkdir(parents=True, exist_ok=True)
        url = f"https://huggingface.co/{MODEL_ID}/resolve/main/{f['path']}"
        if f["size"] >= 16 * 1024 * 1024:
            cdn_url, clen, accepts_range = resolve_cdn(f["path"])
            size = clen or f["size"]
            if accepts_range and size >= 16 * 1024 * 1024:
                fd = os.open(str(dest), os.O_CREAT | os.O_WRONLY | os.O_TRUNC, 0o644)
                os.ftruncate(fd, size)
                open_fds[dest] = fd
                pos = 0
                while pos < size:
                    end = min(pos + chunk_bytes - 1, size - 1)
                    tasks.append((cdn_url, dest, pos, end))
                    pos = end + 1
            else:
                small_files.append((cdn_url, dest, size))
        else:
            small_files.append((url, dest, f["size"]))

    def fetch_chunk(cdn_url: str, dest: Path, start: int, end: int) -> int:
        expected = end - start + 1
        fd = open_fds[dest]
        last_err = None
        for attempt in range(4):
            try:
                _, r = follow_redirects("GET", cdn_url, headers={"Range": f"bytes={start}-{end}"}, preload=False)
                try:
                    if r.status not in (200, 206):
                        raise RuntimeError(f"Range HTTP {r.status}")
                    offset = start
                    written = 0
                    while True:
                        buf = r.read(4 * 1024 * 1024)
                        if not buf:
                            break
                        os.pwrite(fd, buf, offset)
                        n = len(buf)
                        offset += n
                        written += n
                    if written != expected:
                        raise RuntimeError(f"Short read {written} != {expected}")
                    return written
                finally:
                    r.release_conn()
            except Exception as e:
                last_err = e
                time.sleep(0.3 * (attempt + 1))
        raise RuntimeError(f"Chunk {dest.name}[{start}-{end}] failed: {last_err}")

    def fetch_small(url: str, dest: Path, expected_size: int) -> int:
        last_err = None
        for attempt in range(4):
            try:
                _, r = follow_redirects("GET", url, preload=True)
                if r.status != 200:
                    raise RuntimeError(f"GET {dest.name} HTTP {r.status}")
                dest.write_bytes(r.data)
                return len(r.data)
            except Exception as e:
                last_err = e
                time.sleep(0.3 * (attempt + 1))
        raise RuntimeError(f"Small file {dest.name} failed: {last_err}")

    try:
        with ThreadPoolExecutor(max_workers=max_workers) as pool:
            futs = [pool.submit(fetch_small, *sf) for sf in small_files]
            futs += [pool.submit(fetch_chunk, *t) for t in tasks]
            for fut in as_completed(futs):
                fut.result()
    finally:
        for fd in open_fds.values():
            try:
                os.close(fd)
            except OSError:
                pass

    elapsed = time.perf_counter() - t0
    actual_bytes = sum(p.stat().st_size for p in MODEL_DIR.rglob("*") if p.is_file())
    return {
        "ok": True,
        "method": f"direct_http_range_{max_workers}w_{chunk_mb}mb",
        "total_gb": round(actual_bytes / (1024**3), 3),
        "elapsed_s": round(elapsed, 3),
        "mb_s": round((actual_bytes / (1024**2)) / max(elapsed, 0.001), 1),
    }


def bootstrap_model_and_prompt():
    t0 = time.perf_counter()
    if not PROMPT_PT.is_file():
        raise RuntimeError(f"Missing pre-baked voice prompt: {PROMPT_PT}")

    errors: list[str] = []
    overlay_done = threading.Event()
    weights_done = threading.Event()

    def t_install_overlay():
        try:
            if overlay_already_present():
                print("[Qwen3Daemon] Overlay already present, skipping uv install.", flush=True)
                return
            ti = time.perf_counter()
            if OVERLAY_DIR.exists():
                shutil.rmtree(OVERLAY_DIR)
            OVERLAY_DIR.mkdir(parents=True, exist_ok=True)
            uv_bin = shutil.which("uv") or "/usr/local/bin/uv"
            env = os.environ.copy()
            env["UV_LINK_MODE"] = "copy"
            pkgs = [
                "qwen-tts==0.1.1",
                "transformers==4.57.3",
                "tokenizers==0.22.2",
                "huggingface-hub==0.36.0",
                "onnxruntime",
                "coloredlogs",
                "humanfriendly",
                "flatbuffers",
            ]
            res = subprocess.run(
                [
                    uv_bin, "pip", "install",
                    "--python", sys.executable,
                    "--target", str(OVERLAY_DIR),
                    "--no-deps",
                ] + pkgs,
                env=env,
                capture_output=True,
                text=True,
            )
            if res.returncode != 0:
                raise RuntimeError(f"uv overlay failed rc={res.returncode}: {(res.stderr or '')[-800:]}")
            print(f"[Qwen3Daemon] Overlay installed ({len(pkgs)} wheels) in {time.perf_counter()-ti:.2f}s", flush=True)
        except Exception as e:
            errors.append(f"overlay: {e}")
        finally:
            overlay_done.set()

    def t_download_weights():
        try:
            if weights_already_present():
                print("[Qwen3Daemon] Model weights already present, skipping download.", flush=True)
                return
            dl_out = Path("/content/_qwen3_dl_result.json")
            dl_out.unlink(missing_ok=True)
            res = subprocess.run(
                [sys.executable, "-u", __file__, "--download-only", str(dl_out)],
                capture_output=True,
                text=True,
            )
            if res.returncode == 0 and dl_out.exists():
                info = json.loads(dl_out.read_text(encoding="utf-8"))
                print(
                    f"[Qwen3Daemon] Direct HTTP downloaded {info.get('total_gb')} GB in {info.get('elapsed_s')}s ({info.get('mb_s')} MB/s)",
                    flush=True,
                )
                return
            print(f"[Qwen3Daemon] Direct HTTP failed, falling back to huggingface_hub: {(res.stderr or '')[-300:]}", flush=True)
            env = os.environ.copy()
            env["HF_HUB_DISABLE_TELEMETRY"] = "1"
            dl_code = (
                "from huggingface_hub import snapshot_download; "
                f"snapshot_download(repo_id={MODEL_ID!r}, local_dir={str(MODEL_DIR)!r}, max_workers=8)"
            )
            r2 = subprocess.run([sys.executable, "-c", dl_code], env=env, capture_output=True, text=True)
            if r2.returncode != 0:
                raise RuntimeError(f"hf fallback failed: {(r2.stderr or '')[-600:]}")
        except Exception as e:
            errors.append(f"download: {e}")
        finally:
            weights_done.set()

    th1 = threading.Thread(target=t_install_overlay)
    th2 = threading.Thread(target=t_download_weights)
    th1.start()
    th2.start()

    # Main thread immediately imports torch + CUDA init without waiting for overlay
    import numpy as np  # noqa: F401
    import torch

    _ = torch.empty((1,), device="cuda:0")
    torch.cuda.synchronize()

    overlay_done.wait()
    if errors:
        raise RuntimeError("; ".join(errors))

    sys.path.insert(0, str(OVERLAY_DIR))
    importlib.invalidate_caches()
    install_sox_stub()

    from qwen_tts import Qwen3TTSModel

    loaded_prompt = torch.load(str(PROMPT_PT), map_location="cuda:0", weights_only=False)
    torch.cuda.synchronize()

    weights_done.wait()
    th1.join()
    th2.join()
    if errors:
        raise RuntimeError("; ".join(errors))

    t_load0 = time.perf_counter()
    model = Qwen3TTSModel.from_pretrained(
        str(MODEL_DIR),
        device_map="cuda:0",
        dtype=torch.float16,
        attn_implementation="sdpa",
    )
    torch.cuda.synchronize()
    boot_s = round(time.perf_counter() - t0, 2)
    load_s = round(time.perf_counter() - t_load0, 2)
    print(f"[Qwen3Daemon] MODEL READY in {boot_s:.2f}s (from_pretrained={load_s:.2f}s, torch={torch.__version__})", flush=True)
    return model, loaded_prompt, boot_s


def synthesize_bucketed(model, loaded_prompt, tasks: list, batch_size: int = 16):
    import numpy as np
    import torch

    # Sort by text length to eliminate padding waste across Batch=16!
    indexed = sorted(
        [(int(idx), str(text)) for idx, text in tasks if str(text).strip()],
        key=lambda x: len(x[1]),
    )
    sr_out = 24000
    i = 0
    cur_bs = max(1, min(batch_size, 16))
    while i < len(indexed):
        batch = indexed[i : i + cur_bs]
        texts = [x[1] for x in batch]
        try:
            with torch.inference_mode():
                wavs, sr = model.generate_voice_clone(
                    text=texts,
                    language=["Chinese"] * len(texts),
                    voice_clone_prompt=loaded_prompt,
                    non_streaming_mode=True,
                )
            torch.cuda.synchronize()
            sr_out = int(sr)
            for (orig_idx, _), w in zip(batch, wavs):
                arr = np.asarray(w, dtype=np.float32).reshape(-1)
                np.save(f"/content/_qwen3_chunk_{orig_idx}.npy", arr)
            i += len(batch)
        except RuntimeError as e:
            if "out of memory" in str(e).lower() and cur_bs > 1:
                torch.cuda.empty_cache()
                cur_bs = max(1, cur_bs // 2)
                print(f"[Qwen3Daemon] CUDA OOM detected, backing off batch_size -> {cur_bs}", flush=True)
                continue
            raise
    return sr_out


def serve():
    model, loaded_prompt, boot_s = bootstrap_model_and_prompt()

    if os.path.exists(SOCK_PATH):
        os.remove(SOCK_PATH)
    srv = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    srv.bind(SOCK_PATH)
    srv.listen(4)
    print(f"[Qwen3Daemon] Listening on {SOCK_PATH} (default_batch={DEFAULT_BATCH_SIZE})", flush=True)

    first_req = True
    while True:
        conn, _ = srv.accept()
        try:
            chunks = []
            while True:
                d = conn.recv(65536)
                if not d:
                    break
                chunks.append(d)
                if b"\n" in d:
                    break
            raw = b"".join(chunks).split(b"\n", 1)[0]
            if not raw:
                continue
            req = json.loads(raw.decode("utf-8"))
            if req.get("ping"):
                resp = {"ok": True, "sr": 24000, "model": "qwen3_tts", "boot_sec": boot_s}
                conn.sendall((json.dumps(resp) + "\n").encode("utf-8"))
                continue
            if req.get("shutdown"):
                conn.sendall((json.dumps({"ok": True}) + "\n").encode("utf-8"))
                conn.close()
                break

            tasks = req.get("tasks") or []
            bs = int(req.get("batch_size") or DEFAULT_BATCH_SIZE)
            t_syn0 = time.perf_counter()
            sr = synthesize_bucketed(model, loaded_prompt, tasks, batch_size=bs)
            syn_s = round(time.perf_counter() - t_syn0, 2)
            resp = {
                "ok": True,
                "sr": sr,
                "synth_sec": syn_s,
                "cold_load_sec": boot_s if first_req else 0.0,
                "model": "qwen3_tts",
            }
            first_req = False
            conn.sendall((json.dumps(resp) + "\n").encode("utf-8"))
        except Exception as e:
            traceback.print_exc()
            try:
                conn.sendall((json.dumps({"ok": False, "error": str(e)[:400]}) + "\n").encode("utf-8"))
            except Exception:
                pass
        finally:
            try:
                conn.close()
            except Exception:
                pass


if __name__ == "__main__":
    if len(sys.argv) >= 3 and sys.argv[1] == "--download-only":
        info = download_weights_fast_http(max_workers=12, chunk_mb=32)
        Path(sys.argv[2]).write_text(json.dumps(info, ensure_ascii=False), encoding="utf-8")
    else:
        serve()
