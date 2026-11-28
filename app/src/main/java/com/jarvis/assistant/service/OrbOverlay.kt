package com.jarvis.assistant.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.os.SystemClock
import android.provider.Settings as AndroidSettings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import com.jarvis.assistant.Settings
import com.jarvis.assistant.ui.OrbView
import kotlin.math.abs

/**
 * Small floating orb shown over other apps while Jarvis runs.
 * Tap: talk / confirm / stop speaking. Long press: open Jarvis. Drag: move it.
 * Needs "Display over other apps" permission; silently hidden without it.
 */
class OrbOverlay(
    private val context: Context,
    private val settings: Settings,
    private val onTap: () -> Unit,
    private val onLongPress: () -> Unit,
) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val density = context.resources.displayMetrics.density
    private val size = (56 * density).toInt()
    private var view: OrbView? = null

    private val params = WindowManager.LayoutParams(
        size,
        size,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
    }

    val isShowing: Boolean get() = view != null

    fun canShow(): Boolean = AndroidSettings.canDrawOverlays(context)

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        if (view != null || !canShow()) return
        val dm = context.resources.displayMetrics
        params.x = if (settings.orbX >= 0) settings.orbX else dm.widthPixels - size - (12 * density).toInt()
        params.y = if (settings.orbY >= 0) settings.orbY else dm.heightPixels / 3
        val v = OrbView(context)
        v.contentDescription = "Jarvis"
        v.setOnTouchListener(DragTouch())
        try {
            wm.addView(v, params)
            view = v
        } catch (e: Exception) {
            Log.w(TAG, "Could not add orb overlay", e)
        }
    }

    fun hide() {
        val v = view ?: return
        view = null
        runCatching { wm.removeView(v) }
    }

    fun setMode(mode: OrbView.Mode) {
        view?.mode = mode
    }

    fun setLevel(level: Float) {
        view?.level = level
    }

    private inner class DragTouch : android.view.View.OnTouchListener {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var downAt = 0L
        private var dragging = false

        override fun onTouch(v: android.view.View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    startX = params.x
                    startY = params.y
                    downAt = SystemClock.uptimeMillis()
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) dragging = true
                    if (dragging) {
                        params.x = (startX + dx).toInt().coerceAtLeast(0)
                        params.y = (startY + dy).toInt().coerceAtLeast(0)
                        runCatching { wm.updateViewLayout(v, params) }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) {
                        settings.orbX = params.x
                        settings.orbY = params.y
                    } else if (SystemClock.uptimeMillis() - downAt > LONG_PRESS_MS) {
                        onLongPress()
                    } else {
                        v.performClick()
                        onTap()
                    }
                }
            }
            return true
        }
    }

    private companion object {
        const val TAG = "OrbOverlay"
        const val LONG_PRESS_MS = 600L
    }
}
