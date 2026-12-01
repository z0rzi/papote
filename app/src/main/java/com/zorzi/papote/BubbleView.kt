package com.zorzi.papote

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * The bubble: a round mic while idle; while recording, a pill with cancel at
 * one end, coloured waves following the voice in the middle and OK at
 * the end against the screen edge (where the mic was, under the finger of a
 * hold); a spinner while transcribing.
 */
class BubbleView(context: Context) : View(context) {
    enum class State { IDLE, RECORDING, TRANSCRIBING }

    var state = State.IDLE
        set(value) {
            if (value == State.RECORDING && field != State.RECORDING) {
                startedAt = SystemClock.uptimeMillis()
                level = 0f
                targetLevel = 0f
            }
            field = value
            invalidate()
        }

    /** On the left edge, the pill grows rightwards and its ends swap. */
    var onLeft = false
        set(value) { field = value; invalidate() }

    /** 0: a circle at the screen edge; 1: the whole pill. */
    var expansion = 0f
        set(value) { field = value; invalidate() }

    /** The finger of a hold is over cancel: letting go cancels. */
    var cancelArmed = false
        set(value) { if (field != value) { field = value; invalidate() } }

    /** Loudness from 0 to 1, set from the recording thread. */
    @Volatile var targetLevel = 0f

    private val dp = resources.displayMetrics.density
    private val pad = 8 * dp
    private val radius = 24 * dp
    private val buttonRadius = 18 * dp
    /** How far from cancel's centre a finger still counts as on it. */
    private val cancelReach = buttonRadius + 10 * dp

    /** OK's centre, a pill's half-height in from the screen edge the bubble is docked to. */
    val confirmInset get() = pad + radius
    /** The pill's top edge in the view. */
    val pillTop get() = pad

    private var level = 0f
    private var startedAt = 0L
    private var lastFrame = 0L
    private var spin = 0f

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val rect = RectF()
    private val path = Path()

    /** Centre of the cancel button, in a view `width` wide. */
    private fun cancelCenterX(width: Int) = if (onLeft) width - pad - radius else pad + radius

    /** `x`, in a view `width` wide, is on the cancel button. */
    fun isOverCancel(x: Float, width: Int) = abs(x - cancelCenterX(width)) <= cancelReach

    /** `x`, in a view `width` wide, is on the cancel button or beyond it, away from OK. */
    fun isPastCancel(x: Float, width: Int): Boolean {
        val cancelX = cancelCenterX(width)
        return if (onLeft) x >= cancelX - cancelReach else x <= cancelX + cancelReach
    }

    private fun confirmCenterX() = if (onLeft) pad + radius else width - pad - radius

    override fun onDraw(canvas: Canvas) {
        val cy = height / 2f
        val home = confirmCenterX()
        // The pill, from the circle at `home` to the whole width.
        val far = if (onLeft) lerp(home + radius, width - pad, expansion) else lerp(home - radius, pad, expansion)
        val left = min(far, home - radius)
        val right = maxOf(far, home + radius)

        fill.color = SHADOW
        rect.set(left - 2 * dp, cy - radius - 2 * dp, right + 2 * dp, cy + radius + 2 * dp)
        canvas.drawRoundRect(rect, radius + 2 * dp, radius + 2 * dp, fill)
        fill.color = Palette.DARK
        rect.set(left, cy - radius, right, cy + radius)
        canvas.drawRoundRect(rect, radius, radius, fill)

        when (state) {
            State.IDLE -> mic(canvas, home, cy)
            State.TRANSCRIBING -> {
                line.color = Color.WHITE
                line.strokeWidth = 3 * dp
                val r = radius - 10 * dp
                rect.set(home - r, cy - r, home + r, cy + r)
                canvas.drawArc(rect, spin, 270f, false, line)
                spin = (spin + 9f) % 360f
                postInvalidateOnAnimation()
            }
            State.RECORDING -> {
                // The contents fade in once the pill is mostly open.
                val alpha = ((expansion - 0.4f) / 0.6f).coerceIn(0f, 1f)
                follow()
                val cancelX = cancelCenterX(width)
                confirm(canvas, home, cy, alpha)
                cancel(canvas, cancelX, cy, alpha)
                val inner = buttonRadius + 8 * dp
                waves(canvas, min(home, cancelX) + inner, maxOf(home, cancelX) - inner, cy, radius * 0.75f, alpha)
                postInvalidateOnAnimation()
            }
        }
    }

    /** Rises fast, falls slowly, like a VU meter: waves.ts's rates at 30 fps, for any frame rate. */
    private fun follow() {
        val now = SystemClock.uptimeMillis()
        val frames = ((now - lastFrame) / 1000f * 30f).coerceIn(0f, 3f)
        lastFrame = now
        val t = targetLevel
        val rate = if (t > level) 0.5f else 0.12f
        level += (t - level) * (1 - (1 - rate).pow(frames))
    }

