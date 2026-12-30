"""StillVoice "Studio Silence" — Modal Serverless Audio Enhancement Backend.

Designed for Modal's $30/mo free tier (~600–3,000 audio hours/month depending on mode)
with strict zero-retention temporary file handling and optional X-API-Key authentication.

Deploy:
    modal setup
    modal secret create stillvoice-secrets STILLVOICE_API_KEY=<your-strong-key>  # optional
    modal deploy app.py
"""

from __future__ import annotations

import os
import subprocess
import tempfile
import time
from pathlib import Path

import modal
from fastapi import FastAPI, File, Form, Header, HTTPException, UploadFile
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import JSONResponse, StreamingResponse

from dsp import (
    DEFAULT_AIC_MODEL,
    MAX_DURATION_SECONDS,
    MAX_UPLOAD_BYTES,
    MODEL_SAMPLE_RATES,
    OUTPUT_MIME_TYPES,
    RETENTION_POLICY,
    SERVICE_NAME,
    SERVICE_VERSION,
    SUPPORTED_AIC_MODELS,
    SUPPORTED_MODES,
    build_ffmpeg_encode_args,
    cleanup_path,
    describe_cloud_engine,
    iter_file_and_cleanup,
    mix_wet_dry,
    parse_bool_form,
    peak_normalize_safe,
    process_with_overlap_add,
    redact_secrets,
    resolve_aic_sdk_model,
    sanitize_filename,
    validate_aic_license_key,
    validate_audio_upload,
    validate_duration_seconds,
    validate_enhance_params,
    verify_api_key,
    zero_retention_tempdir,
)

# ---------------------------------------------------------------------------
# Modal App & Container Images (Zero GPL Python Libraries)
# ---------------------------------------------------------------------------

app = modal.App(SERVICE_NAME)

# Secret lookup is lazy in Modal; required_keys=[] lets the app deploy and run
# even if the user chooses not to create an API key secret for personal testing.
optional_secret = modal.Secret.from_name("stillvoice-secrets", required_keys=[])

# Optional CPU fallback toggle for MossFormer2 if running without GPU quota.
MOSSFORMER_GPU = None if os.environ.get("STILLVOICE_MOSSFORMER_CPU") == "1" else "L4"

base_apt_deps = ("ffmpeg", "libsndfile1")

# Lightweight CPU image for FastAPI gateway, upload validation, and FFmpeg DSP.
gateway_image = (
    modal.Image.debian_slim(python_version="3.11")
    .apt_install(*base_apt_deps)
    .pip_install(
        "fastapi>=0.115.0,<1.0.0",
        "python-multipart>=0.0.12,<1.0.0",
        "uvicorn>=0.32.0,<1.0.0",
        "numpy>=1.26.4,<2.0.0",
        "soundfile>=0.12.1,<1.0.0",
    )
    .add_local_file("dsp.py", remote_path="/root/dsp.py")
)

# DeepFilterNet3 (MIT / Apache-2.0, 48 kHz) — ultra-cheap CPU path (~$0.009/audio-hr).
deepfilter_image = (
    modal.Image.debian_slim(python_version="3.11")
    .apt_install(*base_apt_deps)
    .pip_install(
        "numpy>=1.26.4,<2.0.0",
        "scipy>=1.13.1,<2.0.0",
        "soundfile>=0.12.1,<1.0.0",
        "torch>=2.2.0,<2.6.0",
        "torchaudio>=2.2.0,<2.6.0",
        "deepfilternet==0.5.6",
        "nara-wpe==0.0.11",
        extra_index_url="https://download.pytorch.org/whl/cpu",
    )
    .add_local_file("dsp.py", remote_path="/root/dsp.py")
)

# ClearerVoice-Studio MossFormer2_SE_48K (Apache-2.0, 48 kHz) + nara_wpe dereverb (MIT).
mossformer_image = (
    modal.Image.debian_slim(python_version="3.11")
    .apt_install(*base_apt_deps)
    .pip_install(
        "numpy>=1.26.4,<2.0.0",
        "scipy>=1.13.1,<2.0.0",
        "soundfile>=0.12.1,<1.0.0",
        "torch>=2.2.0,<2.6.0",
        "torchaudio>=2.2.0,<2.6.0",
        "clearvoice==0.1.2",
        "nara-wpe==0.0.11",
    )
    .add_local_file("dsp.py", remote_path="/root/dsp.py")
)

