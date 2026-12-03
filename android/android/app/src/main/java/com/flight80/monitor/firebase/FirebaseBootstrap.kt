package com.flight80.monitor.firebase

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.DatabaseException
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.messaging.FirebaseMessaging

data class FirebaseBootstrapState(
    val isConfigured: Boolean,
    val appName: String? = null,
)

/**
 * Performs lightweight, offline-safe Firebase initialization for Auth, Realtime Database,
 * and Cloud Messaging when genuine google-services.json resources are bundled in the APK.
 *
 * Local camera monitoring, OCR, and tablet alerts continue operating normally even when
 * the device has no internet connectivity.
 */
object FirebaseBootstrap {

    @Volatile
    var state: FirebaseBootstrapState = FirebaseBootstrapState(isConfigured = false)
        private set

    fun initialize(context: Context): FirebaseBootstrapState {
        val app = try {
            FirebaseApp.getApps(context).firstOrNull() ?: FirebaseApp.initializeApp(context)
        } catch (_: IllegalStateException) {
            null
        }

        if (app == null) {
            state = FirebaseBootstrapState(isConfigured = false)
            return state
        }

        // Enable local Realtime Database disk caching before any database reference is read/written.
        try {
            FirebaseDatabase.getInstance(app).setPersistenceEnabled(true)
        } catch (_: DatabaseException) {
            // Persistence was already enabled or a reference was already acquired.
        }

        state = FirebaseBootstrapState(
            isConfigured = true,
            appName = app.name,
        )
        return state
    }

    fun authOrNull(): FirebaseAuth? =
        if (state.isConfigured) FirebaseAuth.getInstance() else null

    fun databaseOrNull(): FirebaseDatabase? =
        if (state.isConfigured) FirebaseDatabase.getInstance() else null

    fun messagingOrNull(): FirebaseMessaging? =
        if (state.isConfigured) FirebaseMessaging.getInstance() else null
}
