package com.jarvis.assistant.tools

import android.Manifest
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.Settings
import android.telecom.TelecomManager
import android.util.Log
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.router.DurationParser
import com.jarvis.assistant.router.FuzzyMatcher
import com.jarvis.assistant.router.TimeParser
import com.jarvis.assistant.router.ToolCall
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Executes tool calls. [plan] runs on a background thread (lookups); the returned
 * actions run on the main thread. Calls and messages always come back as [Plan.Confirm].
 */
class ToolExecutor(private val context: Context) {

    sealed class Plan {
        /** Execute now; returns the sentence to speak. */
        class Run(val action: () -> String) : Plan()

        /** Ask first; [action] runs only after a spoken "yes" or a tap. */
        class Confirm(val question: String, val summary: String, val action: () -> String) : Plan()

        /** Nothing to execute (e.g. not found / missing permission). */
        class Say(val speech: String) : Plan()
    }

    /** Set by the notification listener service once notification access is granted. */
    interface NotificationSource {
        fun currentNotifications(): List<NotificationSummary.Item>
    }

    @Volatile var notificationSource: NotificationSource? = null

    private val contacts = ContactResolver(context)
    @Volatile private var torchOn = false
    @Volatile private var launchBlocked = false
    private var torchCallbackRegistered = false

    fun plan(call: ToolCall): Plan = try {
        when (call) {
            is ToolCall.OpenApp -> planOpenApp(call.name)
            is ToolCall.SetAlarm -> Plan.Run(guarded { setAlarm(call) })
            is ToolCall.SetTimer -> Plan.Run(guarded { setTimer(call.seconds) })
            is ToolCall.CallContact -> planCall(call.name)
            is ToolCall.DraftSms -> planSms(call.name, call.text)
            is ToolCall.Toggle -> Plan.Run(guarded { toggle(call) })
            is ToolCall.Media -> Plan.Run { media(call.action) }
            ToolCall.ReadNotifications -> planNotifications()
            ToolCall.BatteryStatus -> Plan.Say(batteryStatus())
            ToolCall.GetTimeDate -> Plan.Say(timeDate())
            is ToolCall.Chat -> Plan.Say("")
        }
    } catch (e: Exception) {
        Log.e(TAG, "plan failed for $call", e)
        Plan.Say("Sorry, that didn't work.")
    }

    // ------------------------------------------------------------------ apps

    private data class AppEntry(val label: String, val pkg: String)

