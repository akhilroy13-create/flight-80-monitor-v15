package com.flight80.monitor.data.remote

import android.content.Context
import android.os.Build
import com.flight80.monitor.alerts.AlertAckEntry
import com.flight80.monitor.alerts.AlertCategory
import com.flight80.monitor.alerts.AlertClassification
import com.flight80.monitor.alerts.AlertPriority
import com.flight80.monitor.alerts.NotificationDeliveryState
import com.flight80.monitor.alerts.RecipientDeliveryStatus
import com.flight80.monitor.alerts.RecipientDeliverySummary
import com.flight80.monitor.alerts.SharedAlertRecord
import com.flight80.monitor.alerts.SyncStatus
import com.flight80.monitor.auth.AuthAndInviteValidator
import com.flight80.monitor.auth.AuthSession
import com.flight80.monitor.auth.DeviceHeartbeat
import com.flight80.monitor.auth.DeviceRegistration
import com.flight80.monitor.auth.DeviceRole
import com.flight80.monitor.auth.FamilyMember
import com.flight80.monitor.auth.FamilyPreferencesStore
import com.flight80.monitor.auth.FamilySummary
import com.flight80.monitor.auth.InvitationSummary
import com.flight80.monitor.auth.UserRole
import com.flight80.monitor.data.local.SqliteEventQueueStore
import com.flight80.monitor.firebase.FirebaseBootstrap
import com.flight80.monitor.sync.AlertSyncScheduler
import com.google.android.gms.tasks.Task
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.UserProfileChangeRequest
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.ValueEventListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

sealed interface RepoResult<out T> {
    data class Success<T>(val data: T) : RepoResult<T>
    data class Error(val message: String) : RepoResult<Nothing>
}

data class FamilyLiveState(
    val familySummary: FamilySummary? = null,
    val members: List<FamilyMember> = emptyList(),
    val devices: List<DeviceRegistration> = emptyList(),
    val heartbeats: Map<String, DeviceHeartbeat> = emptyMap(),
    val sharedAlerts: List<SharedAlertRecord> = emptyList(),
    val deliveriesByEventId: Map<String, List<RecipientDeliverySummary>> = emptyMap(),
    val acksByEventId: Map<String, List<AlertAckEntry>> = emptyMap(),
    val listenerError: String? = null,
)

/**
 * Central repository bridging Firebase Authentication, Firebase Realtime Database, FCM token
 * synchronization, and the trusted Apps Script Relay.
 *
 * Security & privacy invariants:
 * - Never attaches a cascading listener to `families/{familyId}` (which has no parent `.read` rule);
 *   instead attaches explicit per-branch listeners (`meta`, `members`, `devices`, `heartbeat`, `alerts`,
 *   `alertAcknowledgements`, `notificationDeliveries`).
 * - Writes alerts create-only at `families/{familyId}/alerts/{eventId}` and appends parent
 *   acknowledgements separately at `families/{familyId}/alertAcknowledgements/{eventId}/{ackId}`.
 * - Stores FCM tokens solely at `familyPrivateTokens/{familyId}/{uid}/{deviceId}`.
 * - Stores private device registration details solely at `familyDevicePrivate/{familyId}/{ownerUid}/{deviceId}`.
 */
class FirebaseFamilyRepository private constructor(context: Context) {
    private val appContext = context.applicationContext
    val preferencesStore = FamilyPreferencesStore(appContext)
    val localQueue = SqliteEventQueueStore.getInstance(appContext)
    val relayClient = RelayClient()

    private val _authSession = MutableStateFlow<AuthSession?>(currentSessionOrNull())
    val authSession: StateFlow<AuthSession?> = _authSession.asStateFlow()

    private val _liveFamilyState = MutableStateFlow(FamilyLiveState())
    val liveFamilyState: StateFlow<FamilyLiveState> = _liveFamilyState.asStateFlow()

    private val listenerLock = Any()
    private val attachedListeners = mutableListOf<Pair<DatabaseReference, ValueEventListener>>()
    private var attachedFamilyId: String? = null
    private var authListener: FirebaseAuth.AuthStateListener? = null

    init {
        FirebaseBootstrap.authOrNull()?.let { auth ->
            val listener = FirebaseAuth.AuthStateListener { firebaseAuth ->
                val session = firebaseAuth.currentUser?.toAuthSession()
                _authSession.value = session
                if (session == null) {
                    detachFamilyListeners()
                }
            }
            authListener = listener
            auth.addAuthStateListener(listener)
        }
    }

    fun isFirebaseConfigured(): Boolean = FirebaseBootstrap.state.isConfigured

    fun currentSessionOrNull(): AuthSession? =
        FirebaseBootstrap.authOrNull()?.currentUser?.toAuthSession()

    suspend fun verifyActiveSession(): AuthSession? {
        val auth = FirebaseBootstrap.authOrNull() ?: return null
        val user = auth.currentUser ?: return null
        return try {
            user.reload().awaitTask()
            val refreshed = auth.currentUser?.toAuthSession()
            _authSession.value = refreshed
            if (refreshed != null) {
                resumePendingSyncIfEligible()
            }
            refreshed
        } catch (_: Exception) {
            // Token revoked, account deleted, or disabled server-side
            val hadSession = (_authSession.value != null)
            if (hadSession && auth.currentUser == null) {
                signOut()
            }
            auth.currentUser?.toAuthSession()
        }
    }

    suspend fun getFreshIdToken(forceRefresh: Boolean = false): String? {
        val user = FirebaseBootstrap.authOrNull()?.currentUser ?: return null
        return try {
            user.getIdToken(forceRefresh).awaitTask()?.token
        } catch (_: Exception) {
            null
        }
    }

