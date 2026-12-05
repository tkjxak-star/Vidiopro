package com.cinemapro.video.engine

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraConstrainedHighSpeedCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Range
import android.util.Size
import android.view.Surface
import kotlin.math.roundToInt

enum class FocusMode { CONTINUOUS, MANUAL, LOCKED }

/** Semua pengaturan yang dikirim ke kamera. Diubah lewat CameraController.apply(). */
data class ShotParams(
    val isoAuto: Boolean = true,
    val iso: Int = 100,
    val shutterAuto: Boolean = true,
    val exposureNs: Long = 20_833_333L,
    val evSteps: Int = 0,
    val aeLock: Boolean = false,
    val focusMode: FocusMode = FocusMode.CONTINUOUS,
    val focusDiopter: Float = 0f,
    /** Titik fokus/metering di koordinat tampilan (0..1, sudah termasuk crop). null = tengah. */
    val focusPoint: Pair<Float, Float>? = null,
    val awbMode: Int = CaptureRequest.CONTROL_AWB_MODE_AUTO,
    val awbLock: Boolean = false,
    /** true selama WB custom mengukur area tengah. */
    val awbMeasureCenter: Boolean = false,
    val torch: Boolean = false,
    /** Stabilisasi optik (lensa bergerak). */
    val ois: Boolean = true,
    /** Stabilisasi elektronik (crop digital). */
    val eis: Boolean = true,
    val zoom: Float = 1f,
    /** 0 = bawaan lensa. */
    val aperture: Float = 0f,
    val faceAf: Boolean = false,
)

data class LiveResult(
    val iso: Int?,
    val exposureNs: Long?,
    val focusDiopter: Float?,
    val afState: Int?,
    val aeState: Int?,
    val faces: Int = 0,
    /** Mode yang benar-benar dijalankan HP (dari CaptureResult). */
    val oisOn: Boolean? = null,
    val eisOn: Boolean? = null,
)

/** Kamera Camera2: sesi normal atau sesi high-speed (120/240 fps). */
class CameraController(private val context: Context) {

    interface Listener {
        fun onCameraReady()
        fun onCameraError(message: String)
        fun onLiveResult(result: LiveResult)
        fun onAfLocked(diopter: Float?)
    }

    private val thread = HandlerThread("camera").apply { start() }
    private val handler = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var caps: CameraCaps? = null
    private var surface: Surface? = null
    private var fps = 30
    private var highSpeed = false
    private var listener: Listener? = null
    private var params = ShotParams()
    private var generation = 0

    /** Rotasi layar (0/90/180/270) + putar 180 dari menu; dipakai untuk peta sentuh. */
    @Volatile var displayRotation = 0
    @Volatile var extraRotation = 0

    @Volatile private var lastIso: Int? = null
    @Volatile private var lastExposure: Long? = null
    @Volatile private var lastFocus: Float? = null
    private var afLockPending = false
    @Volatile private var faceRegion: MeteringRectangle? = null
    private var lastFaceSubmit = 0L
    private var resultCounter = 0

    @SuppressLint("MissingPermission")
    fun open(
        caps: CameraCaps,
        size: Size,
        fps: Int,
        highSpeed: Boolean,
        target: Surface,
        initial: ShotParams,
        listener: Listener,
    ) {
        handler.post {
            closeInternal()
            val gen = ++generation
            this.caps = caps
            this.surface = target
            this.fps = fps
            this.highSpeed = highSpeed
            this.listener = listener
            this.params = initial
            val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            try {
                manager.openCamera(caps.lens.id, object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        if (gen != generation) {
                            camera.close(); return
                        }
                        device = camera
                        createSession(camera, gen)
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                        if (device == camera) device = null
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        camera.close()
                        if (device == camera) device = null
                        if (gen == generation) post { it.onCameraError("Kamera error ($error)") }
                    }
                }, handler)
            } catch (e: Exception) {
                post { it.onCameraError("Tidak bisa membuka kamera: ${e.message}") }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun createSession(camera: CameraDevice, gen: Int) {
        val s = surface ?: return
        val cb = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(sess: CameraCaptureSession) {
                if (gen != generation) {
                    sess.close(); return
                }
                session = sess
                submit()
                post { it.onCameraReady() }
            }

            override fun onConfigureFailed(sess: CameraCaptureSession) {
                post { it.onCameraError("Konfigurasi kamera gagal (${fps} fps)") }
            }
        }
        try {
            if (highSpeed) {
                camera.createConstrainedHighSpeedCaptureSession(listOf(s), cb, handler)
            } else {
                camera.createCaptureSession(listOf(s), cb, handler)
            }
        } catch (e: Exception) {
            post { it.onCameraError("Sesi kamera gagal: ${e.message}") }
        }
    }

