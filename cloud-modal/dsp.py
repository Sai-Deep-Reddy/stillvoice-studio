"""Pure, reusable DSP, validation, and zero-retention helpers for StillVoice Cloud.

This module intentionally depends only on the Python standard library and NumPy so it
can be unit-tested locally without Modal, PyTorch, or GPU dependencies.
"""

from __future__ import annotations

import hmac
import math
import os
import re
import shutil
import tempfile
from contextlib import contextmanager
from pathlib import Path
from typing import Iterator

import numpy as np

# ---------------------------------------------------------------------------
# Public constants shared with FastAPI endpoints
# ---------------------------------------------------------------------------

SERVICE_NAME = "stillvoice-studio"
SERVICE_VERSION = "1.0.0"
RETENTION_POLICY = "zero-retention"

SUPPORTED_MODES: tuple[str, ...] = ("mossformer", "resemble", "deepfilter", "aicoustics")
SUPPORTED_OUTPUT_FORMATS: tuple[str, ...] = ("wav", "m4a")
SUPPORTED_AIC_MODELS: tuple[str, ...] = ("quail-voice-focus", "sparrow")
DEFAULT_AIC_MODEL: str = "quail-voice-focus"

# Verified aic-sdk 4.0.0 model artifact IDs (sparrow maps to rook-ms-l-48khz replacement).
AIC_SDK_MODEL_MAP: dict[str, tuple[str, int]] = {
    "quail-voice-focus": ("quail-vf-2.3-l-16khz", 16000),
    "sparrow": ("rook-ms-l-48khz", 48000),
}

MODEL_SAMPLE_RATES: dict[str, int] = {
    "mossformer": 48000,
    "resemble": 44100,
    "deepfilter": 48000,
    "aicoustics": 48000,
}

MAX_UPLOAD_BYTES: int = 200 * 1024 * 1024  # 200 MB
MAX_DURATION_SECONDS: float = 60.0 * 60.0  # 60 minutes

ALLOWED_AUDIO_EXTENSIONS: frozenset[str] = frozenset(
    {
        ".wav",
        ".wave",
        ".m4a",
        ".mp3",
        ".flac",
        ".ogg",
        ".opus",
        ".aac",
        ".3gp",
        ".webm",
    }
)

ALLOWED_AUDIO_MIMES: frozenset[str] = frozenset(
    {
        "audio/wav",
        "audio/x-wav",
        "audio/wave",
        "audio/vnd.wave",
        "audio/mp4",
        "audio/x-m4a",
        "audio/m4a",
        "audio/aac",
        "audio/x-aac",
        "audio/mpeg",
        "audio/mp3",
        "audio/flac",
        "audio/x-flac",
        "audio/ogg",
        "audio/opus",
        "audio/3gpp",
        "audio/webm",
        "video/webm",
        "application/octet-stream",
    }
)

OUTPUT_MIME_TYPES: dict[str, str] = {
    "wav": "audio/wav",
    "m4a": "audio/mp4",
}

_SAFE_STEM_RE = re.compile(r"[^A-Za-z0-9._-]+")
_WINDOWS_DRIVE_RE = re.compile(r"^[A-Za-z]:")


# ---------------------------------------------------------------------------
# Wet / Dry Mixing
# ---------------------------------------------------------------------------

