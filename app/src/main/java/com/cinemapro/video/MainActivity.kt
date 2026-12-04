package com.cinemapro.video

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CaptureRequest
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.provider.MediaStore
import android.util.Range
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExtendableBuilder
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.cinemapro.video.databinding.ActivityMainBinding
import com.cinemapro.video.ui.FnTile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity(), SensorEventListener {

    /** Parameter yang diatur lewat dial di panel kanan. */
    private enum class Fn { ISO, SHUTTER, FOCUS, EV, ZOOM, WB }

    /** Semua pengaturan pengguna. null = otomatis. */
    private class ProSettings {
        var quality: Quality = Quality.FHD
        var fps = 30
        var iso: Int? = null
        var shutterNs: Long? = null
        var awbMode = CaptureRequest.CONTROL_AWB_MODE_AUTO
        var focusDiopter: Float? = null
        var evIndex = 0
        var gridMode = 1
        var showLevel = true
        var showHistogram = true
        var torch = false
        var aeLock = false
        var awbLock = false
    }

    private lateinit var b: ActivityMainBinding
    private val s = ProSettings()

    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var caps: CameraCaps? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var selected: Fn = Fn.EV
    private var zoomRatio = 1f
    private var linearZoom = 0f
    private var lastVideo: Uri? = null

    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var sensorManager: SensorManager
    private var smoothTilt = 0f

    private val isoStops = listOf(
        50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000,
        1250, 1600, 2000, 2500, 3200, 4000, 5000, 6400, 12800
    )
    private val shutterDenoms =
        listOf(8000, 4000, 2000, 1000, 500, 250, 125, 100, 60, 50, 48, 30, 25, 24)

    private val statusTicker = object : Runnable {
        override fun run() {
            updateStatusBar()
            handler.postDelayed(this, 5000)
        }
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (has(Manifest.permission.CAMERA)) {
                b.txtMessage.visibility = View.GONE
                startCamera()
            } else {
                b.txtMessage.visibility = View.VISIBLE
            }
        }

    private val orientationListener by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN || recording != null) return
                val rotation = when (orientation) {
                    in 45 until 135 -> Surface.ROTATION_270
                    in 225 until 315 -> Surface.ROTATION_90
                    else -> return
                }
                videoCapture?.targetRotation = rotation
            }
        }
    }

    // ================================================================ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()
        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager

        setupUi()
        updateUi()

        val missing = requiredPermissions().filterNot { has(it) }
        if (missing.isEmpty()) startCamera() else permissionLauncher.launch(missing.toTypedArray())
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        val sensor = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        sensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        if (orientationListener.canDetectOrientation()) orientationListener.enable()
        handler.post(statusTicker)
        loadLatestThumbnail()
    }

    override fun onPause() {
        super.onPause()
        sensorManager.unregisterListener(this)
        orientationListener.disable()
        handler.removeCallbacks(statusTicker)
    }

    override fun onStop() {
        super.onStop()
        recording?.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        analysisExecutor.shutdown()
        ioExecutor.shutdown()
    }

    // ================================================================ permissions

    private fun requiredPermissions(): List<String> {
        val list = mutableListOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            list += Manifest.permission.WRITE_EXTERNAL_STORAGE
        }
        return list
    }

    private fun has(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    // ================================================================ UI setup

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun setupUi() {
        // Panel kiri
        b.btnMenu.setOnClickListener { showMenu() }
        b.btnQuality.setOnClickListener { pickQuality() }
        b.btnFps.setOnClickListener { pickFps() }
        b.btnLens.setOnClickListener { switchCamera() }
        b.imgThumb.setOnClickListener { openLastVideo() }

        // Panel kanan: tombol Fn yang memilih dial
        b.tileIso.setOnClickListener { select(Fn.ISO) }
        b.tileShutter.setOnClickListener { select(Fn.SHUTTER) }
        b.tileFocus.setOnClickListener { select(Fn.FOCUS) }
        b.tileEv.setOnClickListener { select(Fn.EV) }
        b.tileZoom.setOnClickListener { select(Fn.ZOOM) }
        b.tileWb.setOnClickListener { select(Fn.WB) }

        // Panel kanan: tombol Fn on/off
        b.tileGrid.setOnClickListener {
            s.gridMode = (s.gridMode + 1) % 3
            updateUi()
        }
        b.tileLevel.setOnClickListener {
            s.showLevel = !s.showLevel
            updateUi()
        }
        b.tileHist.setOnClickListener {
            if (recording != null) return@setOnClickListener
            s.showHistogram = !s.showHistogram
            bindCamera()
        }
        b.tileTorch.setOnClickListener {
            if (caps?.hasFlash != true) return@setOnClickListener
            s.torch = !s.torch
            camera?.cameraControl?.enableTorch(s.torch)
            updateUi()
        }

        b.btnAeLock.setOnClickListener {
            s.aeLock = !s.aeLock
            applyCameraSettings()
            updateUi()
        }
        b.btnAwbLock.setOnClickListener {
            s.awbLock = !s.awbLock
            applyCameraSettings()
            updateUi()
        }

        // Dial
        b.btnAuto.setOnClickListener { setSelectedAuto() }
        b.btnMinus.setOnClickListener { stepDial(-1) }
        b.btnPlus.setOnClickListener { stepDial(+1) }
        b.seekDial.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) onDialValue(progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {}
            override fun onStopTrackingTouch(seekBar: SeekBar) {}
        })

        b.btnRecord.setOnClickListener { toggleRecording() }
        b.txtMessage.setOnClickListener {
            permissionLauncher.launch(requiredPermissions().toTypedArray())
        }
        setupGestures()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupGestures() {
        val scale = ScaleGestureDetector(this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val cam = camera ?: return false
                    cam.cameraControl.setZoomRatio(zoomRatio * detector.scaleFactor)
                    return true
                }
            })

        b.previewView.setOnTouchListener { view, event ->
            scale.onTouchEvent(event)
            if (event.action == MotionEvent.ACTION_UP && !scale.isInProgress &&
                event.eventTime - event.downTime < 250
            ) {
                tapToFocus(event.x, event.y)
                view.performClick()
            }
            true
        }
    }

    private fun tapToFocus(x: Float, y: Float) {
        val cam = camera ?: return
        if (s.focusDiopter != null) return // fokus manual aktif
        val point = b.previewView.meteringPointFactory.createPoint(x, y)
        val flags = if (isManualExposure() || s.aeLock) FocusMeteringAction.FLAG_AF
        else FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
        val action = FocusMeteringAction.Builder(point, flags)
            .setAutoCancelDuration(5, TimeUnit.SECONDS)
            .build()
        cam.cameraControl.startFocusAndMetering(action)
    }

    // ================================================================ menu (panel kiri)

    private fun showMenu() {
        val items = arrayOf("Resolusi", "Frame rate", "Reset semua ke AUTO", "Tentang aplikasi")
        AlertDialog.Builder(this)
            .setTitle("Menu")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> pickQuality()
                    1 -> pickFps()
                    2 -> resetAll()
                    3 -> AlertDialog.Builder(this)
                        .setTitle(getString(R.string.app_name))
                        .setMessage(
                            "Versi ${appVersion()}\n" +
                                "Kamera video manual untuk semua HP Android 7.0+."
                        )
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
            .show()
    }

    private fun pickQuality() {
        if (recording != null) return
        val list = caps?.qualities ?: return
        if (list.isEmpty()) return
        val labels = list.map { qualityLabel(it) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Resolusi")
            .setSingleChoiceItems(labels, list.indexOf(s.quality)) { d, which ->
                s.quality = list[which]
                d.dismiss()
                bindCamera()
            }
            .show()
    }

    private fun pickFps() {
        if (recording != null) return
        val list = caps?.fpsOptions ?: return
        if (list.isEmpty()) {
            toast("HP ini tidak mendukung pilihan FPS tetap")
            return
        }
        val labels = list.map { "$it fps" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Frame rate")
            .setSingleChoiceItems(labels, list.indexOf(s.fps)) { d, which ->
                s.fps = list[which]
                // Shutter tidak boleh lebih lambat dari 1 frame
                s.shutterNs?.let { if (it > 1_000_000_000L / s.fps) s.shutterNs = null }
                d.dismiss()
                bindCamera()
            }
            .show()
    }

    private fun resetAll() {
        s.iso = null
        s.shutterNs = null
        s.focusDiopter = null
        s.evIndex = 0
        s.awbMode = CaptureRequest.CONTROL_AWB_MODE_AUTO
        s.aeLock = false
        s.awbLock = false
        camera?.cameraControl?.setLinearZoom(0f)
        camera?.cameraControl?.cancelFocusAndMetering()
        applyCameraSettings()
        configureDial()
        updateUi()
    }

    // ================================================================ camera

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            provider = future.get()
            bindCamera()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCamera() {
        val p = provider ?: return
        var selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
        var info = selector.filter(p.availableCameraInfos).firstOrNull()
        if (info == null && lensFacing == CameraSelector.LENS_FACING_FRONT) {
            toast("Kamera depan tidak tersedia")
            lensFacing = CameraSelector.LENS_FACING_BACK
            selector = CameraSelector.DEFAULT_BACK_CAMERA
            info = selector.filter(p.availableCameraInfos).firstOrNull()
        }
        if (info == null) {
            // HP tanpa kamera belakang (mis. tablet): pakai kamera apa saja
            info = p.availableCameraInfos.firstOrNull()
            if (info == null) {
                toast("Kamera tidak ditemukan")
                return
            }
            selector = info.cameraSelector
        }

        val c = CameraCaps(info)
        caps = c
        if (c.qualities.isNotEmpty() && s.quality !in c.qualities) {
            s.quality = if (Quality.FHD in c.qualities) Quality.FHD else c.qualities.first()
        }
        if (c.fpsOptions.isNotEmpty() && s.fps !in c.fpsOptions) {
            s.fps = if (30 in c.fpsOptions) 30 else c.fpsOptions.first()
        }

        val ratio = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
            .build()
        val previewBuilder = Preview.Builder().setResolutionSelector(ratio)
        applyFps(previewBuilder)
        val preview = previewBuilder.build()
        preview.setSurfaceProvider(b.previewView.surfaceProvider)

        val recorder = Recorder.Builder()
            .setQualitySelector(
                QualitySelector.from(s.quality, FallbackStrategy.lowerQualityOrHigherThan(s.quality))
            )
            .build()
        val videoBuilder = VideoCapture.Builder(recorder)
        applyFps(videoBuilder)
        val vc = videoBuilder.build()
        vc.targetRotation = b.previewView.display?.rotation ?: Surface.ROTATION_90
        videoCapture = vc

        val analysis = if (s.showHistogram) {
            ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also { a ->
                    a.setAnalyzer(analysisExecutor, LumaAnalyzer { hist ->
                        b.histogram.post { b.histogram.setData(hist) }
                    })
                }
        } else null

        p.unbindAll()
        camera = try {
            if (analysis != null) p.bindToLifecycle(this, selector, preview, vc, analysis)
            else p.bindToLifecycle(this, selector, preview, vc)
        } catch (e: Exception) {
            // Sebagian HP tidak sanggup 3 stream sekaligus: matikan histogram dan coba lagi
            try {
                p.unbindAll()
                s.showHistogram = false
                p.bindToLifecycle(this, selector, preview, vc)
            } catch (e2: Exception) {
                toast("Gagal membuka kamera: ${e2.message}")
                null
            }
        }

        camera?.let { cam ->
            cam.cameraControl.enableTorch(s.torch && c.hasFlash)
            cam.cameraInfo.zoomState.removeObservers(this)
            cam.cameraInfo.zoomState.observe(this) { z ->
                zoomRatio = z.zoomRatio
                linearZoom = z.linearZoom
                b.tileZoom.set("ZOOM", String.format(Locale.US, "%.1fx", zoomRatio))
                if (selected == Fn.ZOOM) {
                    b.txtDialValue.text = String.format(Locale.US, "%.1fx", zoomRatio)
                    b.seekDial.progress = (linearZoom * 100).roundToInt()
                }
            }
        }
        if (!isSupported(selected)) selected = if (c.manualSensor) Fn.ISO else Fn.ZOOM
        applyCameraSettings()
        configureDial()
        updateUi()
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun <T> applyFps(builder: ExtendableBuilder<T>) {
        if (caps?.fpsOptions?.contains(s.fps) == true) {
            Camera2Interop.Extender(builder).setCaptureRequestOption(
                CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(s.fps, s.fps)
            )
        }
    }

    /** Menerapkan ISO, shutter, WB, fokus, EV dan kunci AE/AWB tanpa restart kamera. */
    @OptIn(ExperimentalCamera2Interop::class)
    private fun applyCameraSettings() {
        val cam = camera ?: return
        val c = caps ?: return
        val options = CaptureRequestOptions.Builder()

        if (c.fpsOptions.contains(s.fps)) {
            options.setCaptureRequestOption(
                CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(s.fps, s.fps)
            )
        }
        if (isManualExposure()) {
            options.setCaptureRequestOption(
                CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF
            )
            options.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, effectiveIso())
            options.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, effectiveShutter())
            options.setCaptureRequestOption(
                CaptureRequest.SENSOR_FRAME_DURATION, 1_000_000_000L / s.fps
            )
        } else if (s.aeLock) {
            options.setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, true)
        }

        options.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, s.awbMode)
        if (s.awbLock) options.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, true)

        val focus = s.focusDiopter
        if (focus != null && c.minFocusDiopter > 0f) {
            options.setCaptureRequestOption(
                CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF
            )
            options.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, focus)
        }

        Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(options.build())
        if (!isManualExposure() && c.evRange.upper > c.evRange.lower) {
            cam.cameraControl.setExposureCompensationIndex(s.evIndex)
        }
    }

    private fun switchCamera() {
        if (recording != null) return
        lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK)
            CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
        // Rentang ISO/shutter berbeda per kamera, jadi kembali ke otomatis
        s.iso = null
        s.shutterNs = null
        s.focusDiopter = null
        s.evIndex = 0
        s.awbMode = CaptureRequest.CONTROL_AWB_MODE_AUTO
        s.torch = false
        s.aeLock = false
        s.awbLock = false
        bindCamera()
    }

    // ================================================================ manual values

    private fun isManualExposure(): Boolean =
        caps?.manualSensor == true && (s.iso != null || s.shutterNs != null)

    private fun effectiveIso(): Int {
        val range = caps?.isoRange ?: return 400
        return range.clamp(s.iso ?: 400)
    }

    /** Default shutter mengikuti aturan 180°: 1 / (2 × fps). */
    private fun effectiveShutter(): Long {
        val default = 1_000_000_000L / (2 * s.fps)
        val range = caps?.exposureRange ?: return default
        return range.clamp(s.shutterNs ?: default)
    }

    private fun isoOptions(): List<Int> {
        val range = caps?.isoRange ?: return emptyList()
        return isoStops.filter { range.contains(it) }
    }

    private fun shutterOptions(): List<Long> {
        val range = caps?.exposureRange ?: return emptyList()
        return shutterDenoms.filter { it >= s.fps }
            .map { 1_000_000_000L / it }
            .filter { range.contains(it) }
    }

    private fun isSupported(fn: Fn): Boolean {
        val c = caps ?: return false
        return when (fn) {
            Fn.ISO, Fn.SHUTTER -> c.manualSensor
            Fn.FOCUS -> c.minFocusDiopter > 0f
            Fn.EV -> c.evRange.upper > c.evRange.lower
            Fn.ZOOM -> true
            Fn.WB -> c.awbModes.size > 1
        }
    }

    private fun select(fn: Fn) {
        if (!isSupported(fn)) {
            toast("Tidak didukung oleh kamera ini")
            return
        }
        selected = fn
        configureDial()
        updateUi()
    }

    /** Mengatur rentang dan posisi slider sesuai parameter yang dipilih. */
    private fun configureDial() {
        val c = caps ?: return
        val (max, pos) = when (selected) {
            Fn.ISO -> {
                val o = isoOptions()
                val target = effectiveIso()
                (o.size - 1) to (o.indices.minByOrNull { abs(o[it] - target) } ?: 0)
            }
            Fn.SHUTTER -> {
                val o = shutterOptions()
                val target = effectiveShutter()
                (o.size - 1) to (o.indices.minByOrNull { abs(o[it] - target) } ?: 0)
            }
            Fn.WB -> (c.awbModes.size - 1) to c.awbModes.indexOf(s.awbMode).coerceAtLeast(0)
            Fn.FOCUS -> {
                val d = s.focusDiopter ?: 0f
                100 to (d / c.minFocusDiopter * 100f).roundToInt()
            }
            Fn.EV -> (c.evRange.upper - c.evRange.lower) to (s.evIndex - c.evRange.lower)
            Fn.ZOOM -> 100 to (linearZoom * 100).roundToInt()
        }
        val safeMax = max.coerceAtLeast(0)
        b.seekDial.max = safeMax
        b.seekDial.progress = pos.coerceIn(0, safeMax)
    }

    private fun stepDial(delta: Int) {
        val next = (b.seekDial.progress + delta).coerceIn(0, b.seekDial.max)
        b.seekDial.progress = next
        onDialValue(next)
    }

    private fun onDialValue(progress: Int) {
        val c = caps ?: return
        when (selected) {
            Fn.ISO -> isoOptions().getOrNull(progress)?.let { s.iso = it }
            Fn.SHUTTER -> shutterOptions().getOrNull(progress)?.let { s.shutterNs = it }
            Fn.WB -> c.awbModes.getOrNull(progress)?.let { s.awbMode = it }
            Fn.FOCUS -> s.focusDiopter = c.minFocusDiopter * progress / 100f
            Fn.EV -> s.evIndex = c.evRange.lower + progress
            Fn.ZOOM -> {
                camera?.cameraControl?.setLinearZoom(progress / 100f)
                return
            }
        }
        applyCameraSettings()
        updateUi()
    }

    private fun setSelectedAuto() {
        when (selected) {
            Fn.ISO, Fn.SHUTTER -> {
                s.iso = null
                s.shutterNs = null
            }
            Fn.WB -> s.awbMode = CaptureRequest.CONTROL_AWB_MODE_AUTO
            Fn.FOCUS -> s.focusDiopter = null
            Fn.EV -> s.evIndex = 0
            Fn.ZOOM -> camera?.cameraControl?.setLinearZoom(0f)
        }
        camera?.cameraControl?.cancelFocusAndMetering()
        applyCameraSettings()
        configureDial()
        updateUi()
    }

    // ================================================================ recording

    @SuppressLint("MissingPermission")
    private fun toggleRecording() {
        val vc = videoCapture ?: return
        recording?.let {
            it.stop()
            return
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            !has(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        ) {
            permissionLauncher.launch(requiredPermissions().toTypedArray())
            return
        }

        val name = "CVP_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/CinemaVideoPro")
            }
        }
        val output = MediaStoreOutputOptions.Builder(
            contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        ).setContentValues(values).build()

        var pending = vc.output.prepareRecording(this, output)
        if (has(Manifest.permission.RECORD_AUDIO)) pending = pending.withAudioEnabled()

        recording = pending.start(ContextCompat.getMainExecutor(this)) { event ->
            when (event) {
                is VideoRecordEvent.Start -> updateUi()
                is VideoRecordEvent.Status -> {
                    val sec = TimeUnit.NANOSECONDS.toSeconds(event.recordingStats.recordedDurationNanos)
                    b.txtRecTime.text = String.format(
                        Locale.US, "%02d:%02d:%02d", sec / 3600, (sec % 3600) / 60, sec % 60
                    )
                }
                is VideoRecordEvent.Finalize -> {
                    recording = null
                    if (event.hasError()) {
                        toast("Rekaman gagal (kode ${event.error})")
                    } else {
                        toast("Tersimpan di Movies/CinemaVideoPro")
                        showThumbnail(event.outputResults.outputUri)
                    }
                    updateUi()
                    updateStatusBar()
                }
            }
        }
        updateUi()
    }

    // ================================================================ thumbnail klip terakhir

    private fun loadLatestThumbnail() {
        ioExecutor.execute {
            val uri = try {
                contentResolver.query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Video.Media._ID),
                    "${MediaStore.Video.Media.DISPLAY_NAME} LIKE ?",
                    arrayOf("CVP_%"),
                    "${MediaStore.Video.Media.DATE_ADDED} DESC"
                )?.use { cursor ->
                    if (cursor.moveToFirst()) ContentUris.withAppendedId(
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cursor.getLong(0)
                    ) else null
                }
            } catch (e: Exception) {
                null
            }
            if (uri != null) showThumbnail(uri)
        }
    }

    private fun showThumbnail(uri: Uri) {
        if (uri == Uri.EMPTY) return
        lastVideo = uri
        ioExecutor.execute {
            val bitmap: Bitmap? = try {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(this, uri)
                    retriever.getFrameAtTime(0)
                } finally {
                    retriever.release()
                }
            } catch (e: Exception) {
                null
            }
            if (bitmap != null) b.imgThumb.post { b.imgThumb.setImageBitmap(bitmap) }
        }
    }

    private fun openLastVideo() {
        val uri = lastVideo ?: run {
            toast("Belum ada klip")
            return
        }
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "video/*")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (e: ActivityNotFoundException) {
            toast("Tidak ada aplikasi pemutar video")
        }
    }

    // ================================================================ level sensor

    override fun onSensorChanged(event: SensorEvent) {
        val rotationDeg = when (displayRotation()) {
            Surface.ROTATION_90 -> 90f
            Surface.ROTATION_180 -> 180f
            Surface.ROTATION_270 -> 270f
            else -> 0f
        }
        var tilt = Math.toDegrees(
            atan2(event.values[0].toDouble(), event.values[1].toDouble())
        ).toFloat() - rotationDeg
        while (tilt > 180f) tilt -= 360f
        while (tilt < -180f) tilt += 360f
        smoothTilt += 0.15f * (tilt - smoothTilt)
        if (s.showLevel) b.levelView.setTilt(smoothTilt)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    @Suppress("DEPRECATION")
    private fun displayRotation(): Int = windowManager.defaultDisplay.rotation

    // ================================================================ status bar

    private fun updateStatusBar() {
        val rec = recording != null
        b.stStatus.text = if (rec) "● REC" else "STBY"
        b.stStatus.setTextColor(
            ContextCompat.getColor(this, if (rec) R.color.rec_red else R.color.white)
        )
        b.stFormat.text = "${qualityLabel(s.quality)} ${s.fps}"

        // Perkiraan sisa waktu rekam dari ruang penyimpanan dan bitrate
        b.stRemain.text = try {
            val path = getExternalFilesDir(null)?.path ?: filesDir.path
            val free = StatFs(path).availableBytes
            val mbps = when (s.quality) {
                Quality.UHD -> 48.0
                Quality.FHD -> 16.0
                Quality.HD -> 10.0
                else -> 4.0
            } * (s.fps / 30.0).coerceAtLeast(1.0)
            val minutes = free / (mbps * 1_000_000 / 8) / 60
            if (minutes >= 600) "${(minutes / 60).toInt()} jam" else "${minutes.toInt()} mnt"
        } catch (e: Exception) {
            "—"
        }

        val bm = getSystemService(BATTERY_SERVICE) as? BatteryManager
        val level = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        b.stBattery.text = if (level in 0..100) "$level%" else "—"
    }

    // ================================================================ UI state

    private fun updateUi() {
        val c = caps
        val rec = recording != null
        val manual = isManualExposure()

        // Panel kiri
        b.btnQuality.text = qualityLabel(s.quality)
        b.btnFps.text = "${s.fps}p"
        b.txtLens.text = if (lensFacing == CameraSelector.LENS_FACING_BACK) "BLKG" else "DEPAN"
        for (v in listOf<View>(b.btnQuality, b.btnFps, b.btnLens, b.btnMenu, b.tileHist)) {
            v.isEnabled = !rec
            v.alpha = if (rec) 0.4f else 1f
        }

        // Grid Fn
        b.tileIso.set("ISO", if (manual) "${effectiveIso()}" else "AUTO")
        b.tileShutter.set("SHUTTER", if (manual) shutterLabel(effectiveShutter()) else "AUTO")
        b.tileFocus.set("FOKUS", s.focusDiopter?.let { focusLabel(it) } ?: "AF")
        b.tileEv.set("EV", if (manual) "—" else evLabel())
        b.tileZoom.set("ZOOM", String.format(Locale.US, "%.1fx", zoomRatio))
        b.tileWb.set("WB", awbLabel(s.awbMode))
        b.tileGrid.set("GRID", arrayOf("OFF", "3×3", "2.39")[s.gridMode])
        b.tileLevel.set("LEVEL", if (s.showLevel) "ON" else "OFF")
        b.tileHist.set("HISTO", if (s.showHistogram) "ON" else "OFF")
        b.tileTorch.set("TORCH", if (s.torch) "ON" else "OFF")

        val dialTiles: Map<Fn, FnTile> = mapOf(
            Fn.ISO to b.tileIso, Fn.SHUTTER to b.tileShutter, Fn.FOCUS to b.tileFocus,
            Fn.EV to b.tileEv, Fn.ZOOM to b.tileZoom, Fn.WB to b.tileWb
        )
        dialTiles.forEach { (fn, tile) ->
            tile.isActivated = fn == selected
            tile.alpha = if (isSupported(fn)) 1f else 0.35f
        }
        b.tileGrid.isActivated = s.gridMode > 0
        b.tileLevel.isActivated = s.showLevel
        b.tileHist.isActivated = s.showHistogram
        b.tileTorch.isActivated = s.torch
        b.tileTorch.alpha = if (c?.hasFlash == true) 1f else 0.35f

        b.btnAeLock.isActivated = s.aeLock
        b.btnAeLock.alpha = if (manual) 0.35f else 1f
        b.btnAwbLock.isActivated = s.awbLock

        // Dial
        b.txtDialTitle.text = when (selected) {
            Fn.ISO -> "ISO"
            Fn.SHUTTER -> "SHUTTER SPEED"
            Fn.FOCUS -> "FOKUS MANUAL"
            Fn.EV -> "KOMPENSASI EV"
            Fn.ZOOM -> "ZOOM"
            Fn.WB -> "WHITE BALANCE"
        }
        b.txtDialValue.text = when (selected) {
            Fn.ISO -> if (manual) "${effectiveIso()}" else "AUTO"
            Fn.SHUTTER -> if (manual) shutterLabel(effectiveShutter()) else "AUTO"
            Fn.FOCUS -> s.focusDiopter?.let { focusLabel(it) } ?: "AF"
            Fn.EV -> if (manual) "—" else evLabel()
            Fn.ZOOM -> String.format(Locale.US, "%.1fx", zoomRatio)
            Fn.WB -> awbLabel(s.awbMode)
        }

        // Viewfinder
        b.gridView.mode = s.gridMode
        b.levelView.visibility = visible(s.showLevel)
        b.histogram.visibility = visible(s.showHistogram)
        b.recBorder.visibility = visible(rec)

        // Tombol rekam
        b.btnRecord.isSelected = rec
        if (!rec) b.txtRecTime.text = "STBY"
        b.txtRecTime.setTextColor(
            ContextCompat.getColor(this, if (rec) R.color.rec_red else R.color.white)
        )
        updateStatusBar()
    }

    private fun visible(show: Boolean) = if (show) View.VISIBLE else View.GONE

    private fun qualityLabel(q: Quality) = when (q) {
        Quality.UHD -> "4K"
        Quality.FHD -> "1080p"
        Quality.HD -> "720p"
        else -> "480p"
    }

    private fun shutterLabel(ns: Long) = "1/${(1_000_000_000.0 / ns).roundToInt()}"

    private fun awbLabel(mode: Int) = when (mode) {
        CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT -> "3200K"
        CaptureRequest.CONTROL_AWB_MODE_WARM_FLUORESCENT -> "3500K"
        CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT -> "4000K"
        CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT -> "5600K"
        CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT -> "6500K"
        CaptureRequest.CONTROL_AWB_MODE_SHADE -> "7500K"
        CaptureRequest.CONTROL_AWB_MODE_TWILIGHT -> "SENJA"
        else -> "AUTO"
    }

    private fun focusLabel(diopter: Float) =
        if (diopter < 0.05f) "∞" else String.format(Locale.US, "%.2fm", 1f / diopter)

    private fun evLabel(): String {
        val step = caps?.evStep ?: 0f
        return String.format(Locale.US, "%+.1f", s.evIndex * step)
    }

    private fun appVersion(): String = try {
        @Suppress("DEPRECATION")
        packageManager.getPackageInfo(packageName, 0).versionName ?: "-"
    } catch (e: Exception) {
        "-"
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
