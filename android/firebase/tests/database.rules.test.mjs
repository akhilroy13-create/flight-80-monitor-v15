import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import test, { after, before, beforeEach } from 'node:test';
import {
  assertFails,
  assertSucceeds,
  initializeTestEnvironment,
} from '@firebase/rules-unit-testing';
import { get, ref, remove, set, update } from 'firebase/database';

const __dirname = dirname(fileURLToPath(import.meta.url));
const RULES_PATH = resolve(__dirname, '../database.rules.json');
const DB_URL = 'https://flight80monitor-default-rtdb.firebaseio.com';

const FAMILY_A = 'fam-alpha-001';
const FAMILY_B = 'fam-beta-002';
const PARENT_1 = 'uid-parent-1';
const PARENT_2 = 'uid-parent-2';
const MONITOR_UID = 'uid-tablet-svc';
const OUTSIDER_UID = 'uid-family-b-parent';

const TABLET_DEV_ID = 'dev-tablet-1';
const INACTIVE_TABLET_DEV_ID = 'dev-tablet-old';
const PHONE_1_DEV_ID = 'dev-phone-1';
const PHONE_2_DEV_ID = 'dev-phone-2';
const EVENT_1 = 'evt-spo2-001';

let testEnv;

function makeBaseSeed() {
  return {
    families: {
      [FAMILY_A]: {
        meta: {
          familyId: FAMILY_A,
          familyName: 'Nursery Alpha',
          createdByUid: PARENT_1,
          createdAt: 1730000000000,
          maxParents: 2,
          maxMonitorDevices: 1,
        },
        members: {
          [PARENT_1]: {
            uid: PARENT_1,
            email: 'p1@example.com',
            displayName: 'Mom',
            role: 'parent',
            joinedAt: 1730000000100,
          },
          [PARENT_2]: {
            uid: PARENT_2,
            email: 'p2@example.com',
            displayName: 'Dad',
            role: 'parent',
            joinedAt: 1730000000200,
          },
          [MONITOR_UID]: {
            uid: MONITOR_UID,
            email: 'tablet@example.com',
            displayName: 'Nursery Tablet Account',
            role: 'monitor_device',
            joinedAt: 1730000000300,
          },
        },
        devices: {
          [TABLET_DEV_ID]: {
            deviceId: TABLET_DEV_ID,
            ownerUid: MONITOR_UID,
            deviceName: 'Nursery Tablet',
            deviceRole: 'monitor_tablet',
            registeredAt: 1730000000400,
            active: true,
          },
          [INACTIVE_TABLET_DEV_ID]: {
            deviceId: INACTIVE_TABLET_DEV_ID,
            ownerUid: MONITOR_UID,
            deviceName: 'Retired Tablet',
            deviceRole: 'monitor_tablet',
            registeredAt: 1730000000350,
            active: false,
          },
          [PHONE_1_DEV_ID]: {
            deviceId: PHONE_1_DEV_ID,
            ownerUid: PARENT_1,
            deviceName: 'Mom Pixel',
            deviceRole: 'parent_phone',
            registeredAt: 1730000000450,
            active: true,
          },
          [PHONE_2_DEV_ID]: {
            deviceId: PHONE_2_DEV_ID,
            ownerUid: PARENT_2,
            deviceName: 'Dad Phone',
            deviceRole: 'parent_phone',
            registeredAt: 1730000000460,
            active: true,
          },
        },
        alerts: {
          [EVENT_1]: {
            eventId: EVENT_1,
            familyId: FAMILY_A,
            deviceId: TABLET_DEV_ID,
            deviceOwnerUid: MONITOR_UID,
            category: 'SPO2_HIGH_PRIORITY',
            priority: 'HIGH',
            title: 'SpO2 Below High-Priority Threshold',
            description: 'Validated SpO2 reading 88% below 90% threshold.',
            createdAtEpochMs: 1730000100000,
            sourceTimestampEpochMs: 1730000099500,
            acknowledged: false,
            notificationStatus: {
              state: 'SENT',
              updatedAtEpochMs: 1730000102000,
              deliveredCount: 2,
              failedCount: 0,
              detail: 'Sent=2, RetryableFailed=0, PermanentFailed=0',
            },
          },
        },
      },
      [FAMILY_B]: {
        meta: {
          familyId: FAMILY_B,
          familyName: 'Other Family',
          createdByUid: OUTSIDER_UID,
          createdAt: 1730000000000,
          maxParents: 2,
          maxMonitorDevices: 1,
        },
        members: {
          [OUTSIDER_UID]: {
            uid: OUTSIDER_UID,
            email: 'other@example.com',
            displayName: 'Other Parent',
            role: 'parent',
            joinedAt: 1730000000100,
          },
        },
        alerts: {
          'evt-beta-1': {
            eventId: 'evt-beta-1',
            familyId: FAMILY_B,
            deviceId: 'dev-b-tab',
            deviceOwnerUid: OUTSIDER_UID,
            category: 'CAMERA_DISCONNECTED',
            priority: 'WARNING',
            title: 'Camera Stream Disconnected',
            description: 'Beta family camera alert',
            createdAtEpochMs: 1730000200000,
            sourceTimestampEpochMs: 1730000199000,
            acknowledged: false,
          },
        },
      },
    },
    familyPrivateTokens: {
      [FAMILY_A]: {
        [PARENT_1]: {
          [PHONE_1_DEV_ID]: {
            token: 'fcm-token-parent-1-secret-1234567890',
            uid: PARENT_1,
            deviceId: PHONE_1_DEV_ID,
            role: 'parent',
            platform: 'android',
            updatedAt: 1730000001000,
          },
        },
        [PARENT_2]: {
          [PHONE_2_DEV_ID]: {
            token: 'fcm-token-parent-2-secret-0987654321',
            uid: PARENT_2,
            deviceId: PHONE_2_DEV_ID,
            role: 'parent',
            platform: 'android',
            updatedAt: 1730000001100,
          },
        },
      },
    },
    familyDevicePrivate: {
      [FAMILY_A]: {
        [PARENT_1]: {
          [PHONE_1_DEV_ID]: {
            deviceId: PHONE_1_DEV_ID,
            ownerUid: PARENT_1,
            appVersion: '0.1.0',
            osVersion: 'Android 16',
            deviceModel: 'Pixel 9',
            updatedAt: 1730000001000,
          },
        },
      },
    },
    invitations: {
      'sample-hash-1': {
        codeHash: 'sample-hash-1',
        familyId: FAMILY_A,
        status: 'CREATED',
      },
    },
  };
}