def mix_wet_dry(dry: np.ndarray, wet: np.ndarray, wet_dry: float) -> np.ndarray:
    """Safely blend dry (original) and wet (enhanced) audio signals.

    Args:
        dry: Original waveform array, shape ``(N,)`` or ``(N, C)`` / ``(C, N)``.
        wet: Processed waveform array with matching channel layout.
        wet_dry: Mix ratio in ``[0.0, 1.0]``. ``0.0`` returns dry, ``1.0`` returns wet.

    Returns:
        Blended ``float32`` waveform matching ``dry.shape`` and clipped safely to ``[-1.0, 1.0]``.
    """
    if not isinstance(wet_dry, (int, float)) or not math.isfinite(wet_dry):
        raise ValueError(f"wet_dry must be a finite float in [0.0, 1.0], got {wet_dry!r}")
    if wet_dry < 0.0 or wet_dry > 1.0:
        raise ValueError(f"wet_dry must be within [0.0, 1.0], got {wet_dry!r}")

    dry_arr = np.asarray(dry, dtype=np.float64)
    wet_arr = np.asarray(wet, dtype=np.float64)

    if dry_arr.ndim != wet_arr.ndim:
        raise ValueError(
            f"dry and wet must have the same number of dimensions, "
            f"got {dry_arr.shape} vs {wet_arr.shape}"
        )

    # Align length along the last axis (handles minor STFT/model frame rounding).
    if dry_arr.shape != wet_arr.shape:
        if dry_arr.ndim == 1:
            target = dry_arr.shape[0]
            if wet_arr.shape[0] >= target:
                wet_arr = wet_arr[:target]
            else:
                wet_arr = np.pad(wet_arr, (0, target - wet_arr.shape[0]), mode="constant")
        elif dry_arr.ndim == 2 and dry_arr.shape[0] == wet_arr.shape[0]:
            target = dry_arr.shape[1]
            if wet_arr.shape[1] >= target:
                wet_arr = wet_arr[:, :target]
            else:
                wet_arr = np.pad(wet_arr, ((0, 0), (0, target - wet_arr.shape[1])), mode="constant")
        elif dry_arr.ndim == 2 and dry_arr.shape[1] == wet_arr.shape[1]:
            target = dry_arr.shape[0]
            if wet_arr.shape[0] >= target:
                wet_arr = wet_arr[:target, :]
            else:
                wet_arr = np.pad(wet_arr, ((0, target - wet_arr.shape[0]), (0, 0)), mode="constant")
        else:
            raise ValueError(f"Incompatible shapes for wet/dry mix: {dry_arr.shape} vs {wet_arr.shape}")

    dry_arr = np.nan_to_num(dry_arr, nan=0.0, posinf=1.0, neginf=-1.0)
    wet_arr = np.nan_to_num(wet_arr, nan=0.0, posinf=1.0, neginf=-1.0)

    ratio = float(wet_dry)
    if ratio == 0.0:
        mixed = dry_arr
    elif ratio == 1.0:
        mixed = wet_arr
    else:
        mixed = (1.0 - ratio) * dry_arr + ratio * wet_arr

    return np.clip(mixed, -1.0, 1.0).astype(np.float32)


def peak_normalize_safe(audio: np.ndarray, ceiling_db: float = -1.0) -> np.ndarray:
    """Scale waveform peak down only if it exceeds ``ceiling_db`` (never boosts noise)."""
    arr = np.nan_to_num(np.asarray(audio, dtype=np.float32), nan=0.0, posinf=1.0, neginf=-1.0)
    peak = float(np.max(np.abs(arr))) if arr.size else 0.0
    ceiling_lin = float(10.0 ** (ceiling_db / 20.0))
    if peak > ceiling_lin and peak > 0.0:
        arr = arr * (ceiling_lin / peak)
    return arr.astype(np.float32)


# ---------------------------------------------------------------------------
# Overlap-Add Chunking (VRAM safety for Resemble Enhance on L4 GPU)
# ---------------------------------------------------------------------------

def _raised_cosine_fade_in(length: int) -> np.ndarray:
    """Symmetric raised-cosine fade-in curve where ``fade_in + fade_in[::-1] == 1.0``."""
    if length <= 0:
        return np.empty(0, dtype=np.float64)
    # Sample at bin centers (n + 0.5) / length so fade_in[i] + fade_in[-1 - i] == 1.0 exactly.
    t = (np.arange(length, dtype=np.float64) + 0.5) / float(length)
    return 0.5 * (1.0 - np.cos(np.pi * t))


