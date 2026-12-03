# Firebase Realtime Database Security Rules Test Plan

These test cases verify `/firebase/database.rules.json` using the **Firebase Local Emulator Suite** (`@firebase/rules-unit-testing`) on a developer machine with Node.js + Java 17+ installed, complementing the JVM policy tests in `FirebaseRulesSpecTest.kt`.

## Test Matrix

| # | Scenario | Actor / Auth State | Expected Result | Rules Clause Enforced |
|---|---|---|---|---|
| 1 | Unauthenticated read of `/families/{fid}/alerts` | `auth == null` | **DENIED** | `.read` requires `auth != null` and membership |
| 2 | Parent-level read at `/families/{fid}` directly | Authenticated member of `famA` | **DENIED** | No `.read` rule on `/families/{fid}` (prevents read cascade) |
| 3 | Cross-family read of `/families/famB/alerts` | Authenticated member of `famA` | **DENIED** | `members.child(auth.uid).exists()` |
| 4 | Parent A reading Parent B's FCM token at `/familyPrivateTokens/{fid}/{parentB}` | Authenticated `parentA` in `famA` | **DENIED** | `auth.uid === $uid` strictly |
| 5 | Parent writing own FCM token at `/familyPrivateTokens/{fid}/{parentA}/{devId}` | Authenticated `parentA` in `famA` | **ALLOWED** | `auth.uid === $uid` + family member |
| 6 | Parent A reading tablet's private metadata at `/familyDevicePrivate/{fid}/{tabletUid}` | Authenticated `parentA` in `famA` | **DENIED** | `auth.uid === $ownerUid` strictly |
| 7 | `monitor_device` user acknowledging an alert | Authenticated `monitor_device` member in `famA` | **DENIED** | `members.child(auth.uid).child('role').val() === 'parent'` |
| 8 | Direct client read/listing of `/invitations` or `/inviteAttempts` | Authenticated parent | **DENIED** | `.read: false`, `.write: false` |
| 9 | Direct client join by guessing `familyId` (`families/famB/members/{attackerUid}`) | Authenticated outsider | **DENIED** | Requires empty family OR existing `parent` matching `auth.uid` |
| 10 | Direct write to `userFamilies/{attackerUid}/famB` without membership | Authenticated outsider | **DENIED** | Checks `root.child('families/famB/members/' + $uid).exists()` |
| 11 | Alert/heartbeat write from unregistered, inactive, or `parent_phone` device | Authenticated member | **DENIED** | `active === true && ownerUid === auth.uid && deviceRole === 'monitor_tablet'` |
| 12 | `monitor_device` user registering/promoting a `monitor_tablet` | Authenticated `monitor_device` member | **DENIED** | `members.child(auth.uid).child('role').val() === 'parent'` required for `monitor_tablet` |
| 13 | Parent modifying another member's device `ownerUid` | Authenticated `parent` in `famA` | **DENIED** | Only deactivation (`active: false`) with unchanged `ownerUid`/`deviceRole`/`deviceName` allowed |
| 14 | Parent updating `/alerts/{eventId}` fields, `notificationStatus`, or spoofing `uid` | Authenticated `parent` in `famA` | **DENIED** | `alerts/$eventId` is strictly create-only (`!data.exists()`); `notificationStatus` `.write: false` |
| 15 | Concurrent Parent 1 then Parent 2 acknowledgements at `/alertAcknowledgements/{eventId}/{ackId}` | Authenticated Parent 1 & Parent 2 | **ALLOWED** | Parent-only append-only path; overwrite/delete by another parent denied (`!data.exists()`) |
| 16 | Direct client write to `/families/{fid}/notificationDeliveries/{eventId}` | Authenticated `parent` in `famA` | **DENIED** | `.write: false` (Apps Script admin OAuth only) |
| 17 | Removed member reading `/families/{fid}/alerts` or `/familyPrivateTokens/{fid}/{removedUid}` | Previously authenticated user removed from `members` | **DENIED** | `members.child(auth.uid).exists()` fails immediately |

## Running the Firebase Emulator Test Suite Locally

The executable `@firebase/rules-unit-testing` suite lives at `/firebase/tests/database.rules.test.mjs` and loads `/firebase/database.rules.json` directly via `/firebase/firebase.json`.

1. Install Firebase CLI (`npm install -g firebase-tools`) and ensure Java 17+ is on `PATH`.
2. Install dependencies inside `firebase/` and run against the Realtime Database Emulator:
   ```bash
   cd firebase
   npm install
   firebase emulators:exec --only database "npm test"
   ```
   *(Note: Not executed in environments lacking Java; run locally or in CI with JDK 17+ to exercise all 9 Emulator test cases.)*
