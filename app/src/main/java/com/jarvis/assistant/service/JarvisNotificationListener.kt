package com.jarvis.assistant.service

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.tools.NotificationSummary
import com.jarvis.assistant.tools.ToolExecutor

/**
 * Gives read_notifications() access to the current notifications.
 * Nothing is stored or sent anywhere; notifications are only read when you ask.
 */
class JarvisNotificationListener : NotificationListenerService(), ToolExecutor.NotificationSource {

    private val labels = HashMap<String, String>()

    override fun onListenerConnected() {
        super.onListenerConnected()
        JarvisApp.instance.assistant.tools.notificationSource = this
        Log.i(TAG, "Notification listener connected")
    }

    override fun onListenerDisconnected() {
        val tools = JarvisApp.instance.assistant.tools
        if (tools.notificationSource === this) tools.notificationSource = null
        super.onListenerDisconnected()
    }

    override fun currentNotifications(): List<NotificationSummary.Item> {
        val active: Array<StatusBarNotification> = try {
            activeNotifications ?: return emptyList()
        } catch (e: Exception) {
            Log.w(TAG, "activeNotifications failed", e)
            return emptyList()
        }
        return active
            .filter { sbn ->
                sbn.packageName != packageName &&
                    !sbn.isOngoing &&
                    sbn.isClearable &&
                    (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0
            }
            .map { sbn ->
                val extras = sbn.notification.extras
                val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
                val text = (extras.getCharSequence(Notification.EXTRA_TEXT)
                    ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT))?.toString().orEmpty()
                NotificationSummary.Item(appLabel(sbn.packageName), title, text, sbn.postTime)
            }
    }

    private fun appLabel(pkg: String): String = synchronized(labels) {
        labels.getOrPut(pkg) {
            try {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
            } catch (e: PackageManager.NameNotFoundException) {
                pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }
            }
        }
    }

    companion object {
        private const val TAG = "NotifListener"

        fun isEnabled(context: Context): Boolean =
            NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

        fun component(context: Context) = ComponentName(context, JarvisNotificationListener::class.java)
    }
}