def split_audio_chunks(
    audio: np.ndarray,
    chunk_samples: int,
    overlap_samples: int,
) -> list[np.ndarray]:
    """Split a 1D waveform into overlapping chunks for GPU VRAM-safe inference.

    Args:
        audio: 1D mono waveform array of shape ``(N,)``.
        chunk_samples: Maximum number of samples per chunk (> 0).
        overlap_samples: Overlap length between adjacent chunks (>= 0, <= chunk_samples // 2).

    Returns:
        List of 1D ``float32`` arrays covering the entire input signal.
    """
    arr = np.asarray(audio, dtype=np.float32)
    if arr.ndim != 1:
        raise ValueError(f"split_audio_chunks expects 1D mono audio, got shape {arr.shape}")
    if chunk_samples <= 0:
        raise ValueError(f"chunk_samples must be > 0, got {chunk_samples}")
    if overlap_samples < 0:
        raise ValueError(f"overlap_samples must be >= 0, got {overlap_samples}")
    if overlap_samples > 0 and 2 * overlap_samples > chunk_samples:
        raise ValueError(
            f"overlap_samples ({overlap_samples}) must be <= chunk_samples // 2 ({chunk_samples // 2}) "
            "to guarantee exact pairwise overlap-add reconstruction"
        )

    total = arr.shape[0]
    if total == 0:
        return []
    if total <= chunk_samples:
        return [arr.copy()]

    hop = chunk_samples - overlap_samples
    chunks: list[np.ndarray] = []
    start = 0
    while start < total:
        end = min(start + chunk_samples, total)
        chunks.append(arr[start:end].copy())
        if end >= total:
            break
        start += hop
    return chunks


def stitch_audio_chunks(
    chunks: list[np.ndarray],
    total_samples: int,
    chunk_samples: int,
    overlap_samples: int,
) -> np.ndarray:
    """Reconstruct a 1D waveform from overlapping chunks via raised-cosine overlap-add.

    Guarantees partition-of-unity weighting (``w_out + w_in == 1.0``) across every overlap
    region, so passing unmodified chunks reproduces the original signal with error < 1e-6.
    """
    if total_samples < 0:
        raise ValueError(f"total_samples must be >= 0, got {total_samples}")
    if chunk_samples <= 0:
        raise ValueError(f"chunk_samples must be > 0, got {chunk_samples}")
    if overlap_samples < 0:
        raise ValueError(f"overlap_samples must be >= 0, got {overlap_samples}")
    if overlap_samples > 0 and 2 * overlap_samples > chunk_samples:
        raise ValueError(
            f"overlap_samples ({overlap_samples}) must be <= chunk_samples // 2 ({chunk_samples // 2})"
        )
    if total_samples == 0:
        return np.empty(0, dtype=np.float32)
    if not chunks:
        raise ValueError("chunks cannot be empty when total_samples > 0")

    if len(chunks) == 1:
        single = np.asarray(chunks[0], dtype=np.float32)
        if single.shape[0] >= total_samples:
            return single[:total_samples].copy()
        return np.pad(single, (0, total_samples - single.shape[0]), mode="constant")

    hop = chunk_samples - overlap_samples
    out = np.zeros(total_samples, dtype=np.float64)
    weight_sum = np.zeros(total_samples, dtype=np.float64)

    fade_in = _raised_cosine_fade_in(overlap_samples)
    fade_out = 1.0 - fade_in

    num_chunks = len(chunks)
    for idx, raw_chunk in enumerate(chunks):
        chunk = np.asarray(raw_chunk, dtype=np.float64)
        start = idx * hop
        expected_len = min(chunk_samples, total_samples - start)
        if expected_len <= 0:
            break

        # Guard against slight model output length jitter.
        if chunk.shape[0] > expected_len:
            chunk = chunk[:expected_len]
        elif chunk.shape[0] < expected_len:
            chunk = np.pad(chunk, (0, expected_len - chunk.shape[0]), mode="constant")

        win = np.ones(expected_len, dtype=np.float64)
        if idx > 0 and overlap_samples > 0:
            ov = min(overlap_samples, expected_len)
            win[:ov] *= fade_in[:ov]
        if idx < num_chunks - 1 and overlap_samples > 0:
            ov = min(overlap_samples, expected_len)
            win[-ov:] *= fade_out[-ov:]

        end = start + expected_len
        out[start:end] += chunk * win
        weight_sum[start:end] += win

    nonzero = weight_sum > 1e-12
    out[nonzero] /= weight_sum[nonzero]
    return out.astype(np.float32)


