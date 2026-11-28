package com.jarvis.assistant.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

object Notifications {
    const val CH_SERVICE = "jarvis_listening"
    const val CH_CONFIRM = "jarvis_confirm"
    const val ID_SERVICE = 1
    const val ID_CONFIRM = 2

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_SERVICE, "Wake word listening", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while Jarvis listens for the wake word."
                setShowBadge(false)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_CONFIRM, "Call and message confirmations", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Asks you to confirm calls and messages."
            },
        )
    }

    fun canPost(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
}
