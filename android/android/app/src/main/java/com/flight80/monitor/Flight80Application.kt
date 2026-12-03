package com.flight80.monitor

import android.app.Application
import com.flight80.monitor.firebase.FirebaseBootstrap
import com.flight80.monitor.notifications.NotificationHelper

class Flight80Application : Application() {
    override fun onCreate() {
        super.onCreate()
        FirebaseBootstrap.initialize(this)
        NotificationHelper.ensureChannels(this)
    }
}
