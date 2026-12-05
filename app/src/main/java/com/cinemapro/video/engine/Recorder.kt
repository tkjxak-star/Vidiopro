package com.cinemapro.video.engine

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.view.Surface
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Konfigurasi satu klip. */
data class RecordConfig(
    val width: Int,
    val height: Int,
    val captureFps: Int,
    val projectFps: Float,
    val mime: String,
    val withAudio: Boolean,
    val folder: String,
    val fileName: String,
    val cameraRealtimeClock: Boolean,
)

/**
 * Encoder video (Surface) + AAC + MediaMuxer.
 * Video pts = (waktu kamera - T0) x skala slow motion.
 */
class Recorder(private val context: Context, val config: RecordConfig) {

    var inputSurface: Surface? = null
        private set
    var outputUri: Uri? = null
        private set
    var encodedWidth = config.width
        private set
    var encodedHeight = config.height
        private set

    private var video: MediaCodec? = null
    private var audio: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var pfd: ParcelFileDescriptor? = null
    private var filePath: String? = null

    private val lock = Object()
    private var videoTrack = -1
    private var audioTrack = -1
    private var muxerStarted = false
    private val pending = ArrayList<Triple<Int, ByteBuffer, MediaCodec.BufferInfo>>()

    private var videoThread: Thread? = null
    @Volatile private var running = false
    @Volatile private var videoEos = false

    private var t0 = 0L
    private val clockOffset: Long =
        if (config.cameraRealtimeClock) SystemClock.elapsedRealtimeNanos() - System.nanoTime() else 0L
    /** > 1 berarti slow motion. */
    val slowFactor: Float =
        if (config.captureFps > config.projectFps * 1.5f) config.captureFps / config.projectFps else 1f
    private val useAudio = config.withAudio && slowFactor == 1f
    @Volatile var lastVideoPtsNs = 0L
        private set
    private var lastAudioPtsUs = -1L

    // ------------------------------------------------------------ setup

