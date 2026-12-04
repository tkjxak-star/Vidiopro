package com.cinemapro.video

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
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
import android.view.Gravity
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.LinearLayout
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

    /** Daftar pilihan yang bisa dibuka di panel kanan. */
    private enum class ListKind { RES, FPS, LOOK, LENS, ISO, SHUTTER, WB, EV, MENU }

    /** Semua pengaturan pengguna. null = otomatis. */
    private class ProSettings {
        var quality: Quality = Quality.FHD
        var fps = 30
        var iso: Int? = null
        var shutterNs: Long? = null
        var awbMode = CaptureRequest.CONTROL_AWB_MODE_AUTO
        var focusDiopter: Float? = null
        var evIndex = 0
        var effect = CaptureRequest.CONTROL_EFFECT_MODE_OFF
        var showGrid = true
        var showFrame = false
        var showLevel = true
        var showHistogram = true
        var stabilization = true
        var torch = false
        var aeLock = false
        var awbLock = false
        var cleanDisplay = false
    }

    private class Row(val label: String, val value: String? = null)

    private lateinit var b: ActivityMainBinding
    private val s = ProSettings()

    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var caps: CameraCaps? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var zoomRatio = 1f
    private var minZoom = 1f
    private var maxZoom = 1f
    private var lastVideo: Uri? = null
    private var clipNumber = 1

    private var listKind: ListKind? = null
    private val listAdapter = PickAdapter()
    private var focusA: Float? = null
    private var focusB: Float? = null
    private var focusAnimator: ValueAnimator? = null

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
    private val zoomPresets = listOf(0.5f, 0.6f, 1f, 2f, 3f, 5f, 10f)

    private val statusTicker = object : Runnable {
        override fun run() {
            updateInfoStrip()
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

        b.txtProject.text = SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US).format(Date())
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
        loadLatestClip()
    }

    override fun onPause() {
        super.onPause()
        sensorManager.unregisterListener(this)
        orientationListener.disable()
        handler.removeCallbacks(statusTicker)
        focusAnimator?.cancel()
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

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (b.pageGrid.visibility != View.VISIBLE) showGridPage() else super.onBackPressed()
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
        // Grid parameter
        b.cellRes.setOnClickListener { openList(ListKind.RES) }
        b.cellProjectFps.setOnClickListener { openList(ListKind.FPS) }
        b.cellFps.setOnClickListener { openList(ListKind.FPS) }
        b.cellLook.setOnClickListener { openList(ListKind.LOOK) }
        b.evRuler.setOnClickListener { openList(ListKind.EV) }
        b.cellLens.setOnClickListener { openList(ListKind.LENS) }
        b.cellIso.setOnClickListener { openList(ListKind.ISO) }
        b.cellShutter.setOnClickListener { openList(ListKind.SHUTTER) }
        b.cellWb.setOnClickListener { openList(ListKind.WB) }
        b.cellFocus.setOnClickListener { openFocusPage() }
        b.btnMenu.setOnClickListener { openList(ListKind.MENU) }

        // Halaman daftar
        b.listView.adapter = listAdapter
        b.listView.setOnItemClickListener { _, _, position, _ -> onListPick(position) }
        b.txtListTitle.setOnClickListener { showGridPage() }
        b.btnListAuto.setOnClickListener { onListAuto() }

        // Halaman fokus
        b.txtFocusBack.setOnClickListener { showGridPage() }
        b.seekFocus.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val c = caps ?: return
                focusAnimator?.cancel()
                s.focusDiopter = c.minFocusDiopter * progress / 1000f
                applyCameraSettings()
                updateUi()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {}
            override fun onStopTrackingTouch(seekBar: SeekBar) {}
        })
        b.btnFocusA.setOnClickListener { rackFocusTo(focusA, "A") }
        b.btnFocusB.setOnClickListener { rackFocusTo(focusB, "B") }
        b.btnFocusA.setOnLongClickListener {
            focusA = s.focusDiopter ?: 0f
            toast("Titik A disimpan")
            updateUi()
            true
        }
        b.btnFocusB.setOnLongClickListener {
            focusB = s.focusDiopter ?: 0f
            toast("Titik B disimpan")
            updateUi()
            true
        }
        b.btnFocusAf.setOnClickListener {
            focusAnimator?.cancel()
            s.focusDiopter = null
            applyCameraSettings()
            updateUi()
        }
        b.btnFocusOk.setOnClickListener { showGridPage() }

        // Strip bawah
        b.btnDisp.setOnClickListener {
            s.cleanDisplay = !s.cleanDisplay
            updateUi()
        }
        b.btnFiles.setOnClickListener { openGallery() }
        b.imgThumb.setOnClickListener { openLastVideo() }

        // Grab + REC
        b.btnGrab.setOnClickListener { grabFrame() }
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

    // ================================================================ halaman panel kanan

    private fun showGridPage() {
        listKind = null
        b.pageGrid.visibility = View.VISIBLE
        b.pageList.visibility = View.GONE
        b.pageFocus.visibility = View.GONE
        updateUi()
    }

    private fun openList(kind: ListKind) {
        if (caps == null && kind != ListKind.MENU) return
        if (recording != null && kind in listOf(ListKind.RES, ListKind.FPS)) {
            toast("Tidak bisa diubah saat merekam")
            return
        }
        if (kind in listOf(ListKind.ISO, ListKind.SHUTTER) && caps?.manualSensor != true) {
            toast("Kamera ini tidak mendukung ISO/shutter manual")
            return
        }
        if (kind == ListKind.EV && isManualExposure()) {
            toast("EV hanya aktif saat ISO dan shutter Auto")
            return
        }
        listKind = kind
        b.txtListTitle.text = "‹  " + when (kind) {
            ListKind.RES -> "Resolusi"
            ListKind.FPS -> "FPS"
            ListKind.LOOK -> "Look"
            ListKind.LENS -> "Lens"
            ListKind.ISO -> "ISO"
            ListKind.SHUTTER -> "Shutter"
            ListKind.WB -> "WB"
            ListKind.EV -> "EV"
            ListKind.MENU -> "Menu"
        }
        b.btnListAuto.visibility = if (kind in listOf(
                ListKind.ISO, ListKind.SHUTTER, ListKind.WB, ListKind.EV, ListKind.LOOK
            )
        ) View.VISIBLE else View.GONE

        b.pageGrid.visibility = View.GONE
        b.pageFocus.visibility = View.GONE
        b.pageList.visibility = View.VISIBLE
        refreshList(center = true)
    }

    private fun refreshList(center: Boolean) {
        val kind = listKind ?: return
        val (rows, selected) = buildRows(kind)
        listAdapter.rows = rows
        listAdapter.selected = selected
        listAdapter.notifyDataSetChanged()
        if (center && selected >= 0) {
            b.listView.post {
                b.listView.setSelectionFromTop(selected, b.listView.height / 2 - dp(20))
            }
        }
    }

    private fun buildRows(kind: ListKind): Pair<List<Row>, Int> {
        val c = caps
        val manual = isManualExposure()
        return when (kind) {
            ListKind.RES -> {
                val q = c?.qualities.orEmpty()
                q.map { Row(qualityLabel(it)) } to q.indexOf(s.quality)
            }
            ListKind.FPS -> {
                val f = c?.fpsOptions.orEmpty()
                if (f.isEmpty()) listOf(Row("30 (otomatis)")) to 0
                else f.map { Row("$it") } to f.indexOf(s.fps)
            }
            ListKind.LOOK -> {
                val e = c?.effects.orEmpty()
                e.map { Row(lookName(it)) } to e.indexOf(s.effect)
            }
            ListKind.LENS -> {
                val presets = lensPresets()
                val rows = presets.map { Row(zoomLabel(it)) } + Row(
                    if (lensFacing == CameraSelector.LENS_FACING_BACK) "Kamera depan"
                    else "Kamera belakang"
                )
                val sel = presets.indexOfFirst { abs(it - zoomRatio) < 0.05f }
                rows to sel
            }
            ListKind.ISO -> {
                val o = isoOptions()
                val sel = if (manual) o.indices.minByOrNull { abs(o[it] - effectiveIso()) } ?: -1
                else -1
                o.map { Row("$it") } to sel
            }
            ListKind.SHUTTER -> {
                val o = shutterOptions()
                val sel = if (manual) {
                    o.indices.minByOrNull { abs(o[it] - effectiveShutter()) } ?: -1
                } else -1
                o.map { Row(shutterLabel(it)) } to sel
            }
            ListKind.WB -> {
                val m = c?.awbModes.orEmpty()
                m.map { Row(awbName(it)) } to m.indexOf(s.awbMode)
            }
            ListKind.EV -> {
                if (c == null) return emptyList<Row>() to -1
                val rows = (c.evRange.lower..c.evRange.upper).map {
                    Row(String.format(Locale.US, "%+.1f", it * c.evStep))
                }
                rows to (s.evIndex - c.evRange.lower)
            }
            ListKind.MENU -> menuRows() to -1
        }
    }

    private fun menuRows(): List<Row> {
        val c = caps
        val list = mutableListOf<Row>()
        if (c?.hasStabilization == true) list += Row("Stabilisasi", onOff(s.stabilization))
        list += Row("Garis grid", onOff(s.showGrid))
        list += Row("Frame 2.39:1", onOff(s.showFrame))
        list += Row("Waterpass", onOff(s.showLevel))
        list += Row("Histogram", onOff(s.showHistogram))
        if (c?.hasFlash == true) list += Row("Senter", onOff(s.torch))
        list += Row("Kunci AE", onOff(s.aeLock))
        list += Row("Kunci AWB", onOff(s.awbLock))
        list += Row("Reset semua ke Auto", "›")
        list += Row("Versi aplikasi", appVersion())
        return list
    }

    private fun onListPick(position: Int) {
        val c = caps
        when (listKind) {
            ListKind.RES -> {
                val q = c?.qualities?.getOrNull(position) ?: return
                if (q != s.quality) {
                    s.quality = q
                    bindCamera()
                }
            }
            ListKind.FPS -> {
                val f = c?.fpsOptions?.getOrNull(position) ?: return
                if (f != s.fps) {
                    s.fps = f
                    // Shutter tidak boleh lebih lambat dari 1 frame
                    s.shutterNs?.let { if (it > 1_000_000_000L / s.fps) s.shutterNs = null }
                    bindCamera()
                }
            }
            ListKind.LENS -> {
                val presets = lensPresets()
                if (position < presets.size) {
                    camera?.cameraControl?.setZoomRatio(presets[position])
                } else {
                    switchCamera()
                    showGridPage()
                    return
                }
            }
            ListKind.ISO -> isoOptions().getOrNull(position)?.let { s.iso = it }
            ListKind.SHUTTER -> shutterOptions().getOrNull(position)?.let { s.shutterNs = it }
            ListKind.WB -> c?.awbModes?.getOrNull(position)?.let { s.awbMode = it }
            ListKind.LOOK -> c?.effects?.getOrNull(position)?.let { s.effect = it }
            ListKind.EV -> if (c != null) s.evIndex = c.evRange.lower + position
            ListKind.MENU -> {
                onMenuPick(menuRows().getOrNull(position)?.label ?: return)
            }
            null -> return
        }
        applyCameraSettings()
        updateUi()
        refreshList(center = false)
    }

    private fun onMenuPick(label: String) {
        when (label) {
            "Stabilisasi" -> s.stabilization = !s.stabilization
            "Garis grid" -> s.showGrid = !s.showGrid
            "Frame 2.39:1" -> s.showFrame = !s.showFrame
            "Waterpass" -> s.showLevel = !s.showLevel
            "Histogram" -> if (recording == null) {
                s.showHistogram = !s.showHistogram
                bindCamera()
            }
            "Senter" -> {
                s.torch = !s.torch
                camera?.cameraControl?.enableTorch(s.torch)
            }
            "Kunci AE" -> s.aeLock = !s.aeLock
            "Kunci AWB" -> s.awbLock = !s.awbLock
            "Reset semua ke Auto" -> resetAll()
        }
    }

    private fun onListAuto() {
        when (listKind) {
            ListKind.ISO, ListKind.SHUTTER -> {
                s.iso = null
                s.shutterNs = null
            }
            ListKind.WB -> s.awbMode = CaptureRequest.CONTROL_AWB_MODE_AUTO
            ListKind.EV -> s.evIndex = 0
            ListKind.LOOK -> s.effect = CaptureRequest.CONTROL_EFFECT_MODE_OFF
            else -> return
        }
        camera?.cameraControl?.cancelFocusAndMetering()
        applyCameraSettings()
        updateUi()
        refreshList(center = true)
    }

    private fun openFocusPage() {
        val c = caps ?: return
        if (c.minFocusDiopter <= 0f) {
            toast("Lensa ini fokus tetap (tidak bisa fokus manual)")
            return
        }
        b.seekFocus.progress = ((s.focusDiopter ?: 0f) / c.minFocusDiopter * 1000).roundToInt()
        b.pageGrid.visibility = View.GONE
        b.pageList.visibility = View.GONE
        b.pageFocus.visibility = View.VISIBLE
        updateUi()
    }

    /** Pindah fokus halus ke titik A/B (focus pull). */
    private fun rackFocusTo(target: Float?, name: String) {
        val c = caps ?: return
        if (target == null) {
            toast("Tahan tombol $name untuk menyimpan titik fokus")
            return
        }
        focusAnimator?.cancel()
        val from = s.focusDiopter ?: 0f
        var lastApply = 0L
        focusAnimator = ValueAnimator.ofFloat(from, target).apply {
            duration = 1200
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                val v = anim.animatedValue as Float
                s.focusDiopter = v
                b.seekFocus.progress = (v / c.minFocusDiopter * 1000).roundToInt()
                b.txtFocusValue.text = focusLabel(v)
                val now = System.currentTimeMillis()
                if (now - lastApply > 33 || anim.animatedFraction >= 1f) {
                    lastApply = now
                    applyCameraSettings()
                }
            }
            start()
        }
        handler.postDelayed({ updateUi() }, 1250)
    }

    private fun resetAll() {
        s.iso = null
        s.shutterNs = null
        s.focusDiopter = null
        s.evIndex = 0
        s.awbMode = CaptureRequest.CONTROL_AWB_MODE_AUTO
        s.aeLock = false
        s.awbLock = false
        s.effect = CaptureRequest.CONTROL_EFFECT_MODE_OFF
        camera?.cameraControl?.setZoomRatio(1f)
        camera?.cameraControl?.cancelFocusAndMetering()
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
                minZoom = z.minZoomRatio
                maxZoom = z.maxZoomRatio
                b.valLens.text = lensLabel()
                if (listKind == ListKind.LENS) refreshList(center = false)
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

    /** Menerapkan ISO, shutter, WB, fokus, EV, stabilisasi dan kunci AE/AWB. */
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

        if (s.effect in c.effects) {
            options.setCaptureRequestOption(CaptureRequest.CONTROL_EFFECT_MODE, s.effect)
        }
        if (c.hasStabilization) {
            options.setCaptureRequestOption(
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                if (s.stabilization) CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
                else CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF
            )
        }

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
        if (recording != null) {
            toast("Tidak bisa ganti kamera saat merekam")
            return
        }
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
        s.effect = CaptureRequest.CONTROL_EFFECT_MODE_OFF
        focusA = null
        focusB = null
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
            .sortedDescending() // sudut besar (180°) di atas, seperti kamera sinema
    }

    private fun lensPresets(): List<Float> {
        val list = zoomPresets.filter { it >= minZoom - 0.01f && it <= maxZoom + 0.01f }
        return list.ifEmpty { listOf(1f) }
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

        val name = String.format(Locale.US, "CVP_%03d_", clipNumber) +
            SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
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
                    val stats = event.recordingStats
                    b.txtTimecode.text = timecode(stats.recordedDurationNanos)
                    b.audioMeter.setAmplitude(stats.audioStats.audioAmplitude)
                }
                is VideoRecordEvent.Finalize -> {
                    recording = null
                    b.audioMeter.reset()
                    b.txtTimecode.text = "00:00:00:00"
                    if (event.hasError()) {
                        toast("Rekaman gagal (kode ${event.error})")
                    } else {
                        toast("Tersimpan di Movies/CinemaVideoPro")
                        clipNumber++
                        showThumbnail(event.outputResults.outputUri)
                    }
                    updateUi()
                }
            }
        }
        updateUi()
    }

    /** Timecode HH:MM:SS:FF sesuai frame rate. */
    private fun timecode(nanos: Long): String {
        val totalSec = TimeUnit.NANOSECONDS.toSeconds(nanos)
        val frames = ((nanos % 1_000_000_000L) * s.fps / 1_000_000_000L).toInt()
        return String.format(
            Locale.US, "%02d:%02d:%02d:%02d",
            totalSec / 3600, (totalSec % 3600) / 60, totalSec % 60, frames
        )
    }

    // ================================================================ Grab (simpan frame)

    private fun grabFrame() {
        val bitmap = b.previewView.bitmap ?: run {
            toast("Preview belum siap")
            return
        }
        ioExecutor.execute {
            val ok = try {
                val name = "CVP_GRAB_" +
                    SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/CinemaVideoPro")
                    }
                }
                val uri = contentResolver.insert(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
                ) ?: throw IllegalStateException("insert gagal")
                contentResolver.openOutputStream(uri)?.use {
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)
                }
                true
            } catch (e: Exception) {
                false
            }
            handler.post { toast(if (ok) "Frame disimpan ke Pictures/CinemaVideoPro" else "Gagal menyimpan frame") }
        }
    }

    // ================================================================ file & thumbnail

    private fun loadLatestClip() {
        ioExecutor.execute {
            var uri: Uri? = null
            var count = 0
            try {
                contentResolver.query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Video.Media._ID),
                    "${MediaStore.Video.Media.DISPLAY_NAME} LIKE ?",
                    arrayOf("CVP_%"),
                    "${MediaStore.Video.Media.DATE_ADDED} DESC"
                )?.use { cursor ->
                    count = cursor.count
                    if (cursor.moveToFirst()) uri = ContentUris.withAppendedId(
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cursor.getLong(0)
                    )
                }
            } catch (e: Exception) {
                // tanpa izin baca: abaikan
            }
            handler.post {
                clipNumber = count + 1
                updateUi()
            }
            uri?.let { showThumbnail(it) }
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

    private fun openGallery() {
        try {
            startActivity(
                Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_GALLERY)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: ActivityNotFoundException) {
            openLastVideo()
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
        b.levelMini.setTilt(smoothTilt)
        if (s.showLevel) b.levelView.setTilt(smoothTilt)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    @Suppress("DEPRECATION")
    private fun displayRotation(): Int = windowManager.defaultDisplay.rotation

    // ================================================================ UI state

    private fun updateInfoStrip() {
        b.infoMode.text = "Off"
        b.infoFormat.text = "H.264"
        val bm = getSystemService(BATTERY_SERVICE) as? BatteryManager
        val level = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        b.infoBattery.text = if (level in 0..100) "$level %" else "—"
        b.infoMem.text = try {
            val path = getExternalFilesDir(null)?.path ?: filesDir.path
            String.format(Locale.US, "%.1f GB", StatFs(path).availableBytes / 1e9)
        } catch (e: Exception) {
            "—"
        }
    }

    private fun updateUi() {
        val c = caps
        val rec = recording != null
        val manual = isManualExposure()

        // Grid parameter
        b.valRes.text = qualityLabel(s.quality)
        b.valProjectFps.text = "${s.fps}"
        b.valFps.text = "${s.fps}"
        b.valLook.text = lookName(s.effect)
        b.valLens.text = lensLabel()
        b.valIso.text = if (manual) "${effectiveIso()}" else "Auto"
        b.valShutter.text = if (manual) shutterAngle(effectiveShutter()).removeSuffix("°") else "Auto"
        b.valWb.text = awbShort(s.awbMode)
        b.valFocus.text = s.focusDiopter?.let { focusLabel(it) } ?: "Auto"
        b.txtClip.text = String.format(Locale.US, "%03d", clipNumber)

        b.cellRes.alpha = if (rec) 0.4f else 1f
        b.cellFps.alpha = if (rec) 0.4f else 1f
        b.cellProjectFps.alpha = if (rec) 0.4f else 1f
        b.cellIso.alpha = if (c?.manualSensor == true) 1f else 0.4f
        b.cellShutter.alpha = if (c?.manualSensor == true) 1f else 0.4f
        b.cellFocus.alpha = if ((c?.minFocusDiopter ?: 0f) > 0f) 1f else 0.4f

        // Halaman fokus
        b.txtFocusValue.text = s.focusDiopter?.let { focusLabel(it) } ?: "AF"
        b.btnFocusA.text = focusA?.let { "A  ${focusLabel(it)}" } ?: "A"
        b.btnFocusB.text = focusB?.let { "B  ${focusLabel(it)}" } ?: "B"
        b.btnFocusAf.isActivated = s.focusDiopter == null
        b.btnFocusAf.setTextColor(if (s.focusDiopter == null) Color.BLACK else getColorCompat(R.color.accent_text))

        // Viewfinder
        val clean = s.cleanDisplay
        b.gridView.showGrid = s.showGrid && !clean
        b.gridView.showFrame = s.showFrame
        b.levelView.visibility = visible(s.showLevel && !clean)
        b.histogram.visibility = visible(s.showHistogram && !clean)
        b.evRuler.visibility = visible(!clean)
        b.evRuler.setEv(if (manual) 0f else s.evIndex * (c?.evStep ?: 0f))
        b.recBorder.visibility = visible(rec)
        b.btnDisp.setTextColor(if (clean) Color.WHITE else getColorCompat(R.color.accent_text))

        // REC
        b.btnRecord.isSelected = rec
        b.txtRecLabel.setTextColor(if (rec) Color.WHITE else getColorCompat(R.color.rec_red))
        b.txtRecLabel.text = if (rec) "STOP" else "REC"

        updateInfoStrip()
    }

    private fun getColorCompat(id: Int) = ContextCompat.getColor(this, id)

    private fun visible(show: Boolean) = if (show) View.VISIBLE else View.GONE

    private fun onOff(on: Boolean) = if (on) "On" else "Off"

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    private fun qualityLabel(q: Quality) = when (q) {
        Quality.UHD -> "4K"
        Quality.FHD -> "1080p"
        Quality.HD -> "720p"
        else -> "480p"
    }

    private fun zoomLabel(z: Float) =
        if (z < 1f) String.format(Locale.US, "%.1fx  ultra-wide", z)
        else String.format(Locale.US, "%.0fx", z)

    private fun lensLabel(): String {
        val zoom = String.format(Locale.US, "%.1fx", zoomRatio)
        return if (lensFacing == CameraSelector.LENS_FACING_FRONT) "Depan $zoom" else zoom
    }

    /** Shutter ditampilkan sebagai sudut (gaya kamera sinema) + kecepatan. */
    private fun shutterLabel(ns: Long) = "${shutterAngle(ns)}  (1/${(1_000_000_000.0 / ns).roundToInt()})"

    private fun shutterAngle(ns: Long) =
        String.format(Locale.US, "%.1f°", 360.0 * s.fps * ns / 1_000_000_000.0)

    private fun lookName(effect: Int) = when (effect) {
        CaptureRequest.CONTROL_EFFECT_MODE_MONO -> "Mono"
        CaptureRequest.CONTROL_EFFECT_MODE_SEPIA -> "Sepia"
        CaptureRequest.CONTROL_EFFECT_MODE_NEGATIVE -> "Negatif"
        CaptureRequest.CONTROL_EFFECT_MODE_SOLARIZE -> "Solarize"
        CaptureRequest.CONTROL_EFFECT_MODE_POSTERIZE -> "Poster"
        CaptureRequest.CONTROL_EFFECT_MODE_AQUA -> "Aqua"
        CaptureRequest.CONTROL_EFFECT_MODE_WHITEBOARD -> "Whiteboard"
        CaptureRequest.CONTROL_EFFECT_MODE_BLACKBOARD -> "Blackboard"
        else -> "Standar"
    }

    private fun awbName(mode: Int) = when (mode) {
        CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT -> "Tungsten 3200K"
        CaptureRequest.CONTROL_AWB_MODE_WARM_FLUORESCENT -> "Neon hangat 3500K"
        CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT -> "Neon 4000K"
        CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT -> "Siang 5600K"
        CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT -> "Berawan 6500K"
        CaptureRequest.CONTROL_AWB_MODE_SHADE -> "Teduh 7500K"
        CaptureRequest.CONTROL_AWB_MODE_TWILIGHT -> "Senja"
        else -> "Auto"
    }

    private fun awbShort(mode: Int) = when (mode) {
        CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT -> "3200K"
        CaptureRequest.CONTROL_AWB_MODE_WARM_FLUORESCENT -> "3500K"
        CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT -> "4000K"
        CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT -> "5600K"
        CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT -> "6500K"
        CaptureRequest.CONTROL_AWB_MODE_SHADE -> "7500K"
        CaptureRequest.CONTROL_AWB_MODE_TWILIGHT -> "Senja"
        else -> "Auto"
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

    // ================================================================ adapter daftar

    /** Daftar gaya "roda pilihan": baris terpilih disorot merah. */
    private inner class PickAdapter : BaseAdapter() {
        var rows: List<Row> = emptyList()
        var selected = -1

        override fun getCount() = rows.size
        override fun getItem(position: Int): Any = rows[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = convertView as? LinearLayout ?: makeRow()
            val label = row.getChildAt(0) as TextView
            val value = row.getChildAt(1) as TextView
            val r = rows[position]
            val isSel = position == selected

            label.text = if (isSel) "●   ${r.label}" else r.label
            label.gravity = if (r.value == null) Gravity.CENTER else Gravity.CENTER_VERTICAL or Gravity.START
            label.setTextColor(if (isSel) Color.BLACK else Color.argb(220, 255, 255, 255))
            label.setTypeface(null, if (isSel) Typeface.BOLD else Typeface.NORMAL)

            value.visibility = if (r.value == null) View.GONE else View.VISIBLE
            value.text = r.value ?: ""
            value.setTextColor(if (r.value == "Off") Color.argb(150, 255, 255, 255) else getColorCompat(R.color.accent_text))

            row.setBackgroundColor(if (isSel) getColorCompat(R.color.accent) else Color.BLACK)
            return row
        }

        private fun makeRow(): LinearLayout = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40))
            setPadding(dp(12), 0, dp(12), 0)
            addView(
                TextView(context).apply { textSize = 13f; isSingleLine = true },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            )
            addView(
                TextView(context).apply { textSize = 12f },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
    }
}
