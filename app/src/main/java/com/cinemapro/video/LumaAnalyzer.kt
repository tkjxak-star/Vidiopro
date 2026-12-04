package com.cinemapro.video

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy

/** Menghitung histogram kecerahan dari plane Y (YUV), ±6 kali per detik. */
class LumaAnalyzer(private val onResult: (FloatArray) -> Unit) : ImageAnalysis.Analyzer {

    private var last = 0L

    override fun analyze(image: ImageProxy) {
        val now = System.currentTimeMillis()
        if (now - last < 150) {
            image.close()
            return
        }
        last = now

        val plane = image.planes[0]
        val buffer = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val bins = IntArray(BINS)
        val limit = buffer.limit()

        var y = 0
        while (y < image.height) {
            val row = y * rowStride
            var x = 0
            while (x < image.width) {
                val index = row + x * pixelStride
                if (index < limit) {
                    val v = buffer.get(index).toInt() and 0xFF
                    bins[v * BINS / 256]++
                }
                x += 4
            }
            y += 4
        }
        image.close()

        val max = (bins.maxOrNull() ?: 1).coerceAtLeast(1)
        onResult(FloatArray(BINS) { bins[it].toFloat() / max })
    }

    companion object {
        private const val BINS = 64
    }
}