    fun prepare(audioSampleRate: Int, audioChannels: Int) {
        val outFps = if (slowFactor > 1f) config.projectFps.toInt().coerceAtLeast(1) else config.captureFps
        val bitrate = bitrateFor(config.width, config.height, outFps, config.mime)
        val vf = MediaFormat.createVideoFormat(config.mime, config.width, config.height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, outFps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        var v = MediaCodec.createEncoderByType(config.mime)
        try {
            if (config.captureFps > 60 && Build.VERSION.SDK_INT >= 23) {
                vf.setInteger(MediaFormat.KEY_OPERATING_RATE, config.captureFps)
                vf.setInteger(MediaFormat.KEY_PRIORITY, 0)
            }
            v.configure(vf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        } catch (e: Exception) {
            v.release()
            v = MediaCodec.createEncoderByType(config.mime)
            vf.removeKeySafe(MediaFormat.KEY_OPERATING_RATE)
            vf.removeKeySafe(MediaFormat.KEY_PRIORITY)
            try {
                v.configure(vf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            } catch (e2: Exception) {
                // Encoder menolak ukuran bukan kelipatan 16 (mis. 1080): pakai 1088
                v.release()
                v = MediaCodec.createEncoderByType(config.mime)
                encodedWidth = (config.width + 15) / 16 * 16
                encodedHeight = (config.height + 15) / 16 * 16
                vf.setInteger(MediaFormat.KEY_WIDTH, encodedWidth)
                vf.setInteger(MediaFormat.KEY_HEIGHT, encodedHeight)
                v.configure(vf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }
        }
        inputSurface = v.createInputSurface()
        video = v

        if (useAudio) {
            val af = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, audioSampleRate, audioChannels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, if (audioChannels == 2) 256_000 else 128_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
            }
            val a = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            a.configure(af, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            audio = a
        }

        muxer = createMuxer()
    }

    private fun MediaFormat.removeKeySafe(key: String) {
        if (Build.VERSION.SDK_INT >= 29) {
            removeKey(key)
        } else if (containsKey(key)) {
            setInteger(key, 0)
        }
    }

    private fun createMuxer(): MediaMuxer {
        val name = config.fileName + ".mp4"
        val relative = Environment.DIRECTORY_MOVIES + "/CinemaVideoPro/" + config.folder
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, relative)
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values
            ) ?: throw IllegalStateException("Tidak bisa membuat file video")
            outputUri = uri
            val fd = context.contentResolver.openFileDescriptor(uri, "rw")
                ?: throw IllegalStateException("Tidak bisa membuka file video")
            pfd = fd
            return MediaMuxer(fd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        }
        @Suppress("DEPRECATION")
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "CinemaVideoPro/" + config.folder)
        dir.mkdirs()
        val file = File(dir, name)
        filePath = file.absolutePath
        return MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    }

    fun start() {
        t0 = System.nanoTime()
        running = true
        video?.start()
        audio?.start()
        videoThread = Thread({ drainVideoLoop() }, "venc").apply { start() }
    }

    /**
     * Dipanggil oleh GlRenderer untuk setiap frame kamera.
     * Mengembalikan pts (ns) atau null untuk membuang frame.
     */
    fun ptsForCameraTimestamp(cameraTsNs: Long): Long? {
        if (!running) return null
        val mono = cameraTsNs - clockOffset
        val rel = mono - t0
        if (rel < 0) return null
        val pts = (rel * slowFactor).toLong()
        if (pts <= lastVideoPtsNs && lastVideoPtsNs != 0L) return null
        lastVideoPtsNs = pts
        return pts
    }

    /** PCM dari AudioEngine (thread audio). */
    fun onPcm(data: ShortArray, count: Int, ptsNs: Long) {
        val a = audio ?: return
        if (!running) return
        val rel = ptsNs - t0
        if (rel < 0) return
        var ptsUs = rel / 1000
        if (ptsUs <= lastAudioPtsUs) ptsUs = lastAudioPtsUs + 1
        lastAudioPtsUs = ptsUs
        try {
            val idx = a.dequeueInputBuffer(10_000)
            if (idx >= 0) {
                val buf = a.getInputBuffer(idx) ?: return
                buf.clear()
                val bytes = minOf(count * 2, buf.capacity())
                buf.order(ByteOrder.nativeOrder()).asShortBuffer().put(data, 0, bytes / 2)
                a.queueInputBuffer(idx, 0, bytes, ptsUs, 0)
            }
            drain(a, isVideo = false, endOfStream = false)
        } catch (e: Exception) {
            // encoder sudah ditutup
        }
    }

    private fun drainVideoLoop() {
        val v = video ?: return
        try {
            while (true) {
                val done = drain(v, isVideo = true, endOfStream = !running)
                if (done) break
                if (!running && !videoEos) {
                    // menunggu EOS
                }
            }
        } catch (e: Exception) {
            // encoder error
        }
    }

    /** @return true jika EOS diterima. */
    private fun drain(codec: MediaCodec, isVideo: Boolean, endOfStream: Boolean): Boolean {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val idx = codec.dequeueOutputBuffer(info, if (isVideo) 10_000 else 0)
            when {
                idx == MediaCodec.INFO_TRY_AGAIN_LATER -> return false
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> addTrack(codec.outputFormat, isVideo)
                idx >= 0 -> {
                    val buf = codec.getOutputBuffer(idx)
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (buf != null && info.size > 0) write(isVideo, buf, info)
                    codec.releaseOutputBuffer(idx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        if (isVideo) videoEos = true
                        return true
                    }
                }
            }
        }
    }

    private fun addTrack(format: MediaFormat, isVideo: Boolean) {
        synchronized(lock) {
            val m = muxer ?: return
            if (isVideo) videoTrack = m.addTrack(format) else audioTrack = m.addTrack(format)
            val ready = videoTrack >= 0 && (!useAudio || audioTrack >= 0)
            if (ready && !muxerStarted) {
                m.start()
                muxerStarted = true
                for ((track, b, i) in pending) {
                    m.writeSampleData(if (track == 0) videoTrack else audioTrack, b, i)
                }
                pending.clear()
            }
        }
    }

