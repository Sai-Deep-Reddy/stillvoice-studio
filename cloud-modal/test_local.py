"""Local unit tests for StillVoice cloud-modal dsp.py (no Modal/PyTorch required).

Run:
    python test_local.py
"""

from __future__ import annotations

import ast
import sys
import unittest
from pathlib import Path

import numpy as np

# Ensure local dsp.py is importable regardless of current working directory.
HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

import dsp  # noqa: E402


class TestWetDryMixing(unittest.TestCase):
    def test_endpoints_and_midpoint(self) -> None:
        dry = np.array([0.2, -0.4, 0.0, 0.6], dtype=np.float32)
        wet = np.array([0.8, 0.2, -0.5, -0.2], dtype=np.float32)

        np.testing.assert_allclose(dsp.mix_wet_dry(dry, wet, 0.0), dry, atol=1e-6)
        np.testing.assert_allclose(dsp.mix_wet_dry(dry, wet, 1.0), wet, atol=1e-6)
        np.testing.assert_allclose(
            dsp.mix_wet_dry(dry, wet, 0.25),
            0.75 * dry + 0.25 * wet,
            atol=1e-6,
        )
        np.testing.assert_allclose(
            dsp.mix_wet_dry(dry, wet, 0.5),
            0.5 * dry + 0.5 * wet,
            atol=1e-6,
        )

    def test_mismatched_lengths_and_nans(self) -> None:
        dry = np.array([0.2, 0.4, 0.6, 0.8], dtype=np.float32)
        wet_short = np.array([0.1, np.nan], dtype=np.float32)
        out = dsp.mix_wet_dry(dry, wet_short, 0.5)
        self.assertEqual(out.shape, dry.shape)
        self.assertTrue(np.all(np.isfinite(out)))
        np.testing.assert_allclose(out, np.array([0.15, 0.2, 0.3, 0.4], dtype=np.float32), atol=1e-6)

    def test_invalid_ratio_rejected(self) -> None:
        x = np.zeros(4, dtype=np.float32)
        for bad in (-0.01, 1.01, float("nan"), float("inf")):
            with self.assertRaises(ValueError):
                dsp.mix_wet_dry(x, x, bad)

    def test_multichannel_mixing(self) -> None:
        dry = np.full((2, 100), 0.2, dtype=np.float32)
        wet = np.full((2, 102), 0.6, dtype=np.float32)
        out = dsp.mix_wet_dry(dry, wet, 0.5)
        self.assertEqual(out.shape, dry.shape)
        np.testing.assert_allclose(out, 0.4, atol=1e-6)


class TestOverlapAddChunking(unittest.TestCase):
    def test_exact_reconstruction_multiple_lengths(self) -> None:
        rng = np.random.default_rng(42)
        cases = [
            (1000, 2000, 200),   # shorter than single chunk
            (2000, 2000, 200),   # exact single chunk
            (4000, 1000, 250),   # exact multi-chunk
            (48000 * 5 + 317, 48000, 4800),  # odd tail length
            (10000, 1024, 512),  # max valid 50% overlap
            (10000, 1024, 0),    # zero overlap
        ]
        for total, chunk_len, overlap in cases:
            signal = rng.uniform(-0.9, 0.9, size=total).astype(np.float32)
            chunks = dsp.split_audio_chunks(signal, chunk_len, overlap)
            reconstructed = dsp.stitch_audio_chunks(chunks, total, chunk_len, overlap)
            max_err = float(np.max(np.abs(reconstructed - signal)))
            self.assertEqual(reconstructed.shape, signal.shape)
            self.assertLess(
                max_err,
                1e-5,
                f"Reconstruction error {max_err} exceeded 1e-5 for {(total, chunk_len, overlap)}",
            )

    def test_process_with_overlap_add_scaling(self) -> None:
        t = np.linspace(0, 3.0, 3 * 44100, endpoint=False, dtype=np.float32)
        sig = 0.5 * np.sin(2.0 * np.pi * 440.0 * t).astype(np.float32)
        out = dsp.process_with_overlap_add(
            sig,
            sample_rate=44100,
            fn=lambda c: c * 0.5,
            chunk_seconds=1.0,
            overlap_seconds=0.1,
        )
        max_err = float(np.max(np.abs(out - sig * 0.5)))
        self.assertLess(max_err, 1e-5)

    def test_invalid_overlap_rejected(self) -> None:
        sig = np.zeros(1000, dtype=np.float32)
        with self.assertRaises(ValueError):
            dsp.split_audio_chunks(sig, chunk_samples=100, overlap_samples=51)