before(async () => {
  testEnv = await initializeTestEnvironment({
    projectId: 'flight80monitor',
    database: {
      databaseURL: DB_URL,
      rules: readFileSync(RULES_PATH, 'utf8'),
    },
  });
});

beforeEach(async () => {
  await testEnv.clearDatabase();
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const adminDb = ctx.database();
    await set(ref(adminDb, '/'), makeBaseSeed());
  });
});

after(async () => {
  await testEnv.cleanup();
});

test('1. Parent acknowledgement allowed at alertAcknowledgements/$eventId/$ackId', async () => {
  const p1Db = testEnv.authenticatedContext(PARENT_1).database();
  await assertSucceeds(
    set(ref(p1Db, `families/${FAMILY_A}/alertAcknowledgements/${EVENT_1}/ack-p1-1`), {
      ackId: 'ack-p1-1',
      uid: PARENT_1,
      displayName: 'Mom',
      acknowledgedAtEpochMs: 1730000200000,
    }),
  );
});

test('2. Monitoring-device (monitor_device) acknowledgement is denied', async () => {
  const tabletDb = testEnv.authenticatedContext(MONITOR_UID).database();
  await assertFails(
    set(ref(tabletDb, `families/${FAMILY_A}/alertAcknowledgements/${EVENT_1}/ack-tab-1`), {
      ackId: 'ack-tab-1',
      uid: MONITOR_UID,
      displayName: 'Nursery Tablet Account',
      acknowledgedAtEpochMs: 1730000200000,
    }),
  );
});