def process_with_overlap_add(
    audio: np.ndarray,
    sample_rate: int,
    fn,
    chunk_seconds: float = 20.0,
    overlap_seconds: float = 1.0,
) -> np.ndarray:
    """Convenience helper to run a 1D inference callable across VRAM-safe overlapping chunks."""
    if sample_rate <= 0:
        raise ValueError(f"sample_rate must be > 0, got {sample_rate}")
    if chunk_seconds <= 0:
        raise ValueError(f"chunk_seconds must be > 0, got {chunk_seconds}")
    if overlap_seconds < 0:
        raise ValueError(f"overlap_seconds must be >= 0, got {overlap_seconds}")

    chunk_samples = int(round(chunk_seconds * sample_rate))
    overlap_samples = int(round(overlap_seconds * sample_rate))
    chunks = split_audio_chunks(audio, chunk_samples, overlap_samples)
    if not chunks:
        return np.empty(0, dtype=np.float32)

    processed = [np.asarray(fn(chunk), dtype=np.float32) for chunk in chunks]
    return stitch_audio_chunks(processed, len(audio), chunk_samples, overlap_samples)


# ---------------------------------------------------------------------------
# FFmpeg Broadcast Vocal DSP Chain
# ---------------------------------------------------------------------------

def build_broadcast_dsp_filter(
    broadcast_dsp: bool = True,
    *,
    highpass_hz: int = 80,
    boxy_hz: int = 300,
    boxy_gain_db: float = -2.5,
    boxy_q: float = 1.5,
    presence_hz: int = 4500,
    presence_gain_db: float = 2.0,
    presence_q: float = 1.2,
    comp_threshold_db: float = -18.0,
    comp_ratio: float = 3.0,
    comp_attack_ms: float = 10.0,
    comp_release_ms: float = 100.0,
    comp_makeup_db: float = 2.0,
    deesser_intensity: float = 0.4,
    target_lufs: float = -16.0,
    target_lra: float = 11.0,
    target_tp: float = -1.5,
    limiter_db: float = -1.0,
) -> str:
    """Build the exact FFmpeg ``-af`` broadcast vocal clarity filter chain.

    Chain order:
        highpass=f=80 -> boxy cut 300 Hz -> presence 4.5 kHz -> acompressor
        -> deesser -> loudnorm=I=-16:LRA=11:TP=-1.5 -> alimiter=-1.0dB
    """
    if not broadcast_dsp:
        return ""

    stages = [
        f"highpass=f={int(highpass_hz)}:poles=2",
        f"equalizer=f={int(boxy_hz)}:width_type=q:w={boxy_q:g}:g={boxy_gain_db:g}",
        f"equalizer=f={int(presence_hz)}:width_type=q:w={presence_q:g}:g={presence_gain_db:g}",
        (
            f"acompressor=threshold={comp_threshold_db:g}dB"
            f":ratio={comp_ratio:g}"
            f":attack={comp_attack_ms:g}"
            f":release={comp_release_ms:g}"
            f":makeup={comp_makeup_db:g}dB"
        ),
        f"deesser=i={deesser_intensity:g}:m=0.5:f=0.5:s=o",
        f"loudnorm=I={target_lufs:g}:LRA={target_lra:g}:TP={target_tp:g}",
        f"alimiter=limit={limiter_db:.1f}dB:level=disabled",
    ]
    return ",".join(stages)


