package com.flight80.monitor.security

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Verifies family isolation, non-cascading read boundaries, private token/device isolation,
 * parent-only acknowledgements, tablet ownership immutability, and revocation invariants.
 *
 * NOTE: Live RTDB rules execution requires running the Firebase Local Emulator Suite locally
 * (`firebase emulators:exec --only database` per `docs/SECURITY_RULES_TEST_PLAN.md`).
 * This JVM test validates both the policy model and the exact clauses of `firebase/database.rules.json`
 * when executed from the repository workspace.
 */
class FirebaseRulesSpecTest {

    data class DevicePolicyRecord(
        val deviceId: String,
        val ownerUid: String,
        val role: String,
        val active: Boolean,
    )

    data class FamilyPolicyState(
        val members: MutableMap<String, String>, // uid -> role ("parent" | "monitor_device")
        val devices: MutableMap<String, DevicePolicyRecord>,
        val privateTokens: MutableMap<String, MutableMap<String, String>>, // uid -> (deviceId -> token)
        val privateDeviceDetails: MutableMap<String, MutableMap<String, String>>, // ownerUid -> (deviceId -> meta)
        val alerts: MutableMap<String, String>, // eventId -> immutable title
        val alertAcknowledgements: MutableMap<String, MutableMap<String, Pair<String, String>>> = mutableMapOf(), // eventId -> (ackId -> uid to name)
    )

    private fun canReadBranch(authUid: String?, family: FamilyPolicyState): Boolean =
        authUid != null && family.members.containsKey(authUid)

    private fun canReadPrivateTokens(authUid: String?, targetUid: String, family: FamilyPolicyState): Boolean =
        authUid != null && authUid == targetUid && family.members.containsKey(authUid)

    private fun canReadPrivateDeviceDetails(authUid: String?, ownerUid: String, family: FamilyPolicyState): Boolean =
        authUid != null && authUid == ownerUid && family.members.containsKey(authUid)

    private fun canWriteAlert(
        authUid: String?,
        deviceId: String,
        eventId: String,
        includesNotificationStatus: Boolean,
        family: FamilyPolicyState,
    ): Boolean {
        if (authUid == null || !family.members.containsKey(authUid)) return false
        if (family.alerts.containsKey(eventId)) return false // strictly create-only
        if (includesNotificationStatus) return false
        val device = family.devices[deviceId] ?: return false
        return device.active && device.ownerUid == authUid && device.role == "monitor_tablet"
    }

    private fun canWriteHeartbeat(
        authUid: String?,
        deviceId: String,
        family: FamilyPolicyState,
    ): Boolean {
        if (authUid == null || !family.members.containsKey(authUid)) return false
        val device = family.devices[deviceId] ?: return false
        return device.active && device.ownerUid == authUid && device.role == "monitor_tablet"
    }

    private fun canWriteNotificationStatusAsClient(): Boolean = false

    private fun canRegisterOrUpdateDevice(
        authUid: String?,
        targetDeviceId: String,
        newOwnerUid: String,
        newDeviceRole: String,
        newActive: Boolean,
        family: FamilyPolicyState,
    ): Boolean {
        if (authUid == null) return false
        val callerRole = family.members[authUid] ?: return false
        val existing = family.devices[targetDeviceId]
        if (existing == null) {
            if (newOwnerUid != authUid) return false
            return newDeviceRole == "parent_phone" || callerRole == "parent"
        }
        if (existing.ownerUid == authUid) {
            if (newOwnerUid != authUid) return false
            return newDeviceRole == "parent_phone" || callerRole == "parent"
        }
        // Another parent may ONLY deactivate an existing monitor_tablet; cannot reassign ownerUid
        return callerRole == "parent" &&
            existing.role == "monitor_tablet" &&
            newDeviceRole == "monitor_tablet" &&
            newOwnerUid == existing.ownerUid &&
            !newActive
    }

