package com.cinemapro.video.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/** Histogram luminansi (kecerahan) dari gambar kamera. */
class HistogramView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var data = FloatArray(0)
    private val density = resources.displayMetrics.density
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(140, 0, 0, 0) }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(200, 255, 255, 255) }
    private val path = Path()
    private val rect = RectF()

    fun setData(values: FloatArray) {
        data = values
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        canvas.drawRoundRect(rect, 8 * density, 8 * density, bg)
        if (data.isEmpty()) return

        val pad = 4 * density
        val w = width - 2 * pad
        val h = height - 2 * pad
        val step = w / (data.size - 1)
        path.reset()
        path.moveTo(pad, pad + h)
        for (i in data.indices) {
            path.lineTo(pad + i * step, pad + h - data[i] * h)
        }
        path.lineTo(pad + w, pad + h)
        path.close()
        canvas.drawPath(path, fill)
    }
}
