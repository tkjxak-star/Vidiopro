package com.cinemapro.video.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import java.util.Locale
import kotlin.math.abs

/** Waterpass digital: garis menjadi hijau saat HP rata (kemiringan < 1°). */
class LevelView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var tilt = 0f
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val ref = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(140, 255, 255, 255)
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11f * density
        textAlign = Paint.Align.CENTER
    }

    fun setTilt(degrees: Float) {
        tilt = degrees
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val half = width * 0.4f
        val level = abs(tilt) < 1f
        val color = if (level) Color.rgb(76, 217, 100) else Color.WHITE
        paint.color = color
        text.color = color

        // Penanda tetap di kiri/kanan
        canvas.drawLine(cx - width * 0.5f + 2 * density, cy, cx - half - 6 * density, cy, ref)
        canvas.drawLine(cx + half + 6 * density, cy, cx + width * 0.5f - 2 * density, cy, ref)

        canvas.save()
        canvas.rotate(tilt, cx, cy)
        canvas.drawLine(cx - half, cy, cx + half, cy, paint)
        canvas.restore()

        if (height > 30 * density) {
            canvas.drawText(String.format(Locale.US, "%.1f°", tilt), cx, cy + 16 * density, text)
        }
    }
}
