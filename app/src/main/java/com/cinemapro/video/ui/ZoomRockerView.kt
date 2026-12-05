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
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(18, 18, 18) }
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 225, 0) }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 255, 255, 255); textSize = 10f * d; textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()

    /** Mode horizontal (W kiri, T kanan) bila lebih lebar daripada tinggi. */
    private val horizontal get() = width > height
    private val top get() = 30f * d
    private val bottom get() = height - 30f * d
    private val mid get() = (top + bottom) / 2f
    private val left get() = 12f * d
    private val right get() = width - 12f * d
    private val midX get() = (left + right) / 2f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (horizontal) {
            val cy = height / 2f
            val th = 13f * d
            rect.set(left - 4 * d, cy - th / 2, right + 4 * d, cy + th / 2)
            canvas.drawRoundRect(rect, th / 2, th / 2, track)
            canvas.drawCircle(midX + pos * (right - left) / 2f, cy, 8.5f * d, knob)
            return
        }
        val cx = width / 2f
        text.textSize = 13f * d
        canvas.drawText("T", cx, 18 * d, text)
        canvas.drawText("W", cx, height - 4 * d, text)
        // jalur tebal membulat seperti tuas zoom kamera
        val tw = 13f * d
        rect.set(cx - tw / 2, top - 4 * d, cx + tw / 2, bottom + 4 * d)
        canvas.drawRoundRect(rect, tw / 2, tw / 2, track)
        val y = mid - pos * (bottom - top) / 2f
        canvas.drawCircle(cx, y, 8.5f * d, knob)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val raw = (if (horizontal) (event.x - midX) / ((right - left) / 2f)
                           else (mid - event.y) / ((bottom - top) / 2f)).coerceIn(-1f, 1f)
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
