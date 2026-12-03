package com.flight80.monitor.ui.family

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.flight80.monitor.alerts.AlertThresholds
import com.flight80.monitor.alerts.SharedAlertRecord
import com.flight80.monitor.alerts.SyncStatus
import com.flight80.monitor.auth.AuthSession
import com.flight80.monitor.auth.DeviceHeartbeat
import com.flight80.monitor.auth.DeviceRegistration
import com.flight80.monitor.auth.DeviceRole
import com.flight80.monitor.auth.FamilyMember
import com.flight80.monitor.auth.FamilyPreferencesSnapshot
import com.flight80.monitor.auth.FamilySummary
import com.flight80.monitor.auth.HealthEvaluation
import com.flight80.monitor.auth.InvitationSummary
import com.flight80.monitor.auth.MonitoringHealthEvaluator
import com.flight80.monitor.auth.UserRole
import com.flight80.monitor.data.remote.FirebaseFamilyRepository
import com.flight80.monitor.data.remote.RelayResponse
import com.flight80.monitor.data.remote.RepoResult
import com.flight80.monitor.sync.AlertSyncScheduler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class FamilySubTab(val label: String) {
    ALERTS("Alerts"),
    PAIRING("Pairing"),
    SETTINGS("Settings"),
}

data class FamilyUiState(
    val isFirebaseConfigured: Boolean = false,
    val session: AuthSession? = null,
    val prefs: FamilyPreferencesSnapshot = FamilyPreferencesSnapshot(),
    val activeSubTab: FamilySubTab = FamilySubTab.ALERTS,
    val isCreateAccountMode: Boolean = false,
    val emailInput: String = "",
    val passwordInput: String = "",
    val displayNameInput: String = "",
    val authBusy: Boolean = false,
    val authError: String? = null,

    val familySummary: FamilySummary? = null,
    val members: List<FamilyMember> = emptyList(),
    val devices: List<DeviceRegistration> = emptyList(),
    val monitorHeartbeat: DeviceHeartbeat? = null,
    val monitorHealth: HealthEvaluation = MonitoringHealthEvaluator.evaluate(null, System.currentTimeMillis()),
    val sharedAlerts: List<SharedAlertRecord> = emptyList(),
    val pendingSyncCount: Int = 0,
    val authBlockedCount: Int = 0,
    val selectedAlertEventId: String? = null,
    val alertActionBusy: Boolean = false,
    val alertActionMessage: String? = null,

    val familyNameInput: String = "",
    val inviteCodeInput: String = "",
    val deviceNameInput: String = "",
    val selectedDeviceRole: DeviceRole = DeviceRole.PARENT_PHONE,
    val replaceExistingMonitor: Boolean = false,
    val generatedInvite: InvitationSummary? = null,
    val pairingBusy: Boolean = false,
    val pairingMessage: String? = null,
    val pairingIsError: Boolean = false,

    val relayUrlInput: String = "",
    val relayTestMessage: String? = null,
    val spo2WarningInput: String = "",
    val spo2HighInput: String = "",
    val spo2VeryHighInput: String = "",
    val pulseLowInput: String = "",
    val pulseHighInput: String = "",
    val repeatIntervalInput: String = AlertThresholds.DEFAULT_REPEAT_INTERVAL_SEC.toString(),
    val soundEnabled: Boolean = true,
    val vibrationEnabled: Boolean = true,
    val settingsMessage: String? = null,
    val settingsIsError: Boolean = false,
) {
    val selectedAlert: SharedAlertRecord?
        get() = selectedAlertEventId?.let { id -> sharedAlerts.firstOrNull { it.eventId == id } }

    val currentUserRole: UserRole?
        get() = session?.uid?.let { uid -> members.firstOrNull { it.uid == uid }?.role }
}

class FamilyViewModel(application: Application) : AndroidViewModel(application) {
    private val repo = FirebaseFamilyRepository.getInstance(application)

    private val _uiState = MutableStateFlow(
        FamilyUiState(isFirebaseConfigured = repo.isFirebaseConfigured()),
    )
    val uiState: StateFlow<FamilyUiState> = _uiState.asStateFlow()

