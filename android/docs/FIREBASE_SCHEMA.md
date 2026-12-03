# Firebase Realtime Database Schema — Flight-80 Monitor

Firebase Project ID: `flight80monitor`  
Database Service: Firebase Realtime Database (no Cloud Firestore, no Cloud Functions, no Firebase Analytics).

## Top-Level Structure

```text
/
├── userFamilies/{uid}/{familyId}
├── familyPrivateTokens/{familyId}/{uid}/{deviceId}
├── familyDevicePrivate/{familyId}/{ownerUid}/{deviceId}
├── families/{familyId}/
│   ├── meta                         (explicit member .read)
│   ├── members/{uid}                (explicit member .read)
│   ├── devices/{deviceId}           (explicit member .read; minimal shared summary)
│   ├── heartbeat/{deviceId}         (explicit member .read)
│   ├── alerts/{eventId}             (explicit member .read; strictly create-only by active monitor_tablet)
│   │   └── notificationStatus       (Apps Script admin writes only; .write: false for all clients)
│   ├── alertAcknowledgements/{eventId}/{ackId}  (explicit member .read; parent-only append-only)
│   └── notificationDeliveries/{eventId}
│       └── recipients/{uid}_{deviceId}  (Apps Script admin writes only; NO raw FCM tokens)
├── invitations/{codeHash}           (.read: false, .write: false — Apps Script admin only)
└── inviteAttempts/{uid}             (.read: false, .write: false — Apps Script admin only)
```

> **Access Control Principle:** `/families/{familyId}` has **no parent-level `.read` rule**. Each shared sub-branch defines explicit `.read` rules, while private FCM tokens (`/familyPrivateTokens`) and private device registration metadata (`/familyDevicePrivate`) are isolated strictly to `auth.uid === $uid` / `$ownerUid` so parents and devices cannot read another user's private tokens or registration details.

## Node Definitions

### 1. `/userFamilies/{uid}/{familyId}`
- **Purpose:** Fast lookup of the family IDs a signed-in user belongs to without scanning `/families`.
- **Fields:**
  - `role`: `"parent" | "monitor_device"` (must match `/families/{familyId}/members/{uid}/role`)
  - `joinedAt`: `number` (epoch ms)
- **Access:** Readable only by `auth.uid === $uid`.

### 2. `/familyPrivateTokens/{familyId}/{uid}/{deviceId}`
- **Purpose:** Segregated storage for each user's per-device FCM registration tokens.
- **Fields:** `token`, `uid`, `deviceId`, `role`, `platform` (`"android"`), `updatedAt`.
- **Access:** `.read` and `.write` permitted strictly to `auth != null && auth.uid === $uid && memberExists`. Other parents and devices cannot read this path; Google Apps Script reads tokens using its privileged OAuth token, restricts notifications to active `role === 'parent'` members on active `parent_phone` devices, and automatically prunes unregistered tokens (`404` / `UNREGISTERED` / `INVALID_ARGUMENT`).

### 3. `/familyDevicePrivate/{familyId}/{ownerUid}/{deviceId}`
- **Purpose:** Segregated per-user device registration metadata (`appVersion`, `osVersion`, `deviceModel`, `updatedAt`).
- **Access:** `.read` and `.write` permitted strictly to `auth != null && auth.uid === $ownerUid && memberExists`.

### 4. `/families/{familyId}/meta`
- **Fields:** `familyId`, `familyName` (2–64 chars), `createdByUid`, `createdAt`, `maxParents` (`2`), `maxMonitorDevices` (`1`).
- **Access:** Readable by active family members.

### 5. `/families/{familyId}/members/{uid}`
- **Fields:** `uid`, `email`, `displayName`, `role` (`"parent" | "monitor_device"`), `joinedAt`.
- **Access:** Readable by active family members. Removed members immediately lose read and write access across all nodes. New members outside initial family creation join solely via Apps Script `redeemInvitation`.