test('3. Parents cannot modify notificationStatus (or spoof alert creation with notificationStatus)', async () => {
  const p1Db = testEnv.authenticatedContext(PARENT_1).database();
  const tabletDb = testEnv.authenticatedContext(MONITOR_UID).database();

  await assertFails(
    update(ref(p1Db, `families/${FAMILY_A}/alerts/${EVENT_1}/notificationStatus`), {
      state: 'FAILED',
      deliveredCount: 0,
    }),
  );

  await assertFails(
    set(ref(p1Db, `families/${FAMILY_A}/alerts/${EVENT_1}/notificationStatus/state`), 'NO_RECIPIENTS'),
  );

  // Even the active monitor tablet cannot pre-populate notificationStatus when creating an alert
  await assertFails(
    set(ref(tabletDb, `families/${FAMILY_A}/alerts/evt-spoof-status`), {
      eventId: 'evt-spoof-status',
      familyId: FAMILY_A,
      deviceId: TABLET_DEV_ID,
      deviceOwnerUid: MONITOR_UID,
      category: 'CAMERA_DISCONNECTED',
      priority: 'WARNING',
      title: 'Camera Disconnected',
      description: 'Stream lost',
      createdAtEpochMs: 1730000300000,
      sourceTimestampEpochMs: 1730000299000,
      acknowledged: false,
      notificationStatus: { state: 'SENT' },
    }),
  );
});

test('4. Alert core fields cannot be changed after creation (alerts/$eventId is strictly create-only)', async () => {
  const p1Db = testEnv.authenticatedContext(PARENT_1).database();
  const tabletDb = testEnv.authenticatedContext(MONITOR_UID).database();

  await assertFails(
    update(ref(p1Db, `families/${FAMILY_A}/alerts/${EVENT_1}`), {
      title: 'Tampered Title',
      acknowledged: true,
    }),
  );

  await assertFails(
    update(ref(tabletDb, `families/${FAMILY_A}/alerts/${EVENT_1}`), {
      description: 'Overwritten description',
    }),
  );

  await assertFails(remove(ref(p1Db, `families/${FAMILY_A}/alerts/${EVENT_1}`)));
});

test('5. Two parents can append independent acknowledgement entries concurrently', async () => {
  const p1Db = testEnv.authenticatedContext(PARENT_1).database();
  const p2Db = testEnv.authenticatedContext(PARENT_2).database();

  await Promise.all([
    assertSucceeds(
      set(ref(p1Db, `families/${FAMILY_A}/alertAcknowledgements/${EVENT_1}/ack-concurrent-1`), {
        ackId: 'ack-concurrent-1',
        uid: PARENT_1,
        displayName: 'Mom',
        acknowledgedAtEpochMs: 1730000400000,
      }),
    ),
    assertSucceeds(
      set(ref(p2Db, `families/${FAMILY_A}/alertAcknowledgements/${EVENT_1}/ack-concurrent-2`), {
        ackId: 'ack-concurrent-2',
        uid: PARENT_2,
        displayName: 'Dad',
        acknowledgedAtEpochMs: 1730000400050,
      }),
    ),
  ]);

  const adminRead = await get(ref(p1Db, `families/${FAMILY_A}/alertAcknowledgements/${EVENT_1}`));
  const val = adminRead.val();
  if (!val['ack-concurrent-1'] || !val['ack-concurrent-2']) {
    throw new Error('Expected both concurrent parent acknowledgements to be preserved.');
  }
});