    private var hydratedSettingsOnce = false

    init {
        viewModelScope.launch {
            repo.preferencesStore.getOrCreateDeviceId()
        }

        viewModelScope.launch {
            repo.authSession.collect { session ->
                _uiState.update { it.copy(session = session) }
                if (session != null) {
                    repo.restoreFirstFamilyMembershipIfUnset(session.uid)
                    repo.refreshAndSyncFcmToken()
                }
            }
        }

        viewModelScope.launch {
            repo.preferencesStore.preferencesFlow.collect { prefs ->
                if (prefs.activeFamilyId.isNotBlank() && repo.currentSessionOrNull() != null) {
                    repo.attachFamilyListeners(prefs.activeFamilyId)
                    if (prefs.deviceRole == DeviceRole.MONITOR_TABLET) {
                        AlertSyncScheduler.ensurePeriodicHeartbeatScheduled(getApplication())
                    }
                }

                _uiState.update { state ->
                    val shouldHydrateInputs = !hydratedSettingsOnce
                    if (shouldHydrateInputs) hydratedSettingsOnce = true
                    state.copy(
                        prefs = prefs,
                        deviceNameInput = if (shouldHydrateInputs) prefs.deviceName else state.deviceNameInput,
                        selectedDeviceRole = if (shouldHydrateInputs) prefs.deviceRole else state.selectedDeviceRole,
                        relayUrlInput = if (shouldHydrateInputs) prefs.relayUrl else state.relayUrlInput,
                        spo2WarningInput = if (shouldHydrateInputs) prefs.thresholds.spo2WarningBelow?.toString().orEmpty() else state.spo2WarningInput,
                        spo2HighInput = if (shouldHydrateInputs) prefs.thresholds.spo2HighPriorityBelow?.toString().orEmpty() else state.spo2HighInput,
                        spo2VeryHighInput = if (shouldHydrateInputs) prefs.thresholds.spo2VeryHighPriorityBelow?.toString().orEmpty() else state.spo2VeryHighInput,
                        pulseLowInput = if (shouldHydrateInputs) prefs.thresholds.pulseLowBelow?.toString().orEmpty() else state.pulseLowInput,
                        pulseHighInput = if (shouldHydrateInputs) prefs.thresholds.pulseHighAbove?.toString().orEmpty() else state.pulseHighInput,
                        repeatIntervalInput = if (shouldHydrateInputs) prefs.thresholds.repeatAlertIntervalSec.toString() else state.repeatIntervalInput,
                        soundEnabled = if (shouldHydrateInputs) prefs.thresholds.soundEnabled else state.soundEnabled,
                        vibrationEnabled = if (shouldHydrateInputs) prefs.thresholds.vibrationEnabled else state.vibrationEnabled,
                    )
                }
            }
        }

        viewModelScope.launch {
            repo.liveFamilyState.collect { live ->
                val localRecords = repo.localQueue.getAllRecent(100)
                val localById = localRecords.associateBy { it.eventId }
                val mergedById = linkedMapOf<String, SharedAlertRecord>()
                live.sharedAlerts.forEach { remote ->
                    val local = localById[remote.eventId]
                    val combined = if (local != null && local.syncStatus != SyncStatus.COMPLETED) {
                        remote.copy(
                            syncStatus = local.syncStatus,
                            lastSyncError = local.lastSyncError,
                            retryCount = local.retryCount,
                        )
                    } else {
                        remote
                    }
                    mergedById[remote.eventId] = combined
                }
                localRecords.forEach { local ->
                    if (!mergedById.containsKey(local.eventId)) {
                        mergedById[local.eventId] = local
                    }
                }
                val mergedAlerts = mergedById.values.sortedByDescending { it.createdAtEpochMs }

                val monitorDevice = live.devices.firstOrNull {
                    it.deviceRole == DeviceRole.MONITOR_TABLET && it.active
                }
                val heartbeat = monitorDevice?.let { live.heartbeats[it.deviceId] }
                    ?: live.heartbeats.values.maxByOrNull { it.lastSeenEpochMs }
                val healthEval = MonitoringHealthEvaluator.evaluate(heartbeat, System.currentTimeMillis())

                _uiState.update { state ->
                    state.copy(
                        familySummary = live.familySummary,
                        members = live.members,
                        devices = live.devices,
                        monitorHeartbeat = heartbeat,
                        monitorHealth = healthEval,
                        sharedAlerts = mergedAlerts,
                        pendingSyncCount = repo.localQueue.pendingCount(),
                        authBlockedCount = localRecords.count { it.syncStatus == SyncStatus.AUTH_BLOCKED },
                        alertActionMessage = live.listenerError ?: state.alertActionMessage,
                    )
                }
            }
        }
    }

