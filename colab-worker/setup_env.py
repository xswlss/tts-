import json
import os
import shutil
import subprocess
import sys
import time

t0 = time.time()
raw_mode = os.environ.get("COLAB_ENGINE_MODE", "t4_2x").strip().lower()
MODE_MAP = {
    "fast_1x": "t4_1x",
    "fast_2x": "t4_2x",
    "fast": "t4_2x",
    "vllm": "t4_vllm",
    "l4": "l4_4x",
}
engine_mode = MODE_MAP.get(raw_mode, raw_mode)
if engine_mode not in ("t4_1x", "t4_2x", "t4_vllm", "l4_4x"):
    engine_mode = "t4_2x"

RCLONE_CONF = "/tmp/rclone.conf"
HAS_RCLONE_CONF = os.path.exists(RCLONE_CONF)
BASE_REMOTE = os.environ.get("COLAB_BASE_CACHE", "gdrive:ai-audiobook/cache/cosyvoice2_model_code.tar.zst")
VLLM_REMOTE = os.environ.get("COLAB_VLLM_CACHE", "gdrive:ai-audiobook/cache/cosyvoice2_vllm_py311_bundle.tar.zst")
VLLM_VENV = "/content/vllm_py311"

print(f"[ColabSetup] requested={engine_mode} | drive_cache={'ON' if HAS_RCLONE_CONF else 'OFF'}", flush=True)


