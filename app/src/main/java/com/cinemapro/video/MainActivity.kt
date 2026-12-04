package com.cinemapro.video

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Range
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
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

    private enum class Panel { ISO, SHUTTER, WB, FOCUS, EV }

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
    }

    private lateinit var b: ActivityMainBinding
    private val s = ProSettings()

    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var caps: CameraCaps? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var panel: Panel? = null

    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private lateinit var sensorManager: SensorManager
    private var smoothTilt = 0f

    private val isoStops = listOf(
        50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000,
        1250, 1600, 2000, 2500, 3200, 4000, 5000, 6400, 12800
    )
    private val shutterDenoms = listOf(8000, 4000, 2000, 1000, 500, 250, 125, 100, 60, 50, 48, 30, 25, 24)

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

    // ---------------------------------------------------------------- lifecycle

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
    }

    override fun onPause() {
        super.onPause()
        sensorManager.unregisterListener(this)
        orientationListener.disable()
    }

    override fun onStop() {
        super.onStop()
        recording?.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        analysisExecutor.shutdown()
    }

    // ---------------------------------------------------------------- permissions

    private fun requiredPermissions(): List<String> {
        val list = mutableListOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            list += Manifest.permission.WRITE_EXTERNAL_STORAGE
        }
        return list
    }

    private fun has(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    // ---------------------------------------------------------------- UI setup

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun setupUi() {
        b.btnRecord.setOnClickListener { toggleRecording() }
        b.btnSwitch.setOnClickListener { switchCamera() }
        b.chipQuality.setOnClickListener { cycleQuality() }
        b.chipFps.setOnClickListener { cycleFps() }
        b.chipIso.setOnClickListener { openPanel(Panel.ISO) }
        b.chipShutter.setOnClickListener { openPanel(Panel.SHUTTER) }
        b.chipWb.setOnClickListener { openPanel(Panel.WB) }
        b.chipFocus.setOnClickListener { openPanel(Panel.FOCUS) }
        b.chipEv.setOnClickListener { openPanel(Panel.EV) }

        b.btnGrid.setOnClickListener {
            s.gridMode = (s.gridMode + 1) % 3
            updateUi()
        }
        b.btnLevel.setOnClickListener {
            s.showLevel = !s.showLevel
            updateUi()
        }
        b.btnHist.setOnClickListener {
            if (recording != null) return@setOnClickListener
            s.showHistogram = !s.showHistogram
            bindCamera()
        }
        b.btnTorch.setOnClickListener {
            s.torch = !s.torch
            camera?.cameraControl?.enableTorch(s.torch)
            updateUi()
        }

        b.btnAuto.setOnClickListener { setPanelAuto() }
        b.btnClosePanel.setOnClickListener {
            panel = null
            updateUi()
        }
        b.seekManual.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) onPanelValue(progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {}
            override fun onStopTrackingTouch(seekBar: SeekBar) {}
        })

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
                    val zoom = cam.cameraInfo.zoomState.value?.zoomRatio ?: 1f
                    cam.cameraControl.setZoomRatio(zoom * detector.scaleFactor)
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
        val flags = if (isManualExposure()) FocusMeteringAction.FLAG_AF
        else FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
        val action = FocusMeteringAction.Builder(point, flags)
            .setAutoCancelDuration(5, TimeUnit.SECONDS)
            .build()
        cam.cameraControl.startFocusAndMetering(action)
    }

    // ---------------------------------------------------------------- camera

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
                b.txtZoom.text = String.format(Locale.US, "%.1fx", z.zoomRatio)
            }
        }
        applyCameraSettings()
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

    /** Menerapkan ISO, shutter, white balance, fokus manual dan EV tanpa restart kamera. */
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
        }
        options.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, s.awbMode)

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
        panel = null
        bindCamera()
    }

    private fun cycleQuality() {
        if (recording != null) return
        val list = caps?.qualities ?: return
        if (list.isEmpty()) return
        s.quality = list[(list.indexOf(s.quality) + 1) % list.size]
        bindCamera()
    }

    private fun cycleFps() {
        if (recording != null) return
        val list = caps?.fpsOptions ?: return
        if (list.isEmpty()) {
            toast("HP ini tidak mendukung pilihan FPS tetap")
            return
        }
        s.fps = list[(list.indexOf(s.fps) + 1) % list.size]
        // Shutter tidak boleh lebih lambat dari 1 frame
        s.shutterNs?.let { if (it > 1_000_000_000L / s.fps) s.shutterNs = null }
        bindCamera()
    }

    // ---------------------------------------------------------------- manual values

    private fun isManualExposure(): Boolean =
        caps?.manualSensor == true && (s.iso != null || s.shutterNs != null)

    private fun effectiveIso(): Int {
        val range = caps?.isoRange ?: return 400
        return range.clamp(s.iso ?: 400)
    }

    /** Default shutter mengikuti aturan 180°: 1 / (2 × fps). */
    private fun effectiveShutter(): Long {
        val range = caps?.exposureRange ?: return 1_000_000_000L / (2 * s.fps)
        return range.clamp(s.shutterNs ?: (1_000_000_000L / (2 * s.fps)))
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

    private fun openPanel(p: Panel) {
        panel = if (panel == p) null else p
        val c = caps
        if (panel != null && c != null) {
            val (max, pos) = when (p) {
                Panel.ISO -> {
                    val o = isoOptions()
                    val target = effectiveIso()
                    (o.size - 1) to (o.indices.minByOrNull { abs(o[it] - target) } ?: 0)
                }
                Panel.SHUTTER -> {
                    val o = shutterOptions()
                    val target = effectiveShutter()
                    (o.size - 1) to (o.indices.minByOrNull { abs(o[it] - target) } ?: 0)
                }
                Panel.WB -> (c.awbModes.size - 1) to c.awbModes.indexOf(s.awbMode).coerceAtLeast(0)
                Panel.FOCUS -> {
                    val d = s.focusDiopter ?: 0f
                    100 to (d / c.minFocusDiopter * 100f).roundToInt()
                }
                Panel.EV -> (c.evRange.upper - c.evRange.lower) to (s.evIndex - c.evRange.lower)
            }
            b.seekManual.max = max.coerceAtLeast(0)
            b.seekManual.progress = pos.coerceIn(0, max.coerceAtLeast(0))
        }
        updateUi()
    }

    private fun onPanelValue(progress: Int) {
        val c = caps ?: return
        when (panel) {
            Panel.ISO -> isoOptions().getOrNull(progress)?.let { s.iso = it }
            Panel.SHUTTER -> shutterOptions().getOrNull(progress)?.let { s.shutterNs = it }
            Panel.WB -> c.awbModes.getOrNull(progress)?.let { s.awbMode = it }
            Panel.FOCUS -> s.focusDiopter = c.minFocusDiopter * progress / 100f
            Panel.EV -> s.evIndex = c.evRange.lower + progress
            null -> return
        }
        applyCameraSettings()
        updateUi()
    }

    private fun setPanelAuto() {
        when (panel) {
            Panel.ISO, Panel.SHUTTER -> {
                s.iso = null
                s.shutterNs = null
            }
            Panel.WB -> s.awbMode = CaptureRequest.CONTROL_AWB_MODE_AUTO
            Panel.FOCUS -> s.focusDiopter = null
            Panel.EV -> s.evIndex = 0
            null -> return
        }
        // Kembalikan kamera ke mode otomatis penuh lalu terapkan ulang sisanya
        camera?.cameraControl?.cancelFocusAndMetering()
        applyCameraSettings()
        panel?.let { val p = it; panel = null; openPanel(p) }
    }

    // ---------------------------------------------------------------- recording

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
                    b.txtRec.text = String.format(
                        Locale.US, "● REC %02d:%02d:%02d", sec / 3600, (sec % 3600) / 60, sec % 60
                    )
                }
                is VideoRecordEvent.Finalize -> {
                    recording = null
                    b.txtRec.text = "● REC 00:00:00"
                    if (event.hasError()) {
                        toast("Rekaman gagal (kode ${event.error})")
                    } else {
                        toast("Tersimpan di Movies/CinemaVideoPro")
                    }
                    updateUi()
                }
            }
        }
        updateUi()
    }

    // ---------------------------------------------------------------- level sensor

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

    // ---------------------------------------------------------------- UI state

    private fun updateUi() {
        val c = caps
        val rec = recording != null
        val manual = isManualExposure()

        b.chipQuality.text = qualityLabel(s.quality)
        b.chipFps.text = "${s.fps} FPS"
        b.chipIso.text = if (manual) "ISO ${effectiveIso()}" else "ISO AUTO"
        b.chipShutter.text = if (manual) "S ${shutterLabel(effectiveShutter())}" else "S AUTO"
        b.chipWb.text = "WB ${awbLabel(s.awbMode)}"
        b.chipFocus.text = s.focusDiopter?.let { focusLabel(it) } ?: "AF"
        b.chipEv.text = if (manual) "EV —" else evLabel()

        b.chipIso.visibility = visible(c?.manualSensor == true)
        b.chipShutter.visibility = visible(c?.manualSensor == true)
        b.chipFocus.visibility = visible((c?.minFocusDiopter ?: 0f) > 0f)
        b.chipEv.visibility = visible(c != null && c.evRange.upper > c.evRange.lower)
        b.btnTorch.visibility = visible(c?.hasFlash == true)

        for (v in listOf<View>(b.chipQuality, b.chipFps, b.btnSwitch, b.btnHist)) {
            v.isEnabled = !rec
            v.alpha = if (rec) 0.4f else 1f
        }

        b.gridView.mode = s.gridMode
        b.btnGrid.text = arrayOf("GRID", "GRID", "2.39:1")[s.gridMode]
        b.btnGrid.isActivated = s.gridMode > 0
        b.btnLevel.isActivated = s.showLevel
        b.levelView.visibility = visible(s.showLevel)
        b.btnHist.isActivated = s.showHistogram
        b.histogram.visibility = visible(s.showHistogram)
        b.btnTorch.isActivated = s.torch

        b.btnRecord.isSelected = rec
        b.txtRec.visibility = visible(rec)

        val p = panel
        b.manualPanel.visibility = visible(p != null)
        val chips: Map<Panel, TextView> = mapOf(
            Panel.ISO to b.chipIso, Panel.SHUTTER to b.chipShutter, Panel.WB to b.chipWb,
            Panel.FOCUS to b.chipFocus, Panel.EV to b.chipEv
        )
        chips.forEach { (key, view) -> view.isActivated = key == p }
        b.chipIso.isActivated = b.chipIso.isActivated || manual
        b.chipShutter.isActivated = b.chipShutter.isActivated || manual

        if (p != null) {
            b.txtPanelTitle.text = when (p) {
                Panel.ISO -> "ISO (sensitivitas)"
                Panel.SHUTTER -> "Shutter speed"
                Panel.WB -> "White balance"
                Panel.FOCUS -> "Fokus manual"
                Panel.EV -> "Kompensasi eksposur"
            }
            b.txtPanelValue.text = chips[p]?.text
        }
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
        if (diopter < 0.05f) "MF ∞" else String.format(Locale.US, "MF %.2fm", 1f / diopter)

    private fun evLabel(): String {
        val step = caps?.evStep ?: 0f
        return String.format(Locale.US, "EV %+.1f", s.evIndex * step)
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
