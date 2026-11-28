package com.jarvis.assistant.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import androidx.core.content.ContextCompat

/**
 * Reports when the wake word should pause: battery under 15% (and not charging)
 * or thermal status SEVERE or worse.
 */
class PowerMonitor(
    private val context: Context,
    private val onChange: (lowBattery: Boolean, overheated: Boolean) -> Unit,
) {
    private val pm = context.getSystemService(PowerManager::class.java)
    private var low = false
    private var hot = false
    var batteryPercent = -1
        private set

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) = handleBattery(intent)
    }
    private val thermalListener = PowerManager.OnThermalStatusChangedListener { status ->
        update(low, status >= PowerManager.THERMAL_STATUS_SEVERE)
    }

    fun start() {
        // ACTION_BATTERY_CHANGED is a protected system broadcast; EXPORTED is required for it on API < 33.
        val sticky = ContextCompat.registerReceiver(
            context, receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_EXPORTED,
        )
        sticky?.let { handleBattery(it) }
        pm.addThermalStatusListener(ContextCompat.getMainExecutor(context), thermalListener)
        update(low, pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE)
    }

    fun stop() {
        runCatching { context.unregisterReceiver(receiver) }
        runCatching { pm.removeThermalStatusListener(thermalListener) }
    }

    private fun handleBattery(i: Intent) {
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        batteryPercent = if (level >= 0 && scale > 0) level * 100 / scale else -1
        update(batteryPercent in 0 until LOW_BATTERY_PERCENT && !plugged, hot)
    }

    private fun update(newLow: Boolean, newHot: Boolean) {
        if (newLow == low && newHot == hot) return
        low = newLow
        hot = newHot
        onChange(low, hot)
    }

    companion object {
        const val LOW_BATTERY_PERCENT = 15
    }
}