test('6. One parent cannot overwrite, spoof, or delete the other parent acknowledgement entry', async () => {
  const p1Db = testEnv.authenticatedContext(PARENT_1).database();
  const p2Db = testEnv.authenticatedContext(PARENT_2).database();

  await assertSucceeds(
    set(ref(p1Db, `families/${FAMILY_A}/alertAcknowledgements/${EVENT_1}/ack-p1-locked`), {
      ackId: 'ack-p1-locked',
      uid: PARENT_1,
      displayName: 'Mom',
      acknowledgedAtEpochMs: 1730000500000,
    }),
  );

  // Parent 2 cannot overwrite Parent 1's existing ackId
  await assertFails(
    set(ref(p2Db, `families/${FAMILY_A}/alertAcknowledgements/${EVENT_1}/ack-p1-locked`), {
      ackId: 'ack-p1-locked',
      uid: PARENT_2,
      displayName: 'Dad',
      acknowledgedAtEpochMs: 1730000500100,
    }),
  );

  // Parent 2 cannot delete Parent 1's acknowledgement
  await assertFails(
    remove(ref(p2Db, `families/${FAMILY_A}/alertAcknowledgements/${EVENT_1}/ack-p1-locked`)),
  );

  // Parent 2 cannot forge uid = PARENT_1 under a new ackId
  await assertFails(
    set(ref(p2Db, `families/${FAMILY_A}/alertAcknowledgements/${EVENT_1}/ack-forged`), {
      ackId: 'ack-forged',
      uid: PARENT_1,
      displayName: 'Spoofed Mom',
      acknowledgedAtEpochMs: 1730000500200,
    }),
  );
});

test('7. Private FCM tokens and private device metadata are strictly isolated per owner UID', async () => {
  const p1Db = testEnv.authenticatedContext(PARENT_1).database();
  const p2Db = testEnv.authenticatedContext(PARENT_2).database();
  const tabletDb = testEnv.authenticatedContext(MONITOR_UID).database();

  // Parent 1 can read & write own token
  await assertSucceeds(get(ref(p1Db, `familyPrivateTokens/${FAMILY_A}/${PARENT_1}`)));
  await assertSucceeds(
    set(ref(p1Db, `familyPrivateTokens/${FAMILY_A}/${PARENT_1}/${PHONE_1_DEV_ID}`), {
      token: 'fcm-token-parent-1-refreshed-1234567890',
      uid: PARENT_1,
      deviceId: PHONE_1_DEV_ID,
      role: 'parent',
      platform: 'android',
      updatedAt: 1730000600000,
    }),
  );

  // Parent 1 & tablet cannot read or write Parent 2's private FCM tokens
  await assertFails(get(ref(p1Db, `familyPrivateTokens/${FAMILY_A}/${PARENT_2}`)));
  await assertFails(get(ref(tabletDb, `familyPrivateTokens/${FAMILY_A}/${PARENT_2}`)));
  await assertFails(
    set(ref(p1Db, `familyPrivateTokens/${FAMILY_A}/${PARENT_2}/${PHONE_2_DEV_ID}`), {
      token: 'fcm-token-hijack-attempt-1234567890',
      uid: PARENT_2,
      deviceId: PHONE_2_DEV_ID,
      role: 'parent',
      platform: 'android',
      updatedAt: 1730000600000,
    }),
  );

  // Private device metadata is isolated per ownerUid
  await assertSucceeds(get(ref(p1Db, `familyDevicePrivate/${FAMILY_A}/${PARENT_1}`)));
  await assertFails(get(ref(p2Db, `familyDevicePrivate/${FAMILY_A}/${PARENT_1}`)));
});

