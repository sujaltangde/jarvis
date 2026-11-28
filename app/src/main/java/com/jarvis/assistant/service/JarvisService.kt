package com.jarvis.assistant.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.R
import com.jarvis.assistant.Settings
import com.jarvis.assistant.assistant.Assistant
import com.jarvis.assistant.ui.MainActivity
import com.jarvis.assistant.ui.OrbView
import com.jarvis.assistant.util.CrashReporter
import com.jarvis.assistant.voice.WakeWordEngine

/**
 * Foreground service (type "microphone") that keeps the wake word running, hosts the
 * floating orb and the confirmation notification. Started only from the visible app,
 * as Android 14+ requires for microphone services.
 */
class JarvisService : Service(), Assistant.MicHost, Assistant.Listener,
    SharedPreferences.OnSharedPreferenceChangeListener {

    private val app get() = application as JarvisApp
    private val settings get() = app.settings
    private val main = Handler(Looper.getMainLooper())

    private lateinit var wake: WakeWordEngine
    private lateinit var orb: OrbOverlay
    private lateinit var power: PowerMonitor
    private var initialized = false
    private val pauseReasons = LinkedHashSet<String>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Notifications.createChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            settings.wakeEnabled = false
            shutdown()
            return START_NOT_STICKY
        }
        if (!initialized) {
            CrashReporter.enter(this, CrashReporter.STAGE_SERVICE)
            if (!goForeground()) {
                CrashReporter.leave(this, CrashReporter.STAGE_SERVICE)
                stopSelf()
                return START_NOT_STICKY
            }
            setup()
            CrashReporter.leave(this, CrashReporter.STAGE_SERVICE)
        }
        when (intent?.action) {
            ACTION_LISTEN -> app.assistant.startListening()
            ACTION_CONFIRM -> app.assistant.confirm(true)
            ACTION_CANCEL -> app.assistant.confirm(false)
        }
        return START_STICKY
    }

    private fun goForeground(): Boolean {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "No microphone permission; not starting")
            return false
        }
        return try {
            ServiceCompat.startForeground(
                this, Notifications.ID_SERVICE, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
            true
        } catch (e: Exception) {
            // e.g. restarted by the system while the app is in the background (Android 14+ forbids that for mic).
            Log.e(TAG, "startForeground failed", e)
            false
        }
    }

    private fun setup() {
        initialized = true
        running = true
        wake = WakeWordEngine(this, settings) { label -> main.post { onKeyword(label) } }
        orb = OrbOverlay(
            this, settings,
            onTap = { onOrbTap() },
            onLongPress = { openApp() },
        )
        power = PowerMonitor(this) { low, hot ->
            setReason(REASON_BATTERY, low)
            setReason(REASON_HEAT, hot)
        }
        if (!settings.wakeEnabled) pauseReasons += REASON_USER
        app.assistant.micHost = this
        app.assistant.addListener(this)
        settings.prefs.registerOnSharedPreferenceChangeListener(this)
        power.start()
        if (settings.orbEnabled) orb.show()
        applyWakeState()
    }

    private fun shutdown() {
        if (initialized) {
            initialized = false
            settings.prefs.unregisterOnSharedPreferenceChangeListener(this)
            app.assistant.removeListener(this)
            if (app.assistant.micHost === this) app.assistant.micHost = null
            power.stop()
            orb.hide()
            wake.release()
        }
        running = false
        NotificationManagerCompat.from(this).cancel(Notifications.ID_CONFIRM)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (initialized) shutdown()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ wake word

    private fun onKeyword(label: String) {
        if (!initialized) return
        if (label == WakeWordEngine.STOP_LABEL) {
            app.assistant.stopSpeaking()
        } else {
            app.assistant.onWakeWord()
        }
    }

    override fun pauseWakeWord(reason: String) = setReason(reason, true)

    override fun resumeWakeWord(reason: String) = setReason(reason, false)

    private fun setReason(reason: String, paused: Boolean) {
        val changed = if (paused) pauseReasons.add(reason) else pauseReasons.remove(reason)
        if (changed && initialized) applyWakeState()
    }

    private fun applyWakeState() {
        if (pauseReasons.isEmpty()) {
            if (!wake.start()) Log.w(TAG, "Wake word failed: ${wake.lastError}")
        } else {
            wake.stop()
        }
        updateNotification()
    }

    // ------------------------------------------------------------------ assistant events

    override fun onStateChanged(state: Assistant.State, status: String) {
        if (!initialized) return
        orb.setMode(
            when (state) {
                Assistant.State.IDLE, Assistant.State.CONFIRMING -> OrbView.Mode.IDLE
                Assistant.State.LISTENING -> OrbView.Mode.LISTENING
                Assistant.State.THINKING -> OrbView.Mode.THINKING
                Assistant.State.SPEAKING -> OrbView.Mode.SPEAKING
            },
        )
        updateNotification()
    }

    override fun onListeningLevel(level: Float) {
        if (initialized) orb.setLevel(level)
    }

    @SuppressLint("MissingPermission") // guarded by Notifications.canPost
    override fun onConfirmationChanged(pending: Assistant.PendingConfirmation?) {
        val nm = NotificationManagerCompat.from(this)
        if (pending == null) {
            nm.cancel(Notifications.ID_CONFIRM)
            return
        }
        if (!Notifications.canPost(this)) return
        val n = NotificationCompat.Builder(this, Notifications.CH_CONFIRM)
            .setSmallIcon(R.drawable.ic_stat_jarvis)
            .setContentTitle("Confirm: ${pending.summary}")
            .setContentText(pending.question)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setTimeoutAfter(Assistant.CONFIRM_TIMEOUT_MS)
            .setContentIntent(activityIntent())
            .addAction(0, getString(R.string.cancel), serviceIntent(ACTION_CANCEL, 3))
            .addAction(0, getString(R.string.confirm), serviceIntent(ACTION_CONFIRM, 4))
            .build()
        nm.notify(Notifications.ID_CONFIRM, n)
    }

    private fun onOrbTap() {
        val a = app.assistant
        when (a.state) {
            Assistant.State.CONFIRMING -> a.confirm(true)
            Assistant.State.SPEAKING, Assistant.State.THINKING -> a.stopSpeaking()
            else -> a.startListening()
        }
    }

    private fun openApp() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    // ------------------------------------------------------------------ settings

    override fun onSharedPreferenceChanged(prefs: SharedPreferences?, key: String?) {
        if (!initialized) return
        when (key) {
            Settings.KEY_WAKE_ENABLED -> if (settings.wakeEnabled) setReason(REASON_USER, false) else shutdown()
            Settings.KEY_WAKE_PHRASE, Settings.KEY_WAKE_SENSITIVITY -> {
                wake.reloadKeywords()
                updateNotification()
            }
            Settings.KEY_ORB_ENABLED -> if (settings.orbEnabled) orb.show() else orb.hide()
        }
    }

    // ------------------------------------------------------------------ notification

    private fun statusText(): String = when {
        REASON_BATTERY in pauseReasons -> "Paused: battery below ${PowerMonitor.LOW_BATTERY_PERCENT}%"
        REASON_HEAT in pauseReasons -> "Paused: phone is too hot"
        REASON_USER in pauseReasons -> "Wake word off"
        initialized && wake.lastError != null && !wake.isRunning -> wake.lastError ?: ""
        app.assistant.state == Assistant.State.LISTENING -> "Listening…"
        app.assistant.state == Assistant.State.THINKING -> "Thinking…"
        app.assistant.state == Assistant.State.SPEAKING -> "Speaking…"
        else -> "Say “${settings.wakePhrase.replaceFirstChar { it.uppercase() }}”"
    }

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, Notifications.CH_SERVICE)
            .setSmallIcon(R.drawable.ic_stat_jarvis)
            .setContentTitle("Jarvis")
            .setContentText(statusText())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(activityIntent())
            .addAction(0, "Talk", serviceIntent(ACTION_LISTEN, 1))
            .addAction(0, "Stop", serviceIntent(ACTION_STOP, 2))
            .build()

    @SuppressLint("MissingPermission")
    private fun updateNotification() {
        if (!initialized || !Notifications.canPost(this)) return
        NotificationManagerCompat.from(this).notify(Notifications.ID_SERVICE, buildNotification())
    }

    private fun activityIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun serviceIntent(action: String, code: Int): PendingIntent = PendingIntent.getService(
        this, code, Intent(this, JarvisService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        private const val TAG = "JarvisService"
        const val ACTION_STOP = "com.jarvis.assistant.STOP"
        const val ACTION_LISTEN = "com.jarvis.assistant.LISTEN"
        const val ACTION_CONFIRM = "com.jarvis.assistant.CONFIRM"
        const val ACTION_CANCEL = "com.jarvis.assistant.CANCEL"

        private const val REASON_USER = "user"
        private const val REASON_BATTERY = "battery"
        private const val REASON_HEAT = "heat"

        @Volatile var running = false
            private set

        /** Starts the always-on wake word. Call from a visible Activity. */
        fun start(context: Context) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
            try {
                ContextCompat.startForegroundService(context, Intent(context, JarvisService::class.java))
            } catch (e: Exception) {
                Log.e(TAG, "Could not start service", e)
            }
        }
    }
}