    private fun write(isVideo: Boolean, buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        synchronized(lock) {
            val m = muxer ?: return
            buf.position(info.offset)
            buf.limit(info.offset + info.size)
            if (!muxerStarted) {
                if (pending.size > 600) return
                val copy = ByteBuffer.allocateDirect(info.size)
                copy.put(buf)
                copy.flip()
                val ci = MediaCodec.BufferInfo()
                ci.set(0, info.size, info.presentationTimeUs, info.flags)
                pending += Triple(if (isVideo) 0 else 1, copy, ci)
                return
            }
            m.writeSampleData(if (isVideo) videoTrack else audioTrack, buf, info)
        }
    }

    /** Hentikan rekaman. Panggil setelah surface encoder dilepas dari renderer. */
    fun stop(): Boolean {
        running = false
        // audio EOS
        audio?.let { a ->
            try {
                val idx = a.dequeueInputBuffer(20_000)
                if (idx >= 0) {
                    a.queueInputBuffer(idx, 0, 0, maxOf(lastAudioPtsUs + 1, 0), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                }
                val end = System.currentTimeMillis() + 1000
                while (System.currentTimeMillis() < end) {
                    if (drain(a, isVideo = false, endOfStream = true)) break
                    Thread.sleep(5)
                }
            } catch (e: Exception) {
            }
        }
        try {
            video?.signalEndOfInputStream()
        } catch (e: Exception) {
        }
        videoThread?.join(2000)
        if (!videoEos) {
            // paksa keluar jika encoder tidak mengirim EOS
            videoThread?.interrupt()
        }

        var ok = false
        synchronized(lock) {
            try {
                if (muxerStarted) {
                    muxer?.stop()
                    ok = true
                }
            } catch (e: Exception) {
                ok = false
            }
            try {
                muxer?.release()
            } catch (e: Exception) {
            }
            muxer = null
        }
        try { video?.stop() } catch (e: Exception) {}
        try { video?.release() } catch (e: Exception) {}
        try { audio?.stop() } catch (e: Exception) {}
        try { audio?.release() } catch (e: Exception) {}
        inputSurface?.release()
        try { pfd?.close() } catch (e: Exception) {}

        finishFile(ok)
        return ok
    }

    private fun finishFile(ok: Boolean) {
        val uri = outputUri
        if (Build.VERSION.SDK_INT >= 29 && uri != null) {
            if (ok) {
                val values = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                context.contentResolver.update(uri, values, null, null)
            } else {
                context.contentResolver.delete(uri, null, null)
                outputUri = null
            }
            return
        }
        val path = filePath ?: return
        if (!ok) {
            File(path).delete()
            return
        }
        val latch = java.util.concurrent.CountDownLatch(1)
        MediaScannerConnection.scanFile(context, arrayOf(path), arrayOf("video/mp4")) { _, u ->
            outputUri = u ?: Uri.fromFile(File(path))
            latch.countDown()
        }
        latch.await(2, java.util.concurrent.TimeUnit.SECONDS)
        if (outputUri == null) outputUri = Uri.fromFile(File(path))
    }

    /** Lama rekaman (waktu putar) dalam ns. */
    fun durationNs(): Long = if (!running) 0L else ((System.nanoTime() - t0) * slowFactor).toLong()

    companion object {
        fun bitrateFor(w: Int, h: Int, fps: Int, mime: String): Int {
            val bpp = if (mime == MediaFormat.MIMETYPE_VIDEO_HEVC) 0.11 else 0.17
            val b = w.toDouble() * h * fps.coerceIn(24, 60) * bpp
            return b.toLong().coerceIn(4_000_000L, 120_000_000L).toInt()
        }
    }
}
