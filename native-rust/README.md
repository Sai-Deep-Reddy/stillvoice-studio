# Optional Native Rust Plugin — DeepFilterNet3 (`libDF`) for Android

StillVoice works **100% out of the box with zero NDK/C++ build** using:
1. Pure-Kotlin zero-allocation 48 kHz `BroadcastDspChain` (HPF, adaptive STFT spectral denoiser, EQ, expander, compressor, de-esser, soft-clipper, ITU-R BS.1770 `-16 LUFS` normalizer, `-1.0 dBTP` true-peak limiter).
2. Optional downloadable **`DPDFNet-2 48kHz` (~10.6 MB)** & **`DPDFNet-8 48kHz` (~14.9 MB)** ONNX models via `sherpa-onnx` (`v2.0.4` AAR, Apache-2.0).

This folder documents how to optionally compile **`DeepFilterNet3` (`libDF`)** as an Android `.so` library with **16 KB ELF page alignment** (required by Google Play for Android 15+/16 devices targeting API 35+) if you want a third native neural engine later.

## License

- **DeepFilterNet3** (`Rikorose/DeepFilterNet`): dual-licensed **MIT / Apache-2.0** (commercial mobile bundling safe).
- Sample rate: native **48 kHz** full-band speech enhancement.

## Prerequisites

Install on a developer machine with Android NDK (`r27+` recommended for native 16 KB ELF alignment):

```bash
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
cargo install cargo-ndk
```

Set `ANDROID_NDK_HOME` to your NDK path (e.g. `.../Android/Sdk/ndk/27.2.12479018`).

## Minimal `Cargo.toml` JNI Wrapper Template

Create a crate wrapper referencing `deep_filter` (from `Rikorose/DeepFilterNet` `libDF`):

```toml
[package]
name = "stillvoice_df_jni"
version = "0.1.0"
edition = "2021"

[lib]
crate-type = ["cdylib"]

[dependencies]
jni = "0.21"
# Point to a pinned commit/tag of Rikorose/DeepFilterNet/libDF with default-features = false
# df = { package = "deep_filter", git = "https://github.com/Rikorose/DeepFilterNet.git", tag = "v0.5.6", default-features = false, features = ["tract"] }
```

## Build with 16 KB ELF Page Alignment

Pass `-Wl,-z,max-page-size=16384` via `RUSTFLAGS` (required for Android 15+ 16 KB page-size compatibility):

```bash
export RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384"

cargo ndk \
  -t arm64-v8a \
  -t armeabi-v7a \
  -o ../android/app/src/main/jniLibs \
  build --release
```

## Verify 16 KB Alignment

Confirm every generated `.so` reports `align 2**14` (16384 bytes) on `LOAD` segments:

```bash
llvm-readelf -l ../android/app/src/main/jniLibs/arm64-v8a/libstillvoice_df_jni.so | grep LOAD
```

## Optional `sherpa-onnx` AAR Bundling (No Rust Needed)

To enable **DPDFNet-2 48kHz** / **DPDFNet-8 48kHz** directly in the APK without compiling Rust:
1. Download the verified Apache-2.0 AAR:
   - `https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-2.0.4.aar` (58.1 MB)
   - or smaller static ONNX Runtime variant: `sherpa-onnx-static-link-onnxruntime-2.0.4.aar` (42.1 MB)
2. Place it in `android/app/libs/`.
3. Uncomment the `implementation(fileTree("libs") { include("*.aar") })` line in `android/app/build.gradle.kts`.
4. `SherpaDpdfNetEngine` automatically detects `com.k2fsa.sherpa.onnx.OfflineSpeechDenoiser` on the classpath at runtime.