class TestBroadcastDspFilter(unittest.TestCase):
    def test_filter_contains_required_stages_in_order(self) -> None:
        af = dsp.build_broadcast_dsp_filter(broadcast_dsp=True)
        expected_tokens = [
            "highpass=f=80",
            "equalizer=f=300",
            "equalizer=f=4500",
            "acompressor=",
            "deesser=",
            "loudnorm=I=-16:LRA=11:TP=-1.5",
            "alimiter=limit=-1.0dB:level=disabled",
        ]
        last_idx = -1
        for token in expected_tokens:
            idx = af.find(token)
            self.assertNotEqual(idx, -1, f"Missing {token!r} in filter string: {af}")
            self.assertGreater(idx, last_idx, f"Filter stage {token!r} is out of order in: {af}")
            last_idx = idx

    def test_disabled_filter_is_empty(self) -> None:
        self.assertEqual(dsp.build_broadcast_dsp_filter(broadcast_dsp=False), "")

    def test_ffmpeg_encode_args(self) -> None:
        wav_args = dsp.build_ffmpeg_encode_args("in.wav", "out.wav", "wav", 48000, True)
        self.assertIn("pcm_s16le", wav_args)
        self.assertIn("-af", wav_args)

        m4a_args = dsp.build_ffmpeg_encode_args("in.wav", "out.m4a", "m4a", 44100, False)
        self.assertIn("aac", m4a_args)
        self.assertNotIn("-af", m4a_args)


class TestValidationAndSanitization(unittest.TestCase):
    def test_auth_verification(self) -> None:
        self.assertTrue(dsp.verify_api_key(None, None))
        self.assertTrue(dsp.verify_api_key("anything", ""))
        self.assertTrue(dsp.verify_api_key("secret-123", "secret-123"))
        self.assertFalse(dsp.verify_api_key(None, "secret-123"))
        self.assertFalse(dsp.verify_api_key("", "secret-123"))
        self.assertFalse(dsp.verify_api_key("wrong", "secret-123"))

    def test_filename_sanitization(self) -> None:
        self.assertEqual(
            dsp.sanitize_filename("../../etc/passwd.wav", "wav", "_studio"),
            "passwd_studio.wav",
        )
        self.assertEqual(
            dsp.sanitize_filename(r"C:\Users\bob\my memo (1)!.m4a", "m4a", "_mossformer"),
            "my_memo_1_mossformer.m4a",
        )
        self.assertEqual(
            dsp.sanitize_filename("CON.wav", "wav", "_studio"),
            "file_CON_studio.wav",
        )
        self.assertEqual(
            dsp.sanitize_filename("...///", "wav", "_clean"),
            "recording_clean.wav",
        )
        long_name = "a" * 200 + ".mp3"
        sanitized = dsp.sanitize_filename(long_name, "m4a", "_s")
        self.assertTrue(sanitized.endswith("_s.m4a"))
        self.assertLessEqual(len(sanitized), 90)

    def test_upload_and_param_validation(self) -> None:
        self.assertEqual(dsp.validate_audio_upload("clip.m4a", "audio/mp4", 1024), ".m4a")
        self.assertEqual(dsp.validate_audio_upload("noext", "audio/wav", 1024), ".wav")

        with self.assertRaises(ValueError):
            dsp.validate_audio_upload("bad.exe", "application/octet-stream", 1024)
        with self.assertRaises(ValueError):
            dsp.validate_audio_upload("empty.wav", "audio/wav", 0)
        with self.assertRaises(ValueError):
            dsp.validate_audio_upload("huge.wav", "audio/wav", dsp.MAX_UPLOAD_BYTES + 1)

        params = dsp.validate_enhance_params("MOSSFORMER", 0.75, "M4A", 0.5, 0.4)
        self.assertEqual(params["mode"], "mossformer")
        self.assertEqual(params["output_format"], "m4a")

        with self.assertRaises(ValueError):
            dsp.validate_enhance_params("unknown", 0.5, "wav", 0.5, 0.5)
        with self.assertRaises(ValueError):
            dsp.validate_enhance_params("deepfilter", 1.5, "wav", 0.5, 0.5)

    def test_aicoustics_mode_model_and_key_validation(self) -> None:
        self.assertIn("aicoustics", dsp.SUPPORTED_MODES)

        params = dsp.validate_enhance_params(
            "AICOUSTICS", 1.0, "wav", 0.5, 0.5, aic_model="quail-voice-focus"
        )
        self.assertEqual(params["mode"], "aicoustics")
        self.assertEqual(params["aic_model"], "quail-voice-focus")

        sparrow_params = dsp.validate_enhance_params(
            "aicoustics", 0.8, "m4a", 0.5, 0.5, aic_model="SPARROW"
        )
        self.assertEqual(sparrow_params["aic_model"], "sparrow")

        self.assertEqual(
            dsp.resolve_aic_sdk_model("quail-voice-focus"),
            ("quail-vf-2.3-l-16khz", 16000),
        )
        self.assertEqual(
            dsp.resolve_aic_sdk_model("sparrow"),
            ("rook-ms-l-48khz", 48000),
        )

        with self.assertRaises(ValueError):
            dsp.validate_aic_model("invalid-model")
        with self.assertRaises(ValueError):
            dsp.validate_enhance_params(
                "aicoustics", 1.0, "wav", 0.5, 0.5, aic_model="unknown"
            )

        # Missing license key must fail for mode='aicoustics' without echoing key material.
        for bad_key in (None, "", "   "):
            with self.assertRaises(ValueError) as ctx:
                dsp.validate_aic_license_key("aicoustics", bad_key)
            self.assertIn("X-AIC-License-Key", str(ctx.exception))

        self.assertEqual(
            dsp.validate_aic_license_key("aicoustics", "  aic_test_key_123  "),
            "aic_test_key_123",
        )
        # Other modes do not require an ai-coustics license key.
        self.assertIsNone(dsp.validate_aic_license_key("resemble", None))
        self.assertIsNone(dsp.validate_aic_license_key("mossformer", ""))
        self.assertIsNone(dsp.validate_aic_license_key("deepfilter", None))

        # Secret redaction and engine label formatting
        redacted = dsp.redact_secrets(
            "SDK failed for key aic_secret_9999 and api sv_key_8888",
            "aic_secret_9999",
            "sv_key_8888",
        )
        self.assertNotIn("aic_secret_9999", redacted)
        self.assertNotIn("sv_key_8888", redacted)
        self.assertIn("[REDACTED]", redacted)

        self.assertEqual(
            dsp.describe_cloud_engine("resemble", dereverb=True, denoise_only=False),
            "Studio Cloud (Resemble Enhance 44.1kHz + WPE)",
        )
        self.assertEqual(
            dsp.describe_cloud_engine("aicoustics", aic_model="sparrow"),
            "Studio Cloud (ai-coustics Rook 48k)",
        )

    def test_parse_bool_form(self) -> None:
        self.assertTrue(dsp.parse_bool_form("true"))
        self.assertTrue(dsp.parse_bool_form("1"))
        self.assertFalse(dsp.parse_bool_form("false"))
        self.assertFalse(dsp.parse_bool_form("0"))
        with self.assertRaises(ValueError):
            dsp.parse_bool_form("maybe")

    def test_duration_limit(self) -> None:
        dsp.validate_duration_seconds(120.0)
        with self.assertRaises(ValueError):
            dsp.validate_duration_seconds(dsp.MAX_DURATION_SECONDS + 1.0)
        with self.assertRaises(ValueError):
            dsp.validate_duration_seconds(0.0)


