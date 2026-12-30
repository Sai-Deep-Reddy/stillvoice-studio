# StillVoice

Private, offline-first Android voice recorder and 3-stage voice-over studio (**Noise Removal**, **Voice Isolation**, **Voice Clarity**) with optional cloud enhancement (`Free Cloud`, `Modal`, `ai-coustics`).

## Key Features
- **Live Denoise while Recording:** Non-blocking streaming PCM16 capture (48 kHz WAV) paired with **`DPDFNet Baseline INT8`** (`~0.27× RT` on Dimensity 6020 — 3.7× faster than real-time) with a `PARTIAL_WAKE_LOCK` and `480 ms` coalesced batches. Keeps the untouched 48 kHz original alongside the cleaned copy.
- **3-Stage Offline Cleanup:**
  1. **Noise Removal:** `DPDFNet-2 48kHz` (HD offline), `DeepFilterNet3 48kHz` (fast long clips), `DPDFNet-2 Fast 16kHz`, `DPDFNet Baseline INT8`, `DPDFNet-8 48kHz`, or built-in DSP.
  2. **Voice Isolation:** `TEN VAD` (16 ms) / `Silero VAD` (32 ms) / adaptive RMS gate (`Quiet -30 dB` / `Silent -54 dB`).
  3. **Voice Clarity:** Broadcast EQ, gentle compression, de-esser, and `-16 LUFS` loudness normalization.
- **Model Comparison & Reset to Defaults:** Built-in ranked comparison sheet in **Settings → Model Comparison**, plus **Reset to Best Defaults** and **Background Battery (Unrestricted)** status check.
- **Optional Cloud Studio:** Zero-key public HuggingFace Space, self-hosted `cloud-modal/` backend (`Resemble`, `MossFormer2`, `DeepFilterNet3`), or `ai-coustics` pass-through.

## Measured On-Device Speeds (Vivo V2315 · Dimensity 6020 · 4 GB RAM)
| Model | Size | Speed | Best For |
| :--- | :--- | :--- | :--- |
| **DPDFNet-2 48kHz** | 10.6 MB | `~0.78× RT` | Best offline HD (`+41.8 dB` 3-step) |
| **DPDFNet Baseline INT8** | 2.9 MB | `~0.27× RT` | Best live (10–60+ min safe, `+21.9 dB`) |
| **DeepFilterNet3 48kHz** | 8.6 MB | `~0.26× RT` | Fast 48 kHz live & offline |
| **DPDFNet-2 Fast (16kHz)** | 10.2 MB | `0.53× / ~1.5× RT` | Reverb-heavy offline takes |
| **DPDFNet-8 48kHz** | 14.9 MB | `~1.8× RT` | Heaviest offline-only denoiser |
| **GTCRN Live (16kHz)** | 0.5 MB | `~0.10× RT` | Ultra-light battery saver |

## Build & Test
```powershell
cd android
gradle testDebugUnitTest assembleDebug --no-daemon
```
Latest debug APK and ZIP archive are attached to the **Releases** tab of this private repository.

## Project Layout
- `android/` — Native Kotlin + Jetpack Compose Android app (`sherpa-onnx` v2.0.4 + ONNX Runtime)
- `cloud-modal/` — Optional Modal GPU backend (`app.py`, `dsp.py`)
- `native-rust/` — Optional native Rust build notes
- `test-audio/` — Small sample audio fixtures for local benchmarks
