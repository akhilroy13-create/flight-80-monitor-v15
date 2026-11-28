# Keep Media3 RTSP classes intact when R8 minification is enabled in release builds
-keep class androidx.media3.exoplayer.rtsp.** { *; }
-dontwarn androidx.media3.**
