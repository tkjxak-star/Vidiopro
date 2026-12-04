package com.cinemapro.video.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View

/** Skala eksposur -2 … +2 EV dengan penanda nilai saat ini. */
class EvRulerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var value = 0f
    private val density = resources.displayMetrics.density
    private val bg = Paint().apply { color = Color.argb(215, 245, 245, 245) }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(30, 30, 30)
        strokeWidth = 1f * density
        textSize = 9f * density
        textAlign = Paint.Align.CENTER
    }
    private val marker = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(20, 20, 20) }
    private val path = Path()

    fun setEv(ev: Float) {
        value = ev.coerceIn(-2f, 2f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(0f, h * 0.3f, w, h, bg)

        val pad = 10 * density
        val span = w - 2 * pad
        val baseY = h * 0.3f
        // 13 tick: tiap 1/3 EV dari -2 sampai +2
        for (i in 0..12) {
            val x = pad + span * i / 12f
            val major = i % 3 == 0
            canvas.drawLine(x, baseY + 2 * density, x, baseY + (if (major) 5f else 3.5f) * density, ink)
        }
        val labels = arrayOf("-2", "1", "0", "1", "2+")
        for (i in 0..4) {
            val x = pad + span * i / 4f
            canvas.drawText(labels[i], x, h - 2.5f * density, ink)
        }

        val mx = pad + span * (value + 2f) / 4f
        path.reset()
        path.moveTo(mx - 4 * density, 0f)
        path.lineTo(mx + 4 * density, 0f)
        path.lineTo(mx, baseY)
        path.close()
        canvas.drawPath(path, marker)
    }
}