    suspend fun signIn(email: String, password: String): RepoResult<AuthSession> {
        val auth = FirebaseBootstrap.authOrNull()
            ?: return RepoResult.Error("Firebase google-services.json is not bundled in this APK yet.")

        AuthAndInviteValidator.validateEmail(email)?.let { return RepoResult.Error(it) }
        if (password.isBlank()) return RepoResult.Error("Password is required.")

        return try {
            val result = auth.signInWithEmailAndPassword(email.trim(), password).awaitTask()
            val user = result.user ?: return RepoResult.Error("Sign-in succeeded without a user profile.")
            val session = user.toAuthSession()
            _authSession.value = session
            restoreFirstFamilyMembershipIfUnset(session.uid)
            refreshAndSyncFcmToken()
            resumePendingSyncIfEligible()
            RepoResult.Success(session)
        } catch (err: Exception) {
            RepoResult.Error(mapFirebaseAuthError(err))
        }
    }

    suspend fun registerAccount(
        email: String,
        password: String,
        displayName: String,
    ): RepoResult<AuthSession> {
        val auth = FirebaseBootstrap.authOrNull()
            ?: return RepoResult.Error("Firebase google-services.json is not bundled in this APK yet.")

        AuthAndInviteValidator.validateEmail(email)?.let { return RepoResult.Error(it) }
        AuthAndInviteValidator.validatePassword(password)?.let { return RepoResult.Error(it) }
        val cleanName = displayName.trim().ifBlank { email.trim().substringBefore('@') }.take(48)

        return try {
            val result = auth.createUserWithEmailAndPassword(email.trim(), password).awaitTask()
            val user = result.user ?: return RepoResult.Error("Account creation failed.")
            runCatching {
                user.updateProfile(
                    UserProfileChangeRequest.Builder().setDisplayName(cleanName).build(),
                ).awaitTask()
            }
            val session = AuthSession(
                uid = user.uid,
                email = user.email.orEmpty(),
                displayName = cleanName,
            )
            _authSession.value = session
            refreshAndSyncFcmToken()
            RepoResult.Success(session)
        } catch (err: Exception) {
            RepoResult.Error(mapFirebaseAuthError(err))
        }
    }

    suspend fun signOut() {
        val uid = currentSessionOrNull()?.uid
        val prefs = preferencesStore.preferencesFlow.first()
        if (uid != null && prefs.activeFamilyId.isNotBlank() && prefs.deviceId.isNotBlank()) {
            runCatching {
                FirebaseBootstrap.databaseOrNull()
                    ?.getReference("familyPrivateTokens/${prefs.activeFamilyId}/$uid/${prefs.deviceId}")
                    ?.removeValue()
                    ?.awaitTask()
            }
        }
        detachFamilyListeners()
        FirebaseBootstrap.authOrNull()?.signOut()
        _authSession.value = null
        _liveFamilyState.value = FamilyLiveState()
        // NOTE: Local offline SQLite queue is intentionally preserved across signOut() so
        // unsynced alerts are never lost and drain automatically when signed back in.
    }

    suspend fun createFamilyAndPairDevice(
        familyName: String,
        deviceRole: DeviceRole,
        deviceName: String,
    ): RepoResult<FamilySummary> {
        val db = FirebaseBootstrap.databaseOrNull()
            ?: return RepoResult.Error("Firebase Realtime Database is unavailable.")
        val session = currentSessionOrNull()
            ?: return RepoResult.Error("Sign in first before creating a family.")

        AuthAndInviteValidator.validateFamilyName(familyName)?.let { return RepoResult.Error(it) }
        val prefs = preferencesStore.preferencesFlow.first()
        AuthAndInviteValidator.validateDeviceRegistrationRelayRequirement(deviceRole, prefs.relayUrl)
            ?.let { return RepoResult.Error(it) }
        val relayIdToken = if (deviceRole == DeviceRole.MONITOR_TABLET) {
            getFreshIdToken() ?: return RepoResult.Error("Session expired. Sign in again.")
        } else {
            null
        }

        val cleanFamilyName = familyName.trim()
        val deviceId = preferencesStore.getOrCreateDeviceId()
        val cleanDeviceName = deviceName.trim().ifBlank { "Flight-80 Device" }.take(64)
        val familyId = "fam-" + UUID.randomUUID().toString().replace("-", "").take(16)
        val now = System.currentTimeMillis()

        return try {
            val metaMap = mapOf(
                "familyId" to familyId,
                "familyName" to cleanFamilyName,
                "createdByUid" to session.uid,
                "createdAt" to now,
                "maxParents" to 2,
                "maxMonitorDevices" to 1,
            )
            val memberMap = mapOf(
                "uid" to session.uid,
                "email" to session.email,
                "displayName" to session.displayName,
                "role" to UserRole.PARENT.wireValue,
                "joinedAt" to now,
            )

            // Write members first so downstream rules (userFamilies & devices) pass membership checks cleanly
            val familyRef = db.getReference("families/$familyId")
            familyRef.child("meta").setValue(metaMap).awaitTask()
            familyRef.child("members/${session.uid}").setValue(memberMap).awaitTask()
            db.getReference("userFamilies/${session.uid}/$familyId").setValue(
                mapOf("role" to UserRole.PARENT.wireValue, "joinedAt" to now),
            ).awaitTask()

            preferencesStore.setActiveFamily(familyId, cleanFamilyName)
            attachFamilyListeners(familyId)

            if (deviceRole == DeviceRole.MONITOR_TABLET) {
                when (
                    val relayResp = relayClient.registerMonitorDevice(
                        relayUrl = prefs.relayUrl,
                        idToken = relayIdToken!!,
                        familyId = familyId,
                        deviceId = deviceId,
                        deviceName = cleanDeviceName,
                        replaceExisting = false,
                    )
                ) {
                    is RelayResponse.Error -> {
                        return RepoResult.Error(
                            "Created family '$cleanFamilyName', but monitoring tablet registration via relay failed: ${relayResp.message}",
                        )
                    }
                    is RelayResponse.Success -> {
                        writePrivateDeviceMetadata(db, familyId, session.uid, deviceId, now)
                    }
                }
            } else {
                val deviceMap = mapOf(
                    "deviceId" to deviceId,
                    "ownerUid" to session.uid,
                    "deviceName" to cleanDeviceName,
                    "deviceRole" to DeviceRole.PARENT_PHONE.wireValue,
                    "registeredAt" to now,
                    "active" to true,
                )
                familyRef.child("devices/$deviceId").setValue(deviceMap).awaitTask()
                writePrivateDeviceMetadata(db, familyId, session.uid, deviceId, now)
            }

            preferencesStore.setDeviceConfig(deviceRole, cleanDeviceName)
            refreshAndSyncFcmToken()

            RepoResult.Success(
                FamilySummary(
                    familyId = familyId,
                    familyName = cleanFamilyName,
                    createdByUid = session.uid,
                    createdAtEpochMs = now,
                ),
            )
        } catch (err: Exception) {
            RepoResult.Error(err.message ?: "Failed to create family.")
        }
    }

