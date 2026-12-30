# StillVoice "Studio Silence" — Modal Serverless Backend

Deploy-ready serverless voice enhancement API built on **Modal** ($30/mo free starter credits) with **strict zero retention** (every temporary file lives inside a deleted temp directory; nothing is written to Volumes, S3, or logs).

## Supported Modes

| `mode` | Model | License | Sample Rate | Compute | Est. Cost / Audio Hr* |
|---|---|---|---|---|---|
| `deepfilter` | DeepFilterNet3 | MIT / Apache-2.0 | 48 kHz | CPU (2 vCPU) | **~$0.009 / hr** |
| `mossformer` | ClearerVoice `MossFormer2_SE_48K` (+ optional `nara_wpe` dereverb) | Apache-2.0 (+ MIT) | 48 kHz | L4 GPU (or CPU via env) | **~$0.03–$0.05 / hr** |
| `resemble` | Resemble Enhance (overlap-add chunked, `denoise_only`/`lambd`/`tau`) | MIT | 44.1 kHz | L4 GPU (24 GB VRAM) | **~$0.05–$0.12 / hr** |
| `aicoustics` | ai-coustics SDK (`quail-voice-focus` → `quail-vf-2.3-l-16khz`, `sparrow` → `rook-ms-l-48khz`) | Commercial (30-day trial / BYO key) | 48 kHz out | CPU (2 vCPU) | **~$0.01 / hr + SDK license** |

\*Approximate effective cost assuming typical RTF on Modal L4 (~$0.80/hr GPU wall-clock) and CPU (~$0.047/core-hr). On Modal's **$30/mo free tier**, that equals **~600–3,000 audio hours/month** (scale-to-zero when idle = $0).

## Quick Deploy

```bash
# 1. Install Modal CLI locally
pip install modal

# 2. Authenticate with your Modal account
modal setup

# 3. (Recommended) Set an API key so only your app can call /enhance
modal secret create stillvoice-secrets STILLVOICE_API_KEY="replace-with-random-secret"

# 4. Deploy from clearvoice-studio/cloud-modal/
cd cloud-modal
modal deploy app.py
```

Modal prints your HTTPS base URL, e.g.:
```
https://<workspace>--stillvoice-studio-fastapi-app.modal.run
```

> **Tip:** To run `mossformer` on CPU instead of L4 GPU, set `STILLVOICE_MOSSFORMER_CPU=1` before deploying.

## Endpoints

### `GET /health`
Returns service status, supported modes, max upload size (200 MB / 60 min), `retention_policy: "zero-retention"`, and whether `X-API-Key` is required.

```bash
curl https://<your-url>.modal.run/health
```

### `POST /enhance`
Multipart form upload:

| Field | Type | Default | Description |
|---|---|---|---|
| `file` | file | *(required)* | Audio file (`wav`, `m4a`, `mp3`, `flac`, `ogg`, `opus`, `aac`, `3gp`, `webm`), ≤ 200 MB, ≤ 60 min |
| `mode` | string | `mossformer` | `mossformer` \| `resemble` \| `deepfilter` \| `aicoustics` |
| `aic_model` | string | `quail-voice-focus` | `aicoustics` only: `quail-voice-focus` (`quail-vf-2.3-l-16khz`) \| `sparrow` (`rook-ms-l-48khz`) |
| `X-AIC-License-Key` | header | *(required for `aicoustics`)* | User's ai-coustics SDK license key — **strictly per-request in memory; never logged, cached, or stored** |
| `denoise_only` | bool | `false` | `resemble` only: run denoiser stage without CFM enhancer |
| `wet_dry` | float | `1.0` | `0.0` (original) to `1.0` (fully enhanced) |
| `dereverb` | bool | `false` | Enable single-channel `nara_wpe` dereverb (best with `mossformer`) |
| `broadcast_dsp` | bool | `true` | Apply FFmpeg chain: `highpass=f=80`, boxy cut `300 Hz`, presence `4.5 kHz`, `acompressor`, `deesser`, `loudnorm=I=-16:LRA=11:TP=-1.5`, `alimiter=-1.0dB` |
| `output_format` | string | `wav` | `wav` (PCM16) or `m4a` (AAC 192 kbps) |
| `lambd` | float | `0.5` | `resemble` only: denoise/enhance balance (`0.0`–`1.0`) |
| `tau` | float | `0.5` | `resemble` only: CFM prior temperature (`0.0`–`1.0`) |

