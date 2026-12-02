package com.flight80.monitor

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import com.flight80.monitor.notifications.NotificationHelper
import com.flight80.monitor.ui.camera.ConnectCameraRoute
import com.flight80.monitor.ui.theme.Flight80Theme

class MainActivity : ComponentActivity() {
    private val deepLinkEventId = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        extractNotificationDeepLink(intent)

        setContent {
            Flight80Theme {
                ConnectCameraRoute(
                    deepLinkEventId = deepLinkEventId.value,
                    onConsumeDeepLink = { deepLinkEventId.value = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractNotificationDeepLink(intent)
    }

    private fun extractNotificationDeepLink(intent: Intent?) {
        val eventId = intent?.getStringExtra(NotificationHelper.EXTRA_EVENT_ID)
        if (!eventId.isNullOrBlank()) {
            deepLinkEventId.value = eventId
        }
    }
}