    suspend fun registerCurrentDeviceInFamily(
        deviceRole: DeviceRole,
        deviceName: String,
        replaceExistingMonitor: Boolean = false,
    ): RepoResult<Unit> {
        val db = FirebaseBootstrap.databaseOrNull()
            ?: return RepoResult.Error("Firebase Realtime Database is unavailable.")
        val session = currentSessionOrNull()
            ?: return RepoResult.Error("Sign in first to register this device.")
        val prefs = preferencesStore.preferencesFlow.first()
        val familyId = prefs.activeFamilyId
        if (familyId.isBlank()) {
            return RepoResult.Error("Create or join a family first.")
        }

        val deviceId = preferencesStore.getOrCreateDeviceId()
        val cleanName = deviceName.trim().ifBlank { prefs.deviceName }.take(64)

        val callerRole = resolveMemberRole(db, familyId, session.uid)
            ?: return RepoResult.Error("Account is not an active member of this family.")

        if (deviceRole == DeviceRole.MONITOR_TABLET) {
            if (callerRole != UserRole.PARENT) {
                return RepoResult.Error("Only an authorized family parent can register or replace the primary monitoring tablet.")
            }
            AuthAndInviteValidator.validateDeviceRegistrationRelayRequirement(deviceRole, prefs.relayUrl)
                ?.let { return RepoResult.Error(it) }
            val idToken = getFreshIdToken()
                ?: return RepoResult.Error("Session expired. Sign in again.")
            when (
                val relayResp = relayClient.registerMonitorDevice(
                    relayUrl = prefs.relayUrl,
                    idToken = idToken,
                    familyId = familyId,
                    deviceId = deviceId,
                    deviceName = cleanName,
                    replaceExisting = replaceExistingMonitor,
                )
            ) {
                is RelayResponse.Error -> return RepoResult.Error(relayResp.message)
                is RelayResponse.Success -> {
                    writePrivateDeviceMetadata(db, familyId, session.uid, deviceId, System.currentTimeMillis())
                }
            }
        } else {
            val now = System.currentTimeMillis()
            val existingSelf = runCatching {
                db.getReference("families/$familyId/devices/$deviceId").get().awaitTask()
            }.getOrNull()

            val existingOwner = existingSelf?.child("ownerUid")?.getValue(String::class.java)
            if (!existingOwner.isNullOrBlank() && existingOwner != session.uid) {
                return RepoResult.Error("Cannot overwrite a device owned by another family member.")
            }

            val registeredAt = existingSelf?.child("registeredAt")?.getValue(Long::class.java) ?: now
            val newDeviceMap = mapOf(
                "deviceId" to deviceId,
                "ownerUid" to session.uid,
                "deviceName" to cleanName,
                "deviceRole" to DeviceRole.PARENT_PHONE.wireValue,
                "registeredAt" to registeredAt,
                "active" to true,
            )

            try {
                db.getReference("families/$familyId/devices/$deviceId").setValue(newDeviceMap).awaitTask()
                writePrivateDeviceMetadata(db, familyId, session.uid, deviceId, now)
            } catch (err: Exception) {
                return RepoResult.Error(err.message ?: "Failed to register device in Firebase.")
            }
        }

        preferencesStore.setDeviceConfig(deviceRole, cleanName)
        refreshAndSyncFcmToken()
        return RepoResult.Success(Unit)
    }

    suspend fun generateInvitation(): RepoResult<InvitationSummary> {
        val prefs = preferencesStore.preferencesFlow.first()
        if (prefs.activeFamilyId.isBlank()) {
            return RepoResult.Error("Create or join a family first.")
        }
        if (prefs.relayUrl.isBlank()) {
            return RepoResult.Error("Configure the Apps Script Relay URL in Settings before generating invitations.")
        }
        val idToken = getFreshIdToken()
            ?: return RepoResult.Error("Unable to verify Firebase session. Sign in again.")

        return when (
            val resp = relayClient.generateInvitation(
                relayUrl = prefs.relayUrl,
                idToken = idToken,
                familyId = prefs.activeFamilyId,
            )
        ) {
            is RelayResponse.Success -> RepoResult.Success(resp.data)
            is RelayResponse.Error -> RepoResult.Error(resp.message)
        }
    }

