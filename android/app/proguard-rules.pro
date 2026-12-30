# StillVoice ProGuard / R8 Rules
# Preserve sherpa-onnx JNI classes if optional AAR is added later
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keep class com.stillvoice.app.model.** { *; }