### 6. `/families/{familyId}/devices/{deviceId}`
- **Fields (Shared Display Summary Only):**
  - `deviceId` (random app-generated UUID), `ownerUid`, `deviceName`, `deviceRole` (`"monitor_tablet" | "parent_phone"`), `registeredAt`, `active`.
- **Access:**
  - Only an existing `role === 'parent'` member may register or deactivate a `monitor_tablet`.
  - `ownerUid` cannot be reassigned by another member; replacing an existing `monitor_tablet` only allows another parent to set `active: false` on the old tablet without altering its `ownerUid` or metadata.

### 7. `/families/{familyId}/heartbeat/{deviceId}`
- **Fields:** `deviceId`, `ownerUid`, `lastSeenEpochMs`, `appVersion`, `monitoringStatus`, `cameraConnectionState`, `lastValidOcrTimestampMs`, `pendingSyncCount`, `connectivityStatus`.
- **Access:** Writable ONLY by an active `monitor_tablet` (`active === true && ownerUid === auth.uid`).

### 8. `/families/{familyId}/alerts/{eventId}` & `/families/{familyId}/alertAcknowledgements/{eventId}/{ackId}`
- **Create-Only Immutable Alert Fields (`/alerts/{eventId}`, active `monitor_tablet` create-only via `!data.exists()`):**
  - `eventId`, `familyId`, `deviceId`, `deviceOwnerUid`, `category`, `priority`, `title`, `description`, `createdAtEpochMs` (original tablet event timestamp), `sourceTimestampEpochMs`, `acknowledged` (`false`).
  - Once created, NO client can update or delete `/alerts/{eventId}`. Creation is rejected if `notificationStatus`, `ackHistory`, or `acknowledgements` is supplied by the client.
- **Server-Written Summary (`/alerts/{eventId}/notificationStatus`, Apps Script admin OAuth only):**
  - `{ state: "SENT" | "PARTIAL" | "PENDING" | "FAILED" | "NO_RECIPIENTS", updatedAtEpochMs, deliveredCount, failedCount, retryableFailureCount, permanentFailureCount, detail }`.
- **Separated Append-Only Parent Acknowledgements (`/alertAcknowledgements/{eventId}/{ackId}`, `members/{auth.uid}/role === 'parent'` ONLY):**
  - `{ ackId, uid (=== auth.uid), displayName, acknowledgedAtEpochMs }` created only when `!data.exists()` and the referenced alert exists. Both parents append independently without contention or overwrite risk.

> **Safety Note:** RTSP camera credentials, passwords, Firebase ID tokens, and raw video frames are **never** stored in Firebase Realtime Database or sent in FCM payloads.

### 9. `/families/{familyId}/notificationDeliveries/{eventId}`
- Written exclusively by Google Apps Script (`".write": false` for clients; `.read` for active family members).
- Tracks independent per-recipient delivery status and short-lived `IN_PROGRESS` claims under `recipients/{uid}_{deviceId}`:
  - `{ recipientKey, uid, deviceId, memberLabel, status: "PENDING" | "SENT" | "RETRYABLE_FAILURE" | "PERMANENT_FAILURE", attemptCount, lastAttemptEpochMs, lastHttpCode, lastError }`
  - Contains **no raw FCM tokens**. Allows retries to skip already-`SENT` devices and retry only `PENDING` / `RETRYABLE_FAILURE` devices.

### 10. `/invitations/{codeHash}` & `/inviteAttempts/{uid}`
- `.read: false` and `.write: false` for all clients; accessed solely by Apps Script admin OAuth.
- Invitation redemption implements a recoverable 3-step saga because Firebase RTDB REST over HTTPS lacks cross-path ACID multi-key transactions:
  - **`CREATED`** -> **`RESERVED`** (locked via ETag CAS with bounded 60s `reservationExpiresAtEpochMs` & `reservedByUid`) -> **`COMMITTED`** (`used = true`, `committedByUid`, `committedAtEpochMs`).
  - Partial writes to `members` or `userFamilies` leave the code `RESERVED` for `reservedByUid` so retries recover idempotently without stranding single-use codes or exceeding `maxParents`.