def build_ffmpeg_encode_args(
    input_path: str | Path,
    output_path: str | Path,
    output_format: str = "wav",
    sample_rate: int = 48000,
    broadcast_dsp: bool = True,
    m4a_bitrate: str = "192k",
) -> list[str]:
    """Construct a safe FFmpeg command list (no shell=True) for DSP + encoding."""
    fmt = output_format.strip().lower()
    if fmt not in SUPPORTED_OUTPUT_FORMATS:
        raise ValueError(f"Unsupported output_format: {output_format!r}")

    cmd = [
        "ffmpeg",
        "-y",
        "-hide_banner",
        "-loglevel",
        "error",
        "-i",
        str(input_path),
    ]

    af = build_broadcast_dsp_filter(broadcast_dsp=broadcast_dsp)
    if af:
        cmd.extend(["-af", af])

    cmd.extend(["-ar", str(int(sample_rate)), "-ac", "1"])

    if fmt == "wav":
        cmd.extend(["-c:a", "pcm_s16le", str(output_path)])
    else:
        cmd.extend(
            [
                "-c:a",
                "aac",
                "-b:a",
                m4a_bitrate,
                "-movflags",
                "+faststart",
                str(output_path),
            ]
        )
    return cmd


# ---------------------------------------------------------------------------
# Validation, Sanitization & Auth
# ---------------------------------------------------------------------------

def parse_bool_form(value: bool | str | int | None, default: bool = False) -> bool:
    """Parse boolean multipart form values reliably."""
    if value is None:
        return default
    if isinstance(value, bool):
        return value
    if isinstance(value, int):
        return value != 0
    lowered = str(value).strip().lower()
    if lowered in {"1", "true", "yes", "on"}:
        return True
    if lowered in {"0", "false", "no", "off", ""}:
        return False
    raise ValueError(f"Invalid boolean form value: {value!r}")


def validate_aic_model(aic_model: str | None) -> str:
    """Validate and normalize the requested ai-coustics model identifier."""
    norm = (aic_model or DEFAULT_AIC_MODEL).strip().lower()
    if not norm:
        norm = DEFAULT_AIC_MODEL
    if norm not in SUPPORTED_AIC_MODELS:
        raise ValueError(
            f"Unsupported aic_model {aic_model!r}. "
            f"Expected one of: {', '.join(SUPPORTED_AIC_MODELS)}"
        )
    return norm


def resolve_aic_sdk_model(aic_model: str | None) -> tuple[str, int]:
    """Return ``(sdk_model_id, native_sample_rate)`` for a validated ai-coustics model."""
    norm = validate_aic_model(aic_model)
    return AIC_SDK_MODEL_MAP[norm]


def validate_aic_license_key(mode: str, license_key: str | None) -> str | None:
    """Require a non-empty per-request ``X-AIC-License-Key`` when ``mode == 'aicoustics'``.

    Never logs or echoes the key value in exceptions.
    """
    norm_mode = (mode or "").strip().lower()
    if norm_mode != "aicoustics":
        return None
    key = (license_key or "").strip()
    if not key:
        raise ValueError(
            "Missing required X-AIC-License-Key header for mode='aicoustics'."
        )
    return key


def redact_secrets(message: str, *secrets: str | None) -> str:
    """Mask any non-empty secret substrings from an error message before returning/logging."""
    sanitized = str(message or "")
    for secret in secrets:
        token = (secret or "").strip()
        if token and len(token) >= 4 and token in sanitized:
            sanitized = sanitized.replace(token, "[REDACTED]")
    return sanitized


def describe_cloud_engine(
    mode: str,
    aic_model: str = DEFAULT_AIC_MODEL,
    dereverb: bool = False,
    denoise_only: bool = False,
) -> str:
    """Return a clean human-readable engine label for ``X-StillVoice-Engine``."""
    norm_mode = (mode or "").strip().lower()
    derev_tag = " + WPE" if dereverb else ""
    if norm_mode == "mossformer":
        return f"Studio Cloud (MossFormer2 48kHz{derev_tag})"
    if norm_mode == "resemble":
        stage = "Denoise" if denoise_only else "Enhance"
        return f"Studio Cloud (Resemble {stage} 44.1kHz{derev_tag})"
    if norm_mode == "deepfilter":
        return f"Studio Cloud (DeepFilterNet3 48kHz{derev_tag})"
    if norm_mode == "aicoustics":
        norm_aic = validate_aic_model(aic_model)
        label = "Quail VF" if norm_aic == "quail-voice-focus" else "Rook 48k"
        return f"Studio Cloud (ai-coustics {label})"
    return f"Studio Cloud ({norm_mode})"


