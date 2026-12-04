package com.cinemapro.video.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

/**
 * Lapisan di atas viewfinder: grid sepertiga, garis rasio sinema (frame lines),
 * kotak ketuk-fokus dan kotak WB custom.
 */
class GridOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var showGrid: Boolean = true
        set(value) { field = value; invalidate() }

    /** Rasio garis bingkai (mis. 2.39). 0 = mati. */
    var frameRatio: Float = 0f
        set(value) { field = value; invalidate() }

    /** Tampilkan kotak tengah untuk WB custom. */
    var showWbBox: Boolean = false
        set(value) { field = value; invalidate() }

    private var focusX = -1f
    private var focusY = -1f
    private var focusLocked = false
    private val hideFocus = Runnable { focusX = -1f; invalidate() }

    private val density = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(110, 255, 255, 255)
        strokeWidth = 1.2f * density
    }
    private val mask = Paint().apply { color = Color.argb(150, 0, 0, 0) }
    private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 255, 225, 0)
        strokeWidth = 1.2f * density
    }
    private val box = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 255, 225, 0)
        textSize = 9f * density
    }

    /** Tampilkan kotak fokus di titik view (px). locked = tetap tampil. */
    fun showFocusAt(x: Float, y: Float, locked: Boolean) {
        focusX = x
        focusY = y
        focusLocked = locked
        removeCallbacks(hideFocus)
        if (!locked) postDelayed(hideFocus, 2000)
        invalidate()
    }

    fun hideFocusBox() {
        removeCallbacks(hideFocus)
        focusX = -1f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()

        if (showGrid) {
            for (i in 1..2) {
                canvas.drawLine(w * i / 3f, 0f, w * i / 3f, h, line)
                canvas.drawLine(0f, h * i / 3f, w, h * i / 3f, line)
            }
        }

        if (frameRatio > 0f) {
            val viewRatio = w / h
            if (frameRatio > viewRatio + 0.01f) {
                // lebih lebar: bar atas-bawah
                val bar = (h - w / frameRatio) / 2f
                canvas.drawRect(0f, 0f, w, bar, mask)
                canvas.drawRect(0f, h - bar, w, h, mask)
                canvas.drawLine(0f, bar, w, bar, frame)
                canvas.drawLine(0f, h - bar, w, h - bar, frame)
            } else if (frameRatio < viewRatio - 0.01f) {
                // lebih sempit: bar kiri-kanan
                val bar = (w - h * frameRatio) / 2f
                canvas.drawRect(0f, 0f, bar, h, mask)
                canvas.drawRect(w - bar, 0f, w, h, mask)
                canvas.drawLine(bar, 0f, bar, h, frame)
                canvas.drawLine(w - bar, 0f, w - bar, h, frame)
            }
        }

        if (showWbBox) {
            val bw = w * 0.08f
            val bh = bw * 0.4f
            canvas.drawRect(w / 2 - bw / 2, h / 2 - bh / 2, w / 2 + bw / 2, h / 2 + bh / 2, box)
        }

        if (focusX >= 0f) {
            val s = minOf(w, h) * 0.2f
            val l = (focusX - s / 2).coerceIn(0f, w - s)
            val t = (focusY - s / 2).coerceIn(0f, h - s)
            canvas.drawRect(l, t, l + s, t + s, box)
            if (focusLocked) canvas.drawText("AF-L", l + 3 * density, t - 3 * density, label)
        }
    }
}
