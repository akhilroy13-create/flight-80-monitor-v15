package com.flight80.monitor.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FamilyAuthLogicTest {

    enum class InviteStatus { CREATED, RESERVED, COMMITTED }

    data class InviteRecord(
        val codeHash: String,
        val familyId: String,
        val expiresAtMs: Long,
        var status: InviteStatus = InviteStatus.CREATED,
        var reservedByUid: String? = null,
        var reservationExpiresAtMs: Long = 0L,
        var committedByUid: String? = null,
    )

    private class InMemoryInvitationSaga(
        private val maxParents: Int = 2,
        private val reservationTtlMs: Long = 60_000L,
    ) {
        val members = linkedMapOf<String, String>("parent-1" to "parent")
        val userFamilies = linkedMapOf<String, MutableSet<String>>("parent-1" to mutableSetOf("fam-1"))
        var failMembersWriteOnce = false
        var failUserFamiliesWriteOnce = false

        fun redeem(
            invite: InviteRecord,
            uid: String,
            nowMs: Long,
            clockAdvanceBeforeUserFamilyMs: Long = 0L,
            clockAdvanceBeforeCommitMs: Long = 0L,
        ): Pair<Int, String> {
            if (invite.status == InviteStatus.COMMITTED) {
                return if (invite.committedByUid == uid && members.containsKey(uid) && userFamilies[uid]?.contains(invite.familyId) == true) {
                    200 to "Idempotent replay success"
                } else {
                    409 to "Already used"
                }
            }
            if (nowMs > invite.expiresAtMs) return 410 to "Expired"
            if (invite.status == InviteStatus.RESERVED && nowMs <= invite.reservationExpiresAtMs && invite.reservedByUid != uid) {
                return 409 to "Active reservation held by another user"
            }
            val parentCount = members.values.count { it == "parent" }
            if (!members.containsKey(uid) && parentCount >= maxParents) {
                return 409 to "Family capacity reached"
            }

            // CREATED or expired RESERVED or same-UID retry -> RESERVED
            invite.status = InviteStatus.RESERVED
            invite.reservedByUid = uid
            invite.reservationExpiresAtMs = nowMs + reservationTtlMs

            var wroteMemberInThisCall = false
            var wroteUserFamilyInThisCall = false

            if (!members.containsKey(uid)) {
                if (failMembersWriteOnce) {
                    failMembersWriteOnce = false
                    return 503 to "Transient members write error"
                }
                members[uid] = "parent"
                wroteMemberInThisCall = true
            }

            val afterMemberMs = nowMs + clockAdvanceBeforeUserFamilyMs
            if (invite.status != InviteStatus.RESERVED || invite.reservedByUid != uid || afterMemberMs > invite.reservationExpiresAtMs) {
                if (wroteMemberInThisCall) members.remove(uid)
                return 409 to "Reservation expired or stolen before userFamilies"
            }

            val famSet = userFamilies.getOrPut(uid) { mutableSetOf() }
            if (!famSet.contains(invite.familyId)) {
                if (failUserFamiliesWriteOnce) {
                    failUserFamiliesWriteOnce = false
                    return 503 to "Transient userFamilies write error"
                }
                famSet.add(invite.familyId)
                wroteUserFamilyInThisCall = true
            }

            val beforeCommitMs = afterMemberMs + clockAdvanceBeforeCommitMs
            if (invite.status != InviteStatus.RESERVED || invite.reservedByUid != uid || beforeCommitMs > invite.reservationExpiresAtMs) {
                if (wroteUserFamilyInThisCall) {
                    userFamilies[uid]?.remove(invite.familyId)
                    if (userFamilies[uid]?.isEmpty() == true) userFamilies.remove(uid)
                }
                if (wroteMemberInThisCall) members.remove(uid)
                return 409 to "Reservation expired or stolen before commit"
            }

            invite.status = InviteStatus.COMMITTED
            invite.committedByUid = uid
            return 200 to "Committed"
        }
    }

    @Test
    fun emailPasswordAndFamilyValidationEnforceBoundaries() {
        assertNotNull(AuthAndInviteValidator.validateEmail(""))
        assertNotNull(AuthAndInviteValidator.validateEmail("not-an-email"))
        assertNull(AuthAndInviteValidator.validateEmail("parent1@example.com"))

        assertNotNull(AuthAndInviteValidator.validatePassword("short"))
        assertNull(AuthAndInviteValidator.validatePassword("StrongPass123"))

        assertNotNull(AuthAndInviteValidator.validateFamilyName("A"))
        assertNull(AuthAndInviteValidator.validateFamilyName("Nursery Monitor"))
    }

    @Test
    fun inviteCodeNormalizationAndHashingAreDeterministicAndCaseInsensitive() {
        val norm1 = AuthAndInviteValidator.normalizeInviteCode(" flt80-ab23-cd45 ")
        val norm2 = AuthAndInviteValidator.normalizeInviteCode("FLT80AB23CD45")
        assertEquals("FLT80AB23CD45", norm1)
        assertEquals(norm1, norm2)
        assertEquals(
            AuthAndInviteValidator.sha256Hex(norm1),
            AuthAndInviteValidator.sha256Hex(norm2),
        )
        assertEquals(64, AuthAndInviteValidator.sha256Hex(norm1).length)
    }

    @Test
    fun bruteForceInviteLimiterLocksAfterMaxFailedAttemptsAndUnlocksAfterCooldown() {
        val limiter = InviteAttemptLimiter(maxAttempts = 5, windowMs = 60_000L, lockoutMs = 120_000L)
        val t0 = 1_000_000L

        repeat(4) { i ->
            limiter.recordFailure(t0 + i * 1_000L)
            assertFalse(limiter.isLocked(t0 + i * 1_000L))
        }

        // 5th invalid attempt locks out for 120s
        limiter.recordFailure(t0 + 4_000L)
        assertTrue(limiter.isLocked(t0 + 5_000L))
        assertTrue(limiter.remainingLockoutSeconds(t0 + 5_000L) > 100L)

        // Unlocks once cooldown elapses
        assertFalse(limiter.isLocked(t0 + 4_000L + 120_001L))
    }

    @Test
    fun userAndDeviceRolesRoundTripSafely() {
        assertEquals(UserRole.PARENT, UserRole.fromWire("parent"))
        assertEquals(UserRole.MONITOR_DEVICE, UserRole.fromWire("monitor_device"))
        assertEquals(DeviceRole.MONITOR_TABLET, DeviceRole.fromWire("monitor_tablet"))
        assertEquals(DeviceRole.PARENT_PHONE, DeviceRole.fromWire("parent_phone"))
    }

    @Test
    fun invitationSagaRecoversFromPartialFailuresBlocksConcurrentTheftAndEnforcesCapacity() {
        val saga = InMemoryInvitationSaga(maxParents = 2, reservationTtlMs = 60_000L)
        val invite = InviteRecord(
            codeHash = AuthAndInviteValidator.sha256Hex("FLT80AB12CD34"),
            familyId = "fam-1",
            expiresAtMs = 5_000_000L,
        )

        // 1. Failure on members write leaves invite RESERVED for parent-2 (never stranded as used)
        saga.failMembersWriteOnce = true
        assertEquals(503, saga.redeem(invite, "parent-2", 1_000_000L).first)
        assertEquals(InviteStatus.RESERVED, invite.status)
        assertEquals("parent-2", invite.reservedByUid)

        // 2. Competing parent-3 cannot steal active reservation
        assertEquals(409, saga.redeem(invite, "parent-3", 1_010_000L).first)

        // 3. parent-2 retries; members succeeds, userFamilies fails -> still RESERVED, partial state safe
        saga.failUserFamiliesWriteOnce = true
        assertEquals(503, saga.redeem(invite, "parent-2", 1_020_000L).first)
        assertTrue(saga.members.containsKey("parent-2"))
        assertEquals(InviteStatus.RESERVED, invite.status)

        // 4. parent-2 retries again -> userFamilies completes and COMMITS single-use invitation
        assertEquals(200, saga.redeem(invite, "parent-2", 1_030_000L).first)
        assertEquals(InviteStatus.COMMITTED, invite.status)
        assertTrue(saga.userFamilies["parent-2"]?.contains("fam-1") == true)

        // 5. Third user cannot redeem committed invitation or exceed maxParents=2
        assertEquals(409, saga.redeem(invite, "parent-3", 1_040_000L).first)

        // 6. Expired reservation can be taken over cleanly by another valid parent
        val invite2 = InviteRecord("hash-2", "fam-1", expiresAtMs = 5_000_000L)
        saga.members.remove("parent-2")
        saga.userFamilies.remove("parent-2")
        saga.failMembersWriteOnce = true
        assertEquals(503, saga.redeem(invite2, "parent-2", 1_000_000L).first)
        // After 60s TTL expires, parent-3 can safely take over reservation
        assertEquals(200, saga.redeem(invite2, "parent-3", 1_061_000L).first)
        assertEquals("parent-3", invite2.committedByUid)
    }

    @Test
    fun midFlightReservationExpiryRollsBackPartialWritesAndPreventsDuplicateMembership() {
        val saga = InMemoryInvitationSaga(maxParents = 2, reservationTtlMs = 60_000L)
        val invite = InviteRecord(
            codeHash = AuthAndInviteValidator.sha256Hex("FLT80RACE9988"),
            familyId = "fam-1",
            expiresAtMs = 5_000_000L,
        )

        // Parent 2's reservation expires mid-flight right after writing members/{uid}, before userFamilies
        val raceRes = saga.redeem(
            invite = invite,
            uid = "parent-2",
            nowMs = 1_000_000L,
            clockAdvanceBeforeUserFamilyMs = 65_000L,
        )
        assertEquals(409, raceRes.first)
        assertFalse(saga.members.containsKey("parent-2"))
        assertNull(saga.userFamilies["parent-2"])
        assertEquals(InviteStatus.RESERVED, invite.status)

        // Parent 3 now cleanly takes over expired reservation and commits; Parent 2 cannot subsequently join
        assertEquals(200, saga.redeem(invite, "parent-3", 1_070_000L).first)
        assertEquals(InviteStatus.COMMITTED, invite.status)
        assertEquals("parent-3", invite.committedByUid)
        assertEquals(2, saga.members.size)
        assertEquals(409, saga.redeem(invite, "parent-2", 1_075_000L).first)
    }

    @Test
    fun monitorTabletRegistrationRequiresAppsScriptRelayWhileParentPhoneAllowsDirectRegistration() {
        val missingUrlError = AuthAndInviteValidator.validateDeviceRegistrationRelayRequirement(
            deviceRole = DeviceRole.MONITOR_TABLET,
            relayUrl = "",
        )
        assertNotNull(missingUrlError)
        assertTrue(missingUrlError!!.contains("Apps Script Relay URL"))

        val blankUrlError = AuthAndInviteValidator.validateDeviceRegistrationRelayRequirement(
            deviceRole = DeviceRole.MONITOR_TABLET,
            relayUrl = "   ",
        )
        assertNotNull(blankUrlError)

        val validTabletPolicy = AuthAndInviteValidator.validateDeviceRegistrationRelayRequirement(
            deviceRole = DeviceRole.MONITOR_TABLET,
            relayUrl = "https://script.google.com/macros/s/demo-deployment/exec",
        )
        assertNull(validTabletPolicy)

        val parentPhoneWithoutRelay = AuthAndInviteValidator.validateDeviceRegistrationRelayRequirement(
            deviceRole = DeviceRole.PARENT_PHONE,
            relayUrl = "",
        )
        assertNull(parentPhoneWithoutRelay)
    }
}