def validate_enhance_params(
    mode: str,
    wet_dry: float,
    output_format: str,
    lambd: float,
    tau: float,
    aic_model: str | None = DEFAULT_AIC_MODEL,
) -> dict[str, object]:
    """Validate and normalize ``POST /enhance`` form parameters."""
    norm_mode = (mode or "").strip().lower()
    if norm_mode not in SUPPORTED_MODES:
        raise ValueError(
            f"Unsupported mode {mode!r}. Expected one of: {', '.join(SUPPORTED_MODES)}"
        )

    norm_format = (output_format or "").strip().lower()
    if norm_format not in SUPPORTED_OUTPUT_FORMATS:
        raise ValueError(
            f"Unsupported output_format {output_format!r}. "
            f"Expected one of: {', '.join(SUPPORTED_OUTPUT_FORMATS)}"
        )

    for name, val in (("wet_dry", wet_dry), ("lambd", lambd), ("tau", tau)):
        if not isinstance(val, (int, float)) or not math.isfinite(val):
            raise ValueError(f"{name} must be a finite number in [0.0, 1.0], got {val!r}")
        if val < 0.0 or val > 1.0:
            raise ValueError(f"{name} must be within [0.0, 1.0], got {val!r}")

    norm_aic_model = validate_aic_model(aic_model)

    return {
        "mode": norm_mode,
        "output_format": norm_format,
        "wet_dry": float(wet_dry),
        "lambd": float(lambd),
        "tau": float(tau),
        "aic_model": norm_aic_model,
    }


def validate_audio_upload(
    filename: str | None,
    content_type: str | None,
    size_bytes: int,
    max_bytes: int = MAX_UPLOAD_BYTES,
) -> str:
    """Validate uploaded audio filename extension, MIME type, and file size.

    Returns the normalized lowercase file extension (e.g. ``".wav"``).
    """
    if size_bytes <= 0:
        raise ValueError("Uploaded audio file is empty.")
    if size_bytes > max_bytes:
        raise ValueError(
            f"Uploaded file exceeds maximum allowed size of {max_bytes // (1024 * 1024)} MB."
        )

    raw_name = (filename or "audio.wav").replace("\\", "/").split("/")[-1]
    ext = Path(raw_name).suffix.lower()
    mime = (content_type or "").split(";", 1)[0].strip().lower()

    if ext and ext not in ALLOWED_AUDIO_EXTENSIONS:
        raise ValueError(
            f"Unsupported audio file extension {ext!r}. "
            f"Allowed: {', '.join(sorted(ALLOWED_AUDIO_EXTENSIONS))}"
        )

    if mime and mime not in ALLOWED_AUDIO_MIMES:
        # Allow generic audio/* subtypes only if extension is known-safe.
        if not (mime.startswith("audio/") and ext in ALLOWED_AUDIO_EXTENSIONS):
            raise ValueError(f"Unsupported audio MIME type {mime!r}.")

    if not ext:
        # Infer extension from MIME type if filename had none.
        mime_to_ext = {
            "audio/wav": ".wav",
            "audio/x-wav": ".wav",
            "audio/wave": ".wav",
            "audio/mp4": ".m4a",
            "audio/x-m4a": ".m4a",
            "audio/m4a": ".m4a",
            "audio/mpeg": ".mp3",
            "audio/mp3": ".mp3",
            "audio/flac": ".flac",
            "audio/ogg": ".ogg",
            "audio/opus": ".opus",
            "audio/aac": ".aac",
        }
        ext = mime_to_ext.get(mime, "")
        if not ext:
            raise ValueError("Could not determine audio format from filename or Content-Type.")

    return ext