# Resemble Enhance (MIT, 44.1 kHz) — chunked overlap-add for L4 VRAM safety.
resemble_image = (
    modal.Image.debian_slim(python_version="3.11")
    .apt_install(*base_apt_deps)
    .pip_install(
        "numpy>=1.26.4,<2.0.0",
        "scipy>=1.13.1,<2.0.0",
        "soundfile>=0.12.1,<1.0.0",
        "torch>=2.2.0,<2.6.0",
        "torchaudio>=2.2.0,<2.6.0",
        "resemble-enhance==0.0.1",
        "nara-wpe==0.0.11",
    )
    .add_local_file("dsp.py", remote_path="/root/dsp.py")
)

# ai-coustics SDK (commercial trial/license pass-through, CPU, zero key persistence).
aicoustics_image = (
    modal.Image.debian_slim(python_version="3.11")
    .apt_install(*base_apt_deps)
    .pip_install(
        "numpy>=1.26.4,<2.0.0",
        "scipy>=1.13.1,<2.0.0",
        "soundfile>=0.12.1,<1.0.0",
        "aic-sdk==4.0.0",
    )
    .add_local_file("dsp.py", remote_path="/root/dsp.py")
)


# ---------------------------------------------------------------------------
# Internal FFmpeg & Audio I/O Helpers (Zero Retention)
# ---------------------------------------------------------------------------

def _decode_to_mono_wav(src_path: Path, dst_path: Path, sample_rate: int) -> float:
    """Decode any supported audio input to mono PCM float32 WAV and return duration (s)."""
    cmd = [
        "ffmpeg",
        "-y",
        "-hide_banner",
        "-loglevel",
        "error",
        "-i",
        str(src_path),
        "-vn",
        "-ac",
        "1",
        "-ar",
        str(int(sample_rate)),
        "-c:a",
        "pcm_f32le",
        str(dst_path),
    ]
    try:
        proc = subprocess.run(cmd, capture_output=True, text=True, check=False, timeout=120)
    except subprocess.TimeoutExpired as exc:
        raise ValueError("Audio decoding timed out after 120s (corrupt or unsupported container).") from exc
    if proc.returncode != 0:
        raise ValueError(f"Failed to decode uploaded audio: {proc.stderr.strip()[:300]}")

    import soundfile as sf

    info = sf.info(str(dst_path))
    validate_duration_seconds(float(info.duration), MAX_DURATION_SECONDS)
    return float(info.duration)


def _apply_dereverb_wpe(mono_audio, sample_rate: int):
    """Apply optional single-channel nara_wpe dereverberation safely."""
    import numpy as np
    from nara_wpe import np_wpe
    from nara_wpe.utils import istft, stft

    arr = np.asarray(mono_audio, dtype=np.float64)
    # Require at least ~0.5 s of audio so WPE taps remain numerically stable.
    if arr.size < sample_rate // 2 or float(np.max(np.abs(arr))) < 1e-6:
        return arr.astype(np.float32)

    try:
        # nara_wpe utils.stft returns (frames, freq_bins); WPE expects (freq_bins, frames) for 1ch.
        y_stft = stft(arr, size=512, shift=128).T
        z_stft = np_wpe.wpe(y_stft, taps=10, delay=3, iterations=3)
        derev = istft(z_stft.T, size=512, shift=128)
        if derev.shape[0] >= arr.shape[0]:
            derev = derev[: arr.shape[0]]
        else:
            derev = np.pad(derev, (0, arr.shape[0] - derev.shape[0]), mode="constant")
        derev = np.nan_to_num(derev, nan=0.0, posinf=0.0, neginf=0.0)
        return derev.astype(np.float32)
    except Exception:
        # Never abort enhancement if an unusual clip destabilizes WPE covariance inversion.
        return arr.astype(np.float32)


def _postprocess_and_encode(
    enhanced_path: Path,
    out_path: Path,
    output_format: str,
    sample_rate: int,
    broadcast_dsp: bool,
) -> None:
    """Apply optional FFmpeg broadcast DSP chain and encode WAV/M4A."""
    cmd = build_ffmpeg_encode_args(
        input_path=enhanced_path,
        output_path=out_path,
        output_format=output_format,
        sample_rate=sample_rate,
        broadcast_dsp=broadcast_dsp,
        m4a_bitrate="192k",
    )
    try:
        proc = subprocess.run(cmd, capture_output=True, text=True, check=False, timeout=300)
    except subprocess.TimeoutExpired as exc:
        raise RuntimeError("FFmpeg post-processing timed out after 300s.") from exc
    if proc.returncode != 0:
        raise RuntimeError(f"FFmpeg post-processing failed: {proc.stderr.strip()[:300]}")


