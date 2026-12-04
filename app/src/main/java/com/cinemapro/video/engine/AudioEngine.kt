package com.cinemapro.video.engine

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max

/**
 * Mikrofon stereo yang selalu hidup: memberi level kiri/kanan terpisah untuk meter
 * dan mengirim PCM ke encoder AAC saat merekam.
 */
class AudioEngine {

    interface LevelListener {
        /** Level puncak dBFS (-60..0) per kanal. */
        fun onLevels(leftDb: Float, rightDb: Float)
    }

    /** Penerima PCM 16-bit interleaved; ptsNs memakai jam System.nanoTime(). */
    fun interface PcmSink {
        fun onPcm(data: ShortArray, count: Int, ptsNs: Long)
    }

    val sampleRate = 48_000
    var channels = 2
        private set

    @Volatile var gainDb = 0
    @Volatile var sink: PcmSink? = null
    @Volatile var levelListener: LevelListener? = null

    private var record: AudioRecord? = null
    private var thread: Thread? = null
    @Volatile private var running = false
    private val main = Handler(Looper.getMainLooper())

    val isRunning: Boolean get() = running

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (running) return true
        val rec = create(MediaRecorder.AudioSource.CAMCORDER, AudioFormat.CHANNEL_IN_STEREO)
            ?: create(MediaRecorder.AudioSource.MIC, AudioFormat.CHANNEL_IN_STEREO)
            ?: create(MediaRecorder.AudioSource.MIC, AudioFormat.CHANNEL_IN_MONO)
            ?: return false
        record = rec
        channels = rec.channelCount
        try {
            rec.startRecording()
        } catch (e: Exception) {
            rec.release(); record = null; return false
        }
        running = true
        thread = Thread({ loop(rec) }, "audio").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
        return true
    }

    @SuppressLint("MissingPermission")
    private fun create(source: Int, mask: Int): AudioRecord? {
        return try {
            val min = AudioRecord.getMinBufferSize(sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) return null
            val r = AudioRecord(source, sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT, max(min * 4, 16384))
            if (r.state != AudioRecord.STATE_INITIALIZED) {
                r.release(); null
            } else r
        } catch (e: Exception) {
            null
        }
    }

    private fun loop(rec: AudioRecord) {
        val ch = rec.channelCount
        val frames = sampleRate / 100 // 10 ms
        val buf = ShortArray(frames * ch)
        var anchorNs = -1L
        var framesTotal = 0L
        var peakL = 0
        var peakR = 0
        var lastPost = 0L
        while (running) {
            val n = rec.read(buf, 0, buf.size)
            if (n <= 0) {
                if (n < 0) Thread.sleep(5)
                continue
            }
            val nFrames = n / ch
            if (anchorNs < 0) {
                anchorNs = System.nanoTime() - nFrames * 1_000_000_000L / sampleRate
            }
            val pts = anchorNs + framesTotal * 1_000_000_000L / sampleRate
            framesTotal += nFrames

            // Penguatan mic
            val g = gainDb
            if (g != 0) {
                val mul = Math.pow(10.0, g / 20.0).toFloat()
                for (i in 0 until n) {
                    buf[i] = (buf[i] * mul).toInt().coerceIn(-32768, 32767).toShort()
                }
            }

            // Puncak per kanal
            if (ch == 2) {
                var i = 0
                while (i + 1 < n) {
                    peakL = max(peakL, abs(buf[i].toInt()))
                    peakR = max(peakR, abs(buf[i + 1].toInt()))
                    i += 2
                }
            } else {
                for (i in 0 until n) peakL = max(peakL, abs(buf[i].toInt()))
                peakR = peakL
            }

            sink?.onPcm(buf, n, pts)

            val now = System.currentTimeMillis()
            if (now - lastPost >= 33) {
                lastPost = now
                val l = toDb(peakL)
                val r = toDb(peakR)
                peakL = 0; peakR = 0
                levelListener?.let { li -> main.post { li.onLevels(l, r) } }
            }
        }
    }

    private fun toDb(peak: Int): Float {
        if (peak <= 0) return -60f
        return (20f * log10(peak / 32768f)).coerceIn(-60f, 0f)
    }

    fun stop() {
        running = false
        thread?.join(500)
        thread = null
        try {
            record?.stop()
        } catch (e: Exception) {
        }
        record?.release()
        record = null
    }
}
