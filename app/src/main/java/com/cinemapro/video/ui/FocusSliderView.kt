package com.cinemapro.video.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

/**
 * Slider fokus vertikal: ∞ di atas, Near di bawah.
 * Nilai 0..1 (0 = ∞, 1 = jarak terdekat). Penanda A dan B di kanan.
 */
class FocusSliderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var value: Float = 0f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    var markA: Float? = null
        set(v) { field = v; invalidate() }
    var markB: Float? = null
        set(v) { field = v; invalidate() }
    var enabledManual: Boolean = true
        set(v) { field = v; invalidate() }

    /** Dipanggil saat pengguna menggeser (fromUser). */
    var onChange: ((Float) -> Unit)? = null

    private val d = resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 255, 255, 255); strokeWidth = 2f * d
    }
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 225, 0) }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(170, 255, 255, 255); textSize = 10f * d
    }
    private val tagStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 225, 0); style = Paint.Style.STROKE; strokeWidth = 1.2f * d
    }
    private val tagText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 225, 0); textSize = 10f * d; textAlign = Paint.Align.CENTER
    }
    private val path = Path()

    private val top get() = 22f * d
    private val bottom get() = height - 22f * d
    private val trackX get() = 20f * d

    private fun yFor(v: Float) = top + (bottom - top) * v

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        text.textAlign = Paint.Align.CENTER
        canvas.drawText("∞", trackX, top - 6 * d, text)
        canvas.drawText("Near", trackX + 4 * d, bottom + 16 * d, text)
        canvas.drawLine(trackX, top, trackX, bottom, track)

        markA?.let { drawTag(canvas, it, "A") }
        markB?.let { drawTag(canvas, it, "B") }

        knob.alpha = if (enabledManual) 255 else 110
        canvas.drawCircle(trackX, yFor(value), 8f * d, knob)
    }

    private fun drawTag(canvas: Canvas, v: Float, name: String) {
        val y = yFor(v)
        val x0 = trackX + 12 * d
        val w = minOf(40 * d, width - x0 - 2 * d)
        val h = 16 * d
        path.reset()
        path.moveTo(x0, y)
        path.lineTo(x0 + 8 * d, y - h / 2)
        path.lineTo(x0 + w, y - h / 2)
        path.lineTo(x0 + w, y + h / 2)
        path.lineTo(x0 + 8 * d, y + h / 2)
        path.close()
        canvas.drawPath(path, tagStroke)
        canvas.drawText(name, x0 + 8 * d + (w - 8 * d) / 2, y + 4 * d, tagText)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val v = ((event.y - top) / (bottom - top)).coerceIn(0f, 1f)
                value = v
                onChange?.invoke(v)
                return true
            }
            MotionEvent.ACTION_UP -> {
                performClick()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