test('8. Cross-family, unauthenticated, parent-cascade, and removed-member access are denied', async () => {
  const anonDb = testEnv.unauthenticatedContext().database();
  const outsiderDb = testEnv.authenticatedContext(OUTSIDER_UID).database();
  const p1Db = testEnv.authenticatedContext(PARENT_1).database();

  // Unauthenticated & parent-level cascading reads rejected
  await assertFails(get(ref(anonDb, `families/${FAMILY_A}/alerts`)));
  await assertFails(get(ref(p1Db, `families/${FAMILY_A}`)));
  await assertFails(get(ref(p1Db, 'invitations/sample-hash-1')));

  // Cross-family read & write rejected
  await assertFails(get(ref(outsiderDb, `families/${FAMILY_A}/alerts`)));
  await assertFails(get(ref(outsiderDb, `families/${FAMILY_A}/alertAcknowledgements`)));
  await assertFails(
    set(ref(outsiderDb, `families/${FAMILY_A}/alertAcknowledgements/${EVENT_1}/ack-cross`), {
      ackId: 'ack-cross',
      uid: OUTSIDER_UID,
      displayName: 'Outsider',
      acknowledgedAtEpochMs: 1730000700000,
    }),
  );

  // Removed member immediately loses read/write access
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await remove(ref(ctx.database(), `families/${FAMILY_A}/members/${PARENT_1}`));
  });
  await assertFails(get(ref(p1Db, `families/${FAMILY_A}/alerts`)));
  await assertFails(get(ref(p1Db, `familyPrivateTokens/${FAMILY_A}/${PARENT_1}`)));
});

test('9. Tablet ownership immutability and active monitor_tablet restrictions enforced', async () => {
  const p1Db = testEnv.authenticatedContext(PARENT_1).database();
  const tabletDb = testEnv.authenticatedContext(MONITOR_UID).database();

  // monitor_device user cannot register a monitor_tablet
  await assertFails(
    set(ref(tabletDb, `families/${FAMILY_A}/devices/dev-rogue-tablet`), {
      deviceId: 'dev-rogue-tablet',
      ownerUid: MONITOR_UID,
      deviceName: 'Rogue Tablet',
      deviceRole: 'monitor_tablet',
      registeredAt: 1730000800000,
      active: true,
    }),
  );

  // Parent cannot hijack another user's tablet ownerUid
  await assertFails(
    update(ref(p1Db, `families/${FAMILY_A}/devices/${TABLET_DEV_ID}`), {
      ownerUid: PARENT_1,
      active: false,
    }),
  );

  // Parent CAN deactivate existing monitor_tablet while preserving original ownerUid & metadata
  await assertSucceeds(
    set(ref(p1Db, `families/${FAMILY_A}/devices/${TABLET_DEV_ID}`), {
      deviceId: TABLET_DEV_ID,
      ownerUid: MONITOR_UID,
      deviceName: 'Nursery Tablet',
      deviceRole: 'monitor_tablet',
      registeredAt: 1730000000400,
      active: false,
    }),
  );

  // Inactive tablet or parent_phone CANNOT create alerts or write heartbeats
  await assertFails(
    set(ref(tabletDb, `families/${FAMILY_A}/alerts/evt-from-inactive`), {
      eventId: 'evt-from-inactive',
      familyId: FAMILY_A,
      deviceId: TABLET_DEV_ID,
      deviceOwnerUid: MONITOR_UID,
      category: 'CAMERA_DISCONNECTED',
      priority: 'WARNING',
      title: 'Camera Lost',
      description: 'Deactivated tablet',
      createdAtEpochMs: 1730000810000,
      sourceTimestampEpochMs: 1730000809000,
      acknowledged: false,
    }),
  );

  await assertFails(
    set(ref(p1Db, `families/${FAMILY_A}/heartbeat/${PHONE_1_DEV_ID}`), {
      deviceId: PHONE_1_DEV_ID,
      ownerUid: PARENT_1,
      lastSeenEpochMs: 1730000820000,
      appVersion: '0.1.0',
      monitoringStatus: 'ACTIVE',
      cameraConnectionState: 'CONNECTED',
      lastValidOcrTimestampMs: 1730000819000,
      pendingSyncCount: 0,
      connectivityStatus: 'WIFI',
    }),
  );
});
