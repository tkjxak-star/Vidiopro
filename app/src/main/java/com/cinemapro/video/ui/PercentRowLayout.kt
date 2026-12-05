package com.cinemapro.video.ui

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout

/**
 * Baris yang menaruh tiap anak dengan pusat horizontal di fraksi lebar (android:tag="0.29").
 * Dipakai agar posisi tombol potret persis seperti Xperia Video Pro di semua lebar layar.
 */
class PercentRowLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val w = right - left
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            val f = (c.tag as? String)?.toFloatOrNull() ?: continue
            val cw = c.measuredWidth
            val x = (w * f - cw / 2f).toInt().coerceIn(0, maxOf(0, w - cw))
            c.layout(x, c.top, x + cw, c.bottom)
        }
    }
}
