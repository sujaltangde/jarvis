package com.jarvis.assistant.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import com.jarvis.assistant.R
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/** Small animated orb: idle / listening / thinking / speaking. */
class OrbView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    enum class Mode { IDLE, LISTENING, THINKING, SPEAKING }

    var mode: Mode = Mode.IDLE
        set(value) {
            if (field == value) return
            field = value
            updateAnimation()
            invalidate()
        }

    /** 0..1 microphone level while listening. */
    var level: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            if (mode == Mode.LISTENING) invalidate()
        }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val arcRect = RectF()
    private var phase = 0f

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1400
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    private fun colorFor(m: Mode): Int = ContextCompat.getColor(
        context,
        when (m) {
            Mode.IDLE -> R.color.orb_idle
            Mode.LISTENING -> R.color.orb_listening
            Mode.THINKING -> R.color.orb_thinking
            Mode.SPEAKING -> R.color.orb_speaking
        },
    )

    private fun updateAnimation() {
        if (!isAttachedToWindow) return
        if (mode == Mode.IDLE) {
            animator.cancel()
            phase = 0f
        } else if (!animator.isStarted) {
            animator.start()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateAnimation()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        val cx = width / 2f
        val cy = height / 2f
        val maxR = min(width, height) / 2f
        val color = colorFor(mode)
        val pulse = when (mode) {
            Mode.IDLE -> 0f
            Mode.LISTENING -> 0.10f + 0.12f * level
            Mode.THINKING -> 0.04f
            Mode.SPEAKING -> 0.08f
        } * (0.5f + 0.5f * sin(phase * 2 * PI).toFloat())

        val core = maxR * (0.62f + pulse)
        fill.shader = RadialGradient(
            cx - core * 0.3f, cy - core * 0.3f, core * 1.4f,
            intArrayOf(lighten(color), color, darken(color)),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, core, fill)

        ring.color = color
        ring.alpha = if (mode == Mode.IDLE) 90 else 200
        ring.strokeWidth = maxR * 0.08f
        val rr = maxR * 0.9f
        arcRect.set(cx - rr, cy - rr, cx + rr, cy + rr)
        if (mode == Mode.THINKING) {
            canvas.drawArc(arcRect, phase * 360f, 100f, false, ring)
            canvas.drawArc(arcRect, phase * 360f + 180f, 100f, false, ring)
        } else {
            canvas.drawCircle(cx, cy, rr, ring)
        }
    }

    private fun lighten(c: Int): Int = blend(c, 0xFFFFFFFF.toInt(), 0.45f)
    private fun darken(c: Int): Int = blend(c, 0xFF000000.toInt(), 0.45f)

    private fun blend(a: Int, b: Int, t: Float): Int {
        fun ch(x: Int, shift: Int) = (x shr shift) and 0xFF
        val r = (ch(a, 16) * (1 - t) + ch(b, 16) * t).toInt()
        val g = (ch(a, 8) * (1 - t) + ch(b, 8) * t).toInt()
        val bl = (ch(a, 0) * (1 - t) + ch(b, 0) * t).toInt()
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
    }
}
