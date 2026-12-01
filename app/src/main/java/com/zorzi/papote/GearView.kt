package com.zorzi.papote

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View

/**
 * The small settings bubble shown above the pill while recording: faint, and
 * fully opaque once a held finger reaches it.
 */
class GearView(context: Context) : View(context) {
    var armed = false
        set(value) {
            if (field == value) return
            field = value
            alpha = if (value) 1f else IDLE_ALPHA
            invalidate()
        }

    private val dp = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        alpha = IDLE_ALPHA
    }

    /** Faint and unarmed again, after a fade-out. */
    fun reset() {
        animate().cancel()
        armed = false
        alpha = IDLE_ALPHA
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val scale = if (armed) 1.12f else 1f
        fill.color = Palette.DARK
        canvas.drawCircle(cx, cy, 16 * dp * scale, fill)
        fill.color = Color.WHITE
        // Eight teeth around a disc, with a hole.
        for (i in 0 until 8) {
            canvas.save()
            canvas.rotate(i * 45f, cx, cy)
            canvas.drawRoundRect(cx - 2 * dp, cy - 9 * dp, cx + 2 * dp, cy - 5 * dp, 1 * dp, 1 * dp, fill)
            canvas.restore()
        }
        canvas.drawCircle(cx, cy, 6.5f * dp, fill)
        fill.color = Palette.DARK
        canvas.drawCircle(cx, cy, 2.75f * dp, fill)
    }

    private companion object {
        const val IDLE_ALPHA = 0.45f
    }
}