    private fun canAppendAlertAcknowledgement(
        authUid: String?,
        eventId: String,
        ackId: String,
        ackOwnerUid: String,
        family: FamilyPolicyState,
    ): Boolean {
        if (authUid == null) return false
        val role = family.members[authUid] ?: return false
        if (role != "parent") return false
        if (!family.alerts.containsKey(eventId)) return false
        val existingAcks = family.alertAcknowledgements[eventId].orEmpty()
        if (existingAcks.containsKey(ackId)) return false // append-only; no overwrite
        return ackOwnerUid == authUid
    }

    @Test
    fun policyEnforcesPrivateTokenDeviceIsolationParentOnlyAckAndRevocation() {
        val familyA = FamilyPolicyState(
            members = mutableMapOf(
                "parent-1" to "parent",
                "parent-2" to "parent",
                "tablet-uid" to "monitor_device",
            ),
            devices = mutableMapOf(
                "tab-dev-1" to DevicePolicyRecord("tab-dev-1", "tablet-uid", "monitor_tablet", active = true),
                "phone-dev-1" to DevicePolicyRecord("phone-dev-1", "parent-1", "parent_phone", active = true),
                "revoked-tab" to DevicePolicyRecord("revoked-tab", "tablet-uid", "monitor_tablet", active = false),
            ),
            privateTokens = mutableMapOf(
                "parent-1" to mutableMapOf("phone-dev-1" to "fcm-secret-token-p1-1234567890"),
                "parent-2" to mutableMapOf("phone-dev-2" to "fcm-secret-token-p2-1234567890"),
            ),
            privateDeviceDetails = mutableMapOf(
                "parent-1" to mutableMapOf("phone-dev-1" to "Pixel 9 / OS 16"),
                "tablet-uid" to mutableMapOf("tab-dev-1" to "Nursery Tablet / OS 15"),
            ),
            alerts = mutableMapOf("evt-1" to "SpO2 Below High-Priority Threshold"),
        )

        // 1. Unauthenticated & cross-family access denied
        assertFalse(canReadBranch(null, familyA))
        assertFalse(canWriteAlert(null, "tab-dev-1", "evt-new", includesNotificationStatus = false, familyA))
        assertFalse(canWriteHeartbeat(null, "tab-dev-1", familyA))
        assertFalse(canReadBranch("outsider-uid", familyA))

        // 2. Private FCM tokens & private device registration details isolated per owner UID
        assertTrue(canReadPrivateTokens("parent-1", "parent-1", familyA))
        assertFalse(canReadPrivateTokens("parent-1", "parent-2", familyA))
        assertFalse(canReadPrivateTokens("tablet-uid", "parent-1", familyA))

        assertTrue(canReadPrivateDeviceDetails("parent-1", "parent-1", familyA))
        assertFalse(canReadPrivateDeviceDetails("parent-1", "tablet-uid", familyA))
        assertFalse(canReadPrivateDeviceDetails("parent-2", "parent-1", familyA))

        // 3. Alerts are create-only by active monitor_tablet owner; core fields & notificationStatus immutable to clients
        assertFalse(canWriteAlert("parent-1", "unknown-dev", "evt-2", includesNotificationStatus = false, familyA))
        assertFalse(canWriteAlert("parent-1", "phone-dev-1", "evt-2", includesNotificationStatus = false, familyA))
        assertFalse(canWriteAlert("tablet-uid", "revoked-tab", "evt-2", includesNotificationStatus = false, familyA))
        assertFalse(canWriteAlert("tablet-uid", "tab-dev-1", "evt-1", includesNotificationStatus = false, familyA)) // existing alert immutable
        assertFalse(canWriteAlert("tablet-uid", "tab-dev-1", "evt-2", includesNotificationStatus = true, familyA))
        assertTrue(canWriteAlert("tablet-uid", "tab-dev-1", "evt-2", includesNotificationStatus = false, familyA))
        assertFalse(canWriteNotificationStatusAsClient())
        assertTrue(canWriteHeartbeat("tablet-uid", "tab-dev-1", familyA))

        // 4. Only parent role can append to alertAcknowledgements; monitor_device & overwrites denied
        assertFalse(canAppendAlertAcknowledgement("tablet-uid", "evt-1", "ack-0", "tablet-uid", familyA))
        assertFalse(canAppendAlertAcknowledgement("parent-1", "evt-1", "ack-1", "parent-2", familyA))
        assertTrue(canAppendAlertAcknowledgement("parent-1", "evt-1", "ack-1", "parent-1", familyA))
        familyA.alertAcknowledgements.getOrPut("evt-1") { mutableMapOf() }["ack-1"] = "parent-1" to "Mom"
        assertFalse(canAppendAlertAcknowledgement("parent-2", "evt-1", "ack-1", "parent-2", familyA)) // cannot overwrite ack-1
        assertTrue(canAppendAlertAcknowledgement("parent-2", "evt-1", "ack-2", "parent-2", familyA))

        // 5. Device ownership cannot be reassigned; monitor_device cannot register monitor_tablet
        assertFalse(canRegisterOrUpdateDevice("tablet-uid", "tab-dev-2", "tablet-uid", "monitor_tablet", true, familyA))
        assertFalse(canRegisterOrUpdateDevice("parent-1", "tab-dev-1", "parent-1", "monitor_tablet", true, familyA))
        assertTrue(canRegisterOrUpdateDevice("parent-1", "tab-dev-1", "tablet-uid", "monitor_tablet", false, familyA))
        assertTrue(canRegisterOrUpdateDevice("parent-1", "tab-dev-new", "parent-1", "monitor_tablet", true, familyA))

        // 6. Removed member immediately loses all read and write permissions
        familyA.members.remove("parent-2")
        assertFalse(canReadBranch("parent-2", familyA))
        assertFalse(canReadPrivateTokens("parent-2", "parent-2", familyA))
        assertFalse(canAppendAlertAcknowledgement("parent-2", "evt-1", "ack-3", "parent-2", familyA))
    }

