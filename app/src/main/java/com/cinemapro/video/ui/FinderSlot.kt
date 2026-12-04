package com.cinemapro.video.ui

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout
import kotlin.math.max
import kotlin.math.min

/**
 * Slot viewfinder di tengah: lebarnya 16:9 dari tinggi layar,
 * tapi selalu menyisakan ruang minimal untuk panel kanan.
 */
class FinderSlot @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val reserveEnd = (236 * resources.displayMetrics.density).toInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val available = MeasureSpec.getSize(widthMeasureSpec)
        val w = min((h * 16f / 9f).toInt(), max(0, available - reserveEnd))
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
        )
    }
}
