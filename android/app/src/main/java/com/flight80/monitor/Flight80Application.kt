package com.flight80.monitor

import android.app.Application
import com.flight80.monitor.firebase.FirebaseBootstrap

class Flight80Application : Application() {
    override fun onCreate() {
        super.onCreate()
        FirebaseBootstrap.initialize(this)
    }
}