    fun onStart() {
        viewModelScope.launch {
            val active = repo.verifyActiveSession()
            if (active != null) {
                val familyId = _uiState.value.prefs.activeFamilyId
                if (familyId.isNotBlank()) {
                    repo.attachFamilyListeners(familyId)
                }
            }
            refreshPendingCountAndLocalAlerts()
        }
    }

    fun selectSubTab(subTab: FamilySubTab) {
        _uiState.update { it.copy(activeSubTab = subTab, selectedAlertEventId = null) }
    }

    fun toggleAuthMode() {
        _uiState.update {
            it.copy(
                isCreateAccountMode = !it.isCreateAccountMode,
                authError = null,
            )
        }
    }

    fun onEmailChange(v: String) = _uiState.update { it.copy(emailInput = v, authError = null) }
    fun onPasswordChange(v: String) = _uiState.update { it.copy(passwordInput = v, authError = null) }
    fun onDisplayNameChange(v: String) = _uiState.update { it.copy(displayNameInput = v, authError = null) }

    fun submitAuth() {
        val state = _uiState.value
        _uiState.update { it.copy(authBusy = true, authError = null) }
        viewModelScope.launch {
            val result = if (state.isCreateAccountMode) {
                repo.registerAccount(
                    email = state.emailInput,
                    password = state.passwordInput,
                    displayName = state.displayNameInput,
                )
            } else {
                repo.signIn(
                    email = state.emailInput,
                    password = state.passwordInput,
                )
            }
            when (result) {
                is RepoResult.Success -> _uiState.update {
                    it.copy(
                        authBusy = false,
                        passwordInput = "",
                        authError = null,
                    )
                }
                is RepoResult.Error -> _uiState.update {
                    it.copy(
                        authBusy = false,
                        authError = result.message,
                    )
                }
            }
        }
    }

    fun signOut() {
        viewModelScope.launch {
            AlertSyncScheduler.cancelHeartbeatWork(getApplication())
            repo.signOut()
            _uiState.update {
                it.copy(
                    passwordInput = "",
                    selectedAlertEventId = null,
                    generatedInvite = null,
                    pairingMessage = null,
                )
            }
        }
    }

    fun onFamilyNameChange(v: String) = _uiState.update { it.copy(familyNameInput = v) }
    fun onInviteCodeChange(v: String) = _uiState.update { it.copy(inviteCodeInput = v) }
    fun onDeviceNameChange(v: String) = _uiState.update { it.copy(deviceNameInput = v) }
    fun onSelectDeviceRole(role: DeviceRole) = _uiState.update { it.copy(selectedDeviceRole = role) }
    fun onToggleReplaceExistingMonitor(v: Boolean) = _uiState.update { it.copy(replaceExistingMonitor = v) }

    fun createFamily() {
        val state = _uiState.value
        _uiState.update { it.copy(pairingBusy = true, pairingMessage = null, pairingIsError = false) }
        viewModelScope.launch {
            when (
                val res = repo.createFamilyAndPairDevice(
                    familyName = state.familyNameInput,
                    deviceRole = state.selectedDeviceRole,
                    deviceName = state.deviceNameInput,
                )
            ) {
                is RepoResult.Success -> _uiState.update {
                    it.copy(
                        pairingBusy = false,
                        pairingMessage = "Created family '${res.data.familyName}' and paired this device.",
                        pairingIsError = false,
                        familyNameInput = "",
                    )
                }
                is RepoResult.Error -> _uiState.update {
                    it.copy(
                        pairingBusy = false,
                        pairingMessage = res.message,
                        pairingIsError = true,
                    )
                }
            }
        }
    }

