package com.cinemapro.video.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.sign

/**
 * Tuas zoom gaya kamera sinema: T di atas, W di bawah.
 * Geser dari tengah = kecepatan zoom (-1..1). Dilepas = kembali ke tengah (berhenti).
 */
class ZoomRockerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    /** Kecepatan -1 (W penuh) .. 1 (T penuh). */
    var onSpeed: ((Float) -> Unit)? = null
    var label: String = ""
        set(v) { field = v; invalidate() }

    private var pos = 0f // -1..1, positif = ke atas (T)
    private val d = resources.displayMetrics.density
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 0, 0, 0) }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(90, 255, 255, 255) }
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 225, 0) }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 255, 255, 255); textSize = 10f * d; textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()

    private val top get() = 30f * d
    private val bottom get() = height - 30f * d
    private val mid get() = (top + bottom) / 2f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        rect.set(2 * d, 0f, width - 2 * d, height.toFloat())
        canvas.drawRoundRect(rect, 10 * d, 10 * d, bg)
        canvas.drawText("T", cx, 16 * d, text)
        canvas.drawText("W", cx, height - 6 * d, text)
        rect.set(cx - 3 * d, top, cx + 3 * d, bottom)
        canvas.drawRoundRect(rect, 3 * d, 3 * d, track)
        val y = mid - pos * (bottom - top) / 2f
        canvas.drawCircle(cx, y, 8f * d, knob)
        if (label.isNotEmpty()) {
            canvas.save()
            canvas.rotate(-90f, cx, mid)
            canvas.drawText(label, cx, mid - 12 * d, text)
            canvas.restore()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val raw = ((mid - event.y) / ((bottom - top) / 2f)).coerceIn(-1f, 1f)
                pos = raw
                // zona mati kecil + kurva halus agar mudah zoom pelan
                val dead = 0.08f
                val m = ((abs(raw) - dead) / (1f - dead)).coerceAtLeast(0f)
                onSpeed?.invoke(sign(raw) * m * m)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pos = 0f
                onSpeed?.invoke(0f)
                invalidate()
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
