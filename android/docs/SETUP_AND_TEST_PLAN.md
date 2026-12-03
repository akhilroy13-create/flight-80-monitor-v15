# Flight-80 Monitor — Firebase Setup, Installation, Pairing & End-to-End Test Plan

## Part 1: Firebase Console Configuration (`flight80monitor`)

1. Open [Firebase Console](https://console.firebase.google.com) -> Project **`flight80monitor`**.
2. **Firebase Authentication:**
   - Go to **Authentication -> Sign-in method**.
   - Enable **Email/Password**. (Do not enable anonymous sign-in.)
   - Create separate accounts for Parent 1, Parent 2, and optionally a dedicated monitoring tablet account.
3. **Firebase Realtime Database:**
   - Go to **Build -> Realtime Database**.
   - Ensure the database instance exists on the free Spark tier and note its exact URL (e.g., `https://flight80monitor-default-rtdb.firebaseio.com`).
   - Open the **Rules** tab and paste the exact contents of `/firebase/database.rules.json` (or deploy via `firebase deploy --only database`).
4. **Firebase Cloud Messaging (FCM):**
   - FCM HTTP v1 is enabled by default for `flight80monitor` (no legacy Server Key needed).
5. **Genuine `google-services.json`:**
   - In Firebase **Project Settings -> Your apps**, verify Android app package `com.flight80.monitor`.
   - Download `google-services.json` and place it at **`android/app/google-services.json`** (do **not** commit service-account JSON private keys into the repository or APK).
6. **Deploy Apps Script Relay:**
   - Follow `/docs/APPS_SCRIPT_DEPLOYMENT.md` to deploy `/apps-script/Code.gs` and obtain your HTTPS Web App URL.

---

## Part 2: Android Installation & Family Pairing (3 Devices)

### Build & Install
1. Place `google-services.json` into `android/app/google-services.json`.
2. Build with Android SDK 36 & JDK 17:
   ```bash
   cd android
   ./gradlew testDebugUnitTest
   ./gradlew assembleDebug
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```
3. Install the APK on **3 devices**:
   - **Device 1:** Primary Monitoring Tablet (kept with baby & Imou camera / Flight-80 oximeter).
   - **Device 2:** Parent 1 Android Phone.
   - **Device 3:** Parent 2 Android Phone.

### Pairing Steps
1. **On Parent 1 Phone (`Device 2`):**
   - Open **Family** tab -> Sign up / Sign in with Parent 1 email & password.
   - Open **Family -> Settings**: paste the **Apps Script Relay URL**, tap **Test Relay**, configure **Clinician-Instructed Alert Thresholds** + **Save Settings**, and grant Android notification permission (`POST_NOTIFICATIONS`).
   - Open **Family -> Pairing**: select **Parent Phone**, enter Family Name (e.g., `"Baby Nursery"`), tap **Create Family & Pair Device**.
   - Tap **Generate Single-Use Invite Code** and copy the code (valid 15 min, single-use).
2. **On Parent 2 Phone (`Device 3`):**
   - Open **Family** tab -> Create / Sign in with Parent 2's separate email & password.
   - Open **Family -> Settings**: paste the same **Apps Script Relay URL**, tap **Save Settings**, and grant notification permission.
   - Open **Family -> Pairing**: select **Parent Phone**, enter the single-use invite code (`FLT80-XXXX-XXXX`), tap **Verify & Join Family**.
3. **On Monitoring Tablet (`Device 1`):**
   - Open **Family** tab -> Sign in with an authorized **parent** account (required by security rules to register or replace the primary monitoring tablet), paste the **Apps Script Relay URL** in **Settings**, configure **Clinician-Instructed Alert Thresholds**, and tap **Save Settings**.
   - Under **Pairing**, select **Primary Monitoring Tablet** and tap **Register / Update This Device in Family**.
   - Connect the Imou RTSP feed on **Connect**, calibrate Baby & Flight-80 regions on **Calibrate**, and keep **Dashboard** active.

---

## Part 3: End-to-End Test Plan

1. **Automated Unit Tests (`./gradlew testDebugUnitTest`):**
   - Verify all 5 original suites (`RtspUrlBuilderTest`, `CalibrationPersistenceTest`, `OcrReadingValidatorTest`, `TrackingCoordinatorTest`, `EventLogAndFluidTest`) and all 5 Firebase-era suites (`FamilyAuthLogicTest`, `AlertManagerTest`, `NotificationManagerTest`, `OfflineQueueAndHeartbeatTest`, `FirebaseRulesSpecTest`) pass.
2. **Security Rules Emulator Verification (`firebase/tests/database.rules.test.mjs`, `docs/SECURITY_RULES_TEST_PLAN.md`):**
   - Run `cd firebase && npm install && firebase emulators:exec --only database "npm test"` to verify non-cascading reads, create-only `alerts/$eventId`, separated append-only parent `alertAcknowledgements/$eventId/$ackId`, `monitor_device` ack blocks, parent-only tablet ownership immutability, private FCM token isolation, and immediate membership revocation.
3. **RTSP + Calibration + Local OCR Continuity:**
   - Connect tablet to Imou RTSP substream & main stream, calibrate Baby & Flight-80 boxes, verify validated SpO2/Pulse readings and that partial digits (e.g. `"2%"`) never trigger alerts.
4. **Live Alert -> Partial/Retry Delivery -> Shared Ack Flow:**
   - Trigger an alert while one parent phone is temporarily unreachable (or invalid token on one device).
   - Confirm **local tablet alarm sounds & vibrates immediately**.
   - Confirm `PARTIAL` delivery is shown accurately in **Alert Details** (`Parent Device Push Status`), only the failed device is retried, and the already-notified phone does NOT receive duplicate pushes.
   - Tap **Acknowledge Alert** on Parent 1 and then Parent 2 -> verify both independent entries in `/alertAcknowledgements` appear in `Acknowledgement Log` in real time, **and verify tablet local alarm keeps sounding until silenced directly on the tablet**.
5. **Offline Queue, Sign-Out & Auth-Blocked Resilience:**
   - Enable Airplane Mode on tablet -> trigger an alert -> confirm local tablet alarm sounds and `Sync (1)` shows pending item in SQLite (`dbSynced = false`).
   - Force-close/restart app or sign out -> verify pending alert survives in SQLite with original creation timestamp.
   - Restore Wi-Fi and sign in -> confirm `AlertSyncWorker` automatically uploads alert to RTDB once (`dbSynced = true`), sends FCM pushes, and clears pending count without duplicating DB records.
6. **Heartbeat & Stale Status Check:**
   - Confirm parent phones show `Tablet: Online & active`.
   - Disconnect tablet Wi-Fi -> verify status transitions to `Potentially stale` after 2 min and `Offline` after 5 min.

---

## Part 4: Known Limitations & Operational Quota Considerations

1. **Container Build Note:** This AI Studio cloud workspace contains no JDK, Android SDK, or Gradle runtime; `./gradlew testDebugUnitTest`, `./gradlew assembleDebug`, and Firebase Emulator rules tests were **not** executed here and must be run locally or in GitHub Actions after adding your genuine `google-services.json`.
2. **Google Apps Script Free Tier:** Consumer `@gmail.com` accounts allow up to **20,000 `UrlFetchApp` calls/day**, **6 min/execution**, and **~30 concurrent executions**. Cold starts add 1–3s latency to remote pushes; local tablet alarms bypass Apps Script completely and fire immediately.
3. **Firebase Spark (Free) Plan Limits:** RTDB Spark plan supports **100 simultaneous connections**, **1 GB storage**, and **10 GB/month bandwidth** — well above single-family usage (~3 devices).
4. **Android Background / OEM Battery Restrictions:** Exempt **Flight-80 Monitor** from OEM battery optimization on parent phones and the tablet so FCM high-priority pushes and `WorkManager` syncs run promptly.
5. **Supplementary Visual Monitoring Only:** Optical OCR and visual fluid detection can miss events due to lighting, glare, or occlusion. Never use this app as a primary medical monitor or silence the Flight-80 oximeter's own alarms.
