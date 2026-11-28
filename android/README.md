# Flight-80 Monitor (Android — Milestone 1)

Native Android application built with **Kotlin**, **Jetpack Compose**, and **AndroidX Media3 (`media3-exoplayer-rtsp`)** targeting **Android 16 (API 36)** (`minSdk = 26`).

## Scope (Milestone 1)
- Dark Material 3 **Connect Camera** interface.
- Local Wi-Fi RTSP connection to an Imou IP camera on default port `554`, with a **Camera Stream** selector supporting **Substream** (`/cam/realmonitor?channel=1&subtype=1`, default) and **Main Stream** (`/cam/realmonitor?channel=1&subtype=0`).
- Switching between Main Stream and Substream updates the stream path and reconnects without re-entering camera credentials.
- User-entered Camera IP Address, RTSP Port, Username, and masked Password (held in memory for the active session only—never hardcoded, logged, or uploaded).
- Live video preview (`PlayerView` inside Compose `AndroidView`), `Connect` and `Disconnect` controls, connection status badge, and redacted human-readable error messages.
- Lifecycle-aware player teardown/resume across backgrounding (`ON_STOP` / `ON_START`) and seamless screen rotation preservation.

## RTSP Library & Compatibility Notes
- **Library:** `androidx.media3:media3-exoplayer-rtsp:1.11.1` (Google's maintained ExoPlayer successor).
- **Transport:** Configured with `RtspMediaSource.Factory().setForceUseRtpTcp(true).setTimeoutMs(12_000L)` so RTP/RTCP packets interleave over the RTSP TCP socket—avoiding UDP NAT/firewall dropouts common with Imou/Dahua cameras over local Wi-Fi.
- **Known Limitations:**
  - Camera substream should use **H.264** or **H.265/HEVC** video (with SPS/PPS in SDP or in-band) and **AAC / AC3 / G.711** audio if audio is enabled. Proprietary or non-standard audio payloads can cause `ParserException`.
  - Ensure RTSP is enabled on the Imou camera (in the Imou Life app or local web UI) and that your phone is connected to the same local Wi-Fi network without AP/client isolation.
  - On **Android 16 (API 36)** devices where the optional *Local Network Protection* developer setting is manually enabled, ensure local network access is permitted for the app.

## Build & Install on a Physical Phone

### Option 1 — Android Studio (Recommended)
1. Open the `/android` directory in **Android Studio** (Meerkat / Narwhal or newer with JDK 17 and Android SDK 36 installed).
2. Let Gradle sync (`gradle-wrapper.properties` targets Gradle `8.12` and AGP `8.9.2`).
3. Enable **USB Debugging** (or **Wireless Debugging**) on your physical Android phone.
4. Select your phone in the device dropdown and click **Run (`Shift+F10`)**.

### Option 2 — Command Line (Gradle + ADB)
```bash
cd android
gradle wrapper   # generates gradlew + gradle-wrapper.jar if using CLI without Android Studio
./gradlew testDebugUnitTest
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
