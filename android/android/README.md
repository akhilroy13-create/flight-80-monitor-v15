# Flight-80 Monitor (Android — Milestones 1–3)

Native Android application built with **Kotlin**, **Jetpack Compose**, and **AndroidX Media3 (`media3-exoplayer-rtsp`)** targeting **Android 16 (API 36)** (`minSdk = 26`).

## Scope (Milestones 1–3: RTSP, On-Device Vision & Firebase Family Monitoring)
- Dark Material 3 interface with four tabs: **Connect**, **Calibrate**, **Dashboard**, and **Family**.
- Local Wi-Fi RTSP connection to an Imou IP camera on default port `554`, with a **Camera Stream** selector supporting **Substream** (`/cam/realmonitor?channel=1&subtype=1`, default) and **Main Stream** (`/cam/realmonitor?channel=1&subtype=0`).
- Switching between Main Stream and Substream updates the stream path and reconnects without re-entering camera credentials.
- User-entered Camera IP Address, RTSP Port, Username, and masked Password (held in memory for the active session only—never hardcoded, logged, or uploaded).
- **Initial Camera Calibration**: Interactive drag/resize overlays over the live camera feed for **Baby Region** and **Flight-80 Region** (with upper `SpO2` and lower `Pulse` sub-regions), saved locally as normalized coordinates via Jetpack DataStore.
- **On-Device Tracking & Minor Position Changes**: Coarse framing-shift auto-correction, slight oximeter display relocation on OCR misses, low-cadence/on-demand ML Kit face relocation inside the baby region, and recalibration warnings when confidence drops.
- **Local Flight-80 OCR**: Bundled Google ML Kit Text Recognition (`16.0.1`) reading separate SpO2 (`0..100`, rejecting `>100`) and Pulse (`1..3` digits, never truncating 3-digit values) regions with consecutive-frame validation and stale/partial-reading protection.
- **Experimental Baby Visual Monitoring**: Lighting-normalized visual change check near the mouth/nose/chin and bedding that raises *"Possible visual fluid-change event – please check the baby."* alerts without claiming medical detection or *"Baby is safe"*.
- **Firebase Family Monitoring & Offline-First Alerts**:
  - Multi-account **Firebase Authentication** (Email/Password), **Firebase Realtime Database** (granular non-cascading per-branch rules, create-only `alerts`, separated append-only `alertAcknowledgements`, plus segregated `familyPrivateTokens` & `familyDevicePrivate` isolation), and **Firebase Cloud Messaging** (`Flight80MessagingService` with Android 13+ notification channels & deep-links).
  - **SQLite (`flight80_offline_queue.db` v2) + `WorkManager`** durable offline queue tracking `dbSynced` independently of push delivery state, preserving queued events across restarts/sign-out, pausing permanent 401/403 errors (`AUTH_BLOCKED`) until re-authentication, and resuming cleanly.
  - **Local Tablet Alarm (`LocalTabletAlarmController`)**: Audible and vibration alarm independent of internet; parent-only acknowledgements write append-only records in `alertAcknowledgements` without touching `notificationStatus` or silencing the tablet or Flight-80 alarms.
  - **Parent-Configurable Clinician Thresholds**: Unset by default so no arbitrary medical values are invented.
  - **Trusted Notification & Pairing Relay**: Free-tier Google Apps Script (`../apps-script/Code.gs`) verifying JWT `aud`/`iss` (`flight80monitor`) + Identity Toolkit tokens, restricting FCM pushes to active parent phones with `LockService` + ETag CAS `IN_PROGRESS` claims, enforcing atomic `monitor_tablet` swaps, and executing recoverable single-use invitation redemption (`CREATED -> RESERVED -> COMMITTED` with mid-flight expiry rollback).

## RTSP & On-Device Vision Notes
- **Library:** `androidx.media3:media3-exoplayer-rtsp:1.11.1` (Google's maintained ExoPlayer successor) + bundled `com.google.mlkit:text-recognition:16.0.1` + `com.google.mlkit:face-detection:16.1.7`.
- **Transport:** Configured with `RtspMediaSource.Factory().setForceUseRtpTcp(true).setTimeoutMs(12_000L)` so RTP/RTCP packets interleave over the RTSP TCP socket—avoiding UDP NAT/firewall dropouts common with Imou/Dahua cameras over local Wi-Fi.
- **Known Limitations & Safety:**
  - Camera stream should use **H.264** or **H.265/HEVC** video (with SPS/PPS in SDP or in-band) and **AAC / AC3 / G.711** audio if audio is enabled. Proprietary or non-standard audio payloads can cause `ParserException`.
  - Ensure RTSP is enabled on the Imou camera (in the Imou Life app or local web UI) and that your phone is connected to the same local Wi-Fi network without AP/client isolation.
  - On **Android 16 (API 36)** devices where the optional *Local Network Protection* developer setting is manually enabled, ensure local network access is permitted for the app.
  - Supplementary visual assistance only — not a medical device or replacement for direct supervision. Always keep prescribed clinical monitoring and the Flight-80 oximeter's own alarms active.

## Firebase & Relay Setup (Before Building)
- Configured with **Google Services Gradle Plugin `4.6.0`** and **Firebase BoM `35.2.0`** (`firebase-auth`, `firebase-database`, `firebase-messaging`; no Analytics).
- Place your genuine Firebase configuration file at **`android/app/google-services.json`** (matching application ID `com.flight80.monitor` for project `flight80monitor`) before syncing or building with Gradle / GitHub Actions.
- Deploy `../firebase/database.rules.json` to Realtime Database and `../apps-script/Code.gs` as a Google Apps Script Web App (`../docs/APPS_SCRIPT_DEPLOYMENT.md`, `../docs/SETUP_AND_TEST_PLAN.md`).
- `Flight80Application` initializes Firebase safely at startup (`FirebaseBootstrap`) with Realtime Database offline persistence enabled and creates Android notification channels.

## Build & Install on a Physical Phone

### Option 1 — Android Studio (Recommended)
1. Place your genuine `google-services.json` in `android/app/google-services.json`.
2. Open the `/android` directory in **Android Studio** (Meerkat / Narwhal or newer with JDK 17 and Android SDK 36 installed).
3. Let Gradle sync (`gradle-wrapper.properties` targets Gradle `8.12` and AGP `8.9.2`).
4. Enable **USB Debugging** (or **Wireless Debugging**) on your physical Android phone/tablet.
5. Select your device in the dropdown and click **Run (`Shift+F10`)**.

### Option 2 — Command Line (Gradle + ADB)
```bash
cd android
gradle wrapper   # generates gradlew + gradle-wrapper.jar if using CLI without Android Studio
./gradlew testDebugUnitTest
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
