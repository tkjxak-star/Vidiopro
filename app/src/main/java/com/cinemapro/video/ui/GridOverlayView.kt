package com.cinemapro.video.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

/**
 * mode 0 = mati, 1 = grid sepertiga, 2 = grid + garis bingkai sinema 2.39:1.
 */
class GridOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var mode: Int = 1
        set(value) {
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(110, 255, 255, 255)
        strokeWidth = 1.2f * density
    }
    private val mask = Paint().apply { color = Color.argb(150, 0, 0, 0) }
    private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 255, 179, 0)
        strokeWidth = 1.2f * density
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (mode == 0) return
        val w = width.toFloat()
        val h = height.toFloat()

        for (i in 1..2) {
            canvas.drawLine(w * i / 3f, 0f, w * i / 3f, h, line)
            canvas.drawLine(0f, h * i / 3f, w, h * i / 3f, line)
        }
        val c = 10 * density
        canvas.drawLine(w / 2 - c, h / 2, w / 2 + c, h / 2, line)
        canvas.drawLine(w / 2, h / 2 - c, w / 2, h / 2 + c, line)

        if (mode == 2) {
            val frameH = w / 2.39f
            val bar = (h - frameH) / 2f
            if (bar > 0) {
                canvas.drawRect(0f, 0f, w, bar, mask)
                canvas.drawRect(0f, h - bar, w, h, mask)
                canvas.drawLine(0f, bar, w, bar, frame)
                canvas.drawLine(0f, h - bar, w, h - bar, frame)
            }
        }
    }
}
