# Paste into ONE Colab cell (GPU runtime: L4 or A100 recommended) and run.
import os, re, subprocess, secrets, time, glob

# ---- EDIT THESE ----
REPO_ID = "PUT_EXACT_HF_REPO_ID_HERE"      # e.g. "<user>/<model>-abliterated-GGUF"
FILE_GLOB = "*UD-Q4_K_XL*.gguf"            # quant to download (UD = Unsloth Dynamic)
CTX = 16384
N_CPU_MOE = 0   # T4 (16GB): try 20-30 to keep expert layers in system RAM; L4/A100: 0
# --------------------

subprocess.run("pip -q install huggingface_hub", shell=True, check=True)
from huggingface_hub import snapshot_download
path = snapshot_download(REPO_ID, allow_patterns=[FILE_GLOB], local_dir="/content/model")
ggufs = sorted(glob.glob(f"{path}/**/{FILE_GLOB}", recursive=True))
assert ggufs, "No GGUF matched; check REPO_ID / FILE_GLOB"
model = ggufs[0]  # for split files llama.cpp loads the rest from the first shard
print("Model:", model)

# Build llama.cpp with CUDA for the detected GPU only (faster build)
if not os.path.exists("/content/llama.cpp/build/bin/llama-server"):
    gpu = subprocess.run("nvidia-smi --query-gpu=name --format=csv,noheader", shell=True,
                         capture_output=True, text=True).stdout
    arch = "75" if "T4" in gpu else "89" if "L4" in gpu else "80" if "A100" in gpu else "native"
    print("GPU:", gpu.strip(), "-> arch", arch)
    subprocess.run("git clone --depth 1 https://github.com/ggml-org/llama.cpp /content/llama.cpp", shell=True, check=True)
    subprocess.run(f"cd /content/llama.cpp && cmake -B build -DGGML_CUDA=ON -DCMAKE_CUDA_ARCHITECTURES={arch} -DLLAMA_CURL=OFF && cmake --build build -j --target llama-server", shell=True, check=True)

api_key = secrets.token_urlsafe(24)
cmd = ["/content/llama.cpp/build/bin/llama-server", "-m", model, "-ngl", "99", "-c", str(CTX),
       "--host", "127.0.0.1", "--port", "8080", "--api-key", api_key, "--jinja", "-fa", "on"]
if N_CPU_MOE: cmd += ["--n-cpu-moe", str(N_CPU_MOE)]
srv = subprocess.Popen(cmd, stdout=open("/content/server.log", "w"), stderr=subprocess.STDOUT)

# Public HTTPS tunnel
if not os.path.exists("/content/cloudflared"):
    subprocess.run("wget -q -O /content/cloudflared https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-linux-amd64 && chmod +x /content/cloudflared", shell=True, check=True)
tun = subprocess.Popen(["/content/cloudflared", "tunnel", "--url", "http://127.0.0.1:8080"],
                       stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
url = None
for line in tun.stdout:
    m = re.search(r"https://[a-z0-9-]+\.trycloudflare\.com", line)
    if m: url = m.group(0); break
print("\n=== Enter these in the Android app ===\nURL: ", url, "\nKEY:", api_key)
print("Stop with Runtime > Disconnect and delete runtime to save compute units.")
while True: time.sleep(60)   # keep cell (and session) alive