    private fun planOpenApp(name: String): Plan {
        val pm = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val infos = if (Build.VERSION.SDK_INT >= 33) {
            pm.queryIntentActivities(launcher, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(launcher, 0)
        }
        val apps = infos.map { AppEntry(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .filter { it.pkg != context.packageName }
            .distinctBy { it.pkg }
        val best = FuzzyMatcher.best(name, apps, threshold = 0.62) { it.label }
            ?: return Plan.Say("I couldn't find an app called $name.")
        val app = best.first
        return Plan.Run(guarded {
            val intent = pm.getLaunchIntentForPackage(app.pkg)
            if (intent == null) {
                "I couldn't open ${app.label}."
            } else {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (start(intent)) "Opening ${app.label}." else "I couldn't open ${app.label}."
            }
        })
    }

    // ------------------------------------------------------------------ alarms / timers

    private fun setAlarm(c: ToolCall.SetAlarm): String {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, c.hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, c.minute)
            .putExtra(AlarmClock.EXTRA_MESSAGE, c.label)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val time = TimeParser.format(TimeParser.Time(c.hour, c.minute))
        return if (start(intent)) "Alarm set for $time." else "I couldn't reach the clock app."
    }

    private fun setTimer(seconds: Int): String {
        val intent = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_MESSAGE, "Jarvis timer")
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (start(intent)) "Timer set for ${DurationParser.describe(seconds)}." else "I couldn't reach the clock app."
    }

    // ------------------------------------------------------------------ calls / sms

    private fun planCall(name: String): Plan {
        if (!contacts.hasPermission()) return Plan.Say("I need contacts permission to call people. Open Jarvis setup to allow it.")
        val m = contacts.find(name) ?: return Plan.Say("I couldn't find $name in your contacts.")
        return Plan.Confirm(
            question = "Call ${m.name} on ${m.label}?",
            summary = "Call ${m.name} (${m.number})",
            action = guarded { placeCall(m) },
        )
    }

    private fun placeCall(m: ContactResolver.Match): String {
        val uri = Uri.fromParts("tel", m.number, null)
        val canCall = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) ==
            PackageManager.PERMISSION_GRANTED
        if (canCall) {
            try {
                context.getSystemService(TelecomManager::class.java).placeCall(uri, Bundle())
                return "Calling ${m.name}."
            } catch (e: SecurityException) {
                Log.w(TAG, "placeCall denied", e)
            }
        }
        // Without CALL_PHONE: open the dialer with the number filled in.
        val dial = Intent(Intent.ACTION_DIAL, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (start(dial)) "Opened the dialer for ${m.name}. Tap call." else "I couldn't start the call."
    }

    private fun planSms(name: String, text: String): Plan {
        if (!contacts.hasPermission()) return Plan.Say("I need contacts permission to message people. Open Jarvis setup to allow it.")
        val m = contacts.find(name) ?: return Plan.Say("I couldn't find $name in your contacts.")
        return Plan.Confirm(
            question = "Draft a message to ${m.name} saying: $text. Should I open it?",
            summary = "Message ${m.name}: \"$text\"",
            action = guarded {
                // Opens the SMS app pre-filled. Jarvis never sends messages itself.
                val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(m.number)))
                    .putExtra("sms_body", text)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (start(intent)) "Message to ${m.name} is ready. Tap send when you're happy with it." else "I couldn't open your messages app."
            },
        )
    }

    // ------------------------------------------------------------------ toggles

    private fun toggle(c: ToolCall.Toggle): String = when (c.setting) {
        ToolCall.Setting.FLASHLIGHT -> flashlight(c.state)
        ToolCall.Setting.WIFI -> {
            val i = Intent(Settings.Panel.ACTION_WIFI).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (start(i)) "Here are your Wi-Fi controls." else "I couldn't open Wi-Fi settings."
        }
        ToolCall.Setting.BLUETOOTH -> {
            val i = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (start(i)) "Here are your Bluetooth settings." else "I couldn't open Bluetooth settings."
        }
        ToolCall.Setting.DND -> doNotDisturb(c.state)
    }

    private fun flashlight(state: ToolCall.State): String {
        val cm = context.getSystemService(CameraManager::class.java)
        registerTorchCallback(cm)
        val id = cm.cameraIdList.firstOrNull { cid ->
            val ch = cm.getCameraCharacteristics(cid)
            ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                ch.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        } ?: cm.cameraIdList.firstOrNull { cid ->
            cm.getCameraCharacteristics(cid).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return "This phone has no flashlight I can use."
        val on = when (state) {
            ToolCall.State.ON -> true
            ToolCall.State.OFF -> false
            ToolCall.State.TOGGLE -> !torchOn
        }
        return try {
            cm.setTorchMode(id, on)
            torchOn = on
            if (on) "Flashlight on." else "Flashlight off."
        } catch (e: Exception) {
            Log.w(TAG, "torch failed", e)
            "The flashlight is busy right now."
        }
    }

    private fun registerTorchCallback(cm: CameraManager) {
        if (torchCallbackRegistered) return
        torchCallbackRegistered = true
        cm.registerTorchCallback(object : CameraManager.TorchCallback() {
            override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                torchOn = enabled
            }
        }, Handler(Looper.getMainLooper()))
    }

    private fun doNotDisturb(state: ToolCall.State): String {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (!nm.isNotificationPolicyAccessGranted) {
            start(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return "Please allow Do Not Disturb access for Jarvis, then ask again."
        }
        val currentlyOn = nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        val on = when (state) {
            ToolCall.State.ON -> true
            ToolCall.State.OFF -> false
            ToolCall.State.TOGGLE -> !currentlyOn
        }
        nm.setInterruptionFilter(
            if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL,
        )
        return if (on) "Do not disturb is on." else "Do not disturb is off."
    }

    // ------------------------------------------------------------------ media

    private fun media(action: ToolCall.MediaAction): String {
        val am = context.getSystemService(AudioManager::class.java)
        val code = when (action) {
            ToolCall.MediaAction.PLAY -> KeyEvent.KEYCODE_MEDIA_PLAY
            ToolCall.MediaAction.PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE
            ToolCall.MediaAction.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
            ToolCall.MediaAction.PREV -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        }
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        return when (action) {
            ToolCall.MediaAction.PLAY -> "Playing."
            ToolCall.MediaAction.PAUSE -> "Paused."
            ToolCall.MediaAction.NEXT -> "Next track."
            ToolCall.MediaAction.PREV -> "Previous track."
        }
    }

    // ------------------------------------------------------------------ info

    private fun planNotifications(): Plan {
        val src = notificationSource
            ?: return Plan.Say("I need notification access to read them. Open Jarvis setup and allow notification access.")
        return Plan.Say(NotificationSummary.summarize(src.currentNotifications()))
    }

    fun batteryStatus(): String {
        val bm = context.getSystemService(BatteryManager::class.java)
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val sticky = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val status = sticky?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        return when {
            pct !in 0..100 -> "I can't read the battery level right now."
            status == BatteryManager.BATTERY_STATUS_FULL -> "Battery is full at $pct percent."
            charging -> "Battery is at $pct percent and charging."
            pct < 15 -> "Battery is low, at $pct percent. You should charge soon."
            else -> "Battery is at $pct percent."
        }
    }

    fun timeDate(now: Date = Date()): String {
        val time = SimpleDateFormat("h:mm a", Locale.ENGLISH).format(now)
        val date = SimpleDateFormat("EEEE, d MMMM", Locale.ENGLISH).format(now)
        return "It's $time on $date."
    }

    // ------------------------------------------------------------------ helpers

    /**
     * Android blocks activity launches from the background unless the app may draw overlays.
     * Wraps an action so that case produces a helpful sentence instead of a false "Done".
     */
    private fun guarded(block: () -> String): () -> String = {
        launchBlocked = false
        val result = block()
        if (launchBlocked) BLOCKED_MESSAGE else result
    }

    private fun canLaunchActivities(): Boolean =
        JarvisApp.instance.isInForeground || Settings.canDrawOverlays(context)

    private fun start(intent: Intent): Boolean = try {
        if (!canLaunchActivities()) {
            launchBlocked = true
            false
        } else {
            context.startActivity(intent)
            true
        }
    } catch (e: ActivityNotFoundException) {
        Log.w(TAG, "No activity for $intent", e)
        false
    } catch (e: SecurityException) {
        Log.w(TAG, "Not allowed: $intent", e)
        false
    }

    private companion object {
        const val TAG = "ToolExecutor"
        const val BLOCKED_MESSAGE = "I can't open that while you're outside Jarvis. " +
            "Please allow Display over other apps in the Jarvis setup checklist."
    }
}