    fun generateInvitation() {
        _uiState.update { it.copy(pairingBusy = true, pairingMessage = null, pairingIsError = false) }
        viewModelScope.launch {
            when (val res = repo.generateInvitation()) {
                is RepoResult.Success -> _uiState.update {
                    it.copy(
                        pairingBusy = false,
                        generatedInvite = res.data,
                        pairingMessage = "Single-use invitation code generated. Share securely with the second parent.",
                        pairingIsError = false,
                    )
                }
                is RepoResult.Error -> _uiState.update {
                    it.copy(
                        pairingBusy = false,
                        pairingMessage = res.message,
                        pairingIsError = true,
                    )
                }
            }
        }
    }

    fun redeemInvitation() {
        val state = _uiState.value
        _uiState.update { it.copy(pairingBusy = true, pairingMessage = null, pairingIsError = false) }
        viewModelScope.launch {
            when (
                val res = repo.redeemInvitation(
                    inviteCode = state.inviteCodeInput,
                    deviceRole = state.selectedDeviceRole,
                    deviceName = state.deviceNameInput,
                )
            ) {
                is RepoResult.Success -> _uiState.update {
                    it.copy(
                        pairingBusy = false,
                        inviteCodeInput = "",
                        pairingMessage = "Joined family '${res.data.second}' successfully.",
                        pairingIsError = false,
                    )
                }
                is RepoResult.Error -> _uiState.update {
                    it.copy(
                        pairingBusy = false,
                        pairingMessage = res.message,
                        pairingIsError = true,
                    )
                }
            }
        }
    }

    fun registerThisDevice() {
        val state = _uiState.value
        _uiState.update { it.copy(pairingBusy = true, pairingMessage = null, pairingIsError = false) }
        viewModelScope.launch {
            when (
                val res = repo.registerCurrentDeviceInFamily(
                    deviceRole = state.selectedDeviceRole,
                    deviceName = state.deviceNameInput,
                    replaceExistingMonitor = state.replaceExistingMonitor,
                )
            ) {
                is RepoResult.Success -> _uiState.update {
                    it.copy(
                        pairingBusy = false,
                        pairingMessage = "Device paired as ${state.selectedDeviceRole.label}.",
                        pairingIsError = false,
                    )
                }
                is RepoResult.Error -> _uiState.update {
                    it.copy(
                        pairingBusy = false,
                        pairingMessage = res.message,
                        pairingIsError = true,
                    )
                }
            }
        }
    }

    fun openAlertDetails(eventId: String) {
        _uiState.update {
            it.copy(
                activeSubTab = FamilySubTab.ALERTS,
                selectedAlertEventId = eventId,
                alertActionMessage = null,
            )
        }
    }

    fun closeAlertDetails() {
        _uiState.update { it.copy(selectedAlertEventId = null, alertActionMessage = null) }
    }

    fun acknowledgeSelectedAlert() {
        val alert = _uiState.value.selectedAlert ?: return
        _uiState.update { it.copy(alertActionBusy = true, alertActionMessage = null) }
        viewModelScope.launch {
            when (val res = repo.acknowledgeAlert(alert.familyId, alert.eventId)) {
                is RepoResult.Success -> _uiState.update {
                    it.copy(
                        alertActionBusy = false,
                        alertActionMessage = "Alert acknowledged for family record. Tablet & Flight-80 alarms remain independent.",
                    )
                }
                is RepoResult.Error -> _uiState.update {
                    it.copy(
                        alertActionBusy = false,
                        alertActionMessage = res.message,
                    )
                }
            }
        }
    }

    fun triggerSyncNow() {
        repo.localQueue.requeueAuthBlocked()
        AlertSyncScheduler.enqueueImmediateSync(getApplication())
        refreshPendingCountAndLocalAlerts()
        _uiState.update {
            it.copy(alertActionMessage = "Background sync scheduled with Firebase & Relay.")
        }
    }