    fun apply(p: ShotParams) {
        handler.post {
            val focusChanged = p.focusPoint != params.focusPoint
            params = p
            if (p.focusMode == FocusMode.LOCKED && focusChanged) afLockPending = true
            submit()
        }
    }

    /** Ketuk untuk fokus: AF sekali di titik itu, lalu kunci. */
    fun focusLockAt(x: Float, y: Float) {
        handler.post {
            params = params.copy(focusMode = FocusMode.LOCKED, focusPoint = x to y)
            afLockPending = true
            submit()
        }
    }

    private fun submit() {
        val dev = device ?: return
        val sess = session ?: return
        val c = caps ?: return
        val target = surface ?: return
        try {
            val b = dev.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
            b.addTarget(target)
            fill(b, c)
            if (highSpeed && sess is CameraConstrainedHighSpeedCaptureSession) {
                val list = sess.createHighSpeedRequestList(b.build())
                sess.setRepeatingBurst(list, captureCb, handler)
            } else {
                sess.setRepeatingRequest(b.build(), captureCb, handler)
            }
            if (afLockPending && params.focusMode == FocusMode.LOCKED && !highSpeed) {
                afLockPending = false
                b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
                sess.capture(b.build(), null, handler)
                b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
                sess.capture(b.build(), null, handler)
                waitingLock = true
                lockDeadline = System.currentTimeMillis() + 2500
            }
        } catch (e: CameraAccessException) {
            // kamera sedang ditutup
        } catch (e: IllegalStateException) {
            // sesi sudah ditutup
        } catch (e: IllegalArgumentException) {
            post { it.onCameraError("Pengaturan ditolak kamera: ${e.message}") }
        }
    }

    @Volatile private var waitingLock = false
    private var lockDeadline = 0L

    private fun fill(b: CaptureRequest.Builder, c: CameraCaps) {
        val p = params
        b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)

