package com.flight80.monitor.notifications

import com.flight80.monitor.auth.FamilyPreferencesStore
import com.flight80.monitor.data.remote.FirebaseFamilyRepository
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Receives FCM token refreshes and sanitized data-only alert push messages on parent phones.
 */
class Flight80MessagingService : FirebaseMessagingService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        val repo = FirebaseFamilyRepository.getInstance(applicationContext)
        serviceScope.launch {
            repo.syncFcmToken(token)
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        val parsed = NotificationPayloadParser.parse(message.data) ?: return

        serviceScope.launch {
            val prefs = FamilyPreferencesStore(applicationContext).preferencesFlow.first()
            // Only display notifications belonging to the signed-in device's active family
            if (prefs.activeFamilyId.isNotBlank() && prefs.activeFamilyId != parsed.familyId) {
                return@launch
            }
            NotificationHelper.showPushAlert(
                context = applicationContext,
                alert = parsed,
                soundEnabled = prefs.thresholds.soundEnabled,
                vibrationEnabled = prefs.thresholds.vibrationEnabled,
                soundPreferences = prefs.soundPreferences,
            )
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }
}