    fun onRelayUrlChange(v: String) = _uiState.update { it.copy(relayUrlInput = v, relayTestMessage = null) }
    fun onSpo2WarningChange(v: String) = _uiState.update { it.copy(spo2WarningInput = v.filterDigits(), settingsMessage = null) }
    fun onSpo2HighChange(v: String) = _uiState.update { it.copy(spo2HighInput = v.filterDigits(), settingsMessage = null) }
    fun onSpo2VeryHighChange(v: String) = _uiState.update { it.copy(spo2VeryHighInput = v.filterDigits(), settingsMessage = null) }
    fun onPulseLowChange(v: String) = _uiState.update { it.copy(pulseLowInput = v.filterDigits(), settingsMessage = null) }
    fun onPulseHighChange(v: String) = _uiState.update { it.copy(pulseHighInput = v.filterDigits(), settingsMessage = null) }
    fun onRepeatIntervalChange(v: String) = _uiState.update { it.copy(repeatIntervalInput = v.filterDigits(), settingsMessage = null) }
    fun onSoundEnabledChange(v: Boolean) = _uiState.update { it.copy(soundEnabled = v, settingsMessage = null) }
    fun onVibrationEnabledChange(v: Boolean) = _uiState.update { it.copy(vibrationEnabled = v, settingsMessage = null) }

    fun saveSettings() {
        val state = _uiState.value
        val relayInput = state.relayUrlInput.trim()
        if (relayInput.isNotEmpty()) {
            repo.relayClient.validateRelayUrl(relayInput)?.let { err ->
                _uiState.update { it.copy(settingsMessage = err, settingsIsError = true) }
                return
            }
        }

        val thresholds = AlertThresholds(
            spo2WarningBelow = state.spo2WarningInput.toIntOrNull(),
            spo2HighPriorityBelow = state.spo2HighInput.toIntOrNull(),
            spo2VeryHighPriorityBelow = state.spo2VeryHighInput.toIntOrNull(),
            pulseLowBelow = state.pulseLowInput.toIntOrNull(),
            pulseHighAbove = state.pulseHighInput.toIntOrNull(),
            repeatAlertIntervalSec = state.repeatIntervalInput.toIntOrNull()
                ?: AlertThresholds.DEFAULT_REPEAT_INTERVAL_SEC,
            soundEnabled = state.soundEnabled,
            vibrationEnabled = state.vibrationEnabled,
        )

        thresholds.validate()?.let { err ->
            _uiState.update { it.copy(settingsMessage = err, settingsIsError = true) }
            return
        }

        viewModelScope.launch {
            repo.preferencesStore.setRelayUrl(relayInput)
            repo.preferencesStore.saveThresholds(thresholds)
            _uiState.update {
                it.copy(
                    settingsMessage = "Saved notification settings & clinician thresholds locally.",
                    settingsIsError = false,
                )
            }
        }
    }

    fun testRelayConnection() {
        val url = _uiState.value.relayUrlInput.trim()
        _uiState.update { it.copy(relayTestMessage = "Testing relay endpoint…") }
        viewModelScope.launch {
            when (val res = repo.relayClient.healthCheck(url)) {
                is RelayResponse.Success -> _uiState.update { it.copy(relayTestMessage = res.data) }
                is RelayResponse.Error -> _uiState.update { it.copy(relayTestMessage = res.message) }
            }
        }
    }

    private fun refreshPendingCountAndLocalAlerts() {
        val localRecords = repo.localQueue.getAllRecent(100)
        _uiState.update { state ->
            val merged = linkedMapOf<String, SharedAlertRecord>()
            state.sharedAlerts.forEach { merged[it.eventId] = it }
            localRecords.forEach { if (!merged.containsKey(it.eventId)) merged[it.eventId] = it }
            state.copy(
                sharedAlerts = merged.values.sortedByDescending { it.createdAtEpochMs },
                pendingSyncCount = repo.localQueue.pendingCount(),
                authBlockedCount = localRecords.count { it.syncStatus == SyncStatus.AUTH_BLOCKED },
            )
        }
    }

    private fun String.filterDigits(): String = filter { it.isDigit() }.take(4)
}
