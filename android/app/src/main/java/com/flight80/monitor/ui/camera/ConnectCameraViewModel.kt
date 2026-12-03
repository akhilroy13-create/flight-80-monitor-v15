package com.flight80.monitor.ui.camera

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.annotation.OptIn
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.ui.PlayerView
import com.flight80.monitor.alerts.ActiveConditionRecord
import com.flight80.monitor.alerts.AlertCategory
import com.flight80.monitor.alerts.AlertClassification
import com.flight80.monitor.alerts.AlertLifecycleState
import com.flight80.monitor.alerts.AlertManager
import com.flight80.monitor.alerts.AlertNotificationGroup
import com.flight80.monitor.alerts.AlertSoundPreset
import com.flight80.monitor.alerts.AlertThresholds
import com.flight80.monitor.alerts.LocalTabletAlarmController
import com.flight80.monitor.alerts.MonitoringFeatureSettings
import com.flight80.monitor.alerts.NotificationSoundConfig
import com.flight80.monitor.alerts.SharedAlertRecord
import com.flight80.monitor.alerts.SustainedRuleSet
import com.flight80.monitor.auth.DeviceRole
import com.flight80.monitor.auth.FamilyPreferencesSnapshot
import com.flight80.monitor.calibration.CalibrationConfig
import com.flight80.monitor.calibration.CalibrationStore
import com.flight80.monitor.calibration.CalibrationTarget
import com.flight80.monitor.calibration.DataStoreCalibrationRepository
import com.flight80.monitor.calibration.DisplayLayoutMode
import com.flight80.monitor.calibration.NormalizedRect
import com.flight80.monitor.calibration.NormalizedRegion
import com.flight80.monitor.calibration.RegionGeometry
import com.flight80.monitor.data.local.HistoryTimeRangePreset
import com.flight80.monitor.data.local.SqliteVitalsHistoryRepository
import com.flight80.monitor.data.local.VitalsSampleRecord
import com.flight80.monitor.data.local.VitalsStatisticsCalculator
import com.flight80.monitor.data.remote.FirebaseFamilyRepository
import com.flight80.monitor.events.MonitoringEventLogger
import com.flight80.monitor.events.MonitoringEventType
import com.flight80.monitor.notifications.NotificationHelper
import com.flight80.monitor.rtsp.CameraStream
import com.flight80.monitor.rtsp.RtspConfig
import com.flight80.monitor.rtsp.RtspErrorMapper
import com.flight80.monitor.rtsp.RtspUrlBuilder
import com.flight80.monitor.rtsp.RtspValidationResult
import com.flight80.monitor.sync.AlertSyncScheduler
import com.flight80.monitor.sync.HeartbeatWorker
import com.flight80.monitor.vision.FrameCaptureHelper
import com.flight80.monitor.vision.MonitoringPipelineCoordinator
import com.flight80.monitor.vision.ocr.OcrValidationStatus
import com.flight80.monitor.vision.tracking.TrackingStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ConnectCameraViewModel(application: Application) : AndroidViewModel(application) {

    private val calibrationStore: CalibrationStore = DataStoreCalibrationRepository(application)
    private val frameCaptureHelper = FrameCaptureHelper()
    private val pipelineCoordinator = MonitoringPipelineCoordinator()
    private val eventLogger = MonitoringEventLogger()

    private val familyRepo = FirebaseFamilyRepository.getInstance(application)
    private val vitalsHistoryRepo = SqliteVitalsHistoryRepository.getInstance(application)
    private val alertManager = AlertManager()
    private val localAlarmController = LocalTabletAlarmController(application)

    private val _uiState = MutableStateFlow(CameraUiState())
    val uiState: StateFlow<CameraUiState> = _uiState.asStateFlow()

    private val _player = MutableStateFlow<ExoPlayer?>(null)
    val player: StateFlow<ExoPlayer?> = _player.asStateFlow()

    private var shouldResumeOnForeground = false
    private var hasRenderedFrameInSession = false
    private var monitoringJob: Job? = null
    private var hasEditedDraftCalibration = false
    private var lastTrackingWarningRecorded: String? = null
    private var latestFamilyPrefs = FamilyPreferencesSnapshot()
    private var initializedFromPrefs = false
    private var lastValidOcrTimestampMs: Long = 0L
    private var lastHistoryRecordedMs: Long = 0L
    private var lastHistorySpo2: Int? = null
    private var lastHistoryPulse: Int? = null
    private var lastPersistedSnapshotSignature: String = ""

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    _uiState.update { state ->
                        if (state.status == ConnectionStatus.ERROR || state.status == ConnectionStatus.DISCONNECTED) {
                            state
                        } else {
                            state.copy(
                                status = if (hasRenderedFrameInSession) {
                                    ConnectionStatus.RECONNECTING
                                } else {
                                    ConnectionStatus.CONNECTING
                                },
                            )
                        }
                    }
                }

                Player.STATE_READY -> {
                    val now = System.currentTimeMillis()
                    alertManager.resolveCondition(AlertManager.KEY_CAMERA_DISCONNECTED, now)
                    _uiState.update { state ->
                        state.copy(
                            status = ConnectionStatus.CONNECTED,
                            errorMessage = null,
                            activeConditions = alertManager.activeConditionsSnapshot(),
                        )
                    }
                    evaluateMonitoringLoop()
                    publishTabletHeartbeat("MONITORING_READY", "CONNECTED")
                }

                Player.STATE_ENDED -> {
                    val wasStreaming = hasRenderedFrameInSession
                    shouldResumeOnForeground = false
                    stopMonitoringLoop("Camera closed the RTSP stream")
                    releasePlayerInternal()
                    val now = System.currentTimeMillis()
                    val events = eventLogger.record(
                        type = MonitoringEventType.CAMERA_STATUS,
                        message = "Camera closed the RTSP stream.",
                        timestampMs = now,
                    )
                    if (wasStreaming) {
                        emitSystemAlert(
                            category = AlertCategory.CAMERA_DISCONNECTED,
                            description = "Camera closed the active RTSP stream. Check camera power and Wi-Fi.",
                            nowMs = now,
                            conditionKey = AlertManager.KEY_CAMERA_DISCONNECTED,
                        )
                    }
                    publishTabletHeartbeat("CAMERA_DISCONNECTED", "ENDED")
                    _uiState.update { state ->
                        state.copy(
                            status = ConnectionStatus.ERROR,
                            errorMessage = "Camera closed the RTSP stream. Tap Connect to retry.",
                            videoWidth = 0,
                            videoHeight = 0,
                            eventHistory = events,
                            activeConditions = alertManager.activeConditionsSnapshot(),
                        )
                    }
                }

                Player.STATE_IDLE -> Unit
            }
        }

        override fun onRenderedFirstFrame() {
            hasRenderedFrameInSession = true
            val now = System.currentTimeMillis()
            alertManager.resolveCondition(AlertManager.KEY_CAMERA_DISCONNECTED, now)
            val events = eventLogger.record(
                type = MonitoringEventType.CAMERA_STATUS,
                message = "Connected to ${_uiState.value.selectedStream.label} (subtype=${_uiState.value.selectedStream.subtype}).",
                timestampMs = now,
            )
            _uiState.update { state ->
                state.copy(
                    status = ConnectionStatus.CONNECTED,
                    errorMessage = null,
                    eventHistory = events,
                    activeConditions = alertManager.activeConditionsSnapshot(),
                )
            }
            evaluateMonitoringLoop()
            publishTabletHeartbeat("MONITORING_ACTIVE", "CONNECTED")
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                _uiState.update { state ->
                    state.copy(
                        videoWidth = videoSize.width,
                        videoHeight = videoSize.height,
                    )
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val wasStreaming = hasRenderedFrameInSession
            shouldResumeOnForeground = false
            val friendlyMessage = RtspErrorMapper.map(error)
            stopMonitoringLoop("Connection error")
            releasePlayerInternal()
            val now = System.currentTimeMillis()
            val events = eventLogger.record(
                type = MonitoringEventType.CAMERA_STATUS,
                message = friendlyMessage,
                timestampMs = now,
            )
            if (wasStreaming) {
                emitSystemAlert(
                    category = AlertCategory.CAMERA_DISCONNECTED,
                    description = friendlyMessage,
                    nowMs = now,
                    conditionKey = AlertManager.KEY_CAMERA_DISCONNECTED,
                )
            }
            publishTabletHeartbeat("CAMERA_ERROR", "ERROR")
            _uiState.update { state ->
                state.copy(
                    status = ConnectionStatus.ERROR,
                    errorMessage = friendlyMessage,
                    videoWidth = 0,
                    videoHeight = 0,
                    eventHistory = events,
                    activeConditions = alertManager.activeConditionsSnapshot(),
                )
            }
        }
    }

    init {
        viewModelScope.launch {
            familyRepo.preferencesStore.getOrCreateDeviceId()
        }

        viewModelScope.launch {
            familyRepo.preferencesStore.preferencesFlow.collect { prefs ->
                latestFamilyPrefs = prefs
                if (!initializedFromPrefs) {
                    initializedFromPrefs = true
                    NotificationHelper.ensureChannels(getApplication(), prefs.soundPreferences)
                    if (prefs.sustainedSnapshots.isNotEmpty()) {
                        alertManager.restoreSustainedSnapshots(prefs.sustainedSnapshots, System.currentTimeMillis())
                    }
                    viewModelScope.launch(Dispatchers.IO) {
                        val cutoff = System.currentTimeMillis() - prefs.historyRetentionDays.toLong() * MS_PER_DAY
                        vitalsHistoryRepo.pruneOlderThan(cutoff)
                        refreshHistoryInternal()
                    }
                }
                _uiState.update {
                    it.copy(
                        pendingSyncCount = familyRepo.localQueue.pendingCount(),
                        featureSettings = prefs.featureSettings,
                        immediateThresholds = prefs.thresholds,
                        sustainedRules = prefs.sustainedRules,
                        soundPreferences = prefs.soundPreferences,
                        historyRetentionDays = prefs.historyRetentionDays,
                    )
                }
            }
        }

        viewModelScope.launch {
            combine(
                localAlarmController.isAlarmActive,
                localAlarmController.activeAlarmPriority,
                localAlarmController.activeAlarmClassification,
            ) { active, priority, classification ->
                Triple(active, priority, classification)
            }.collect { (active, priority, classification) ->
                _uiState.update {
                    it.copy(
                        localAlarmActive = active,
                        localAlarmPriority = priority,
                        localAlarmClassification = classification,
                    )
                }
            }
        }

        viewModelScope.launch {
            calibrationStore.calibrationFlow.collect { saved ->
                val trackingSnapshot = pipelineCoordinator.configureCalibration(saved)
                _uiState.update { state ->
                    state.copy(
                        savedCalibration = saved,
                        draftCalibration = if (hasEditedDraftCalibration) state.draftCalibration else saved,
                        tracking = trackingSnapshot,
                    )
                }
                evaluateMonitoringLoop()
            }
        }
    }

    fun silenceLocalAlarm() {
        localAlarmController.silenceLocalAlarm()
    }

    fun selectTab(tab: MonitorTab) {
        _uiState.update { state ->
            state.copy(
                activeTab = tab,
                calibrationSavedBanner = false,
                settingsSavedBanner = null,
                settingsErrorBanner = null,
            )
        }
        if (tab == MonitorTab.TRENDS) {
            refreshHistory()
        }
        evaluateMonitoringLoop()
    }

    fun attachPlayerView(playerView: PlayerView?) {
        frameCaptureHelper.attachPlayerView(playerView)
    }

    fun detachPlayerView(playerView: PlayerView) {
        frameCaptureHelper.detachPlayerView(playerView)
    }

    fun onIpAddressChange(value: String) {
        _uiState.update { it.copy(ipAddress = value) }
    }

    fun onPortChange(value: String) {
        val digitsOnly = value.filter { it.isDigit() }.take(5)
        _uiState.update { it.copy(port = digitsOnly) }
    }

    fun onUsernameChange(value: String) {
        _uiState.update { it.copy(username = value) }
    }

    fun onPasswordChange(value: String) {
        _uiState.update { it.copy(password = value) }
    }

    fun onStreamSelected(stream: CameraStream) {
        val current = _uiState.value
        if (current.selectedStream == stream) {
            return
        }

        val shouldReconnect = current.isConnectingOrConnected || _player.value != null
        _uiState.update { state ->
            state.copy(
                selectedStream = stream,
                activeSanitizedEndpoint = if (shouldReconnect) state.activeSanitizedEndpoint else null,
            )
        }

        if (shouldReconnect) {
            connect()
        }
    }

    fun selectCalibrationTarget(target: CalibrationTarget) {
        _uiState.update { state ->
            val updatedVisible = state.visibleCalibrationRegions + target
            state.copy(
                activeCalibrationTarget = target,
                visibleCalibrationRegions = updatedVisible,
            )
        }
    }

    fun toggleCalibrationRegionVisibility(target: CalibrationTarget) {
        _uiState.update { state ->
            val currentlyVisible = target in state.visibleCalibrationRegions
            val nextVisible = if (currentlyVisible) {
                state.visibleCalibrationRegions - target
            } else {
                state.visibleCalibrationRegions + target
            }
            state.copy(visibleCalibrationRegions = nextVisible)
        }
    }

    fun updateDraftRegion(target: CalibrationTarget, region: NormalizedRegion) {
        hasEditedDraftCalibration = true
        val aspect = _uiState.value.videoAspectRatio
        val clamped = region.clamped(aspectRatio = aspect)
        _uiState.update { state ->
            var updatedDraft = state.draftCalibration.withRegion(target, clamped)
            if (target == CalibrationTarget.SPO2 || target == CalibrationTarget.PULSE) {
                updatedDraft = updatedDraft.copy(
                    displayLayoutMode = CalibrationConfig.inferLayoutMode(updatedDraft.spo2, updatedDraft.pulse),
                )
            }
            val check = validateAgainstPreviewFrame(updatedDraft, state)
            state.copy(
                draftCalibration = updatedDraft,
                calibrationSavedBanner = false,
                calibrationValidationError = check,
            )
        }
    }

    fun updateDraftRegion(target: CalibrationTarget, rect: NormalizedRect) {
        val currentRot = _uiState.value.draftCalibration.regionFor(target).rotationDegrees
        updateDraftRegion(
            target = target,
            region = NormalizedRegion.fromRect(target.regionId, rect, currentRot),
        )
    }

    fun setDraftRegionRotation(target: CalibrationTarget, degrees: Float) {
        val current = _uiState.value.draftCalibration.regionFor(target)
        val aspect = _uiState.value.videoAspectRatio
        val rotated = current.withRotation(
            degrees = degrees,
            clampToFrame = true,
            aspectRatio = aspect,
        )
        updateDraftRegion(target, rotated)
    }

    fun adjustDraftRegionRotation(target: CalibrationTarget, deltaDegrees: Float) {
        val current = _uiState.value.draftCalibration.regionFor(target)
        setDraftRegionRotation(target, current.rotationDegrees + deltaDegrees)
    }

    fun selectDisplayLayoutMode(mode: DisplayLayoutMode) {
        hasEditedDraftCalibration = true
        _uiState.update { state ->
            val arranged = state.draftCalibration.withLayoutOrientation(
                mode = mode,
                aspectRatio = state.videoAspectRatio,
            )
            state.copy(
                draftCalibration = arranged,
                visibleCalibrationRegions = state.visibleCalibrationRegions + CalibrationTarget.SPO2 + CalibrationTarget.PULSE,
                calibrationSavedBanner = false,
                calibrationValidationError = validateAgainstPreviewFrame(arranged, state),
            )
        }
    }

    fun resetDraftRegion(target: CalibrationTarget) {
        hasEditedDraftCalibration = true
        _uiState.update { state ->
            val resetDraft = state.draftCalibration.resetRegion(
                target = target,
                aspectRatio = state.videoAspectRatio,
            )
            state.copy(
                draftCalibration = resetDraft,
                visibleCalibrationRegions = state.visibleCalibrationRegions + target,
                calibrationSavedBanner = false,
                calibrationValidationError = validateAgainstPreviewFrame(resetDraft, state),
            )
        }
    }

    fun saveCalibration() {
        val currentState = _uiState.value
        val draft = currentState.draftCalibration
            .copy(
                isCalibrated = true,
                updatedAtEpochMs = System.currentTimeMillis(),
            )
            .normalized(aspectRatio = currentState.videoAspectRatio)

        val validationError = validateAgainstPreviewFrame(draft, currentState)
        if (validationError != null) {
            _uiState.update {
                it.copy(
                    calibrationValidationError = validationError,
                    calibrationSavedBanner = false,
                )
            }
            return
        }

        hasEditedDraftCalibration = false
        lastTrackingWarningRecorded = null

        viewModelScope.launch {
            calibrationStore.save(draft)
            alertManager.resolveCondition(AlertManager.KEY_CALIBRATION_INVALID, System.currentTimeMillis())
            val events = eventLogger.record(
                type = MonitoringEventType.CAMERA_STATUS,
                message = "Camera calibration saved locally (${draft.displayLayoutMode.label} layout).",
                timestampMs = System.currentTimeMillis(),
            )
            _uiState.update { state ->
                state.copy(
                    savedCalibration = draft,
                    draftCalibration = draft,
                    calibrationSavedBanner = true,
                    calibrationValidationError = null,
                    activeFluidAlertMessage = null,
                    eventHistory = events,
                    activeConditions = alertManager.activeConditionsSnapshot(),
                )
            }
        }
    }

    fun resetCalibrationDraft() {
        hasEditedDraftCalibration = true
        _uiState.update { state ->
            val defaults = CalibrationConfig(
                isCalibrated = state.savedCalibration.isCalibrated,
                updatedAtEpochMs = state.savedCalibration.updatedAtEpochMs,
            )
            state.copy(
                draftCalibration = defaults,
                visibleCalibrationRegions = CalibrationTarget.entries.toSet(),
                calibrationSavedBanner = false,
                calibrationValidationError = null,
            )
        }
    }

    fun cancelCalibrationChanges() {
        hasEditedDraftCalibration = false
        _uiState.update { state ->
            state.copy(
                draftCalibration = state.savedCalibration,
                calibrationSavedBanner = false,
                calibrationValidationError = null,
            )
        }
    }

    private fun validateAgainstPreviewFrame(
        config: CalibrationConfig,
        state: CameraUiState,
    ): String? {
        val w = if (state.videoWidth > 0) state.videoWidth else 1600
        val h = if (state.videoHeight > 0) state.videoHeight else 900
        return RegionGeometry.validateCalibration(config, w, h).firstErrorMessage
    }

    fun toggleDashboardOverlay() {
        _uiState.update { it.copy(showOverlayOnDashboard = !it.showOverlayOnDashboard) }
    }

    fun openConditionDetails(condition: ActiveConditionRecord) {
        _uiState.update { it.copy(selectedConditionDetails = condition) }
    }

    fun closeConditionDetails() {
        _uiState.update { it.copy(selectedConditionDetails = null) }
    }

    fun acknowledgeConditionLocally(conditionKey: String) {
        alertManager.acknowledgeConditionLocally(conditionKey)
        val refreshed = alertManager.activeConditionsSnapshot()
        _uiState.update { state ->
            state.copy(
                activeConditions = refreshed,
                selectedConditionDetails = state.selectedConditionDetails?.let { sel ->
                    refreshed.firstOrNull { it.conditionKey == sel.conditionKey } ?: sel
                },
            )
        }
    }

    fun dismissConditionBanner(conditionKey: String) {
        alertManager.dismissBannerLocally(conditionKey)
        val refreshed = alertManager.activeConditionsSnapshot()
        _uiState.update { state ->
            state.copy(
                activeConditions = refreshed,
                activeFluidAlertMessage = if (conditionKey == AlertManager.KEY_VISUAL_FLUID) {
                    null
                } else {
                    state.activeFluidAlertMessage
                },
            )
        }
    }

    fun acknowledgeFluidAlert() {
        val updatedEvents = eventLogger.acknowledgeFluidAlerts()
        alertManager.acknowledgeConditionLocally(AlertManager.KEY_VISUAL_FLUID)
        alertManager.dismissBannerLocally(AlertManager.KEY_VISUAL_FLUID)
        _uiState.update { state ->
            state.copy(
                activeFluidAlertMessage = null,
                eventHistory = updatedEvents,
                activeConditions = alertManager.activeConditionsSnapshot(),
            )
        }
    }

    // --- Independent feature toggles, rules & notification sound actions ---

    fun updateFeatureSettings(transform: (MonitoringFeatureSettings) -> MonitoringFeatureSettings) {
        val next = transform(latestFamilyPrefs.featureSettings)
        val now = System.currentTimeMillis()
        if (!next.spo2MeasurementEnabled || !next.spo2AlertsEnabled) {
            alertManager.resolveCondition(AlertManager.KEY_SPO2_IMMEDIATE, now)
            alertManager.resolveCondition(AlertManager.KEY_SPO2_SUSTAINED, now)
        }
        if (!next.pulseMeasurementEnabled || !next.pulseAlertsEnabled) {
            alertManager.resolveCondition(AlertManager.KEY_PULSE_IMMEDIATE, now)
            alertManager.resolveCondition(AlertManager.KEY_PULSE_SUSTAINED, now)
        }
        if (!next.babyVisualMovementEnabled || !next.babyMovementNotificationsEnabled) {
            alertManager.resolveCondition(AlertManager.KEY_BABY_MOVEMENT, now)
        }
        if (!next.experimentalFluidDetectionEnabled) {
            alertManager.resolveCondition(AlertManager.KEY_VISUAL_FLUID, now)
        }
        if (!next.technicalNotificationsEnabled) {
            alertManager.resolveCondition(AlertManager.KEY_OXIMETER_UNAVAILABLE, now)
        }

        viewModelScope.launch {
            familyRepo.preferencesStore.saveFeatureSettings(next)
            _uiState.update {
                it.copy(
                    featureSettings = next,
                    activeConditions = alertManager.activeConditionsSnapshot(),
                    settingsSavedBanner = "Feature settings updated locally (calibration and history preserved).",
                    settingsErrorBanner = null,
                )
            }
        }
    }

    fun saveImmediateThresholds(thresholds: AlertThresholds) {
        thresholds.validate()?.let { err ->
            _uiState.update { it.copy(settingsErrorBanner = err, settingsSavedBanner = null) }
            return
        }
        viewModelScope.launch {
            familyRepo.preferencesStore.saveThresholds(thresholds)
            _uiState.update {
                it.copy(
                    immediateThresholds = thresholds,
                    settingsSavedBanner = "Saved clinician-instructed immediate thresholds locally.",
                    settingsErrorBanner = null,
                )
            }
        }
    }

    fun saveSustainedRules(rules: SustainedRuleSet) {
        rules.validate()?.let { err ->
            _uiState.update { it.copy(settingsErrorBanner = err, settingsSavedBanner = null) }
            return
        }
        viewModelScope.launch {
            familyRepo.preferencesStore.saveSustainedRules(rules)
            _uiState.update {
                it.copy(
                    sustainedRules = rules,
                    settingsSavedBanner = "Saved sustained duration alert rules locally.",
                    settingsErrorBanner = null,
                )
            }
        }
    }

    fun updateSoundConfig(group: AlertNotificationGroup, config: NotificationSoundConfig) {
        val nextSoundPrefs = latestFamilyPrefs.soundPreferences.updated(group, config)
        NotificationHelper.ensureChannels(getApplication(), nextSoundPrefs)
        viewModelScope.launch {
            familyRepo.preferencesStore.saveSoundPreferences(nextSoundPrefs)
            _uiState.update {
                it.copy(
                    soundPreferences = nextSoundPrefs,
                    settingsSavedBanner = "Updated sound & channel configuration for ${group.label}.",
                    settingsErrorBanner = null,
                )
            }
        }
    }

    fun previewSound(preset: AlertSoundPreset, vibrationEnabled: Boolean) {
        localAlarmController.previewSound(preset, vibrationEnabled)
    }

    fun openSystemChannelSettings(group: AlertNotificationGroup) {
        NotificationHelper.openChannelSettings(
            context = getApplication(),
            group = group,
            soundPreferences = latestFamilyPrefs.soundPreferences,
        )
    }

    fun clearSettingsFeedback() {
        _uiState.update { it.copy(settingsSavedBanner = null, settingsErrorBanner = null) }
    }

    // --- Trends & History actions ---

    fun selectHistoryPreset(preset: HistoryTimeRangePreset) {
        _uiState.update { it.copy(selectedHistoryPreset = preset) }
        refreshHistory()
    }

    fun setCustomHistoryRange(startMs: Long, endMs: Long) {
        _uiState.update {
            it.copy(
                selectedHistoryPreset = HistoryTimeRangePreset.CUSTOM,
                customRangeStartMs = minOf(startMs, endMs),
                customRangeEndMs = maxOf(startMs, endMs),
            )
        }
        refreshHistory()
    }

    fun refreshHistory() {
        viewModelScope.launch(Dispatchers.IO) {
            refreshHistoryInternal()
        }
    }

    private fun refreshHistoryInternal() {
        val state = _uiState.value
        val now = System.currentTimeMillis()
        val preset = state.selectedHistoryPreset
        val rangeEnd = if (preset == HistoryTimeRangePreset.CUSTOM) {
            state.customRangeEndMs ?: now
        } else {
            now
        }
        val rangeStart = if (preset == HistoryTimeRangePreset.CUSTOM) {
            state.customRangeStartMs ?: (rangeEnd - HistoryTimeRangePreset.SIX_HOURS.durationMs!!)
        } else {
            now - (preset.durationMs ?: HistoryTimeRangePreset.SIX_HOURS.durationMs!!)
        }

        val samples = vitalsHistoryRepo.queryRange(rangeStart, rangeEnd, maxSamples = 3500)
        val totalCount = vitalsHistoryRepo.totalCount()
        val prefs = latestFamilyPrefs
        val spo2Limit = prefs.thresholds.spo2WarningBelow
            ?: prefs.thresholds.spo2HighPriorityBelow
            ?: prefs.thresholds.spo2VeryHighPriorityBelow
            ?: prefs.sustainedRules.spo2Rule.takeIf { it.enabled }?.thresholdValue

        val stats = VitalsStatisticsCalculator.compute(
            samples = samples,
            rangeStartMs = rangeStart,
            rangeEndMs = rangeEnd,
            spo2BelowLimit = spo2Limit,
            pulseLowBelowLimit = prefs.thresholds.pulseLowBelow,
            pulseHighAboveLimit = prefs.thresholds.pulseHighAbove,
        )
        _uiState.update {
            it.copy(
                historyStats = stats,
                totalStoredSamplesCount = totalCount,
            )
        }
    }

    fun updateHistoryRetentionDays(days: Int) {
        val clamped = days.coerceIn(1, 90)
        viewModelScope.launch {
            familyRepo.preferencesStore.saveHistoryRetentionDays(clamped)
            withContext(Dispatchers.IO) {
                val cutoff = System.currentTimeMillis() - clamped.toLong() * MS_PER_DAY
                vitalsHistoryRepo.pruneOlderThan(cutoff)
                refreshHistoryInternal()
            }
            _uiState.update {
                it.copy(
                    historyRetentionDays = clamped,
                    settingsSavedBanner = "History retention updated to $clamped days.",
                )
            }
        }
    }

    fun pruneOldHistoryNow() {
        viewModelScope.launch(Dispatchers.IO) {
            val cutoff = System.currentTimeMillis() - latestFamilyPrefs.historyRetentionDays.toLong() * MS_PER_DAY
            vitalsHistoryRepo.pruneOlderThan(cutoff)
            refreshHistoryInternal()
        }
    }

    fun clearHistoryNow() {
        viewModelScope.launch(Dispatchers.IO) {
            vitalsHistoryRepo.clearAll()
            refreshHistoryInternal()
        }
    }

    fun dismissError() {
        _uiState.update { state ->
            state.copy(
                errorMessage = null,
                status = if (state.status == ConnectionStatus.ERROR) {
                    ConnectionStatus.DISCONNECTED
                } else {
                    state.status
                },
            )
        }
    }

    @OptIn(UnstableApi::class)
    fun connect() {
        val snapshot = _uiState.value

        if (!hasLocalOrInternetNetwork()) {
            _uiState.update {
                it.copy(
                    status = ConnectionStatus.ERROR,
                    errorMessage = "No active Wi-Fi or network connection detected. Connect your phone to the same local Wi-Fi as the camera.",
                )
            }
            return
        }

        val validation = RtspUrlBuilder.build(
            rawIpOrHost = snapshot.ipAddress,
            rawPort = snapshot.port,
            username = snapshot.username,
            password = snapshot.password,
            stream = snapshot.selectedStream,
        )

        when (validation) {
            is RtspValidationResult.Invalid -> {
                _uiState.update {
                    it.copy(
                        status = ConnectionStatus.ERROR,
                        errorMessage = validation.message,
                    )
                }
            }

            is RtspValidationResult.Valid -> {
                stopMonitoringLoop("Reconnecting stream")
                releasePlayerInternal()
                hasRenderedFrameInSession = false
                shouldResumeOnForeground = false

                _uiState.update {
                    it.copy(
                        port = validation.port.toString(),
                        status = ConnectionStatus.CONNECTING,
                        errorMessage = null,
                        videoWidth = 0,
                        videoHeight = 0,
                        activeSanitizedEndpoint = validation.sanitizedEndpoint,
                    )
                }

                val appContext = getApplication<Application>()
                val loadControl = DefaultLoadControl.Builder()
                    .setBufferDurationsMs(
                        /* minBufferMs = */ 2_000,
                        /* maxBufferMs = */ 5_000,
                        /* bufferForPlaybackMs = */ 500,
                        /* bufferForPlaybackAfterRebufferMs = */ 1_000,
                    )
                    .build()

                val rtspSource = RtspMediaSource.Factory()
                    .setForceUseRtpTcp(true)
                    .setTimeoutMs(RtspConfig.RTSP_TIMEOUT_MS)
                    .createMediaSource(MediaItem.fromUri(validation.rtspUri))

                val exoPlayer = ExoPlayer.Builder(appContext)
                    .setLoadControl(loadControl)
                    .build()
                    .apply {
                        addListener(playerListener)
                        setMediaSource(rtspSource)
                        playWhenReady = true
                        prepare()
                    }

                _player.value = exoPlayer
            }
        }
    }

    fun disconnect() {
        shouldResumeOnForeground = false
        hasRenderedFrameInSession = false
        stopMonitoringLoop("Disconnected")
        releasePlayerInternal()
        val events = eventLogger.record(
            type = MonitoringEventType.CAMERA_STATUS,
            message = "Disconnected by user.",
            timestampMs = System.currentTimeMillis(),
        )
        _uiState.update { state ->
            state.copy(
                status = ConnectionStatus.DISCONNECTED,
                errorMessage = null,
                videoWidth = 0,
                videoHeight = 0,
                activeSanitizedEndpoint = null,
                fluidMonitoringBaselineReady = false,
                eventHistory = events,
            )
        }
    }

    fun onStart() {
        if (shouldResumeOnForeground && _player.value == null) {
            shouldResumeOnForeground = false
            connect()
        }
    }

    fun onStop(isChangingConfigurations: Boolean) {
        if (isChangingConfigurations) {
            return
        }
        val wasActive = _uiState.value.isConnectingOrConnected
        if (wasActive || _player.value != null) {
            shouldResumeOnForeground = wasActive
            hasRenderedFrameInSession = false
            stopMonitoringLoop("App moved to background")
            releasePlayerInternal()
            _uiState.update { state ->
                state.copy(
                    status = ConnectionStatus.DISCONNECTED,
                    videoWidth = 0,
                    videoHeight = 0,
                    fluidMonitoringBaselineReady = false,
                )
            }
        }
    }

    private fun evaluateMonitoringLoop() {
        val state = _uiState.value
        val shouldRun = state.status == ConnectionStatus.CONNECTED &&
            state.savedCalibration.isCalibrated

        if (!shouldRun) {
            if (monitoringJob != null) {
                monitoringJob?.cancel()
                monitoringJob = null
            }
            return
        }

        if (monitoringJob?.isActive == true) return

        monitoringJob = viewModelScope.launch {
            var loopCounter = 0L
            while (isActive) {
                loopCounter++
                val frame = frameCaptureHelper.captureFrame(maxWidth = 960)
                if (frame != null) {
                    val now = System.currentTimeMillis()
                    try {
                        val prefs = latestFamilyPrefs
                        val features = prefs.featureSettings
                        val update = pipelineCoordinator.processFrame(frame, now, features)

                        val spo2ValidNow = features.spo2MeasurementEnabled &&
                            update.ocr.spo2.validationStatus == OcrValidationStatus.VALIDATED
                        val pulseValidNow = features.pulseMeasurementEnabled &&
                            update.ocr.pulse.validationStatus == OcrValidationStatus.VALIDATED

                        if (spo2ValidNow || pulseValidNow) {
                            lastValidOcrTimestampMs = now
                            val spo2Val = if (spo2ValidNow) update.ocr.spo2.validatedValue else null
                            val pulseVal = if (pulseValidNow) update.ocr.pulse.validatedValue else null
                            val changedValue = (spo2Val != lastHistorySpo2) || (pulseVal != lastHistoryPulse)
                            if (now - lastHistoryRecordedMs >= HISTORY_SAMPLE_INTERVAL_MS || changedValue) {
                                lastHistoryRecordedMs = now
                                lastHistorySpo2 = spo2Val
                                lastHistoryPulse = pulseVal
                                val avgConfidence = (update.tracking.oximeter.confidence).coerceIn(0f, 1f)
                                val sample = VitalsSampleRecord(
                                    timestampEpochMs = now,
                                    spo2 = spo2Val,
                                    pulse = pulseVal,
                                    spo2Status = update.ocr.spo2.validationStatus,
                                    pulseStatus = update.ocr.pulse.validationStatus,
                                    trackingConfidence = avgConfidence,
                                )
                                viewModelScope.launch(Dispatchers.IO) {
                                    vitalsHistoryRepo.recordSample(sample)
                                }
                            }
                        }

                        var updatedEvents = eventLogger.snapshot()
                        if (features.experimentalFluidDetectionEnabled &&
                            update.fluidResult.possibleFluidDetected &&
                            update.fluidResult.noticeText != null
                        ) {
                            updatedEvents = eventLogger.record(
                                type = MonitoringEventType.POSSIBLE_FLUID,
                                message = update.fluidResult.noticeText,
                                timestampMs = now,
                            )
                        }

                        val warningMessage = update.tracking.recalibrationWarningMessage
                        if (warningMessage != null) {
                            if (warningMessage != lastTrackingWarningRecorded) {
                                lastTrackingWarningRecorded = warningMessage
                                updatedEvents = eventLogger.record(
                                    type = MonitoringEventType.TRACKING_WARNING,
                                    message = warningMessage,
                                    timestampMs = now,
                                )
                            }
                        } else if (
                            update.tracking.baby.status == TrackingStatus.LOCKED &&
                            update.tracking.oximeter.status == TrackingStatus.LOCKED
                        ) {
                            lastTrackingWarningRecorded = null
                        }

                        val evalResult = alertManager.evaluateOcrAndFluid(
                            familyId = prefs.activeFamilyId.ifBlank { "local-only" },
                            deviceId = prefs.deviceId.ifBlank { "local-tablet" },
                            deviceOwnerUid = familyRepo.currentSessionOrNull()?.uid ?: "local-user",
                            ocrSnapshot = update.ocr,
                            trackingSnapshot = update.tracking,
                            fluidResult = update.fluidResult,
                            thresholds = prefs.thresholds,
                            nowEpochMs = now,
                            lastValidOcrTimestampMs = lastValidOcrTimestampMs,
                            featureSettings = features,
                            sustainedRules = prefs.sustainedRules,
                            movementObservation = update.babyMovement,
                        )

                        handleEvaluationSideEffects(evalResult)

                        // Persist sustained condition timers cleanly across restarts if state changed
                        val snapshots = alertManager.exportSustainedSnapshots()
                        val snapshotSig = snapshots.joinToString("||") { it.encode() }
                        if (snapshotSig != lastPersistedSnapshotSignature) {
                            lastPersistedSnapshotSignature = snapshotSig
                            viewModelScope.launch(Dispatchers.IO) {
                                familyRepo.preferencesStore.saveSustainedSnapshots(snapshots)
                            }
                        }

                        if (loopCounter % 70L == 0L) {
                            publishTabletHeartbeat("MONITORING_ACTIVE", "CONNECTED")
                        }
                        if (loopCounter % 15L == 0L && _uiState.value.activeTab == MonitorTab.TRENDS) {
                            refreshHistory()
                        }

                        val activeFluidNotice = evalResult.activeConditions
                            .firstOrNull {
                                it.conditionKey == AlertManager.KEY_VISUAL_FLUID &&
                                    it.lifecycleState == AlertLifecycleState.ACTIVE
                            }
                            ?.title

                        _uiState.update { current ->
                            current.copy(
                                tracking = update.tracking,
                                ocr = update.ocr,
                                babyMovement = update.babyMovement,
                                fluidMonitoringBaselineReady = features.experimentalFluidDetectionEnabled &&
                                    update.fluidResult.isBaselineReady,
                                activeFluidAlertMessage = activeFluidNotice,
                                eventHistory = updatedEvents,
                                pendingSyncCount = familyRepo.localQueue.pendingCount(),
                                sustainedSpo2Evaluation = evalResult.sustainedSpo2Evaluation,
                                sustainedPulseEvaluation = evalResult.sustainedPulseEvaluation,
                                activeConditions = evalResult.activeConditions,
                                recentResolvedConditions = evalResult.recentResolvedConditions,
                                lastValidOcrTimestampMs = lastValidOcrTimestampMs,
                            )
                        }
                    } catch (err: Exception) {
                        emitSystemAlert(
                            category = AlertCategory.MONITORING_PROCESSING_FAILURE,
                            description = "On-device vision/OCR pipeline error: ${err.message ?: "unexpected failure"}",
                            nowMs = now,
                        )
                    }
                }
                delay(MONITOR_POLL_INTERVAL_MS)
            }
        }
    }

    private fun handleEvaluationSideEffects(evalResult: AlertManager.EvaluationResult) {
        val prefs = latestFamilyPrefs

        // 1. Trigger local alarm sound for alarmTriggers using group-specific sound presets.
        // Prioritize physiological/visual triggers over technical notices.
        val triggerToPlay = evalResult.alarmTriggers
            .sortedWith(
                compareByDescending<ActiveConditionRecord> {
                    if (it.classification == AlertClassification.PHYSIOLOGICAL) 2
                    else if (it.classification == AlertClassification.VISUAL_OBSERVATION) 1
                    else 0
                }.thenByDescending { it.priority.rank },
            )
            .firstOrNull()

        if (triggerToPlay != null) {
            val soundConfig = prefs.soundPreferences.forGroup(triggerToPlay.soundGroup)
            val allowMasterSound = prefs.thresholds.soundEnabled
            val allowMasterVib = prefs.thresholds.vibrationEnabled
            localAlarmController.triggerAlarm(
                priority = triggerToPlay.priority,
                soundEnabled = allowMasterSound && soundConfig.soundPreset != AlertSoundPreset.SILENT,
                vibrationEnabled = allowMasterVib && soundConfig.vibrationEnabled,
                classification = triggerToPlay.classification,
                soundPreset = soundConfig.soundPreset,
            )
        }

        // 2. Enqueue new unique alert records for cloud/family push when Monitoring Tablet is paired
        enqueueAlertsForFamilySync(evalResult.generatedAlerts)
    }

    private fun enqueueAlertsForFamilySync(alerts: List<SharedAlertRecord>) {
        if (alerts.isEmpty()) return
        val prefs = latestFamilyPrefs
        val canSyncToFamily = prefs.deviceRole == DeviceRole.MONITOR_TABLET &&
            prefs.activeFamilyId.isNotBlank() &&
            familyRepo.currentSessionOrNull() != null

        if (canSyncToFamily) {
            var enqueuedAny = false
            alerts.forEach { alert ->
                if (familyRepo.localQueue.enqueueIfAbsent(alert)) {
                    enqueuedAny = true
                }
            }
            if (enqueuedAny || familyRepo.localQueue.pendingCount() > 0) {
                AlertSyncScheduler.enqueueImmediateSync(getApplication())
            }
        }
    }

    private fun emitSystemAlert(
        category: AlertCategory,
        description: String,
        nowMs: Long,
        conditionKey: String = "tech_${category.name.lowercase()}",
    ) {
        val prefs = latestFamilyPrefs
        if (!prefs.featureSettings.technicalNotificationsEnabled) return
        val record = alertManager.recordSystemAlert(
            category = category,
            description = description,
            familyId = prefs.activeFamilyId.ifBlank { "local-only" },
            deviceId = prefs.deviceId.ifBlank { "local-tablet" },
            deviceOwnerUid = familyRepo.currentSessionOrNull()?.uid ?: "local-user",
            nowEpochMs = nowMs,
            technicalAudible = prefs.featureSettings.technicalNotificationsAudible,
            conditionKey = conditionKey,
        ) ?: return

        if (prefs.featureSettings.technicalNotificationsAudible) {
            val cfg = prefs.soundPreferences.forGroup(AlertNotificationGroup.TECHNICAL)
            localAlarmController.triggerAlarm(
                priority = record.priority,
                soundEnabled = prefs.thresholds.soundEnabled && cfg.soundPreset != AlertSoundPreset.SILENT,
                vibrationEnabled = prefs.thresholds.vibrationEnabled && cfg.vibrationEnabled,
                classification = AlertClassification.TECHNICAL,
                soundPreset = cfg.soundPreset,
            )
        }
        enqueueAlertsForFamilySync(listOf(record))
        _uiState.update {
            it.copy(
                pendingSyncCount = familyRepo.localQueue.pendingCount(),
                activeConditions = alertManager.activeConditionsSnapshot(),
            )
        }
    }

    private fun publishTabletHeartbeat(monitoringStatus: String, cameraState: String) {
        val prefs = latestFamilyPrefs
        if (prefs.deviceRole != DeviceRole.MONITOR_TABLET || prefs.activeFamilyId.isBlank()) {
            return
        }
        viewModelScope.launch {
            val appCtx = getApplication<Application>()
            val version = runCatching {
                appCtx.packageManager.getPackageInfo(appCtx.packageName, 0).versionName ?: "0.1.0"
            }.getOrDefault("0.1.0")
            familyRepo.writeHeartbeat(
                monitoringStatus = monitoringStatus,
                cameraConnectionState = cameraState,
                lastValidOcrTimestampMs = lastValidOcrTimestampMs,
                pendingSyncCount = familyRepo.localQueue.pendingCount(),
                connectivityStatus = HeartbeatWorker.currentConnectivityLabel(appCtx),
                appVersion = version,
            )
        }
    }

    private fun stopMonitoringLoop(reason: String) {
        monitoringJob?.cancel()
        monitoringJob = null
        lastTrackingWarningRecorded = null
        val (pausedTracking, resetOcr) = pipelineCoordinator.onStreamDisconnected(reason)
        _uiState.update { state ->
            state.copy(
                tracking = pausedTracking,
                ocr = resetOcr,
                fluidMonitoringBaselineReady = false,
            )
        }
    }

    private fun releasePlayerInternal() {
        _player.value?.let { existing ->
            existing.removeListener(playerListener)
            existing.stop()
            existing.release()
        }
        _player.value = null
    }

    private fun hasLocalOrInternetNetwork(): Boolean {
        val cm = getApplication<Application>()
            .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val activeNetwork = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return false
        return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    override fun onCleared() {
        shouldResumeOnForeground = false
        monitoringJob?.cancel()
        monitoringJob = null
        localAlarmController.silenceLocalAlarm()
        releasePlayerInternal()
        frameCaptureHelper.release()
        pipelineCoordinator.close()
        _uiState.update { it.copy(password = "") }
        super.onCleared()
    }

    companion object {
        private const val MONITOR_POLL_INTERVAL_MS = 850L
        private const val HISTORY_SAMPLE_INTERVAL_MS = 2_000L
        private const val MS_PER_DAY = 24L * 60L * 60L * 1000L
    }
}