    private fun waves(canvas: Canvas, left: Float, right: Float, cy: Float, half: Float, alpha: Float) {
        if (right <= left || alpha <= 0f) return
        val t = (SystemClock.uptimeMillis() - startedAt) / 1000f
        // A faint ripple even in silence.
        val loud = 0.06f + 0.94f * level
        // Greyer when quiet, full colour when loud; dimmed when about to cancel.
        val vivid = 0.35f + 0.65f * level
        val shown = alpha * if (cancelArmed) 0.35f else 1f
        val span = right - left
        val steps = (span / (2 * dp)).toInt().coerceAtLeast(2)
        line.strokeWidth = 2.5f * dp
        WAVES.forEachIndexed { w, wave ->
            val breath = 0.72f + 0.28f * sin(t * wave.breath + w * 1.9f)
            path.reset()
            for (i in 0..steps) {
                val u = i.toFloat() / steps
                // Pinned at both ends, widest in the middle. sin(π) is a hair
                // below 0 in floats, and a NaN point drops the whole path.
                val envelope = sin(PI.toFloat() * u).coerceAtLeast(0f).pow(1.75f)
                val amp = half * min(1f, loud * 1.1f) * wave.amp * breath * envelope
                val y = cy + amp * sin(2 * PI.toFloat() * wave.cycles * u + t * wave.speed)
                val x = left + u * span
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            line.color = wave.color(vivid, shown)
            canvas.drawPath(path, line)
        }
    }

    private fun cancel(canvas: Canvas, cx: Float, cy: Float, alpha: Float) {
        val r = buttonRadius * if (cancelArmed) 1.12f else 1f
        fill.color = withAlpha(if (cancelArmed) RED else BUTTON, alpha)
        canvas.drawCircle(cx, cy, r, fill)
        line.color = withAlpha(Color.WHITE, alpha)
        line.strokeWidth = 2.5f * dp
        val a = 5.5f * dp
        canvas.drawLine(cx - a, cy - a, cx + a, cy + a, line)
        canvas.drawLine(cx - a, cy + a, cx + a, cy - a, line)
    }

    private fun confirm(canvas: Canvas, cx: Float, cy: Float, alpha: Float) {
        fill.color = withAlpha(Color.WHITE, alpha)
        canvas.drawCircle(cx, cy, buttonRadius, fill)
        line.color = withAlpha(Palette.DARK, alpha)
        line.strokeWidth = 2.75f * dp
        path.reset()
        path.moveTo(cx - 6.5f * dp, cy + 0.5f * dp)
        path.lineTo(cx - 2f * dp, cy + 5f * dp)
        path.lineTo(cx + 7f * dp, cy - 5f * dp)
        canvas.drawPath(path, line)
    }

    private fun mic(canvas: Canvas, cx: Float, cy: Float) {
        fill.color = Color.WHITE
        canvas.drawRoundRect(cx - 5 * dp, cy - 12 * dp, cx + 5 * dp, cy + 3 * dp, 5 * dp, 5 * dp, fill)
        line.color = Color.WHITE
        line.strokeWidth = 2 * dp
        rect.set(cx - 9 * dp, cy - 7 * dp, cx + 9 * dp, cy + 6 * dp)
        canvas.drawArc(rect, 0f, 180f, false, line)
        canvas.drawLine(cx, cy + 6 * dp, cx, cy + 11 * dp, line)
        canvas.drawLine(cx - 5 * dp, cy + 11 * dp, cx + 5 * dp, cy + 11 * dp, line)
    }

    /** waves.ts's waves, back to front. */
    private class Wave(
        val rgb: Int,
        val cycles: Float, val speed: Float, val amp: Float, val breath: Float,
    ) {
        fun color(vivid: Float, alpha: Float): Int {
            fun mix(c: Int) = (128 + (c - 128) * vivid).toInt()
            return Color.argb((255 * alpha).toInt(), mix(Color.red(rgb)), mix(Color.green(rgb)), mix(Color.blue(rgb)))
        }
    }

    private companion object {
        val WAVES = listOf(
            Wave(Palette.PINK, cycles = 1.3f, speed = -1.7f, amp = 0.55f, breath = 0.5f),
            Wave(Palette.CYAN, cycles = 2.9f, speed = 3.3f, amp = 0.65f, breath = 1.7f),
            Wave(Palette.PURPLE, cycles = 2.2f, speed = -2.6f, amp = 0.85f, breath = 1.1f),
            Wave(Palette.BLUE, cycles = 1.6f, speed = 2.1f, amp = 1.0f, breath = 0.8f),
        )
        const val BUTTON = 0xFF3A3A4E.toInt()
        const val SHADOW = 0x40000000
        const val RED = 0xFFE53935.toInt()

        fun lerp(a: Float, b: Float, f: Float) = a + (b - a) * f
        fun withAlpha(color: Int, alpha: Float) =
            Color.argb((Color.alpha(color) * alpha).toInt(), Color.red(color), Color.green(color), Color.blue(color))
    }
}