Example `curl` calls:

```bash
# Ultra-cheap 48 kHz DeepFilterNet3 (CPU)
curl -X POST "https://<your-url>.modal.run/enhance" \
  -H "X-API-Key: <your-secret>" \
  -F "file=@noisy.wav" \
  -F "mode=deepfilter" \
  -F "wet_dry=0.9" \
  -F "broadcast_dsp=true" \
  -F "output_format=m4a" \
  -o cleaned_df.m4a

# Studio MossFormer2_SE_48K + WPE Dereverb (L4 GPU)
curl -X POST "https://<your-url>.modal.run/enhance" \
  -H "X-API-Key: <your-secret>" \
  -F "file=@echo_room.m4a" \
  -F "mode=mossformer" \
  -F "dereverb=true" \
  -F "output_format=wav" \
  -o cleaned_moss.wav

# Resemble Enhance generative restoration (L4 GPU, chunked overlap-add)
curl -X POST "https://<your-url>.modal.run/enhance" \
  -H "X-API-Key: <your-secret>" \
  -F "file=@voice_memo.m4a" \
  -F "mode=resemble" \
  -F "denoise_only=false" \
  -F "lambd=0.6" \
  -F "tau=0.5" \
  -F "wet_dry=0.85" \
  -o cleaned_resemble.wav

# ai-coustics SDK pass-through (30-day free trial at ai-coustics.com; zero key storage)
curl -X POST "https://<your-url>.modal.run/enhance" \
  -H "X-API-Key: <your-secret>" \
  -H "X-AIC-License-Key: <your-aic-license-key>" \
  -F "file=@voice_memo.m4a" \
  -F "mode=aicoustics" \
  -F "aic_model=quail-voice-focus" \
  -F "output_format=wav" \
  -o cleaned_aic.wav
```

> **ai-coustics Privacy & Keys:** Get a 30-day trial key at `developers.ai-coustics.com`. Pass it per request via `X-AIC-License-Key`; the backend returns HTTP `400` if omitted on `mode=aicoustics`, never logs or persists the key, and drops the SDK `Enhancer` object immediately in `finally:`. Only public model artifact files are cached under `/tmp/stillvoice_aic_models`.

## Connecting to the StillVoice Android App

1. Open **StillVoice → Settings → Cloud "Studio Silence"**.
2. Paste your Modal base URL (no trailing slash):
   `https://<workspace>--stillvoice-studio-fastapi-app.modal.run`
3. Paste your `STILLVOICE_API_KEY` (if configured).
4. Enable the **Privacy Consent** toggle (uploads are sent only when you tap *Studio Cloud*).
5. Tap **Test Connection** — it calls `GET /health` and verifies `retention_policy == "zero-retention"`.

## Local Unit Tests

Pure DSP, overlap-add reconstruction, FFmpeg filter building, auth, sanitization, and temp cleanup tests run locally without Modal or PyTorch:

```bash
python test_local.py
```

## Zero-Retention Architecture

- Every upload and intermediate WAV is created inside a unique temp directory (`zero_retention_tempdir()` / `tempfile.mkdtemp()`).
- Responses use `StreamingResponse(iter_file_and_cleanup(...))` which deletes the entire temp directory inside a `finally:` block whether streaming finishes or the client disconnects early.
- No Modal Volumes, buckets, databases, or audio payload logs are used.
- `Cache-Control: no-store` and `X-StillVoice-Retention: zero-retention` are returned on responses.

> Note: No GPL Python packages are included in `requirements.txt`. System `ffmpeg` is installed inside the container image purely as an external CLI binary invoked via subprocess.