class TestZeroRetentionTempCleanup(unittest.TestCase):
    def test_context_manager_cleans_on_normal_and_error_exit(self) -> None:
        created_path: Path | None = None
        with dsp.zero_retention_tempdir("sv_test_") as tmp:
            created_path = tmp
            f = tmp / "secret.wav"
            f.write_bytes(b"RIFFtest")
            self.assertTrue(f.exists())
        assert created_path is not None
        self.assertFalse(created_path.exists())

        err_path: Path | None = None
        with self.assertRaises(RuntimeError):
            with dsp.zero_retention_tempdir("sv_test_err_") as tmp:
                err_path = tmp
                (tmp / "secret.wav").write_bytes(b"RIFFtest")
                raise RuntimeError("boom")
        assert err_path is not None
        self.assertFalse(err_path.exists())

    def test_streaming_generator_cleans_on_complete_and_early_close(self) -> None:
        import tempfile

        # Normal complete read
        d1 = Path(tempfile.mkdtemp(prefix="sv_stream_"))
        f1 = d1 / "out.wav"
        payload = b"0123456789" * 100
        f1.write_bytes(payload)
        got = b"".join(dsp.iter_file_and_cleanup(f1, d1, chunk_size=128))
        self.assertEqual(got, payload)
        self.assertFalse(d1.exists())

        # Early close (simulates client disconnect)
        d2 = Path(tempfile.mkdtemp(prefix="sv_abort_"))
        f2 = d2 / "out.wav"
        f2.write_bytes(payload)
        gen = dsp.iter_file_and_cleanup(f2, d2, chunk_size=64)
        first = next(gen)
        self.assertEqual(len(first), 64)
        gen.close()
        self.assertFalse(d2.exists())


class TestAppSyntaxAndStructure(unittest.TestCase):
    def test_app_py_parses_cleanly(self) -> None:
        app_path = HERE / "app.py"
        source = app_path.read_text(encoding="utf-8")
        tree = ast.parse(source, filename=str(app_path))
        self.assertIsInstance(tree, ast.Module)
        self.assertIn('"/health"', source)
        self.assertIn('"/enhance"', source)
        self.assertIn("STILLVOICE_API_KEY", source)
        self.assertIn("MossFormer2_SE_48K", source)
        self.assertIn("resemble_enhance", source)
        self.assertIn("deepfilternet", source)
        self.assertIn("aic-sdk", source)
        self.assertIn("X-AIC-License-Key", source)
        self.assertIn("AiCousticsWorker", source)
        self.assertIn("nara_wpe", source)
        self.assertIn("zero_retention_tempdir", source)


if __name__ == "__main__":
    unittest.main(verbosity=2)