def validate_duration_seconds(duration_seconds: float, max_seconds: float = MAX_DURATION_SECONDS) -> None:
    """Enforce maximum allowed audio duration."""
    if not math.isfinite(duration_seconds) or duration_seconds <= 0:
        raise ValueError(f"Invalid audio duration: {duration_seconds!r}")
    if duration_seconds > max_seconds:
        raise ValueError(
            f"Audio duration ({duration_seconds / 60.0:.1f} min) exceeds limit "
            f"of {max_seconds / 60.0:.0f} min."
        )


def sanitize_filename(
    filename: str | None,
    output_format: str = "wav",
    suffix: str = "_studio",
    max_stem_length: int = 80,
) -> str:
    """Sanitize a user-supplied filename for safe ``Content-Disposition`` headers."""
    fmt = output_format.strip().lower()
    if fmt not in SUPPORTED_OUTPUT_FORMATS:
        fmt = "wav"

    raw = (filename or "recording").replace("\x00", "")
    # Strip Windows drive prefixes and both slash styles (traversal protection).
    raw = _WINDOWS_DRIVE_RE.sub("", raw)
    raw = raw.replace("\\", "/").rsplit("/", 1)[-1]
    stem = Path(raw).stem

    # Remove control characters and collapse unsafe characters to underscores.
    stem = "".join(ch for ch in stem if 32 <= ord(ch) <= 126)
    stem = _SAFE_STEM_RE.sub("_", stem).strip("._-")
    if not stem or stem in {".", ".."}:
        stem = "recording"

    # Guard against Windows reserved device names.
    if stem.upper() in {"CON", "PRN", "AUX", "NUL"} or re.fullmatch(r"(COM|LPT)[1-9]", stem.upper()):
        stem = f"file_{stem}"

    stem = stem[:max_stem_length].rstrip("._-") or "recording"
    safe_suffix = _SAFE_STEM_RE.sub("_", suffix or "")
    return f"{stem}{safe_suffix}.{fmt}"


def verify_api_key(provided_key: str | None, expected_key: str | None) -> bool:
    """Constant-time API key check.

    When ``expected_key`` is unset/empty, authentication is disabled and returns ``True``.
    """
    expected = (expected_key or "").strip()
    if not expected:
        return True
    provided = (provided_key or "").strip()
    if not provided:
        return False
    return hmac.compare_digest(provided, expected)


# ---------------------------------------------------------------------------
# Strict Zero-Retention Temp File Lifecycle
# ---------------------------------------------------------------------------

def cleanup_path(path: str | Path | None) -> None:
    """Best-effort immediate deletion of a temporary file or directory."""
    if path is None:
        return
    p = Path(path)
    try:
        if p.is_dir():
            shutil.rmtree(p, ignore_errors=True)
        elif p.exists() or p.is_symlink():
            p.unlink(missing_ok=True)
    except OSError:
        pass


@contextmanager
def zero_retention_tempdir(prefix: str = "stillvoice_") -> Iterator[Path]:
    """Context manager yielding a temporary directory deleted unconditionally on exit."""
    tmpdir = Path(tempfile.mkdtemp(prefix=prefix))
    try:
        yield tmpdir
    finally:
        cleanup_path(tmpdir)


def iter_file_and_cleanup(
    file_path: Path,
    cleanup_dir: Path,
    chunk_size: int = 1024 * 1024,
) -> Iterator[bytes]:
    """Stream a file in fixed-size chunks and delete ``cleanup_dir`` in ``finally``.

    Used with FastAPI ``StreamingResponse`` so even large 60-minute WAV responses avoid
    holding full output bytes in RAM while still guaranteeing strict zero retention
    whether streaming finishes normally or the client disconnects early.
    """
    try:
        with open(file_path, "rb") as fh:
            while True:
                data = fh.read(chunk_size)
                if not data:
                    break
                yield data
    finally:
        cleanup_path(cleanup_dir)