    suspend fun redeemInvitation(
        inviteCode: String,
        deviceRole: DeviceRole,
        deviceName: String,
    ): RepoResult<Pair<String, String>> {
        val session = currentSessionOrNull()
            ?: return RepoResult.Error("Sign in first before redeeming an invitation.")
        val prefs = preferencesStore.preferencesFlow.first()
        if (prefs.relayUrl.isBlank()) {
            return RepoResult.Error("Configure the Apps Script Relay URL in Settings to redeem family invitations securely.")
        }
        val idToken = getFreshIdToken()
            ?: return RepoResult.Error("Unable to verify Firebase session. Sign in again.")

        return when (
            val resp = relayClient.redeemInvitation(
                relayUrl = prefs.relayUrl,
                idToken = idToken,
                inviteCode = inviteCode,
                displayName = session.displayName,
            )
        ) {
            is RelayResponse.Error -> RepoResult.Error(resp.message)
            is RelayResponse.Success -> {
                val (familyId, familyName) = resp.data
                preferencesStore.setActiveFamily(familyId, familyName)
                preferencesStore.setDeviceConfig(deviceRole, deviceName)
                attachFamilyListeners(familyId)
                val deviceResult = registerCurrentDeviceInFamily(deviceRole, deviceName)
                if (deviceResult is RepoResult.Error) {
                    return RepoResult.Error("Joined family '$familyName', but device pairing needs attention: ${deviceResult.message}")
                }
                RepoResult.Success(familyId to familyName)
            }
        }
    }

    suspend fun restoreFirstFamilyMembershipIfUnset(uid: String) {
        val prefs = preferencesStore.preferencesFlow.first()
        if (prefs.activeFamilyId.isNotBlank()) {
            attachFamilyListeners(prefs.activeFamilyId)
            resumePendingSyncIfEligible()
            return
        }
        val db = FirebaseBootstrap.databaseOrNull() ?: return
        runCatching {
            val snap = db.getReference("userFamilies/$uid").get().awaitTask()
            val firstFamilyId = snap.children.firstOrNull()?.key
            if (!firstFamilyId.isNullOrBlank()) {
                val metaSnap = db.getReference("families/$firstFamilyId/meta/familyName").get().awaitTask()
                val name = metaSnap.getValue(String::class.java).orEmpty().ifBlank { "Flight-80 Family" }
                preferencesStore.setActiveFamily(firstFamilyId, name)
                attachFamilyListeners(firstFamilyId)
                resumePendingSyncIfEligible()
            }
        }
    }

    fun attachFamilyListeners(familyId: String) {
        if (familyId.isBlank()) return
        val db = FirebaseBootstrap.databaseOrNull() ?: return

        synchronized(listenerLock) {
            if (attachedFamilyId == familyId && attachedListeners.isNotEmpty()) {
                return
            }
            detachFamilyListenersLocked()
            attachedFamilyId = familyId

            val base = db.getReference("families/$familyId")

            fun registerListener(path: String, onChange: (DataSnapshot) -> Unit) {
                val ref = base.child(path)
                val listener = object : ValueEventListener {
                    override fun onDataChange(snapshot: DataSnapshot) {
                        onChange(snapshot)
                    }

                    override fun onCancelled(error: DatabaseError) {
                        handleListenerCancellation(error)
                    }
                }
                ref.addValueEventListener(listener)
                attachedListeners.add(ref to listener)
            }

            registerListener("meta") { snapshot ->
                val summary = parseMetaSnapshot(familyId, snapshot)
                _liveFamilyState.value = _liveFamilyState.value.copy(
                    familySummary = summary,
                    listenerError = null,
                )
            }

            registerListener("members") { snapshot ->
                val members = parseMembersSnapshot(snapshot)
                val uid = currentSessionOrNull()?.uid
                if (uid != null && snapshot.exists() && members.none { it.uid == uid }) {
                    // Membership was revoked from RTDB
                    detachFamilyListeners()
                    _liveFamilyState.value = FamilyLiveState(
                        listenerError = "Family membership removed for this account.",
                    )
                    return@registerListener
                }
                _liveFamilyState.value = _liveFamilyState.value.copy(
                    members = members,
                    listenerError = null,
                )
            }

            registerListener("devices") { snapshot ->
                val devices = parseDevicesSnapshot(snapshot)
                _liveFamilyState.value = _liveFamilyState.value.copy(
                    devices = devices,
                    listenerError = null,
                )
            }

            registerListener("heartbeat") { snapshot ->
                val heartbeats = parseHeartbeatsSnapshot(snapshot)
                _liveFamilyState.value = _liveFamilyState.value.copy(
                    heartbeats = heartbeats,
                    listenerError = null,
                )
            }

            registerListener("alerts") { snapshot ->
                val currentState = _liveFamilyState.value
                val alerts = parseAlertsSnapshot(
                    familyId = familyId,
                    alertsSnap = snapshot,
                    deliveriesByEventId = currentState.deliveriesByEventId,
                    acksByEventId = currentState.acksByEventId,
                )
                alerts.forEach { remoteAlert ->
                    localQueue.updateAcknowledgementFromCloud(
                        eventId = remoteAlert.eventId,
                        acknowledged = remoteAlert.acknowledged,
                        acknowledgedByUid = remoteAlert.acknowledgedByUid,
                        acknowledgedByName = remoteAlert.acknowledgedByName,
                        acknowledgedAtEpochMs = remoteAlert.acknowledgedAtEpochMs,
                    )
                }
                _liveFamilyState.value = _liveFamilyState.value.copy(
                    sharedAlerts = alerts,
                    listenerError = null,
                )
            }

            registerListener("alertAcknowledgements") { snapshot ->
                val acksByEvent = parseAlertAcknowledgementsSnapshot(snapshot)
                val currentState = _liveFamilyState.value
                val enrichedAlerts = currentState.sharedAlerts.map { alert ->
                    mergeAcksIntoAlert(alert, acksByEvent[alert.eventId])
                }
                enrichedAlerts.forEach { alert ->
                    localQueue.updateAcknowledgementFromCloud(
                        eventId = alert.eventId,
                        acknowledged = alert.acknowledged,
                        acknowledgedByUid = alert.acknowledgedByUid,
                        acknowledgedByName = alert.acknowledgedByName,
                        acknowledgedAtEpochMs = alert.acknowledgedAtEpochMs,
                    )
                }
                _liveFamilyState.value = currentState.copy(
                    acksByEventId = acksByEvent,
                    sharedAlerts = enrichedAlerts,
                    listenerError = null,
                )
            }

            registerListener("notificationDeliveries") { snapshot ->
                val deliveriesByEvent = parseNotificationDeliveriesSnapshot(snapshot)
                val currentState = _liveFamilyState.value
                val enrichedAlerts = currentState.sharedAlerts.map { alert ->
                    alert.copy(recipientDeliveries = deliveriesByEvent[alert.eventId].orEmpty())
                }
                _liveFamilyState.value = currentState.copy(
                    deliveriesByEventId = deliveriesByEvent,
                    sharedAlerts = enrichedAlerts,
                    listenerError = null,
                )
            }
        }
    }