def ensure_tools():
    need_apt = []
    if not shutil.which("zstd"):
        need_apt.append("zstd")
    if HAS_RCLONE_CONF and not shutil.which("rclone"):
        need_apt.append("rclone")
    if need_apt:
        subprocess.run(["apt-get", "update", "-qq"], check=False, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        subprocess.run(["apt-get", "install", "-y", "-qq", *need_apt], check=False, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


def run_hb(args, label="step", check=True, interval=15):
    import threading
    t_s = time.time()
    stop = threading.Event()
    def _beat():
        while not stop.wait(interval):
            print(f"[ColabSetup] {label} running... ({time.time()-t_s:.0f}s)", flush=True)
    th = threading.Thread(target=_beat, daemon=True)
    th.start()
    try:
        return subprocess.run(args, check=check, capture_output=True, text=True)
    finally:
        stop.set()
        th.join(timeout=1)


def rclone_cmd(args, label="rclone"):
    return run_hb(["rclone", "--config", RCLONE_CONF, *args], label=label, check=False)


def restore_base_model():
    restored = False
    if HAS_RCLONE_CONF and shutil.which("rclone") and shutil.which("zstd"):
        chk = rclone_cmd(["lsf", BASE_REMOTE], label="check-base-cache")
        if chk.returncode == 0 and chk.stdout.strip():
            print("[ColabSetup] Hit Drive base model+code cache! Pulling at internal speed...", flush=True)
            dl = rclone_cmd(["copyto", "--drive-chunk-size", "64M", BASE_REMOTE, "/content/model_code.tar.zst"], label="pull-base-cache")
            if dl.returncode == 0 and os.path.exists("/content/model_code.tar.zst"):
                run_hb(["tar", "--zstd", "-xf", "/content/model_code.tar.zst", "-C", "/content"], label="extract-base-cache", check=True)
                os.remove("/content/model_code.tar.zst")
                if os.path.exists("/content/pretrained_models/CosyVoice2-0.5B/cosyvoice2.yaml"):
                    restored = True
                    print(f"[ColabSetup] Restored base model+code in {time.time()-t0:.1f}s!", flush=True)
    return restored


def install_lightweight_deps():
    print("[ColabSetup] Installing pinned lightweight inference deps...", flush=True)
    deps = [
        "huggingface_hub==0.30.2", "diffusers==0.32.2", "transformers==4.51.3",
        "soundfile", "librosa", "edge-tts", "nest_asyncio", "conformer==0.3.2",
        "hydra-core>=1.3.2", "HyperPyYAML>=1.2.2", "inflect>=7.3.1", "lightning>=2.2.4",
        "modelscope>=1.15.0", "networkx", "omegaconf>=2.3.0", "onnxruntime-gpu",
        "protobuf", "pyarrow", "pydantic", "rich", "wetext", "WeTextProcessing",
        "openai-whisper", "x-transformers", "pyworld", "gdown", "wget"
    ]
    subprocess.run([sys.executable, "-m", "pip", "install", "-q", *deps], check=False)


def ensure_base_model_and_cache(restored):
    if restored:
        return
    cosy_dir = "/content/CosyVoice"
    if not os.path.exists(cosy_dir):
        print("[ColabSetup] Cloning CosyVoice...", flush=True)
        subprocess.run(["git", "clone", "--depth", "1", "--recursive", "https://github.com/FunAudioLLM/CosyVoice.git", cosy_dir], check=True)
    model_dir = "/content/pretrained_models/CosyVoice2-0.5B"
    os.makedirs(model_dir, exist_ok=True)
    if not os.path.exists(os.path.join(model_dir, "cosyvoice2.yaml")):
        print("[ColabSetup] Downloading FunAudioLLM/CosyVoice2-0.5B...", flush=True)
        subprocess.run([
            sys.executable, "-c",
            "from huggingface_hub import snapshot_download; snapshot_download(repo_id='FunAudioLLM/CosyVoice2-0.5B', local_dir='/content/pretrained_models/CosyVoice2-0.5B')"
        ], check=True)
    if HAS_RCLONE_CONF and shutil.which("rclone") and shutil.which("zstd"):
        print("[ColabSetup] Saving base model+code snapshot to Drive (zstd -1 fast)...", flush=True)
        run_hb([
            "tar", "-I", "zstd -1 -T0", "-cf", "/content/model_code.tar.zst",
            "-C", "/content", "CosyVoice", "pretrained_models/CosyVoice2-0.5B"
        ], label="pack-base-cache", check=False)
        if os.path.exists("/content/model_code.tar.zst"):
            rclone_cmd(["copyto", "--drive-chunk-size", "64M", "/content/model_code.tar.zst", BASE_REMOTE], label="push-base-cache")
            os.remove("/content/model_code.tar.zst")
            print("[ColabSetup] Cached base model+code on Google Drive!", flush=True)


def try_restore_vllm_bundle():
    if not (HAS_RCLONE_CONF and shutil.which("rclone") and shutil.which("zstd")):
        return False, "缺少 rclone.conf 或 zstd，无法拉取 vLLM 快照"
    chk = rclone_cmd(["lsf", VLLM_REMOTE], label="check-vllm-cache")
    if chk.returncode != 0 or not chk.stdout.strip():
        return False, "Drive 尚无 Python 3.11 vLLM 快照 (cosyvoice2_vllm_py311_bundle.tar.zst)"
    print("[ColabSetup] Hit Drive vLLM py3.11 snapshot! Pulling at internal speed...", flush=True)
    dl = rclone_cmd(["copyto", "--drive-chunk-size", "64M", VLLM_REMOTE, "/content/vllm_bundle.tar.zst"], label="pull-vllm-cache")
    if dl.returncode != 0 or not os.path.exists("/content/vllm_bundle.tar.zst"):
        return False, f"拉取 vLLM 快照失败: {dl.stderr.strip()[:120]}"
    run_hb(["tar", "--zstd", "-xf", "/content/vllm_bundle.tar.zst", "-C", "/content"], label="extract-vllm-cache", check=True)
    os.remove("/content/vllm_bundle.tar.zst")
    py_bin = os.path.join(VLLM_VENV, "bin", "python")
    if not os.path.exists(py_bin):
        return False, "vLLM 快照解压后未找到 /content/vllm_py311/bin/python"
    check = subprocess.run([py_bin, "-c", "import torch, vllm; print(torch.__version__, vllm.__version__)"], capture_output=True, text=True)
    if check.returncode != 0:
        return False, f"vLLM py3.11 环境自检失败: {check.stderr.strip()[:120]}"
    print(f"[ColabSetup] vLLM py3.11 bundle ready ({check.stdout.strip()}) in {time.time()-t0:.1f}s!", flush=True)
    return True, ""


ensure_tools()
effective_mode = engine_mode
fallback_reason = ""

if engine_mode == "t4_vllm":
    ok, reason = try_restore_vllm_bundle()
    if ok:
        # Still ensure base model+code exists if bundle only stored the venv
        if not os.path.exists("/content/pretrained_models/CosyVoice2-0.5B/cosyvoice2.yaml"):
            restored = restore_base_model()
            ensure_base_model_and_cache(restored)
        # Ensure edge-tts is available in default python for fallback ref wav generation
        subprocess.run([sys.executable, "-m", "pip", "install", "-q", "edge-tts", "nest_asyncio", "soundfile"], check=False)
    else:
        print(f"[ColabSetup] {reason} -> degrading cleanly to t4_2x", flush=True)
        effective_mode = "t4_2x"
        fallback_reason = reason
        restored = restore_base_model()
        install_lightweight_deps()
        ensure_base_model_and_cache(restored)
else:
    restored = restore_base_model()
    install_lightweight_deps()
    ensure_base_model_and_cache(restored)

metric = {
    "requestedMode": engine_mode,
    "effectiveMode": effective_mode,
    "elapsedSec": round(time.time() - t0, 2),
    "fallbackReason": fallback_reason,
}
print(f"[ColabSetupMetric] {json.dumps(metric, ensure_ascii=False)}", flush=True)
print(f"[ColabSetup] Ready ({effective_mode}) in {time.time()-t0:.1f}s", flush=True)
