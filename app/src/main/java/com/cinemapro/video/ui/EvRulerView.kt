package com.cinemapro.video.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import java.util.Locale
import kotlin.math.abs

/**
 * Meter eksposur −2 … +2 EV: penunjuk kuning tegak + angka nilai di kanan.
 * Gerakan dihaluskan; di luar ±2 penunjuk menempel di ujung dan berkedip.
 */
class EvRulerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var target = 0f
    private var shown = 0f
    private var first = true
    private val density = resources.displayMetrics.density
    private val bg = Paint().apply { color = Color.argb(215, 245, 245, 245) }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(30, 30, 30)
        strokeWidth = 1f * density
        textSize = 9f * density
        textAlign = Paint.Align.CENTER
    }
    private val pointer = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 225, 0) }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 1f * density
    }
    private val valueText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 225, 0)
        textSize = 13f * density
        textAlign = Paint.Align.LEFT
        setShadowLayer(3f * density, 0f, 0f, Color.BLACK)
    }
    private val path = Path()

    /** Nilai EV (boleh di luar ±2: berarti over/under). */
    fun setEv(ev: Float) {
        target = ev
        if (first) { shown = ev; first = false }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // haluskan menuju target
        shown += (target - shown) * 0.35f
        if (abs(target - shown) > 0.01f) postInvalidateOnAnimation()

        val textW = 44 * density
        val w = width - textW
        val h = height.toFloat()
        val top = h * 0.4f
        canvas.drawRect(0f, top, w, h, bg)

        val pad = 9 * density
        val span = w - 2 * pad
        // 13 tick: tiap 1/3 EV dari -2 sampai +2
        for (i in 0..12) {
            val x = pad + span * i / 12f
            val major = i % 3 == 0
            canvas.drawLine(x, top + 1.5f * density, x, top + (if (major) 5f else 3.5f) * density, ink)
        }
        val labels = arrayOf("-2", "1", "0", "1", "2+")
        for (i in 0..4) canvas.drawText(labels[i], pad + span * i / 4f, h - 2f * density, ink)

        // penunjuk: kedip bila di luar rentang
        val over = abs(target) > 2.05f
        val blinkOn = !over || (System.currentTimeMillis() / 300) % 2 == 0L
        if (over) postInvalidateDelayed(150)
        if (blinkOn) {
            val mx = pad + span * (shown.coerceIn(-2f, 2f) + 2f) / 4f
            val bw = 1.6f * density
            canvas.drawRect(mx - bw, top - 3 * density, mx + bw, h - 1 * density, pointer)
            canvas.drawRect(mx - bw, top - 3 * density, mx + bw, h - 1 * density, outline)
            path.reset()
            path.moveTo(mx - 5 * density, 0f)
            path.lineTo(mx + 5 * density, 0f)
            path.lineTo(mx, top - 3 * density)
            path.close()
            canvas.drawPath(path, pointer)
        }

        val txt = when {
            target > 2.05f -> "+2+"
            target < -2.05f -> "−2−"
            abs(shown) < 0.05f -> "±0.0"
            else -> String.format(Locale.US, "%+.1f", shown).replace('-', '−')
        }
        canvas.drawText(txt, w + 5 * density, h - 3 * density, valueText)
    }
}