    private fun handleListenerCancellation(error: DatabaseError) {
        if (error.code == DatabaseError.PERMISSION_DENIED) {
            detachFamilyListeners()
            _liveFamilyState.value = FamilyLiveState(
                listenerError = "Access denied or family membership revoked (${error.message}).",
            )
        } else {
            _liveFamilyState.value = _liveFamilyState.value.copy(
                listenerError = error.message,
            )
        }
    }

    fun detachFamilyListeners() {
        synchronized(listenerLock) {
            detachFamilyListenersLocked()
        }
    }

    private fun detachFamilyListenersLocked() {
        attachedListeners.forEach { (ref, listener) ->
            ref.removeEventListener(listener)
        }
        attachedListeners.clear()
        attachedFamilyId = null
    }

    suspend fun upsertAlertIdempotent(record: SharedAlertRecord): RepoResult<Unit> {
        val db = FirebaseBootstrap.databaseOrNull()
            ?: return RepoResult.Error("Firebase Realtime Database unavailable.")
        val ref = db.getReference("families/${record.familyId}/alerts/${record.eventId}")

        // Alerts are strictly create-only in RTDB security rules; avoid mutating existing nodes.
        val existingSnap = runCatching { ref.get().awaitTask() }.getOrNull()
        if (existingSnap?.exists() == true) {
            return RepoResult.Success(Unit)
        }

        val payload = buildMap<String, Any> {
            put("eventId", record.eventId)
            put("familyId", record.familyId)
            put("deviceId", record.deviceId)
            put("deviceOwnerUid", record.deviceOwnerUid)
            put("category", record.category.name)
            put("classification", record.classification.name)
            put("priority", record.priority.name)
            put("title", record.title)
            put("description", record.description)
            put("createdAtEpochMs", record.createdAtEpochMs)
            put("sourceTimestampEpochMs", record.sourceTimestampEpochMs)
            put("acknowledged", false)
            put("durationSeconds", record.durationSeconds)
            put("conditionKey", record.conditionKey)
            record.metricName?.let { put("metricName", it) }
            record.observedValueText?.let { put("observedValueText", it) }
            record.thresholdText?.let { put("thresholdText", it) }
        }

        return try {
            ref.setValue(payload).awaitTask()
            RepoResult.Success(Unit)
        } catch (err: Exception) {
            // If create race collided with an already-written identical alert, verify remote copy and treat idempotently
            val remoteAfterErr = runCatching { ref.get().awaitTask() }.getOrNull()
            if (remoteAfterErr?.exists() == true &&
                remoteAfterErr.child("deviceId").getValue(String::class.java) == record.deviceId &&
                remoteAfterErr.child("deviceOwnerUid").getValue(String::class.java) == record.deviceOwnerUid
            ) {
                RepoResult.Success(Unit)
            } else {
                RepoResult.Error(err.message ?: "Failed to save alert to Firebase Realtime Database.")
            }
        }
    }

    suspend fun acknowledgeAlert(familyId: String, eventId: String): RepoResult<Unit> {
        val db = FirebaseBootstrap.databaseOrNull()
            ?: return RepoResult.Error("Firebase Realtime Database unavailable.")
        val session = currentSessionOrNull()
            ?: return RepoResult.Error("Sign in to acknowledge alerts.")

        val callerRole = resolveMemberRole(db, familyId, session.uid)
        if (callerRole != UserRole.PARENT) {
            return RepoResult.Error("Only authorized family parents can acknowledge alerts.")
        }

        val now = System.currentTimeMillis()
        val ackId = "ack-" + UUID.randomUUID().toString().replace("-", "").take(16)
        val cleanName = session.displayName.trim().ifBlank { "Parent" }.take(64)
        val ackRef = db.getReference("families/$familyId/alertAcknowledgements/$eventId/$ackId")
        val ackPayload = mapOf(
            "ackId" to ackId,
            "uid" to session.uid,
            "displayName" to cleanName,
            "acknowledgedAtEpochMs" to now,
        )

        return try {
            ackRef.setValue(ackPayload).awaitTask()
            localQueue.updateAcknowledgementFromCloud(
                eventId = eventId,
                acknowledged = true,
                acknowledgedByUid = session.uid,
                acknowledgedByName = cleanName,
                acknowledgedAtEpochMs = now,
            )
            RepoResult.Success(Unit)
        } catch (err: Exception) {
            RepoResult.Error(err.message ?: "Alert record could not be acknowledged.")
        }
    }