        // --- Eksposur
        val manual = c.manualSensor && !highSpeed && (!p.isoAuto || !p.shutterAuto)
        if (manual) {
            val isoR = c.isoRange!!
            val expR = c.exposureRange!!
            val frame = 1_000_000_000L / fps
            val iso = (if (p.isoAuto) lastIso ?: 200 else p.iso).coerceIn(isoR.lower, isoR.upper)
            val exp = (if (p.shutterAuto) lastExposure ?: (frame / 2) else p.exposureNs)
                .coerceIn(expR.lower, minOf(expR.upper, frame))
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            b.set(CaptureRequest.SENSOR_SENSITIVITY, iso)
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, exp)
            b.set(CaptureRequest.SENSOR_FRAME_DURATION, frame)
        } else {
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, if (highSpeed) Range(fps, fps) else c.aeRangeFor(fps))
            val ev = p.evSteps.coerceIn(c.evRange.lower, c.evRange.upper)
            b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, ev)
            b.set(CaptureRequest.CONTROL_AE_LOCK, p.aeLock)
        }
        b.set(
            CaptureRequest.CONTROL_AE_ANTIBANDING_MODE,
            CameraMetadata.CONTROL_AE_ANTIBANDING_MODE_AUTO
        )

        // --- Lampu
        if (c.hasFlash && !highSpeed) {
            b.set(
                CaptureRequest.FLASH_MODE,
                if (p.torch) CameraMetadata.FLASH_MODE_TORCH else CameraMetadata.FLASH_MODE_OFF
            )
        }

        // --- Zoom (dihitung dulu karena region bergantung pada crop)
        val crop: Rect = applyZoom(b, c, p.zoom)

        // --- Region fokus / metering
        val region = p.focusPoint?.let { (x, y) -> meteringAt(x, y, c, crop) }
            ?: (if (p.faceAf && p.focusMode == FocusMode.CONTINUOUS) faceRegion else null)
        if (p.faceAf && c.faceDetectMode != 0) {
            b.set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, c.faceDetectMode)
        }
        if (p.aperture > 0f && c.apertures.size > 1) b.set(CaptureRequest.LENS_APERTURE, p.aperture)

        // --- Fokus
        val canFocus = c.minFocusDiopter > 0f
        when {
            !canFocus -> b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            p.focusMode == FocusMode.MANUAL && !highSpeed -> {
                b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
                b.set(CaptureRequest.LENS_FOCUS_DISTANCE, p.focusDiopter.coerceIn(0f, c.minFocusDiopter))
            }
            p.focusMode == FocusMode.LOCKED && !highSpeed -> {
                b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
                if (region != null && c.maxAfRegions > 0) b.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(region))
            }
            else -> {
                b.set(
                    CaptureRequest.CONTROL_AF_MODE,
                    CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                )
                if (region != null && c.maxAfRegions > 0) b.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(region))
            }
        }
        if (region != null && c.maxAeRegions > 0 && !manual) {
            b.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(region))
        }

        // --- White balance
        val awb = if (c.awbModes.contains(p.awbMode)) p.awbMode else CaptureRequest.CONTROL_AWB_MODE_AUTO
        if (p.awbMeasureCenter) {
            b.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
            b.set(CaptureRequest.CONTROL_AWB_LOCK, false)
            if (c.maxAwbRegions > 0) {
                meteringAt(0.5f, 0.5f, c, crop, 0.2f)?.let {
                    b.set(CaptureRequest.CONTROL_AWB_REGIONS, arrayOf(it))
                }
            }
        } else {
            b.set(CaptureRequest.CONTROL_AWB_MODE, awb)
            b.set(CaptureRequest.CONTROL_AWB_LOCK, p.awbLock)
        }

        // --- Stabiliser
        if (!highSpeed) {
            b.set(
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                when {
                    !p.eis -> CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF
                    // paling kuat & berlaku untuk stream preview (= stream rekaman kita)
                    c.previewStabAvailable -> 2 /* PREVIEW_STABILIZATION */
                    c.eisAvailable -> CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON
                    else -> CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF
                }
            )
        }
        if (c.oisAvailable) {
            b.set(
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                if (p.ois) CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON
                else CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF
            )
        }
    }

    /** Mengatur zoom dan mengembalikan persegi koordinat yang dipakai region. */
    private fun applyZoom(b: CaptureRequest.Builder, c: CameraCaps, zoom: Float): Rect {
        val a = c.activeArray
        val full = Rect(0, 0, a.width(), a.height())
        if (Build.VERSION.SDK_INT >= 30 && c.zoomRatioRange != null) {
            val z = zoom.coerceIn(c.minZoom, c.maxZoom)
            b.set(CaptureRequest.CONTROL_ZOOM_RATIO, z)
            return full // region relatif terhadap bidang pandang yang sudah di-zoom
        }
        val z = zoom.coerceIn(1f, maxOf(1f, c.maxDigitalZoom))
        if (z <= 1.001f) return full
        val w = (a.width() / z).roundToInt()
        val h = (a.height() / z).roundToInt()
        val l = (a.width() - w) / 2
        val t = (a.height() - h) / 2
        val r = Rect(l, t, l + w, t + h)
        b.set(CaptureRequest.SCALER_CROP_REGION, r)
        return r
    }

    /**
     * Peta titik tampilan (0..1, x kanan, y bawah) ke koordinat sensor.
     * rotCW(x, y) = (1 - y, x).
     */
    private fun meteringAt(x: Float, y: Float, c: CameraCaps, crop: Rect, size: Float = 0.12f): MeteringRectangle? {
        var px = x.coerceIn(0f, 1f)
        var py = y.coerceIn(0f, 1f)
        if (c.lens.front) px = 1f - px
        val dispSteps = (((displayRotation + extraRotation) % 360) / 90)
        repeat(dispSteps) {
            val nx = 1f - py; val ny = px; px = nx; py = ny
        }
        val sensorSteps = (4 - (c.sensorOrientation / 90)) % 4
        repeat(sensorSteps) {
            val nx = 1f - py; val ny = px; px = nx; py = ny
        }
        val half = (size * minOf(crop.width(), crop.height()) / 2f).roundToInt().coerceAtLeast(10)
        val cx = crop.left + (px * crop.width()).roundToInt()
        val cy = crop.top + (py * crop.height()).roundToInt()
        val l = (cx - half).coerceIn(crop.left, crop.right - 2 * half)
        val t = (cy - half).coerceIn(crop.top, crop.bottom - 2 * half)
        return MeteringRectangle(l, t, 2 * half, 2 * half, MeteringRectangle.METERING_WEIGHT_MAX - 1)
    }

    private val captureCb = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            val iso = result.get(CaptureResult.SENSOR_SENSITIVITY)
            val exp = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
            val focus = result.get(CaptureResult.LENS_FOCUS_DISTANCE)
            val af = result.get(CaptureResult.CONTROL_AF_STATE)
            val ae = result.get(CaptureResult.CONTROL_AE_STATE)
            if (params.isoAuto || params.shutterAuto) {
                if (params.isoAuto && iso != null) lastIso = iso
                if (params.shutterAuto && exp != null) lastExposure = exp
            }
            if (focus != null) lastFocus = focus
            var faceCount = 0
            if (params.faceAf) {
                val faces = result.get(CaptureResult.STATISTICS_FACES)
                faceCount = faces?.size ?: 0
                val best = faces?.maxByOrNull { it.bounds.width() * it.bounds.height() }
                val newRegion = best?.let {
                    MeteringRectangle(it.bounds, MeteringRectangle.METERING_WEIGHT_MAX - 1)
                }
                val now = System.currentTimeMillis()
                val changed = (newRegion == null) != (faceRegion == null) ||
                    (newRegion != null && faceRegion != null &&
                        kotlin.math.abs(newRegion.x - faceRegion!!.x) + kotlin.math.abs(newRegion.y - faceRegion!!.y) >
                        newRegion.width / 4)
                if (changed && now - lastFaceSubmit > 400) {
                    faceRegion = newRegion
                    lastFaceSubmit = now
                    if (params.focusMode == FocusMode.CONTINUOUS && params.focusPoint == null) submit()
                }
            } else faceRegion = null
            if (waitingLock) {
                val done = af == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED ||
                    af == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED
                if (done || System.currentTimeMillis() > lockDeadline) {
                    waitingLock = false
                    post { it.onAfLocked(focus) }
                }
            }
            // Laporan ke UI ~10x per detik saja
            if (++resultCounter % maxOf(1, fps / 10) == 0) {
                val ois = result.get(CaptureResult.LENS_OPTICAL_STABILIZATION_MODE)
                val eis = result.get(CaptureResult.CONTROL_VIDEO_STABILIZATION_MODE)
                val r = LiveResult(
                    iso, exp, focus, af, ae, faceCount,
                    oisOn = ois?.let { it == CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON },
                    eisOn = eis?.let { it != CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF },
                )
                post { it.onLiveResult(r) }
            }
        }
    }

    fun lastFocusDiopter(): Float? = lastFocus

    private fun post(block: (Listener) -> Unit) {
        val l = listener ?: return
        main.post { block(l) }
    }

    fun close() {
        handler.post {
            generation++
            closeInternal()
        }
    }

    /** Tutup dan tunggu sampai kamera benar-benar terlepas. */
    fun closeBlocking() {
        val latch = java.util.concurrent.CountDownLatch(1)
        handler.post {
            generation++
            closeInternal()
            latch.countDown()
        }
        latch.await(2, java.util.concurrent.TimeUnit.SECONDS)
    }

    private fun closeInternal() {
        try {
            session?.close()
        } catch (e: Exception) {
        }
        session = null
        try {
            device?.close()
        } catch (e: Exception) {
        }
        device = null
        waitingLock = false
    }

    fun release() {
        closeBlocking()
        thread.quitSafely()
    }
}