# ---------------------------------------------------------------------------
# Worker 1: ClearerVoice-Studio MossFormer2_SE_48K (Apache-2.0, 48 kHz)
# ---------------------------------------------------------------------------

@app.cls(
    image=mossformer_image,
    gpu=MOSSFORMER_GPU,
    cpu=2.0,
    memory=8192,
    scaledown_window=90,
    max_containers=3,
    timeout=900,
)
class MossFormerWorker:
    @modal.enter()
    def load(self) -> None:
        from clearvoice import ClearVoice

        self.model = ClearVoice(
            task="speech_enhancement",
            model_names=["MossFormer2_SE_48K"],
        )

    @modal.method()
    def enhance_bytes(
        self,
        raw_audio: bytes,
        ext: str,
        wet_dry: float = 1.0,
        dereverb: bool = False,
        broadcast_dsp: bool = True,
        output_format: str = "wav",
    ) -> bytes:
        import numpy as np
        import soundfile as sf

        sr = MODEL_SAMPLE_RATES["mossformer"]
        with zero_retention_tempdir(prefix="sv_moss_") as tmp:
            src_path = tmp / f"input{ext}"
            dry_path = tmp / "dry_48k.wav"
            pre_path = tmp / "pre_48k.wav"
            raw_out_path = tmp / "wet_raw.wav"
            mixed_path = tmp / "mixed_48k.wav"
            final_path = tmp / f"final.{output_format}"

            src_path.write_bytes(raw_audio)
            _decode_to_mono_wav(src_path, dry_path, sr)
            dry_wav, _ = sf.read(str(dry_path), dtype="float32")
            if dry_wav.ndim > 1:
                dry_wav = dry_wav[:, 0]

            model_input = dry_wav
            if dereverb:
                model_input = _apply_dereverb_wpe(dry_wav, sr)

            sf.write(str(pre_path), model_input, sr, subtype="FLOAT")

            # Run ClearerVoice-Studio MossFormer2_SE_48K
            out_wav = self.model(input_path=str(pre_path), online_write=False)
            self.model.write(out_wav, output_path=str(raw_out_path))

            wet_wav, wet_sr = sf.read(str(raw_out_path), dtype="float32")
            if wet_wav.ndim > 1:
                wet_wav = wet_wav.mean(axis=1)
            if wet_sr != sr:
                import scipy.signal

                gcd = int(np.gcd(sr, wet_sr))
                wet_wav = scipy.signal.resample_poly(wet_wav, sr // gcd, wet_sr // gcd).astype(np.float32)

            mixed = mix_wet_dry(dry_wav, wet_wav, wet_dry)
            mixed = peak_normalize_safe(mixed, ceiling_db=-1.0)
            sf.write(str(mixed_path), mixed, sr, subtype="FLOAT")

            _postprocess_and_encode(mixed_path, final_path, output_format, sr, broadcast_dsp)
            return final_path.read_bytes()


# ---------------------------------------------------------------------------
# Worker 2: Resemble Enhance (MIT, 44.1 kHz, overlap-add chunked for L4 VRAM)
# ---------------------------------------------------------------------------

@app.cls(
    image=resemble_image,
    gpu="L4",
    cpu=2.0,
    memory=12288,
    scaledown_window=90,
    max_containers=2,
    timeout=1200,
)
class ResembleWorker:
    @modal.enter()
    def load(self) -> None:
        import torch

        self.device = "cuda" if torch.cuda.is_available() else "cpu"
        # Warm import so the first request pays minimal Python overhead.
        from resemble_enhance.enhancer import inference as _re_inf  # noqa: F401

    @modal.method()
    def enhance_bytes(
        self,
        raw_audio: bytes,
        ext: str,
        denoise_only: bool = False,
        wet_dry: float = 1.0,
        dereverb: bool = False,
        broadcast_dsp: bool = True,
        output_format: str = "wav",
        lambd: float = 0.5,
        tau: float = 0.5,
    ) -> bytes:
        import numpy as np
        import scipy.signal
        import soundfile as sf
        import torch
        from resemble_enhance.enhancer.inference import denoise as re_denoise
        from resemble_enhance.enhancer.inference import enhance as re_enhance

        sr = MODEL_SAMPLE_RATES["resemble"]  # 44100 Hz
        with zero_retention_tempdir(prefix="sv_resemble_") as tmp:
            src_path = tmp / f"input{ext}"
            dry_path = tmp / "dry_44k.wav"
            mixed_path = tmp / "mixed_44k.wav"
            final_path = tmp / f"final.{output_format}"

            src_path.write_bytes(raw_audio)
            _decode_to_mono_wav(src_path, dry_path, sr)
            dry_wav, _ = sf.read(str(dry_path), dtype="float32")
            if dry_wav.ndim > 1:
                dry_wav = dry_wav[:, 0]

            model_input = _apply_dereverb_wpe(dry_wav, sr) if dereverb else dry_wav

            def _run_chunk(chunk_np: np.ndarray) -> np.ndarray:
                chunk_t = torch.from_numpy(np.ascontiguousarray(chunk_np, dtype=np.float32))
                with torch.inference_mode():
                    if denoise_only:
                        wav_out, out_sr = re_denoise(chunk_t, sr, self.device)
                    else:
                        wav_out, out_sr = re_enhance(
                            dwav=chunk_t,
                            sr=sr,
                            device=self.device,
                            nfe=64,
                            solver="midpoint",
                            lambd=float(lambd),
                            tau=float(tau),
                        )
                out_np = wav_out.detach().cpu().numpy().astype(np.float32).reshape(-1)
                if int(out_sr) != sr:
                    gcd = int(np.gcd(sr, int(out_sr)))
                    out_np = scipy.signal.resample_poly(out_np, sr // gcd, int(out_sr) // gcd).astype(np.float32)
                if torch.cuda.is_available():
                    torch.cuda.empty_cache()
                return out_np

            # 20 s chunks with 1 s raised-cosine overlap keep peak VRAM well inside L4 (24 GB).
            wet_wav = process_with_overlap_add(
                model_input,
                sample_rate=sr,
                fn=_run_chunk,
                chunk_seconds=20.0,
                overlap_seconds=1.0,
            )

            mixed = mix_wet_dry(dry_wav, wet_wav, wet_dry)
            mixed = peak_normalize_safe(mixed, ceiling_db=-1.0)
            sf.write(str(mixed_path), mixed, sr, subtype="FLOAT")

            _postprocess_and_encode(mixed_path, final_path, output_format, sr, broadcast_dsp)
            return final_path.read_bytes()


# ---------------------------------------------------------------------------
# Worker 3: DeepFilterNet3 (MIT/Apache-2.0, 48 kHz) — Ultra-Cheap CPU Path
# ---------------------------------------------------------------------------

@app.cls(
    image=deepfilter_image,
    cpu=2.0,
    memory=2048,
    scaledown_window=120,
    max_containers=8,
    timeout=900,
)
class DeepFilterWorker:
    @modal.enter()
    def load(self) -> None:
        from df.enhance import init_df

        self.model, self.df_state, _ = init_df()

    @modal.method()
    def enhance_bytes(
        self,
        raw_audio: bytes,
        ext: str,
        wet_dry: float = 1.0,
        dereverb: bool = False,
        broadcast_dsp: bool = True,
        output_format: str = "wav",
    ) -> bytes:
        import numpy as np
        import soundfile as sf
        import torch
        from df.enhance import enhance as df_enhance

        sr = MODEL_SAMPLE_RATES["deepfilter"]  # 48000 Hz
        with zero_retention_tempdir(prefix="sv_df_") as tmp:
            src_path = tmp / f"input{ext}"
            dry_path = tmp / "dry_48k.wav"
            mixed_path = tmp / "mixed_48k.wav"
            final_path = tmp / f"final.{output_format}"

            src_path.write_bytes(raw_audio)
            _decode_to_mono_wav(src_path, dry_path, sr)
            dry_wav, _ = sf.read(str(dry_path), dtype="float32")
            if dry_wav.ndim > 1:
                dry_wav = dry_wav[:, 0]

            model_input = _apply_dereverb_wpe(dry_wav, sr) if dereverb else dry_wav

            # DeepFilterNet expects shape (channels, samples) float32 tensor at 48 kHz.
            tensor_in = torch.from_numpy(np.ascontiguousarray(model_input, dtype=np.float32)).unsqueeze(0)
            enhanced_t = df_enhance(self.model, self.df_state, tensor_in)
            wet_wav = enhanced_t.squeeze(0).detach().cpu().numpy().astype(np.float32)

            mixed = mix_wet_dry(dry_wav, wet_wav, wet_dry)
            mixed = peak_normalize_safe(mixed, ceiling_db=-1.0)
            sf.write(str(mixed_path), mixed, sr, subtype="FLOAT")

            _postprocess_and_encode(mixed_path, final_path, output_format, sr, broadcast_dsp)
            return final_path.read_bytes()


# ---------------------------------------------------------------------------
# Worker 4: ai-coustics SDK (per-request X-AIC-License-Key, strictly zero-retention)
# ---------------------------------------------------------------------------

@app.cls(
    image=aicoustics_image,
    cpu=2.0,
    memory=2048,
    scaledown_window=120,
    max_containers=8,
    timeout=900,
)
class AiCousticsWorker:
    @modal.method()
    def enhance_bytes(
        self,
        raw_audio: bytes,
        ext: str,
        aic_license_key: str,
        aic_model: str = DEFAULT_AIC_MODEL,
        wet_dry: float = 1.0,
        broadcast_dsp: bool = True,
        output_format: str = "wav",
    ) -> bytes:
        import aic_sdk as aic
        import numpy as np
        import scipy.signal
        import soundfile as sf

        key = validate_aic_license_key("aicoustics", aic_license_key)
        assert key is not None
        sdk_model_id, target_sr = resolve_aic_sdk_model(aic_model)
        out_sr = MODEL_SAMPLE_RATES["aicoustics"]  # 48 kHz output container

        # Public model artifact cache only (never contains user audio or license keys).
        model_cache_dir = Path("/tmp/stillvoice_aic_models")
        model_cache_dir.mkdir(parents=True, exist_ok=True)

        enhancer = None
        try:
            model_path = aic.Model.download(sdk_model_id, str(model_cache_dir))
            model = aic.Model.from_file(model_path)
            config = aic.AudioConfig.optimal(model)
            model_sr = int(getattr(config, "sample_rate", target_sr))
            block_size = int(getattr(config, "block_size", 480))
            enhancer = aic.Enhancer(model, key, config)

            with zero_retention_tempdir(prefix="sv_aic_") as tmp:
                src_path = tmp / f"input{ext}"
                dry_path = tmp / "dry_in.wav"
                mixed_path = tmp / "mixed_out.wav"
                final_path = tmp / f"final.{output_format}"

                src_path.write_bytes(raw_audio)
                _decode_to_mono_wav(src_path, dry_path, model_sr)
                dry_wav, _ = sf.read(str(dry_path), dtype="float32")
                if dry_wav.ndim > 1:
                    dry_wav = dry_wav[:, 0]

                total_len = dry_wav.shape[0]
                if block_size <= 0:
                    raise RuntimeError("Invalid ai-coustics block_size returned by SDK.")

                pad_len = (block_size - (total_len % block_size)) % block_size
                padded = np.pad(dry_wav, (0, pad_len), mode="constant") if pad_len else dry_wav
                out_chunks = []
                for start in range(0, padded.shape[0], block_size):
                    block = np.ascontiguousarray(padded[start : start + block_size], dtype=np.float32)
                    processed = enhancer.process(block)
                    out_chunks.append(np.asarray(processed, dtype=np.float32).reshape(-1))
                wet_wav = np.concatenate(out_chunks, axis=0)[:total_len] if out_chunks else dry_wav.copy()

                mixed = mix_wet_dry(dry_wav, wet_wav, wet_dry)
                if model_sr != out_sr:
                    gcd = int(np.gcd(out_sr, model_sr))
                    mixed = scipy.signal.resample_poly(
                        mixed, out_sr // gcd, model_sr // gcd
                    ).astype(np.float32)

                mixed = peak_normalize_safe(mixed, ceiling_db=-1.0)
                sf.write(str(mixed_path), mixed, out_sr, subtype="FLOAT")

                _postprocess_and_encode(mixed_path, final_path, output_format, out_sr, broadcast_dsp)
                return final_path.read_bytes()
        except Exception as exc:
            safe_msg = redact_secrets(str(exc), key)
            raise RuntimeError(f"ai-coustics processing failed: {safe_msg}") from None
        finally:
            # Drop SDK instance holding the per-request license key immediately.
            enhancer = None
            del key


# ---------------------------------------------------------------------------
# FastAPI Web Gateway (CPU-only, scales to zero)
# ---------------------------------------------------------------------------

web_app = FastAPI(
    title="StillVoice Studio Silence API",
    version=SERVICE_VERSION,
    description="Zero-retention serverless speech denoising & vocal clarity backend.",
)

web_app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_methods=["GET", "POST", "OPTIONS"],
    allow_headers=["*"],
    expose_headers=[
        "Content-Disposition",
        "X-StillVoice-Mode",
        "X-StillVoice-Engine",
        "X-StillVoice-Sample-Rate",
        "X-StillVoice-Duration-Ms",
        "X-StillVoice-Lufs",
        "X-StillVoice-Retention",
        "X-StillVoice-Elapsed-Ms",
    ],
)


def _check_auth(x_api_key: str | None) -> None:
    expected = os.environ.get("STILLVOICE_API_KEY")
    if not verify_api_key(x_api_key, expected):
        raise HTTPException(status_code=401, detail="Invalid or missing X-API-Key header.")


@web_app.get("/health")
def health() -> JSONResponse:
    """Service health, limits, supported modes, and retention policy."""
    auth_required = bool((os.environ.get("STILLVOICE_API_KEY") or "").strip())
    return JSONResponse(
        content={
            "status": "ok",
            "service": SERVICE_NAME,
            "version": SERVICE_VERSION,
            "supported_modes": list(SUPPORTED_MODES),
            "supported_aic_models": list(SUPPORTED_AIC_MODELS),
            "model_sample_rates": MODEL_SAMPLE_RATES,
            "max_upload_bytes": MAX_UPLOAD_BYTES,
            "max_upload_mb": MAX_UPLOAD_BYTES // (1024 * 1024),
            "max_duration_seconds": int(MAX_DURATION_SECONDS),
            "retention_policy": RETENTION_POLICY,
            "auth_required": auth_required,
        }
    )


@web_app.post("/enhance")
async def enhance_endpoint(
    file: UploadFile = File(...),
    mode: str = Form("mossformer"),
    denoise_only: str = Form("false"),
    wet_dry: float = Form(1.0),
    dereverb: str = Form("false"),
    broadcast_dsp: str = Form("true"),
    output_format: str = Form("wav"),
    lambd: float = Form(0.5),
    tau: float = Form(0.5),
    aic_model: str = Form(DEFAULT_AIC_MODEL),
    x_api_key: str | None = Header(default=None, alias="X-API-Key"),
    x_aic_license_key: str | None = Header(default=None, alias="X-AIC-License-Key"),
):
    """Enhance an uploaded audio file with strict zero-retention cleanup."""
    _check_auth(x_api_key)

    t0 = time.perf_counter()
    try:
        params = validate_enhance_params(
            mode=mode,
            wet_dry=wet_dry,
            output_format=output_format,
            lambd=lambd,
            tau=tau,
            aic_model=aic_model,
        )
        denoise_only_flag = parse_bool_form(denoise_only, default=False)
        dereverb_flag = parse_bool_form(dereverb, default=False)
        broadcast_dsp_flag = parse_bool_form(broadcast_dsp, default=True)
        validated_aic_key = validate_aic_license_key(str(params["mode"]), x_aic_license_key)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc

    norm_mode = str(params["mode"])
    norm_format = str(params["output_format"])
    norm_wet_dry = float(params["wet_dry"])
    norm_lambd = float(params["lambd"])
    norm_tau = float(params["tau"])
    norm_aic_model = str(params["aic_model"])

    # Stream upload to a strictly cleaned temp dir to enforce size limit before loading RAM.
    response_dir = Path(tempfile.mkdtemp(prefix="sv_resp_"))
    cleanup_transferred = False
    try:
        in_path = response_dir / "upload.bin"
        total_bytes = 0
        with open(in_path, "wb") as out_fh:
            while True:
                chunk = await file.read(1024 * 1024)
                if not chunk:
                    break
                total_bytes += len(chunk)
                if total_bytes > MAX_UPLOAD_BYTES:
                    raise HTTPException(
                        status_code=413,
                        detail=f"File exceeds {MAX_UPLOAD_BYTES // (1024 * 1024)} MB limit.",
                    )
                out_fh.write(chunk)

        ext = validate_audio_upload(
            filename=file.filename,
            content_type=file.content_type,
            size_bytes=total_bytes,
            max_bytes=MAX_UPLOAD_BYTES,
        )

        # Pre-check duration on the gateway CPU before spinning up a GPU worker.
        probe_wav = response_dir / "probe.wav"
        duration_sec = _decode_to_mono_wav(in_path, probe_wav, 16000)
        cleanup_path(probe_wav)

        raw_bytes = in_path.read_bytes()
        cleanup_path(in_path)

        if norm_mode == "mossformer":
            enhanced_bytes = MossFormerWorker().enhance_bytes.remote(
                raw_audio=raw_bytes,
                ext=ext,
                wet_dry=norm_wet_dry,
                dereverb=dereverb_flag,
                broadcast_dsp=broadcast_dsp_flag,
                output_format=norm_format,
            )
        elif norm_mode == "resemble":
            enhanced_bytes = ResembleWorker().enhance_bytes.remote(
                raw_audio=raw_bytes,
                ext=ext,
                denoise_only=denoise_only_flag,
                wet_dry=norm_wet_dry,
                dereverb=dereverb_flag,
                broadcast_dsp=broadcast_dsp_flag,
                output_format=norm_format,
                lambd=norm_lambd,
                tau=norm_tau,
            )
        elif norm_mode == "aicoustics":
            assert validated_aic_key is not None
            enhanced_bytes = AiCousticsWorker().enhance_bytes.remote(
                raw_audio=raw_bytes,
                ext=ext,
                aic_license_key=validated_aic_key,
                aic_model=norm_aic_model,
                wet_dry=norm_wet_dry,
                broadcast_dsp=broadcast_dsp_flag,
                output_format=norm_format,
            )
            validated_aic_key = None
        else:
            enhanced_bytes = DeepFilterWorker().enhance_bytes.remote(
                raw_audio=raw_bytes,
                ext=ext,
                wet_dry=norm_wet_dry,
                dereverb=dereverb_flag,
                broadcast_dsp=broadcast_dsp_flag,
                output_format=norm_format,
            )

        out_path = response_dir / f"output.{norm_format}"
        out_path.write_bytes(enhanced_bytes)

        elapsed_ms = int((time.perf_counter() - t0) * 1000)
        duration_ms = int(round(duration_sec * 1000.0))
        engine_label = describe_cloud_engine(
            norm_mode,
            aic_model=norm_aic_model,
            dereverb=dereverb_flag,
            denoise_only=denoise_only_flag,
        )
        out_filename = sanitize_filename(
            file.filename,
            output_format=norm_format,
            suffix=f"_{norm_mode}",
        )
        headers = {
            "Content-Disposition": f'attachment; filename="{out_filename}"',
            "Content-Length": str(len(enhanced_bytes)),
            "X-StillVoice-Mode": norm_mode,
            "X-StillVoice-Engine": engine_label,
            "X-StillVoice-Sample-Rate": str(MODEL_SAMPLE_RATES[norm_mode]),
            "X-StillVoice-Duration-Ms": str(duration_ms),
            "X-StillVoice-Retention": RETENTION_POLICY,
            "X-StillVoice-Elapsed-Ms": str(elapsed_ms),
            "Cache-Control": "no-store",
        }
        if broadcast_dsp_flag:
            headers["X-StillVoice-Lufs"] = "-16.0"

        cleanup_transferred = True
        return StreamingResponse(
            iter_file_and_cleanup(out_path, response_dir),
            media_type=OUTPUT_MIME_TYPES[norm_format],
            headers=headers,
        )
    except HTTPException:
        raise
    except ValueError as exc:
        safe_err = redact_secrets(str(exc), x_aic_license_key, x_api_key)
        raise HTTPException(status_code=400, detail=safe_err) from exc
    except Exception as exc:
        safe_err = redact_secrets(str(exc), x_aic_license_key, x_api_key)
        raise HTTPException(status_code=500, detail=f"Enhancement failed: {safe_err}") from exc
    finally:
        await file.close()
        if not cleanup_transferred:
            cleanup_path(response_dir)


@app.function(
    image=gateway_image,
    cpu=1.0,
    memory=1024,
    scaledown_window=120,
    max_containers=4,
    timeout=1200,
    secrets=[optional_secret],
)
@modal.asgi_app()
def fastapi_app():
    return web_app