    suspend fun writeHeartbeat(
        monitoringStatus: String,
        cameraConnectionState: String,
        lastValidOcrTimestampMs: Long,
        pendingSyncCount: Int,
        connectivityStatus: String,
        appVersion: String,
        minUnchangedIntervalMs: Long = 60_000L,
    ): Boolean {
        val db = FirebaseBootstrap.databaseOrNull() ?: return false
        val session = currentSessionOrNull() ?: return false
        val prefs = preferencesStore.preferencesFlow.first()
        if (prefs.activeFamilyId.isBlank() || prefs.deviceRole != DeviceRole.MONITOR_TABLET) {
            return false
        }
        val deviceId = prefs.deviceId.ifBlank { return false }
        val now = System.currentTimeMillis()
        val signature = "$monitoringStatus|$cameraConnectionState|$pendingSyncCount|$connectivityStatus"

        if (signature == prefs.lastHeartbeatStatusSignature &&
            (now - prefs.lastHeartbeatSentMs) in 0L until minUnchangedIntervalMs
        ) {
            return true // Deduped unchanged heartbeat within window
        }

        return try {
            db.getReference("families/${prefs.activeFamilyId}/heartbeat/$deviceId").setValue(
                mapOf(
                    "deviceId" to deviceId,
                    "ownerUid" to session.uid,
                    "lastSeenEpochMs" to now,
                    "appVersion" to appVersion,
                    "monitoringStatus" to monitoringStatus,
                    "cameraConnectionState" to cameraConnectionState,
                    "lastValidOcrTimestampMs" to lastValidOcrTimestampMs,
                    "pendingSyncCount" to pendingSyncCount,
                    "connectivityStatus" to connectivityStatus,
                ),
            ).awaitTask()
            preferencesStore.recordHeartbeatSent(now, signature)
            true
        } catch (_: Exception) {
            false
        }
    }

    suspend fun refreshAndSyncFcmToken() {
        val messaging = FirebaseBootstrap.messagingOrNull() ?: return
        runCatching {
            val token = messaging.token.awaitTask()
            if (!token.isNullOrBlank()) {
                syncFcmToken(token)
            }
        }
    }

    suspend fun syncFcmToken(token: String) {
        val db = FirebaseBootstrap.databaseOrNull() ?: return
        val session = currentSessionOrNull() ?: return
        val prefs = preferencesStore.preferencesFlow.first()
        if (prefs.activeFamilyId.isBlank() || token.length < 20) return
        val deviceId = preferencesStore.getOrCreateDeviceId()

        val userRole = if (prefs.deviceRole == DeviceRole.MONITOR_TABLET) {
            UserRole.MONITOR_DEVICE.wireValue
        } else {
            UserRole.PARENT.wireValue
        }

        runCatching {
            db.getReference("familyPrivateTokens/${prefs.activeFamilyId}/${session.uid}/$deviceId")
                .setValue(
                    mapOf(
                        "token" to token,
                        "uid" to session.uid,
                        "deviceId" to deviceId,
                        "role" to userRole,
                        "platform" to "android",
                        "updatedAt" to System.currentTimeMillis(),
                    ),
                ).awaitTask()
        }
    }

    suspend fun resumePendingSyncIfEligible() {
        localQueue.requeueAuthBlocked()
        if (localQueue.pendingCount() <= 0 || currentSessionOrNull() == null) return
        val prefs = preferencesStore.preferencesFlow.first()
        if (prefs.activeFamilyId.isNotBlank() && prefs.deviceRole == DeviceRole.MONITOR_TABLET) {
            AlertSyncScheduler.enqueueImmediateSync(appContext)
        }
    }

    private suspend fun writePrivateDeviceMetadata(
        db: com.google.firebase.database.FirebaseDatabase,
        familyId: String,
        uid: String,
        deviceId: String,
        updatedAt: Long,
    ) {
        val appVersion = runCatching {
            appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName ?: "0.1.0"
        }.getOrDefault("0.1.0")
        runCatching {
            db.getReference("familyDevicePrivate/$familyId/$uid/$deviceId").setValue(
                mapOf(
                    "deviceId" to deviceId,
                    "ownerUid" to uid,
                    "appVersion" to appVersion,
                    "osVersion" to "Android ${Build.VERSION.RELEASE ?: Build.VERSION.SDK_INT}",
                    "deviceModel" to "${Build.MANUFACTURER} ${Build.MODEL}".trim().take(64),
                    "updatedAt" to updatedAt,
                ),
            ).awaitTask()
        }
    }

    private suspend fun resolveMemberRole(
        db: com.google.firebase.database.FirebaseDatabase,
        familyId: String,
        uid: String,
    ): UserRole? {
        _liveFamilyState.value.members.firstOrNull { it.uid == uid }?.let { return it.role }
        return runCatching {
            val snap = db.getReference("families/$familyId/members/$uid/role").get().awaitTask()
            val raw = snap.getValue(String::class.java) ?: return@runCatching null
            UserRole.fromWire(raw)
        }.getOrNull()
    }

    private fun parseMetaSnapshot(familyId: String, metaSnap: DataSnapshot): FamilySummary? {
        if (!metaSnap.exists()) return null
        return FamilySummary(
            familyId = familyId,
            familyName = metaSnap.child("familyName").getValue(String::class.java) ?: "Flight-80 Family",
            createdByUid = metaSnap.child("createdByUid").getValue(String::class.java).orEmpty(),
            createdAtEpochMs = metaSnap.child("createdAt").getValue(Long::class.java) ?: 0L,
            maxParents = metaSnap.child("maxParents").getValue(Int::class.java) ?: 2,
            maxMonitorDevices = metaSnap.child("maxMonitorDevices").getValue(Int::class.java) ?: 1,
        )
    }

