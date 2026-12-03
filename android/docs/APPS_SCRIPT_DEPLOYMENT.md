# Google Apps Script Relay Deployment Guide (Free Tier — No Paid GCP/Firebase)

This guide configures `/apps-script/Code.gs` and `/apps-script/appsscript.json` as the trusted notification & family-pairing relay for Firebase project **`flight80monitor`**.

## 1. Enable Required APIs in Project `flight80monitor`
1. Open Google Cloud Console for project **`flight80monitor`**.
2. Go to **APIs & Services -> Library** and confirm **Firebase Cloud Messaging API** (`fcm.googleapis.com`) and **Identity Toolkit API** (`identitytoolkit.googleapis.com`) are enabled (Firebase enables both automatically on Spark/free projects).
3. Copy your GCP **Project Number** (Project Dashboard -> Project info).

## 2. Create and Link the Apps Script Project
1. Sign in to [script.google.com](https://script.google.com) using the Google account that owns Firebase project **`flight80monitor`**.
2. Click **New project** and name it `Flight80-Monitor-Relay`.
3. Open **Project Settings** (gear icon):
   - Check **"Show `appsscript.json` manifest file in editor"**.
   - Under **Google Cloud Platform (GCP) Project**, click **Change project** and enter the **Project Number** of `flight80monitor`.
   - *(Note: If prompted for an OAuth consent screen in GCP Console, configure an **External** or **Internal** consent screen and add your Google owner account as a Test User while in Testing status — no paid billing or App Verification fee is required for personal/family testing.)*
4. Replace the editor's `appsscript.json` with `/apps-script/appsscript.json` and `Code.gs` with `/apps-script/Code.gs`.

## 3. Set Script Properties (No Hardcoded Keys)
In Apps Script **Project Settings -> Script Properties**, add:

| Property | Value | Where to Find |
|---|---|---|
| `FIREBASE_PROJECT_ID` | `flight80monitor` | Firebase Project Settings -> General |
| `FIREBASE_DB_URL` | `https://flight80monitor-default-rtdb.firebaseio.com` *(exact URL without trailing `/`)* | Firebase Console -> Realtime Database -> Data tab header |
| `FIREBASE_WEB_API_KEY` | Your Firebase Web API Key | Firebase Console -> Project Settings -> General -> Web API Key |

## 4. Deploy as Web App & Authorize OAuth Scopes
1. Click **Deploy -> New deployment** (or **Manage deployments -> Edit -> New version** when updating `Code.gs`).
2. Select type **Web app**:
   - **Description:** `Flight-80 Relay`
   - **Execute as:** `Me` (the Firebase project owner)
   - **Who has access:** `Anyone` *(anonymous HTTP transport; every mutating POST action validates the Firebase ID token's JWT `aud`/`iss`/`sub`/`exp` claims for `flight80monitor` AND verifies it against Google Identity Toolkit `accounts:lookup`)*
3. Click **Deploy**, click **Authorize access**, choose the project-owner Google account, and approve the scopes:
   - `firebase.messaging`
   - `firebase.database`
   - `userinfo.email`
   - `script.external_request`
4. Copy the generated **Web app URL** (`https://script.google.com/macros/s/.../exec`).

## 5. Paste the Web App URL into the Android App
Open **Flight-80 Monitor -> Family -> Settings** on each device (monitoring tablet and both parents' phones) and paste the **Web app URL** into **Trusted Relay URL**.

## 6. Smoke-Test the Deployment (`curl`)
Check configuration readiness (no auth required for `healthCheck`, returns no secrets):
```bash
curl -sL -X POST "<YOUR_WEB_APP_URL>" \
  -H "Content-Type: application/json" \
  -d '{"action":"healthCheck"}'
```
Expected response:
```json
{"ok":true,"status":200,"projectId":"flight80monitor","configuredDbUrl":true,"configuredWebApiKey":true}
```

## 7. Security, Consistency & Operational Limitations
1. **POST Redirect Behavior (`302`):** Apps Script Web Apps respond to `POST` with an HTTP `302` redirect to `script.googleusercontent.com` where the JSON output is fetched via `GET`. `RelayClient` in Android validates HTTPS hosts and never forwards secrets in query parameters.
2. **Always-200 HTTP Transport Wrapper:** Apps Script `ContentService` always emits HTTP `200` at the transport layer; callers inspect JSON `{ "ok": boolean, "status": 401/403/409/429/502/503, "error": "..." }`.
3. **RTDB REST Multi-Path Saga & Mid-Flight Expiry Protection (`redeemInvitation`):** Uses `LockService.getScriptLock()` plus an explicit `CREATED -> RESERVED -> COMMITTED` state machine (`ETag` CAS) and re-verifies reservation ownership and `reservationExpiresAtEpochMs` immediately before writing `members`, `userFamilies`, and `COMMITTED`, rolling back newly created partial writes if an expiry or conflict occurs mid-flight.
4. **Parent-Only FCM Recipients & Duplicate-Send Prevention (`sendAlertNotification`):** Restricts delivery strictly to active `members/{uid}/role === 'parent'` users and active `parent_phone` devices (excluding `monitor_device` accounts, the originating tablet, and inactive/removed members). Acquires an exclusive ETag CAS `IN_PROGRESS` claim per recipient (`CLAIM_TTL_MS = 7m`, longer than Apps Script's 6-minute execution limit) inside `LockService`, refreshes the active lease before dispatching/retrying FCM HTTP v1 calls, and only finalizes recipients whose stored `claimId` still matches the worker's `claimId` (never overwriting another worker's active `IN_PROGRESS` claim).
5. **Mandatory Atomic Tablet Registration (`registerMonitorDevice`):** Monitoring tablet registration and replacement always route through the Apps Script relay (no direct Firebase RTDB fallback on `MONITOR_TABLET`), serialized via `LockService` with an atomic ETag CAS update across `families/{familyId}/devices` while preserving `ownerUid` immutability.
6. **Consumer Quotas & Latency:** Consumer Gmail accounts allow **20,000 `UrlFetchApp` calls/day**, **6 min/execution**, and **~30 concurrent executions**. Cold starts add 1–3s latency to remote pushes; local tablet alarms always trigger immediately without waiting for Apps Script or internet.
