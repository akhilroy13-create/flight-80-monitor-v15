# Keep Media3 RTSP classes intact when R8 minification is enabled in release builds
-keep class androidx.media3.exoplayer.rtsp.** { *; }
-dontwarn androidx.media3.**

# Google ML Kit on-device vision rules (Text Recognition & Face Detection)
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**
-keep class * implements com.google.firebase.components.ComponentRegistrar {
    public <init>();
}
-keep class com.google.mlkit.vision.text.internal.** { *; }
-keep class com.google.mlkit.vision.face.internal.** { *; }
-keep class com.google.mlkit.vision.common.internal.** { *; }

# TensorFlow Lite engine used by bundled ML Kit models
-keep class org.tensorflow.lite.** { *; }
-dontwarn org.tensorflow.lite.**
-keepclassmembers class * {
    native <methods>;
}