    private fun parseMembersSnapshot(membersSnap: DataSnapshot): List<FamilyMember> =
        membersSnap.children.mapNotNull { m ->
            val uid = m.child("uid").getValue(String::class.java) ?: m.key ?: return@mapNotNull null
            FamilyMember(
                uid = uid,
                email = m.child("email").getValue(String::class.java).orEmpty(),
                displayName = m.child("displayName").getValue(String::class.java) ?: "Parent",
                role = UserRole.fromWire(m.child("role").getValue(String::class.java)),
                joinedAtEpochMs = m.child("joinedAt").getValue(Long::class.java) ?: 0L,
            )
        }.sortedBy { it.joinedAtEpochMs }

    private fun parseDevicesSnapshot(devicesSnap: DataSnapshot): List<DeviceRegistration> =
        devicesSnap.children.mapNotNull { d ->
            val devId = d.child("deviceId").getValue(String::class.java) ?: d.key ?: return@mapNotNull null
            DeviceRegistration(
                deviceId = devId,
                ownerUid = d.child("ownerUid").getValue(String::class.java).orEmpty(),
                deviceName = d.child("deviceName").getValue(String::class.java) ?: "Device",
                deviceRole = DeviceRole.fromWire(d.child("deviceRole").getValue(String::class.java)),
                registeredAtEpochMs = d.child("registeredAt").getValue(Long::class.java) ?: 0L,
                active = d.child("active").getValue(Boolean::class.java) ?: true,
            )
        }.sortedBy { it.registeredAtEpochMs }

    private fun parseHeartbeatsSnapshot(heartbeatSnap: DataSnapshot): Map<String, DeviceHeartbeat> =
        heartbeatSnap.children.mapNotNull { h ->
            val devId = h.child("deviceId").getValue(String::class.java) ?: h.key ?: return@mapNotNull null
            devId to DeviceHeartbeat(
                deviceId = devId,
                ownerUid = h.child("ownerUid").getValue(String::class.java).orEmpty(),
                lastSeenEpochMs = h.child("lastSeenEpochMs").getValue(Long::class.java) ?: 0L,
                appVersion = h.child("appVersion").getValue(String::class.java).orEmpty(),
                monitoringStatus = h.child("monitoringStatus").getValue(String::class.java).orEmpty(),
                cameraConnectionState = h.child("cameraConnectionState").getValue(String::class.java).orEmpty(),
                lastValidOcrTimestampMs = h.child("lastValidOcrTimestampMs").getValue(Long::class.java) ?: 0L,
                pendingSyncCount = h.child("pendingSyncCount").getValue(Int::class.java) ?: 0,
                connectivityStatus = h.child("connectivityStatus").getValue(String::class.java).orEmpty(),
            )
        }.toMap()

    private fun parseAlertsSnapshot(
        familyId: String,
        alertsSnap: DataSnapshot,
        deliveriesByEventId: Map<String, List<RecipientDeliverySummary>>,
        acksByEventId: Map<String, List<AlertAckEntry>>,
    ): List<SharedAlertRecord> =
        alertsSnap.children.mapNotNull { a ->
            val eventId = a.child("eventId").getValue(String::class.java) ?: a.key ?: return@mapNotNull null
            val category = runCatching {
                AlertCategory.valueOf(a.child("category").getValue(String::class.java).orEmpty())
            }.getOrDefault(AlertCategory.MONITORING_PROCESSING_FAILURE)
            val priority = runCatching {
                AlertPriority.valueOf(a.child("priority").getValue(String::class.java).orEmpty())
            }.getOrDefault(category.defaultPriority)

            val notifSnap = a.child("notificationStatus")
            val deliveryState = when (notifSnap.child("state").getValue(String::class.java)) {
                "SENT" -> NotificationDeliveryState.SENT
                "PARTIAL" -> NotificationDeliveryState.PARTIAL
                "FAILED" -> NotificationDeliveryState.FAILED
                "NO_RECIPIENTS" -> NotificationDeliveryState.NO_RECIPIENTS
                else -> NotificationDeliveryState.PENDING
            }

            val rawClass = a.child("classification").getValue(String::class.java)
            val classification = rawClass?.let {
                runCatching { AlertClassification.valueOf(it) }.getOrNull()
            } ?: category.classification

            val baseRecord = SharedAlertRecord(
                eventId = eventId,
                familyId = a.child("familyId").getValue(String::class.java) ?: familyId,
                deviceId = a.child("deviceId").getValue(String::class.java).orEmpty(),
                deviceOwnerUid = a.child("deviceOwnerUid").getValue(String::class.java).orEmpty(),
                category = category,
                priority = priority,
                title = a.child("title").getValue(String::class.java) ?: category.defaultTitle,
                description = a.child("description").getValue(String::class.java).orEmpty(),
                createdAtEpochMs = a.child("createdAtEpochMs").getValue(Long::class.java) ?: 0L,
                sourceTimestampEpochMs = a.child("sourceTimestampEpochMs").getValue(Long::class.java) ?: 0L,
                syncStatus = SyncStatus.COMPLETED,
                notificationDeliveryState = deliveryState,
                notificationDetail = notifSnap.child("detail").getValue(String::class.java).orEmpty(),
                acknowledged = a.child("acknowledged").getValue(Boolean::class.java) ?: false,
                acknowledgedByUid = a.child("acknowledgedByUid").getValue(String::class.java),
                acknowledgedByName = a.child("acknowledgedByName").getValue(String::class.java),
                acknowledgedAtEpochMs = a.child("acknowledgedAtEpochMs").getValue(Long::class.java),
                ackHistory = emptyList(),
                dbSynced = true,
                recipientDeliveries = deliveriesByEventId[eventId].orEmpty(),
                classification = classification,
                metricName = a.child("metricName").getValue(String::class.java),
                observedValueText = a.child("observedValueText").getValue(String::class.java),
                thresholdText = a.child("thresholdText").getValue(String::class.java),
                durationSeconds = a.child("durationSeconds").getValue(Int::class.java) ?: 0,
                conditionKey = a.child("conditionKey").getValue(String::class.java) ?: category.name,
            )
            mergeAcksIntoAlert(baseRecord, acksByEventId[eventId])
        }.sortedByDescending { it.createdAtEpochMs }

