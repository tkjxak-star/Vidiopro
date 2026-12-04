package com.cinemapro.video.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.log10
import kotlin.math.max

/** Meter level audio 2 kanal (bar bersegmen), diisi dari amplitudo rekaman. */
class AudioMeterView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var level = 0f      // 0..1
    private var peak = 0f
    private val density = resources.displayMetrics.density
    private val off = Paint().apply { color = Color.argb(70, 255, 255, 255) }
    private val on = Paint()
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 255, 255, 255)
        textSize = 7f * density
    }

    /** amplitude 0..1 (linear). Diubah ke skala dB agar mirip meter kamera. */
    fun setAmplitude(amplitude: Double) {
        val db = if (amplitude <= 0.0) -60.0 else 20 * log10(amplitude)
        level = ((db + 60) / 60).toFloat().coerceIn(0f, 1f)
        peak = max(level, peak * 0.92f)
        invalidate()
    }

    fun reset() {
        level = 0f
        peak = 0f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.BLACK)
        val labelW = 8 * density
        val segments = 16
        val gap = 1.5f * density
        val w = (width - labelW - 2 * density)
        val segW = (w - gap * (segments - 1)) / segments
        val rowH = (height - 3 * density) / 2f
        for (row in 0..1) {
            val top = density + row * (rowH + density)
            canvas.drawText(if (row == 0) "1" else "2", 1.5f * density, top + rowH * 0.85f, label)
            val lit = (level * segments).toInt()
            for (i in 0 until segments) {
                val x = labelW + i * (segW + gap)
                val paint = if (i < lit || i == (peak * segments).toInt() - 1) {
                    on.color = when {
                        i >= segments - 2 -> Color.rgb(255, 23, 68)
                        i >= segments - 5 -> Color.rgb(255, 196, 0)
                        else -> Color.WHITE
                    }
                    on
                } else off
                canvas.drawRect(x, top, x + segW, top + rowH, paint)
            }
        }
    }
}