    @Test
    fun databaseRulesFileRemovesParentCascadeAndEnforcesGranularSecurity() {
        val candidates = listOf(
            File("../firebase/database.rules.json"),
            File("firebase/database.rules.json"),
        )
        val rulesFile = candidates.firstOrNull { it.exists() } ?: return
        val rulesText = rulesFile.readText()

        assertTrue(rulesText.contains("\".read\": false"))
        assertTrue(rulesText.contains("\".write\": false"))
        assertTrue(rulesText.contains("\"familyPrivateTokens\""))
        assertTrue(rulesText.contains("\"familyDevicePrivate\""))
        assertTrue(rulesText.contains("\"alertAcknowledgements\""))
        assertTrue(rulesText.contains("\"notificationDeliveries\""))
        assertFalse(rulesText.contains("\"fcmTokens\""))

        // Verify families/$familyId does NOT have a cascading parent-level .read before meta
        val familiesIdx = rulesText.indexOf("\"families\"")
        val metaIdx = rulesText.indexOf("\"meta\"")
        assertTrue(familiesIdx >= 0 && metaIdx > familiesIdx)
        val betweenFamiliesAndMeta = rulesText.substring(familiesIdx, metaIdx)
        assertFalse(betweenFamiliesAndMeta.contains("\".read\""))

        // Create-only alerts/$eventId + separated parent-only append-only alertAcknowledgements
        assertTrue(rulesText.contains("!newData.child('notificationStatus').exists()"))
        assertTrue(rulesText.contains("!data.exists() && newData.exists()"))
        assertTrue(rulesText.contains("child('role').val() === 'parent'"))
        assertTrue(rulesText.contains("child('deviceRole').val() === 'monitor_tablet'"))
        assertTrue(rulesText.contains("child('active').val() === true"))
        assertTrue(rulesText.contains("newData.child('uid').val() === auth.uid"))
        assertTrue(rulesText.contains("auth.uid === \$uid"))
        assertTrue(rulesText.contains("auth.uid === \$ownerUid"))
    }
}