    private fun parseAlertAcknowledgementsSnapshot(
        acksRootSnap: DataSnapshot,
    ): Map<String, List<AlertAckEntry>> {
        val result = linkedMapOf<String, List<AlertAckEntry>>()
        for (eventNode in acksRootSnap.children) {
            val eventId = eventNode.key ?: continue
            val entries = eventNode.children.mapNotNull { ackSnap ->
                val ackId = ackSnap.child("ackId").getValue(String::class.java) ?: ackSnap.key ?: return@mapNotNull null
                AlertAckEntry(
                    ackId = ackId,
                    uid = ackSnap.child("uid").getValue(String::class.java).orEmpty(),
                    displayName = ackSnap.child("displayName").getValue(String::class.java) ?: "Parent",
                    acknowledgedAtEpochMs = ackSnap.child("acknowledgedAtEpochMs").getValue(Long::class.java) ?: 0L,
                )
            }.sortedByDescending { it.acknowledgedAtEpochMs }
            result[eventId] = entries
        }
        return result
    }

    private fun mergeAcksIntoAlert(
        alert: SharedAlertRecord,
        ackEntries: List<AlertAckEntry>?,
    ): SharedAlertRecord {
        val sorted = (ackEntries ?: emptyList()).sortedByDescending { it.acknowledgedAtEpochMs }
        val latest = sorted.firstOrNull()
        return if (latest != null) {
            alert.copy(
                acknowledged = true,
                acknowledgedByUid = latest.uid,
                acknowledgedByName = latest.displayName,
                acknowledgedAtEpochMs = latest.acknowledgedAtEpochMs,
                ackHistory = sorted,
            )
        } else {
            alert.copy(ackHistory = emptyList())
        }
    }

    private fun parseNotificationDeliveriesSnapshot(
        deliveriesSnap: DataSnapshot,
    ): Map<String, List<RecipientDeliverySummary>> {
        val result = linkedMapOf<String, List<RecipientDeliverySummary>>()
        for (eventNode in deliveriesSnap.children) {
            val eventId = eventNode.child("eventId").getValue(String::class.java)
                ?: eventNode.key
                ?: continue
            val list = eventNode.child("recipients").children.mapNotNull { rec ->
                val rKey = rec.child("recipientKey").getValue(String::class.java) ?: rec.key ?: return@mapNotNull null
                val rawStatus = rec.child("status").getValue(String::class.java).orEmpty()
                val status = runCatching { RecipientDeliveryStatus.valueOf(rawStatus) }
                    .getOrDefault(RecipientDeliveryStatus.PENDING)
                RecipientDeliverySummary(
                    recipientKey = rKey,
                    uid = rec.child("uid").getValue(String::class.java).orEmpty(),
                    deviceId = rec.child("deviceId").getValue(String::class.java).orEmpty(),
                    memberLabel = rec.child("memberLabel").getValue(String::class.java) ?: "Parent Device",
                    status = status,
                    attemptCount = rec.child("attemptCount").getValue(Int::class.java) ?: 0,
                    lastHttpCode = rec.child("lastHttpCode").getValue(Int::class.java) ?: 0,
                    lastError = rec.child("lastError").getValue(String::class.java).orEmpty(),
                )
            }.sortedBy { it.memberLabel }
            result[eventId] = list
        }
        return result
    }

    private fun FirebaseUser.toAuthSession(): AuthSession = AuthSession(
        uid = uid,
        email = email.orEmpty(),
        displayName = displayName?.takeIf { it.isNotBlank() }
            ?: email?.substringBefore('@')
            ?: "Parent",
    )

    private fun mapFirebaseAuthError(err: Exception): String {
        val code = (err as? FirebaseAuthException)?.errorCode
        return when (code) {
            "ERROR_INVALID_EMAIL" -> "The email address format is invalid."
            "ERROR_WRONG_PASSWORD", "ERROR_INVALID_CREDENTIAL" -> "Incorrect email or password."
            "ERROR_USER_NOT_FOUND" -> "No account found for this email."
            "ERROR_USER_DISABLED" -> "This account has been disabled."
            "ERROR_EMAIL_ALREADY_IN_USE" -> "An account already exists for this email."
            "ERROR_WEAK_PASSWORD" -> "Password is too weak. Use at least 8 characters."
            "ERROR_TOO_MANY_REQUESTS" -> "Too many authentication attempts. Wait a moment and try again."
            "ERROR_NETWORK_REQUEST_FAILED" -> "Network error while contacting Firebase Authentication."
            else -> err.message ?: "Authentication failed."
        }
    }

    companion object {
        @Volatile
        private var instance: FirebaseFamilyRepository? = null

        fun getInstance(context: Context): FirebaseFamilyRepository =
            instance ?: synchronized(this) {
                instance ?: FirebaseFamilyRepository(context).also { instance = it }
            }
    }
}

private suspend fun <T> Task<T>.awaitTask(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { result ->
        if (cont.isActive) cont.resume(result)
    }
    addOnFailureListener { ex ->
        if (cont.isActive) cont.resumeWithException(ex)
    }
    addOnCanceledListener {
        cont.cancel()
    }
}
