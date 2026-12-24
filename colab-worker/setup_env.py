import configparser
import json
import os
import shutil
import subprocess
import sys
import threading
import time
import urllib.parse
import urllib.request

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
VLLM_BUNDLE_NAME = "cosyvoice2_vllm_py311_bundle.tar.zst"
BASE_BUNDLE_NAME = "cosyvoice2_model_code.tar.zst"
VLLM_VENV = "/content/vllm_py311"

print(f"[ColabSetup] requested={engine_mode} | drive_token={'ON' if HAS_RCLONE_CONF else 'OFF'}", flush=True)

# If switching from Qwen3-TTS on the same warm T4, stop Qwen3 daemon first to free VRAM
subprocess.run(["pkill", "-f", "_qwen3_daemon.py"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
if os.path.exists("/tmp/qwen3_tts_daemon.sock"):
    try:
        os.remove("/tmp/qwen3_tts_daemon.sock")
    except OSError:
        pass


def run_hb(args, label="step", check=True, interval=15):
    ts = time.time()
    stop = threading.Event()

    def _beat():
        while not stop.wait(interval):
            print(f"[ColabSetup] {label} running... ({time.time()-ts:.0f}s)", flush=True)

    th = threading.Thread(target=_beat, daemon=True)
    th.start()
    try:
        return subprocess.run(args, check=check, capture_output=True, text=True)
    finally:
        stop.set()
        th.join(timeout=1)


def ensure_zstd():
    if not shutil.which("zstd"):
        run_hb(["apt-get", "update", "-qq"], label="apt-update", check=False)
        run_hb(["apt-get", "install", "-y", "-qq", "zstd"], label="apt-zstd", check=False)


def get_gdrive_access_token():
    """Parse OAuth token from ephemeral /tmp/rclone.conf (NO rclone binary — avoids Colab disconnects!)."""
    if not HAS_RCLONE_CONF:
        return None
    cp = configparser.ConfigParser()
    cp.read(RCLONE_CONF)
    if "gdrive" not in cp or "token" not in cp["gdrive"]:
        return None
    tok = json.loads(cp["gdrive"]["token"])
    if cp["gdrive"].get("client_id") and cp["gdrive"].get("client_secret") and tok.get("refresh_token"):
        data = urllib.parse.urlencode({
            "client_id": cp["gdrive"]["client_id"],
            "client_secret": cp["gdrive"]["client_secret"],
            "refresh_token": tok["refresh_token"],
            "grant_type": "refresh_token",
        }).encode()
        req = urllib.request.Request("https://oauth2.googleapis.com/token", data=data)
        with urllib.request.urlopen(req, timeout=30) as resp:
            return json.loads(resp.read().decode())["access_token"]
    return tok.get("access_token")


def gdrive_find_file_id(token, name, parent="root", is_folder=False):
    mime_cond = "and mimeType='application/vnd.google-apps.folder'" if is_folder else "and mimeType!='application/vnd.google-apps.folder'"
    q = urllib.parse.quote(f"name='{name}' and '{parent}' in parents {mime_cond} and trashed=false")
    req = urllib.request.Request(
        f"https://www.googleapis.com/drive/v3/files?q={q}&fields=files(id,name,size)",
        headers={"Authorization": f"Bearer {token}"},
    )
    with urllib.request.urlopen(req, timeout=30) as resp:
        files = json.loads(resp.read().decode()).get("files", [])
        return files[0] if files else None


def gdrive_download_cache(filename, dest_path):
    """Stream-download a snapshot from gdrive:ai-audiobook/cache/<filename> via pure Python HTTPS."""
    token = get_gdrive_access_token()
    if not token:
        return False, "缺少有效 Google Drive OAuth token"
    f_root = gdrive_find_file_id(token, "ai-audiobook", "root", is_folder=True)
    if not f_root:
        return False, "Drive 未找到 ai-audiobook 目录"
    f_cache = gdrive_find_file_id(token, "cache", f_root["id"], is_folder=True)
    if not f_cache:
        return False, "Drive 未找到 ai-audiobook/cache 目录"
    meta = gdrive_find_file_id(token, filename, f_cache["id"], is_folder=False)
    if not meta:
        return False, f"Drive 尚无快照 {filename}"
    total = int(meta.get("size") or 0)
    print(f"[ColabSetup] Downloading {filename} ({total/1e9:.2f} GB) via pure-Python Drive API...", flush=True)
    ts = time.time()
    req = urllib.request.Request(
        f"https://www.googleapis.com/drive/v3/files/{meta['id']}?alt=media",
        headers={"Authorization": f"Bearer {token}"},
    )
    got = 0
    last_log = 0
    with urllib.request.urlopen(req, timeout=300) as resp, open(dest_path, "wb") as out:
        while True:
            buf = resp.read(16 * 1024 * 1024)
            if not buf:
                break
            out.write(buf)
            got += len(buf)
            if got - last_log >= 512 * 1024 * 1024 or (total and got >= total):
                last_log = got
                print(f"[ColabSetup] ... pulled {got/1e9:.2f}/{total/1e9:.2f} GB ({time.time()-ts:.1f}s)", flush=True)
    print(f"[ColabSetup] Downloaded {filename} in {time.time()-ts:.1f}s", flush=True)
    return True, ""


def ensure_base_model():
    cosy_dir = "/content/CosyVoice"
    if not os.path.exists(cosy_dir):
        print("[ColabSetup] Cloning CosyVoice...", flush=True)
        run_hb(["git", "clone", "--depth", "1", "--recursive", "https://github.com/FunAudioLLM/CosyVoice.git", cosy_dir], label="clone-cosyvoice")
    model_dir = "/content/pretrained_models/CosyVoice2-0.5B"
    if os.path.exists(os.path.join(model_dir, "cosyvoice2.yaml")):
        return
    os.makedirs(model_dir, exist_ok=True)
    # HuggingFace direct download (~36s) is faster and avoids Drive token/rclone risk; falls back to Drive if HF fails
    print("[ColabSetup] Downloading FunAudioLLM/CosyVoice2-0.5B from HuggingFace (~36s)...", flush=True)
    run_hb([sys.executable, "-m", "pip", "install", "-q", "huggingface_hub==0.30.2"], label="pip-hfhub", check=False)
    dl = run_hb([
        sys.executable, "-c",
        "from huggingface_hub import snapshot_download; snapshot_download(repo_id='FunAudioLLM/CosyVoice2-0.5B', local_dir='/content/pretrained_models/CosyVoice2-0.5B', ignore_patterns=['*.md','*.jpg','*.png','asset/*'])"
    ], label="dl-hf-model", check=False)
    if dl.returncode == 0 and os.path.exists(os.path.join(model_dir, "cosyvoice2.yaml")):
        return
    ensure_zstd()
    ok, reason = gdrive_download_cache(BASE_BUNDLE_NAME, "/content/model_code.tar.zst")
    if ok:
        run_hb(["tar", "--zstd", "-xf", "/content/model_code.tar.zst", "-C", "/content"], label="extract-base-cache", check=True)
        os.remove("/content/model_code.tar.zst")
    else:
        raise RuntimeError(f"无法获取 CosyVoice2-0.5B 底包: HF failed + Drive ({reason})")


def install_lightweight_deps():
    print("[ColabSetup] Installing pinned lightweight inference deps...", flush=True)
    deps = [
        "huggingface_hub==0.30.2", "diffusers==0.32.2", "transformers==4.51.3",
        "soundfile", "librosa", "edge-tts", "nest_asyncio", "conformer==0.3.2",
        "hydra-core>=1.3.2", "HyperPyYAML>=1.2.2", "inflect>=7.3.1", "lightning>=2.2.4",
        "modelscope>=1.15.0", "networkx", "omegaconf>=2.3.0", "onnxruntime-gpu",
        "protobuf", "pyarrow==18.1.0", "setuptools<80", "pydantic", "rich", "wetext", "WeTextProcessing",
        "openai-whisper", "x-transformers", "pyworld", "gdown", "wget"
    ]
    run_hb([sys.executable, "-m", "pip", "install", "-q", *deps], label="pip-deps", check=False)


def repair_vllm_python_symlink(py_bin):
    """Ensure uv-managed Python 3.11 interpreter exists on a fresh Colab VM so venv symlinks work."""
    if os.path.exists(py_bin):
        return True, ""
    target_ver = "3.11.18"
    if os.path.islink(py_bin):
        link_target = os.readlink(py_bin)
        import re as _re
        m = _re.search(r"cpython-(3\.11\.\d+)", link_target)
        if m:
            target_ver = m.group(1)
    if not shutil.which("uv"):
        local_bin = "/root/.local/bin"
        if os.path.exists(os.path.join(local_bin, "uv")):
            os.environ["PATH"] = f"{local_bin}:{os.environ.get('PATH', '')}"
        else:
            run_hb(["bash", "-c", "curl -LsSf https://astral.sh/uv/install.sh | sh"], label="install-uv", check=False)
            os.environ["PATH"] = f"{local_bin}:{os.environ.get('PATH', '')}"
    print(f"[ColabSetup] Restoring uv Python {target_ver} for vLLM venv...", flush=True)
    run_hb(["uv", "python", "install", target_ver], label="uv-python-install", check=False)
    if os.path.exists(py_bin):
        return True, ""
    # Fallback: install any 3.11 and repoint venv symlinks + pyvenv.cfg
    run_hb(["uv", "python", "install", "3.11"], label="uv-python-311", check=False)
    found = run_hb(["uv", "python", "find", "3.11"], label="uv-python-find", check=False)
    real_py = found.stdout.strip().splitlines()[-1].strip() if found.returncode == 0 and found.stdout.strip() else ""
    if not real_py or not os.path.exists(real_py):
        return False, "uv 无法安装 Python 3.11 解释器"
    bin_dir = os.path.dirname(py_bin)
    for name in ("python", "python3", "python3.11"):
        p = os.path.join(bin_dir, name)
        if os.path.lexists(p):
            os.remove(p)
        os.symlink(real_py, p)
    cfg_path = os.path.join(VLLM_VENV, "pyvenv.cfg")
    if os.path.exists(cfg_path):
        lines = open(cfg_path, "r", encoding="utf-8").read().splitlines()
        new_home = os.path.dirname(os.path.realpath(real_py))
        lines = [f"home = {new_home}" if l.strip().startswith("home") else l for l in lines]
        open(cfg_path, "w", encoding="utf-8").write("\n".join(lines) + "\n")
    return os.path.exists(py_bin), "" if os.path.exists(py_bin) else "修复 Python 3.11 软链失败"


def try_restore_vllm_bundle():
    ensure_zstd()
    py_bin = os.path.join(VLLM_VENV, "bin", "python")
    if not os.path.lexists(py_bin):
        try:
            ok, reason = gdrive_download_cache(VLLM_BUNDLE_NAME, "/content/vllm_bundle.tar.zst")
        except Exception as e:
            return False, f"拉取 vLLM 快照异常: {str(e)[:120]}"
        if not ok:
            return False, reason
        run_hb(["tar", "--zstd", "-xf", "/content/vllm_bundle.tar.zst", "-C", "/content"], label="extract-vllm-cache", check=True)
        os.remove("/content/vllm_bundle.tar.zst")
    ok_py, py_err = repair_vllm_python_symlink(py_bin)
    if not ok_py:
        return False, py_err or "vLLM 快照解压后未找到 /content/vllm_py311/bin/python"
    check = run_hb([py_bin, "-c", "import torch, vllm; print(torch.__version__, vllm.__version__)"], label="verify-vllm-venv", check=False)
    if check.returncode != 0:
        return False, f"vLLM py3.11 环境自检失败: {check.stderr.strip()[:120]}"
    print(f"[ColabSetup] vLLM py3.11 bundle ready ({check.stdout.strip().splitlines()[-1]}) in {time.time()-t0:.1f}s!", flush=True)
    return True, ""


effective_mode = engine_mode
fallback_reason = ""

if engine_mode == "t4_vllm":
    ok, reason = try_restore_vllm_bundle()
    if ok:
        ensure_base_model()
        run_hb([sys.executable, "-m", "pip", "install", "-q", "edge-tts", "nest_asyncio", "soundfile"], label="pip-ref-deps", check=False)
    else:
        print(f"[ColabSetup] {reason} -> degrading cleanly to t4_2x", flush=True)
        effective_mode = "t4_2x"
        fallback_reason = reason
        ensure_base_model()
        install_lightweight_deps()
else:
    ensure_base_model()
    install_lightweight_deps()

metric = {
    "requestedMode": engine_mode,
    "effectiveMode": effective_mode,
    "elapsedSec": round(time.time() - t0, 2),
    "fallbackReason": fallback_reason,
}
print(f"[ColabSetupMetric] {json.dumps(metric, ensure_ascii=False)}", flush=True)
print(f"[ColabSetup] Ready ({effective_mode}) in {time.time()-t0:.1f}s", flush=True)
