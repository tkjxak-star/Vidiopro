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
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CaptureRequest
import android.hardware.display.DisplayManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.provider.MediaStore
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.TextureView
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
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.cinemapro.video.databinding.ActivityMainBinding
import com.cinemapro.video.engine.AudioEngine
import com.cinemapro.video.engine.CameraCaps
import com.cinemapro.video.engine.CameraCatalog
import com.cinemapro.video.engine.CameraController
import com.cinemapro.video.engine.FocusMode
import com.cinemapro.video.engine.FormatOption
import com.cinemapro.video.engine.GlRenderer
import com.cinemapro.video.engine.LensSpec
import com.cinemapro.video.engine.LiveResult
import com.cinemapro.video.engine.Looks
import com.cinemapro.video.engine.RecordConfig
import com.cinemapro.video.engine.Recorder
import com.cinemapro.video.engine.ShotParams
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ln
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity(), SensorEventListener,
    CameraController.Listener, GlRenderer.Listener, AudioEngine.LevelListener {

    private enum class ListKind { ORIENT, STAB, RES, PROJECT_FPS, FPS, LOOK, LENS, ISO, SHUTTER, WB, EV, ASPECT, MENU, PROJECTS }

    private class Row(val label: String, val value: String? = null, val key: String = label)

    private data class LensChoice(val lens: LensSpec, val zoom: Float, val label: String)

    private lateinit var b: ActivityMainBinding
    private lateinit var s: Settings
    private lateinit var renderer: GlRenderer
    private lateinit var controller: CameraController
    private val audio = AudioEngine()

    private var lenses: List<LensSpec> = emptyList()
    private var lensChoices: List<LensChoice> = emptyList()
    private var lens: LensSpec? = null
    private var caps: CameraCaps? = null
    private var formats: List<FormatOption> = emptyList()
    private val fpsByFormat = HashMap<String, List<Int>>()
    private var format: FormatOption? = null
    private var highSpeed = false
    private var cameraReady = false

    private var recorder: Recorder? = null
    private var stopping = false
    private var lastVideo: Uri? = null
    private var clipNumber = 1

    // fokus
    private var focusMode = FocusMode.CONTINUOUS
    private var focusDiopter = 0f
    private var focusPoint: Pair<Float, Float>? = null
    private var focusA: Float? = null
    private var focusB: Float? = null
    private var focusAnimator: ValueAnimator? = null
    private var tapLockPending = false
    private var liveIso: Int? = null
    private var liveExpNs: Long? = null
    private var uiLocked = false
    private var oisActual: Boolean? = null
    private var eisActual: Boolean? = null
    private var stabWarned = false

    // WB custom
    private var wbMeasuring = false
    private var wbBefore: Pair<Int, Boolean>? = null

    private var listKind: ListKind? = null
    private val listAdapter = PickAdapter()
    private var meanLuma = 0.45f

    private val io: ExecutorService = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var sensorManager: SensorManager
    private var smoothTilt = 0f

    private val isoStops = listOf(
        25, 32, 40, 50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000,
        1250, 1600, 2000, 2500, 3200, 4000, 5000, 6400, 8000, 10000, 12800
    )
    private val shutterAngles = listOf(
        360f, 270f, 216f, 180f, 172.8f, 150f, 144f, 120f, 112.5f, 90f, 72f, 45f, 22.5f, 11.25f, 5.6f
    )
    private val projectFpsOptions = listOf(23.98f, 24f, 25f, 29.97f, 30f, 48f, 50f, 59.94f, 60f)
    private val aspectOptions = listOf(
        0f to "Off", 2.76f to "2.76:1 Ultra Panavision", 2.39f to "2.39:1 Anamorphic",
        2.35f to "2.35:1 Scope", 2.20f to "2.20:1 70mm", 2.00f to "2.00:1 Univisium",
        1.85f to "1.85:1 Flat", 1.66f to "1.66:1 Europa", 1.43f to "1.43:1 IMAX",
        4f / 3f to "4:3", 1f to "1:1", 9f / 16f to "9:16 Vertikal"
    )

    private val ticker = object : Runnable {
        override fun run() {
            val r = recorder
            if (r != null && !stopping) b.txtTimecode.text = timecode(r.durationNs())
            handler.postDelayed(this, 40)
        }
    }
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
                startEverything()
            } else {
                b.txtMessage.visibility = View.VISIBLE
            }
        }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) = applyRotation()
    }

    // ================================================================ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()
        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        s = Settings(this)
        if (!rotLocked) requestedOrientation = orientationRequest()

        renderer = GlRenderer()
        renderer.listener = this
        controller = CameraController(this)
        audio.levelListener = this

        setupUi()
        lenses = CameraCatalog.lenses(this)
        buildLensChoices()
        updateUi()
    }

    override fun onResume() {
        super.onResume()
        if (recorder == null && !rotLocked) requestedOrientation = orientationRequest()
        hideSystemBars()
        val sensor = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        sensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        (getSystemService(DISPLAY_SERVICE) as DisplayManager).registerDisplayListener(displayListener, handler)
        handler.post(statusTicker)
        handler.post(ticker)

        val missing = requiredPermissions().filterNot { has(it) }
        if (missing.isEmpty()) startEverything() else permissionLauncher.launch(missing.toTypedArray())
    }

    override fun onPause() {
        super.onPause()
        if (recorder != null) stopRecording(blocking = true)
        sensorManager.unregisterListener(this)
        (getSystemService(DISPLAY_SERVICE) as DisplayManager).unregisterDisplayListener(displayListener)
        handler.removeCallbacks(statusTicker)
        handler.removeCallbacks(ticker)
        focusAnimator?.cancel()
        controller.closeBlocking()
        cameraReady = false
        audio.stop()
        b.audioMeter.reset()
        s.save()
    }

    override fun onDestroy() {
        super.onDestroy()
        controller.release()
        renderer.release()
        io.shutdown()
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (b.pageGrid.visibility != View.VISIBLE) {
            if (wbMeasuring) cancelWbCustom()
            showGridPage()
        } else super.onBackPressed()
    }

    private fun startEverything() {
        if (has(Manifest.permission.RECORD_AUDIO)) {
            audio.gainDb = s.micGain
            audio.start()
        }
        if (lenses.isEmpty()) {
            lenses = CameraCatalog.lenses(this)
            buildLensChoices()
        }
        openCamera()
        loadLatestClip()
    }

    // ================================================================ permissions

    private fun requiredPermissions(): List<String> {
        val list = mutableListOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) list += Manifest.permission.WRITE_EXTERNAL_STORAGE
        return list
    }

    private fun has(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    // ================================================================ kamera

    /** Daftar Lens = semua Camera ID (utama, ultrawide, tele, macro, depan). */
    private fun buildLensChoices() {
        // Nama lensa = focal ekuivalen (mis. "26mm · Wide (utama)"), kamera depan = "Depan"
        val seen = mutableMapOf<String, Int>()
        lensChoices = lenses.map {
            val base = if (it.front) "Depan" else "${it.eqFocal}mm" + if (it.type.isNotEmpty()) " · ${it.type}" else ""
            val n = (seen[base] ?: 0) + 1
            seen[base] = n
            LensChoice(it, 1f, if (n > 1) "$base ($n)" else base)
        }
    }

    private fun openCamera() {
        if (!has(Manifest.permission.CAMERA)) return
        if (lenses.isEmpty()) {
            toast("Kamera tidak ditemukan")
            return
        }
        val l = lenses.firstOrNull { it.id == s.lensId }
            ?: lenses.firstOrNull { it.type == "Wide (utama)" }
            ?: lenses.firstOrNull { !it.front }
            ?: lenses.first()
        lens = l
        s.lensId = l.id
        val c = try {
            CameraCatalog.caps(this, l)
        } catch (e: Exception) {
            toast("Kamera tidak bisa dibaca")
            return
        }
        caps = c
        if (!CameraCatalog.hasEncoder(CameraCatalog.MIME_HEVC)) s.hevc = false
        formats = c.formats(mime())
        fpsByFormat.clear()
        formats.forEach { fpsByFormat[it.key] = c.fpsOptions(it, mime()) }
        if (formats.isEmpty()) {
            toast("Tidak ada format video yang didukung")
            return
        }

        var f = formats.firstOrNull { it.key == s.formatKey }
            ?: formats.firstOrNull { it.key == "1920x1080" } ?: formats.first()
        var fpsList = fpsByFormat[f.key].orEmpty()
        if (s.fps !in fpsList) {
            // fps tidak ada di resolusi ini: cari resolusi tertinggi yang sanggup
            val best = c.bestFormatFor(s.fps, f.aspect, mime())
            if (best != null && s.fps > 60) {
                f = best
                fpsList = fpsByFormat[f.key].orEmpty()
            } else {
                s.fps = fpsList.filter { it <= 60 }.minByOrNull { abs(it - s.projectFps.roundToInt()) }
                    ?: fpsList.firstOrNull() ?: 30
            }
        }
        format = f
        s.formatKey = f.key
        if (!c.manualSensor) {
            s.isoAuto = true; s.shutterAuto = true
        }

        val size = c.cameraSizeFor(f, s.fps) ?: android.util.Size(f.width, f.height)
        highSpeed = c.isHighSpeed(f, s.fps)
        renderer.front = l.front
        renderer.look = Looks.of(s.look)
        applyRotation()
        applyCrop()
        cameraReady = false
        s.zoom = s.zoom.coerceIn(c.minZoom, c.maxZoom)
        zoomTarget = s.zoom
        s.aperture = 0f
        val target = renderer.cameraSurface(size)
        controller.open(c, size, s.fps, highSpeed, target, shot(), this)
        updateUi()
    }

    private fun mime() = if (s.hevc) CameraCatalog.MIME_HEVC else CameraCatalog.MIME_AVC

    private fun shot() = ShotParams(
        isoAuto = s.isoAuto,
        iso = s.iso,
        shutterAuto = s.shutterAuto,
        exposureNs = exposureNs(),
        evSteps = s.evSteps,
        aeLock = s.aeLock,
        focusMode = focusMode,
        focusDiopter = focusDiopter,
        focusPoint = focusPoint,
        awbMode = if (s.awbCustom) CaptureRequest.CONTROL_AWB_MODE_AUTO else s.awbMode,
        awbLock = s.awbCustom,
        awbMeasureCenter = wbMeasuring,
        torch = s.torch,
        ois = s.stabMode == 1 || s.stabMode == 3,
        eis = s.stabMode == 2 || s.stabMode == 3,
        zoom = s.zoom,
        aperture = s.aperture,
        faceAf = s.faceAf,
    )

    private fun pushShot() {
        controller.apply(shot())
    }

    private fun exposureNs(): Long = (s.shutterAngle / 360.0 / s.fps * 1e9).toLong()

    private fun applyRotation() {
        @Suppress("DEPRECATION")
        val rot = when (windowManager.defaultDisplay.rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        val extra = if (s.rotate180) 180 else 0
        renderer.displayRotation = rot
        renderer.extraRotation = extra
        controller.displayRotation = rot
        controller.extraRotation = extra
    }

    /** Layar potret = video vertikal (lebar dan tinggi ditukar). */
    private fun isPortrait() =
        resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT

    /** Ukuran penuh frame keluaran (sebelum crop rasio). */
    private fun fullSize(f: FormatOption): Pair<Int, Int> =
        if (isPortrait()) f.height to f.width else f.width to f.height

    /** Ukuran video yang direkam (memperhitungkan crop rasio sinema dan orientasi). */
    private fun encodeSize(f: FormatOption): Pair<Int, Int> {
        val (fw, fh) = fullSize(f)
        val fa = fw.toFloat() / fh
        val r = s.aspect
        if (!s.aspectCrop || r <= 0f || abs(r - fa) < 0.01f) return fw to fh
        val size = if (r > fa) fw to align16(fw / r) else align16(fh * r) to fh
        return if (CameraCatalog.encoderSupports(mime(), size.first, size.second, minOf(s.fps, 60))) size
        else fw to fh
    }

    private fun align16(v: Float) = ((v / 16f).roundToInt() * 16).coerceAtLeast(16)

    private fun applyCrop() {
        val f = format ?: return
        val (w, h) = encodeSize(f)
        val (fw, fh) = fullSize(f)
        val crop = floatArrayOf(w.toFloat() / fw, h.toFloat() / fh)
        renderer.previewCrop = crop
        renderer.encoderCrop = crop
        b.previewFrame.ratio = w.toFloat() / h
    }

    // ---------------------------------------------------------------- callback kamera

    override fun onCameraReady() {
        cameraReady = true
        updateUi()
    }

    override fun onCameraError(message: String) {
        toast(message)
        val main = lenses.firstOrNull { it.type == "Wide (utama)" } ?: lenses.firstOrNull()
        if (lens != null && main != null && lens?.id != main.id && !cameraReady) {
            // Camera ID tersembunyi tidak boleh dibuka oleh HP ini: kembali ke kamera utama
            toast("Camera ID ${lens?.id} dikunci oleh sistem HP — kembali ke kamera utama")
            s.lensId = main.id
            s.zoom = 1f
            openCamera()
            return
        }
        if (highSpeed) {
            // sesi high-speed gagal: kembali ke 30 fps
            s.fps = 30
            openCamera()
        }
    }

    override fun onLiveResult(result: LiveResult) {
        val c = caps ?: return
        if (s.isoAuto && result.iso != null && listKind != ListKind.ISO) b.valIso.text = "Auto"
        if (result.oisOn != oisActual || result.eisOn != eisActual) {
            oisActual = result.oisOn
            eisActual = result.eisOn
            val wantOis = (s.stabMode == 1 || s.stabMode == 3) && c.oisAvailable
            if (wantOis && result.oisOn == false && !stabWarned) {
                stabWarned = true
                toast("HP menolak OIS di mode ini (lensa/fps sekarang)")
            }
            updateUi()
        }
        if (result.iso != liveIso || result.exposureNs != liveExpNs) {
            liveIso = result.iso
            liveExpNs = result.exposureNs
            updatePortParams()
        }
        if (focusMode == FocusMode.CONTINUOUS && result.focusDiopter != null && c.minFocusDiopter > 0f) {
            if (b.pageFocus.visibility == View.VISIBLE) {
                b.focusSlider.value = result.focusDiopter / c.minFocusDiopter
            }
        }
    }

    override fun onAfLocked(diopter: Float?) {
        val c = caps ?: return
        if (!tapLockPending) return
        tapLockPending = false
        if (diopter != null && c.minFocusDiopter > 0f) {
            // Kunci di jarak hasil AF -> fokus manual, bisa disimpan sebagai A/B
            focusMode = FocusMode.MANUAL
            focusDiopter = diopter.coerceIn(0f, c.minFocusDiopter)
            pushShot()
        }
        updateUi()
    }

    override fun onAnalysis(histogram: FloatArray, meanLuma: Float) {
        this.meanLuma = meanLuma
        if (s.histogram && !s.clean) b.histogram.setData(histogram)
        if (isManual() && s.meteredManual) b.evRuler.setEv(meteredEv())
    }

    override fun onLevels(leftDb: Float, rightDb: Float) {
        b.audioMeter.setLevels(leftDb, rightDb)
    }

    /** Selisih eksposur terhadap abu-abu tengah 18% (untuk Metered manual). */
    private fun meteredEv(): Float {
        val lin = Math.pow(meanLuma.coerceAtLeast(0.002f).toDouble(), 2.2)
        return (ln(lin / 0.18) / ln(2.0)).toFloat().coerceIn(-3f, 3f)
    }

    private fun isManual() = caps?.manualSensor == true && !highSpeed && (!s.isoAuto || !s.shutterAuto)

    // ================================================================ UI setup

    @SuppressLint("ClickableViewAccessibility")
    private fun setupUi() {
        b.cellRes.setOnClickListener { openList(ListKind.RES) }
        b.cellProjectFps.setOnClickListener { openList(ListKind.PROJECT_FPS) }
        b.cellFps.setOnClickListener { openList(ListKind.FPS) }
        b.cellLook.setOnClickListener { openList(ListKind.LOOK) }
        b.cellLens.setOnClickListener { openList(ListKind.LENS) }
        b.cellIso.setOnClickListener { openList(ListKind.ISO) }
        b.cellShutter.setOnClickListener { openList(ListKind.SHUTTER) }
        b.cellWb.setOnClickListener { openList(ListKind.WB) }
        b.cellAspect.setOnClickListener { openList(ListKind.ASPECT) }
        b.cellFocus.setOnClickListener { openFocusPage() }
        b.evRuler.setOnClickListener { openList(ListKind.EV) }
        b.btnMenu.setOnClickListener { openMenu(s.menuTab) }
        b.btnMenuClose.setOnClickListener { showGridPage() }
        b.tabMenu1.setOnClickListener { openMenu(1) }
        b.tabMenu2.setOnClickListener { openMenu(2) }
        b.tabMenu3.setOnClickListener { openMenu(3) }
        b.zoomRocker.onSpeed = { v -> setZoomSpeed(v) }
        setupPortraitControls()
        b.txtProject.setOnClickListener { openList(ListKind.PROJECTS) }

        b.listView.adapter = listAdapter
        b.listView.setOnItemClickListener { _, _, position, _ -> onListPick(position) }
        b.txtListTitle.setOnClickListener { backFromList() }
        b.btnListAuto.setOnClickListener { onListHeaderButton() }

        // WB tint
        val tint = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                if (seekBar == b.seekBa) s.ba = progress - 9 else s.gm = progress - 9
                applyWbTint()
                updateWbLabels()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar) {}
            override fun onStopTrackingTouch(seekBar: SeekBar) {}
        }
        b.seekBa.setOnSeekBarChangeListener(tint)
        b.seekGm.setOnSeekBarChangeListener(tint)
        b.btnWbCancel.setOnClickListener { cancelWbCustom(); openList(ListKind.WB) }
        b.btnWbSet.setOnClickListener { setWbCustom() }

        // Fokus
        b.focusSlider.onChange = { v -> setManualFocus(v) }
        b.btnFocusA.setOnClickListener { onFocusMark(isA = true) }
        b.btnFocusB.setOnClickListener { onFocusMark(isA = false) }
        b.btnFocusA.setOnLongClickListener { focusA = sliderValue(); toast("Titik A disimpan"); updateUi(); true }
        b.btnFocusB.setOnLongClickListener { focusB = sliderValue(); toast("Titik B disimpan"); updateUi(); true }
        b.txtFocusBack.setOnClickListener { showGridPage() }
        b.btnFocusMf.setOnClickListener { setManualFocus(sliderValue()) }
        b.btnFocusSpeed.setOnClickListener {
            val speeds = listOf(0.5f, 1f, 2f, 4f, 8f)
            s.rackSeconds = speeds[(speeds.indexOf(s.rackSeconds) + 1) % speeds.size]
            toast("Kecepatan pindah fokus A↔B: ${fmt1(s.rackSeconds)} detik")
        }
        b.btnFocusAf.setOnClickListener {
            focusAnimator?.cancel()
            focusMode = FocusMode.CONTINUOUS
            focusPoint = null
            b.gridView.hideFocusBox()
            pushShot()
            updateUi()
        }
        b.btnFocusOk.setOnClickListener { showGridPage() }

        // Strip bawah
        b.btnDisp.setOnClickListener { s.clean = !s.clean; updateUi() }
        b.btnFiles.setOnClickListener { openGallery() }
        b.imgThumb.setOnClickListener { openLastVideo() }
        b.btnGrab.setOnClickListener { grabFrame() }
        b.btnRecord.setOnClickListener { toggleRecording() }
        b.txtMessage.setOnClickListener { permissionLauncher.launch(requiredPermissions().toTypedArray()) }

        // Viewfinder
        b.previewView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                renderer.setPreview(st, width, height)
            }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                renderer.setPreviewSize(width, height)
            }
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                renderer.setPreview(null, 0, 0)
                return true
            }
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }

        val scale = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val c = caps ?: return false
                zoomAnimator?.cancel()
                zoomTarget = (zoomTarget * detector.scaleFactor).coerceIn(c.minZoom, c.maxZoom)
                startZoomLoop()
                return true
            }
        })
        b.previewView.setOnTouchListener { view, event ->
            scale.onTouchEvent(event)
            if (event.action == MotionEvent.ACTION_UP && !scale.isInProgress &&
                event.eventTime - event.downTime < 300 && event.pointerCount == 1
            ) {
                tapToFocus(event.x, event.y)
                view.performClick()
            }
            true
        }
    }

    /** Sentuh viewfinder: fokus + kunci di titik itu (juga dari halaman Focus). */
    private fun tapToFocus(x: Float, y: Float) {
        val c = caps ?: return
        if (wbMeasuring) return
        val w = b.previewView.width.toFloat()
        val h = b.previewView.height.toFloat()
        if (w <= 0 || h <= 0) return
        // titik di frame penuh kamera (preview bisa ter-crop)
        val f = format ?: return
        val (ew, eh) = encodeSize(f)
        val (fw, fh) = fullSize(f)
        val sx = ew.toFloat() / fw
        val sy = eh.toFloat() / fh
        val nx = (1f - sx) / 2f + sx * (x / w)
        val ny = (1f - sy) / 2f + sy * (y / h)
        focusAnimator?.cancel()
        focusPoint = nx to ny
        b.gridView.showFocusAt(x, y, locked = c.minFocusDiopter > 0f && !highSpeed)
        if (c.minFocusDiopter > 0f && !highSpeed) {
            tapLockPending = true
            focusMode = FocusMode.LOCKED
            controller.focusLockAt(nx, ny)
        } else {
            focusMode = FocusMode.CONTINUOUS
            pushShot()
        }
        updateUi()
    }

    // ================================================================ halaman panel kanan

    private fun showPage(page: View) {
        for (p in listOf(b.pageGrid, b.pageList, b.pageFocus, b.pageWbCustom, b.pageMenu)) {
            p.visibility = if (p == page) View.VISIBLE else View.GONE
        }
        // Potret: halaman selain grid tampil sebagai sheet di atas panel bawah
        b.sheet?.visibility = if (page == b.pageGrid) View.GONE else View.VISIBLE
    }

    private fun showGridPage() {
        listKind = null
        fromMenu = false
        showPage(b.pageGrid)
        updateUi()
    }

    private fun openList(kind: ListKind) {
        if (caps == null && kind !in listOf(ListKind.MENU, ListKind.PROJECTS)) return
        val rec = recorder != null
        if (rec && kind in listOf(ListKind.RES, ListKind.FPS, ListKind.PROJECT_FPS, ListKind.LENS, ListKind.ASPECT, ListKind.PROJECTS)) {
            toast("Tidak bisa diubah saat merekam")
            return
        }
        if (kind in listOf(ListKind.ISO, ListKind.SHUTTER)) {
            if (caps?.manualSensor != true) {
                toast("Kamera ini tidak mendukung ISO/shutter manual"); return
            }
            if (highSpeed) {
                toast("ISO/shutter manual tidak tersedia di ${s.fps} fps"); return
            }
        }
        if (kind == ListKind.EV && isManual()) {
            toast("EV hanya aktif saat ISO dan Shutter Auto"); return
        }
        listKind = kind
        b.txtListTitle.text = "‹  " + when (kind) {
            ListKind.RES -> "Resolution"
            ListKind.PROJECT_FPS -> "Project FPS"
            ListKind.FPS -> "FPS"
            ListKind.LOOK -> "Look"
            ListKind.LENS -> "Lens"
            ListKind.ISO -> "ISO"
            ListKind.SHUTTER -> "Shutter"
            ListKind.WB -> "WB"
            ListKind.EV -> "EV"
            ListKind.ASPECT -> "Aspect"
            ListKind.MENU -> "Menu"
            ListKind.STAB -> "Stabilization"
            ListKind.ORIENT -> "Orientasi layar"
            ListKind.PROJECTS -> "Open project"
        }
        b.btnListAuto.visibility = if (kind in listOf(ListKind.ISO, ListKind.SHUTTER, ListKind.WB, ListKind.EV, ListKind.ASPECT))
            View.VISIBLE else View.GONE
        b.btnListAuto.text = when (kind) {
            ListKind.WB -> "Set"
            ListKind.ASPECT -> if (s.aspectCrop) "Crop" else "Guide"
            else -> "Auto"
        }
        b.wbExtras.visibility = if (kind == ListKind.WB) View.VISIBLE else View.GONE
        if (kind == ListKind.WB) {
            b.seekBa.progress = s.ba + 9
            b.seekGm.progress = s.gm + 9
            updateWbLabels()
        }
        showPage(b.pageList)
        refreshList(center = true)
    }

    private fun refreshList(center: Boolean) {
        val kind = listKind ?: return
        val (rows, selected) = buildRows(kind)
        listAdapter.rows = rows
        listAdapter.selected = selected
        listAdapter.notifyDataSetChanged()
        if (center && selected >= 0) {
            b.listView.post { b.listView.setSelectionFromTop(selected, b.listView.height / 2 - dp(20)) }
        }
    }

    private fun allFps(): List<Int> = fpsByFormat.values.flatten().distinct().sorted()

    private fun buildRows(kind: ListKind): Pair<List<Row>, Int> {
        val c = caps
        return when (kind) {
            ListKind.RES -> formats.map { f ->
                Row(f.label, "${f.width}×${f.height}", f.key)
            } to formats.indexOfFirst { it.key == format?.key }
            ListKind.PROJECT_FPS -> projectFpsOptions.map { Row(fpsText(it)) } to
                projectFpsOptions.indexOfFirst { abs(it - s.projectFps) < 0.01f }
            ListKind.FPS -> {
                val list = allFps()
                val cur = format
                list.map { fps ->
                    val here = cur != null && fpsByFormat[cur.key].orEmpty().contains(fps)
                    val note = when {
                        here && fps > s.projectFps * 1.5f -> "S&Q ${fmt1(fps / s.projectFps)}x"
                        here -> null
                        else -> c?.bestFormatFor(fps, cur?.aspect ?: 1.78f, mime())?.let { "maks ${it.label}" }
                    }
                    Row("$fps", note)
                } to list.indexOf(s.fps)
            }
            ListKind.LOOK -> Looks.names.map { Row(it) } to Looks.names.indexOf(s.look)
            ListKind.LENS -> lensChoices.map { Row(it.label, if (it.lens.aperture > 0f) String.format(Locale.US, "f%.1f", it.lens.aperture) else null) } to lensChoices.indexOfFirst {
                it.lens.id == lens?.id
            }
            ListKind.ISO -> {
                val o = isoOptions()
                o.map { Row("$it") } to (if (!s.isoAuto) o.indices.minByOrNull { abs(o[it] - s.iso) } ?: -1 else -1)
            }
            ListKind.SHUTTER -> {
                val o = angleOptions()
                o.map { Row(shutterLabel(it)) } to
                    (if (!s.shutterAuto) o.indices.minByOrNull { abs(o[it] - s.shutterAngle) } ?: -1 else -1)
            }
            ListKind.WB -> {
                val modes = wbModes()
                val rows = modes.map { Row(awbName(it)) } + Row("Custom")
                val sel = if (s.awbCustom) rows.size - 1 else modes.indexOf(s.awbMode)
                rows to sel
            }
            ListKind.EV -> {
                if (c == null || c.evStep <= 0f) return emptyList<Row>() to -1
                (c.evRange.lower..c.evRange.upper).map {
                    Row(String.format(Locale.US, "%+.1f", it * c.evStep))
                } to (s.evSteps - c.evRange.lower)
            }
            ListKind.ASPECT -> aspectOptions.map { Row(it.second) } to
                aspectOptions.indexOfFirst { abs(it.first - s.aspect) < 0.005f }
            ListKind.MENU -> menuRows() to -1
            ListKind.ORIENT -> orientOrder.map { Row(orientLabel(it)) } to orientOrder.indexOf(s.orient)
            ListKind.STAB -> stabOrder.map { m ->
                Row(stabLabel(m), if (stabAvailable(m)) null else "tidak didukung")
            } to stabOrder.indexOf(s.stabMode)
            ListKind.PROJECTS -> {
                val rows = listOf(Row("+  New project", key = "+new")) +
                    s.projects.sortedDescending().map { Row(it, key = it) }
                rows to rows.indexOfFirst { it.key == s.project }
            }
        }
    }

    private fun menuRows(): List<Row> {
        val c = caps
        val list = mutableListOf<Row>()
        list += Row("Open project", "›", "project")
        list += Row("Cinema Library", "›", "library")
        list += Row("Orientasi layar", orientLabel(), "orient")
        list += Row("Stabiliser", stabLabel(s.stabMode), "stab")
        list += Row("Metered manual", onOff(s.meteredManual), "metered")
        list += Row("Frame lines", onOff(s.frameLines), "frame")
        list += Row("Grid lines", onOff(s.gridLines), "grid")
        list += Row("Aspect mode", if (s.aspectCrop) "Crop" else "Guide", "aspectMode")
        list += Row("Level", onOff(s.level), "level")
        list += Row("Histogram", onOff(s.histogram), "hist")
        list += Row("Peaking", onOff(s.peaking), "peaking")
        list += Row("Zebra", onOff(s.zebra), "zebra")
        if (CameraCatalog.hasEncoder(CameraCatalog.MIME_HEVC)) list += Row("Codec", if (s.hevc) "H.265" else "H.264", "codec")
        list += Row("Mic gain", "+${s.micGain} dB", "mic")
        if (c?.hasFlash == true) list += Row("Torch", onOff(s.torch), "torch")
        list += Row("AE lock", onOff(s.aeLock), "aeLock")
        list += Row("Putar gambar 180°", onOff(s.rotate180), "rot")
        list += Row("Reset ke Auto", "›", "reset")
        list += Row("Versi", appVersion(), "version")
        return list
    }

    private fun onListPick(position: Int) {
        val c = caps
        when (listKind) {
            ListKind.RES -> {
                val f = formats.getOrNull(position) ?: return
                if (f.key != format?.key) {
                    s.formatKey = f.key
                    val fl = fpsByFormat[f.key].orEmpty()
                    if (s.fps !in fl) {
                        val nf = fl.filter { it <= s.fps }.maxOrNull() ?: fl.firstOrNull() ?: 30
                        toast("${f.label} maksimal ${fl.maxOrNull() ?: 30} fps — FPS jadi $nf")
                        s.fps = nf
                    }
                    openCamera()
                }
            }
            ListKind.PROJECT_FPS -> {
                val pf = projectFpsOptions.getOrNull(position) ?: return
                s.projectFps = pf
                // FPS rekam ikut project kecuali sedang slow motion
                val want = pf.roundToInt()
                val fl = format?.let { fpsByFormat[it.key] }.orEmpty()
                if (s.fps <= 60 && want in fl && want != s.fps) {
                    s.fps = want
                    openCamera()
                }
            }
            ListKind.FPS -> {
                val fps = allFps().getOrNull(position) ?: return
                selectFps(fps)
            }
            ListKind.LOOK -> {
                s.look = Looks.names.getOrNull(position) ?: return
                renderer.look = Looks.of(s.look)
            }
            ListKind.LENS -> {
                val ch = lensChoices.getOrNull(position) ?: return
                val changed = ch.lens.id != lens?.id
                if (!changed) {
                    animateZoomTo(ch.zoom)
                    refreshList(center = false)
                    return
                }
                s.zoom = ch.zoom
                zoomTarget = ch.zoom
                if (changed) {
                    s.lensId = ch.lens.id
                    resetFocus()
                    s.awbCustom = false
                    s.torch = false
                    openCamera()
                } else pushShot()
            }
            ListKind.ISO -> isoOptions().getOrNull(position)?.let { s.iso = it; s.isoAuto = false }
            ListKind.SHUTTER -> angleOptions().getOrNull(position)?.let { s.shutterAngle = it; s.shutterAuto = false }
            ListKind.WB -> {
                val modes = wbModes()
                if (position < modes.size) {
                    s.awbMode = modes[position]; s.awbCustom = false
                } else {
                    openWbCustom(); return
                }
            }
            ListKind.EV -> if (c != null) s.evSteps = c.evRange.lower + position
            ListKind.ASPECT -> {
                s.aspect = aspectOptions.getOrNull(position)?.first ?: return
                applyCrop()
            }
            ListKind.ORIENT -> {
                val o = orientOrder.getOrNull(position) ?: return
                if (recorder != null) { toast("Tidak bisa diubah saat merekam"); return }
                s.orient = o
                rotLocked = false
                s.save()
                requestedOrientation = orientationRequest()
            }
            ListKind.STAB -> {
                val m = stabOrder.getOrNull(position) ?: return
                if (!stabAvailable(m)) {
                    toast(if (m == 1 || m == 3) "Lensa ini tidak punya OIS" else "Kamera ini tidak punya EIS"); return
                }
                s.stabMode = m
                s.save()
                stabWarned = false
                pushShot()
                if (m >= 2) toast(
                    if (caps?.previewStabAvailable == true) "EIS kuat (preview stabilization) aktif — tepi gambar sedikit terpotong"
                    else "EIS memotong sedikit tepi gambar untuk meredam goyangan"
                )
            }
            ListKind.MENU -> { onMenuPick(menuRows().getOrNull(position)?.key ?: return); return }
            ListKind.PROJECTS -> {
                val key = buildRows(ListKind.PROJECTS).first.getOrNull(position)?.key ?: return
                s.project = if (key == "+new") Settings.newProjectName() else key
                s.projects.add(s.project)
                s.save()
                lastVideo = null
                b.imgThumb.setImageDrawable(null)
                loadLatestClip()
                showGridPage()
                return
            }
            null -> return
        }
        pushShot()
        updateUi()
        refreshList(center = false)
    }

    /** Pilih fps; jika resolusi sekarang tidak sanggup, otomatis ke resolusi maksimal yang sanggup. */
    private fun selectFps(fps: Int) {
        val c = caps ?: return
        val cur = format ?: return
        if (fpsByFormat[cur.key].orEmpty().contains(fps)) {
            if (fps != s.fps) {
                s.fps = fps
                openCamera()
            }
            return
        }
        val best = c.bestFormatFor(fps, cur.aspect, mime())
        if (best == null) {
            toast("$fps fps tidak didukung kamera ini")
            return
        }
        s.fps = fps
        s.formatKey = best.key
        toast("$fps fps maksimal ${best.label} di HP ini — resolusi otomatis ke ${best.label}")
        openCamera()
    }

    private fun onMenuPick(key: String) {
        when (key) {
            "project" -> { fromMenu = true; openList(ListKind.PROJECTS); return }
            "library" -> openGallery()
            "stab" -> { fromMenu = b.pageMenu.visibility == View.VISIBLE; openList(ListKind.STAB); return }
            "metered" -> s.meteredManual = !s.meteredManual
            "frame" -> s.frameLines = !s.frameLines
            "grid" -> s.gridLines = !s.gridLines
            "aspectMode" -> {
                if (recorder != null) { toast("Tidak bisa diubah saat merekam"); return }
                s.aspectCrop = !s.aspectCrop
                applyCrop()
            }
            "level" -> s.level = !s.level
            "hist" -> s.histogram = !s.histogram
            "peaking" -> { s.peaking = !s.peaking; renderer.peaking = s.peaking }
            "zebra" -> { s.zebra = !s.zebra; renderer.zebra = s.zebra }
            "codec" -> {
                if (recorder != null) { toast("Tidak bisa diubah saat merekam"); return }
                s.hevc = !s.hevc
                openCamera()
            }
            "mic" -> {
                s.micGain = when (s.micGain) { 0 -> 6; 6 -> 12; else -> 0 }
                audio.gainDb = s.micGain
            }
            "torch" -> { s.torch = !s.torch; pushShot() }
            "aeLock" -> { s.aeLock = !s.aeLock; pushShot() }
            "rot" -> { s.rotate180 = !s.rotate180; applyRotation() }
            "orient" -> { fromMenu = b.pageMenu.visibility == View.VISIBLE; openList(ListKind.ORIENT); return }
            "reset" -> resetAll()
        }
        s.save()
        updateUi()
        refreshList(center = false)
        if (b.pageMenu.visibility == View.VISIBLE) buildMenuGrid()
    }

    private fun onListHeaderButton() {
        when (listKind) {
            ListKind.ISO -> s.isoAuto = true
            ListKind.SHUTTER -> s.shutterAuto = true
            ListKind.EV -> s.evSteps = 0
            ListKind.WB -> { openWbCustom(); return }
            ListKind.ASPECT -> {
                if (recorder != null) { toast("Tidak bisa diubah saat merekam"); return }
                s.aspectCrop = !s.aspectCrop
                b.btnListAuto.text = if (s.aspectCrop) "Crop" else "Guide"
                toast(if (s.aspectCrop) "Crop: video direkam dengan rasio ini" else "Guide: hanya garis bantu, video tetap penuh")
                applyCrop()
            }
            else -> return
        }
        pushShot()
        updateUi()
        refreshList(center = true)
    }

    // ---------------------------------------------------------------- Menu 1 / 2 / 3

    private var fromMenu = false

    private class MenuCell(val key: String, val title: String, val value: String, val enabled: Boolean = true)

    private fun openMenu(tab: Int) {
        s.menuTab = tab
        listKind = null
        showPage(b.pageMenu)
        buildMenuGrid()
    }

    private fun backFromList() {
        if (fromMenu) {
            fromMenu = false
            listKind = null
            openMenu(s.menuTab)
        } else showGridPage()
    }

    private fun menuCells(tab: Int): List<MenuCell> {
        val c = caps
        val manualOk = c?.manualSensor == true && !highSpeed
        return when (tab) {
            1 -> listOf(
                MenuCell("m_lens", "Lens", lensLabel()),
                MenuCell("m_iris", "Iris", irisLabel(), (c?.apertures?.size ?: 0) > 1),
                MenuCell("m_hdr", "HDR", "Off", false),
                MenuCell("m_fps", "FPS", "${s.fps}"),
                MenuCell("m_pfps", "Project FPS", fpsText(s.projectFps)),
                MenuCell("m_res", "Video format", format?.let { "${it.width}x${it.height}P" } ?: "—"),
                MenuCell("m_slow", "Slow motion", if (s.fps > s.projectFps * 1.5f) "${fmt1(s.fps / s.projectFps)}x" else "Off"),
                MenuCell("m_markers", "Markers", onOff(s.gridLines)),
                MenuCell("m_light", "Video light", onOff(s.torch), c?.hasFlash == true && !highSpeed),
                MenuCell("m_stab", "Stabilization", stabLabel(s.stabMode)),
                MenuCell("m_aspect", "Aspect", if (s.aspect <= 0f) "Off" else aspectShort(s.aspect)),
            )
            2 -> listOf(
                MenuCell("m_wb", "WB", if (s.awbCustom) "Custom" else awbShort(s.awbMode)),
                MenuCell("m_iso", "ISO", if (!s.isoAuto && manualOk) "${s.iso}" else "Auto", manualOk),
                MenuCell("m_shutter", "Shutter", if (!s.shutterAuto && manualOk) String.format(Locale.US, "%.1f", s.shutterAngle) else "Auto", manualOk),
                MenuCell("m_ev", "AE level", if (c == null) "—" else String.format(Locale.US, "%+.1f", s.evSteps * c.evStep), !isManual()),
                MenuCell("m_mic", "Input volume", "+${s.micGain} dB"),
                MenuCell("m_codec", "Codec", if (s.hevc) "H.265" else "H.264", CameraCatalog.hasEncoder(CameraCatalog.MIME_HEVC)),
                MenuCell("m_face", "Face/Eye AF", onOff(s.faceAf), (c?.faceDetectMode ?: 0) != 0),
                MenuCell("m_focus", "Focus", b.valFocus.text.toString()),
                MenuCell("m_look", "Look", s.look),
            )
            else -> menuRows().filter { it.key != "stab" }.map { MenuCell(it.key, it.label, it.value ?: "") }
        }
    }

    private fun buildMenuGrid() {
        val tab = s.menuTab
        for ((i, t) in listOf(b.tabMenu1, b.tabMenu2, b.tabMenu3).withIndex()) {
            t.setTextColor(color(if (i + 1 == tab) R.color.accent_text else R.color.accent_dark))
        }
        val grid = b.menuGrid
        grid.removeAllViews()
        val cells = menuCells(tab)
        var row: LinearLayout? = null
        cells.forEachIndexed { i, cell ->
            if (i % 2 == 0) {
                row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply {
                        bottomMargin = dp(2)
                    }
                }
                grid.addView(row)
            }
            row!!.addView(makeMenuCell(cell))
        }
        if (cells.size % 2 == 1) row?.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
    }

    private fun makeMenuCell(cell: MenuCell): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundResource(R.drawable.cell_bg)
        setPadding(dp(6), dp(3), dp(4), 0)
        isClickable = true
        alpha = if (cell.enabled) 1f else 0.4f
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(2) }
        addView(TextView(context).apply {
            text = cell.title; textSize = 10f; setTextColor(Color.argb(220, 255, 255, 255)); isSingleLine = true
        })
        addView(TextView(context).apply {
            text = cell.value; textSize = 15f; setTextColor(color(R.color.accent_text)); isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        setOnClickListener { onMenuCell(cell) }
    }

    private fun onMenuCell(cell: MenuCell) {
        if (!cell.enabled) {
            toast(
                when (cell.key) {
                    "m_hdr" -> "HDR belum didukung di versi ini"
                    "m_iris" -> "Iris lensa HP ini tetap ${irisLabel()}"
                    "m_face" -> "Kamera ini tidak punya deteksi wajah"
                    else -> "${cell.title} tidak tersedia di mode ini"
                }
            )
            return
        }
        val list: ListKind? = when (cell.key) {
            "m_lens" -> ListKind.LENS
            "m_fps" -> ListKind.FPS
            "m_res" -> ListKind.RES
            "m_aspect" -> ListKind.ASPECT
            "m_wb" -> ListKind.WB
            "m_iso" -> ListKind.ISO
            "m_shutter" -> ListKind.SHUTTER
            "m_ev" -> ListKind.EV
            "m_stab" -> ListKind.STAB
            "m_pfps" -> ListKind.PROJECT_FPS
            "m_look" -> ListKind.LOOK
            else -> null
        }
        if (list != null) {
            fromMenu = true
            openList(list)
            if (listKind == null) fromMenu = false
            return
        }
        when (cell.key) {
            "m_iris" -> {
                val ap = caps?.apertures.orEmpty()
                val cur = if (s.aperture > 0f) s.aperture else ap.firstOrNull() ?: 0f
                s.aperture = ap[(ap.indexOf(cur) + 1) % ap.size]
                pushShot()
            }
            "m_slow" -> toggleSlowMotion()
            "m_markers" -> s.gridLines = !s.gridLines
            "m_light" -> { s.torch = !s.torch; pushShot() }
            "m_mic" -> onMenuPick("mic")
            "m_codec" -> onMenuPick("codec")
            "m_face" -> { s.faceAf = !s.faceAf; pushShot() }
            "m_focus" -> { openFocusPage(); return }
            else -> { onMenuPick(cell.key); return }
        }
        s.save()
        updateUi()
        buildMenuGrid()
    }

    /** Slow motion On = fps tertinggi (resolusi otomatis menyesuaikan), Off = kembali ke Project FPS. */
    private fun toggleSlowMotion() {
        if (recorder != null) { toast("Tidak bisa diubah saat merekam"); return }
        if (s.fps > s.projectFps * 1.5f) {
            val want = s.projectFps.roundToInt()
            val fl = allFps()
            selectFps(fl.minByOrNull { abs(it - want) } ?: 30)
        } else {
            val hs = allFps().filter { it >= s.projectFps * 2 }.maxOrNull()
            if (hs == null) toast("HP ini tidak mendukung slow motion") else selectFps(hs)
        }
    }

    private fun irisLabel(): String {
        val ap = if (s.aperture > 0f) s.aperture else caps?.apertures?.firstOrNull() ?: lens?.aperture ?: 0f
        return if (ap > 0f) String.format(Locale.US, "F%.1f", ap) else "—"
    }

    // ---------------------------------------------------------------- Zoom halus

    private var zoomTarget = 1f
    private var zoomSpeed = 0f
    private var zoomAnimator: ValueAnimator? = null
    private var zoomLoopRunning = false
    private var lastZoomFrame = 0L

    /** Tuas W-T: kecepatan -1..1. Zoom bergerak eksponensial agar terasa rata seperti lensa sinema. */
    private fun setZoomSpeed(v: Float) {
        zoomAnimator?.cancel()
        zoomSpeed = v
        if (v == 0f) zoomTarget = s.zoom
        startZoomLoop()
    }

    private fun startZoomLoop() {
        if (zoomLoopRunning) return
        zoomLoopRunning = true
        lastZoomFrame = System.nanoTime()
        handler.post(zoomLoop)
    }

    private val zoomLoop = object : Runnable {
        override fun run() {
            val c = caps
            if (c == null) { zoomLoopRunning = false; return }
            val now = System.nanoTime()
            val dt = ((now - lastZoomFrame) / 1e9f).coerceIn(0f, 0.1f)
            lastZoomFrame = now
            if (zoomSpeed != 0f) {
                // kecepatan penuh = 1 stop (2x) per detik
                zoomTarget = (zoomTarget * Math.pow(2.0, (zoomSpeed * dt).toDouble()).toFloat())
                    .coerceIn(c.minZoom, c.maxZoom)
            }
            // haluskan menuju target (ease-out)
            val k = 1f - Math.exp(-dt * 10.0).toFloat()
            val next = s.zoom + (zoomTarget - s.zoom) * k
            val done = zoomSpeed == 0f && abs(zoomTarget - s.zoom) < 0.002f
            s.zoom = if (done) zoomTarget else next
            pushShot()
            b.valLens.text = lensLabel()
            updateMm()
            if (done) {
                zoomLoopRunning = false
                if (b.pageMenu.visibility == View.VISIBLE) buildMenuGrid()
            } else handler.postDelayed(this, 16)
        }
    }

    /** Pindah ke preset zoom dengan gerakan halus (bukan lompat). */
    private fun animateZoomTo(target: Float) {
        val c = caps ?: return
        val to = target.coerceIn(c.minZoom, c.maxZoom)
        zoomAnimator?.cancel()
        zoomSpeed = 0f
        val from = s.zoom
        zoomAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 900
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener {
                val f = it.animatedValue as Float
                // interpolasi logaritmik agar kecepatan terasa rata
                s.zoom = (from * Math.pow((to / from).toDouble(), f.toDouble())).toFloat()
                zoomTarget = s.zoom
                pushShot()
                b.valLens.text = lensLabel()
                updateMm()
            }
            start()
        }
    }

    // ---------------------------------------------------------------- WB

    private fun wbModes(): List<Int> {
        val order = listOf(
            CaptureRequest.CONTROL_AWB_MODE_AUTO,
            CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT,
            CaptureRequest.CONTROL_AWB_MODE_WARM_FLUORESCENT,
            CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT,
            CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT,
            CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT,
            CaptureRequest.CONTROL_AWB_MODE_SHADE,
            CaptureRequest.CONTROL_AWB_MODE_TWILIGHT,
        )
        val avail = caps?.awbModes.orEmpty()
        return order.filter { it in avail }.ifEmpty { listOf(CaptureRequest.CONTROL_AWB_MODE_AUTO) }
    }

    private fun openWbCustom() {
        wbBefore = s.awbMode to s.awbCustom
        wbMeasuring = true
        s.awbCustom = false
        pushShot()
        showPage(b.pageWbCustom)
        b.gridView.showWbBox = true
    }

    private fun setWbCustom() {
        wbMeasuring = false
        s.awbCustom = true
        b.gridView.showWbBox = false
        pushShot()
        toast("WB custom disimpan")
        openList(ListKind.WB)
    }

    private fun cancelWbCustom() {
        wbMeasuring = false
        b.gridView.showWbBox = false
        wbBefore?.let { (m, c) -> s.awbMode = m; s.awbCustom = c }
        pushShot()
    }

    private fun applyWbTint() {
        val ba = s.ba * 0.025f
        val gm = s.gm * 0.025f
        renderer.wbGain = floatArrayOf((1f + ba) * (1f + gm / 2f), 1f - gm, (1f - ba) * (1f + gm / 2f))
    }

    private fun updateWbLabels() {
        b.txtBa.text = "B/A   " + when {
            s.ba > 0 -> "A${s.ba}"; s.ba < 0 -> "B${-s.ba}"; else -> "0"
        }
        b.txtGm.text = "G/M   " + when {
            s.gm > 0 -> "M${s.gm}"; s.gm < 0 -> "G${-s.gm}"; else -> "0"
        }
    }

    // ---------------------------------------------------------------- fokus

    private fun openFocusPage() {
        if (caps == null) return
        showPage(b.pageFocus)
        updateUi()
    }

    private fun sliderValue(): Float {
        val c = caps ?: return 0f
        if (c.minFocusDiopter <= 0f) return 0f
        val d = if (focusMode == FocusMode.MANUAL) focusDiopter else controller.lastFocusDiopter() ?: focusDiopter
        return (d / c.minFocusDiopter).coerceIn(0f, 1f)
    }

    private fun setManualFocus(v: Float) {
        val c = caps ?: return
        if (c.minFocusDiopter <= 0f) { toast("Lensa ini fokus tetap (tidak bisa fokus manual)"); updateUi(); return }
        if (highSpeed) { toast("Fokus manual tidak tersedia di ${s.fps} fps — ketuk layar untuk fokus"); updateUi(); return }
        focusAnimator?.cancel()
        focusMode = FocusMode.MANUAL
        focusDiopter = v.coerceIn(0f, 1f) * c.minFocusDiopter
        b.gridView.hideFocusBox()
        pushShot()
        updateUi()
    }

    private fun onFocusMark(isA: Boolean) {
        val mark = if (isA) focusA else focusB
        if (mark == null) {
            val v = sliderValue()
            if (isA) focusA = v else focusB = v
            toast("Titik ${if (isA) "A" else "B"} disimpan (tahan untuk ganti)")
            updateUi()
        } else rackFocusTo(mark)
    }

    /** Pindah fokus halus ke titik A/B (focus pull). */
    private fun rackFocusTo(target: Float) {
        val c = caps ?: return
        focusAnimator?.cancel()
        val from = sliderValue()
        focusMode = FocusMode.MANUAL
        var lastApply = 0L
        focusAnimator = ValueAnimator.ofFloat(from, target).apply {
            duration = (s.rackSeconds * 1000).toLong()
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                val v = anim.animatedValue as Float
                focusDiopter = v * c.minFocusDiopter
                b.focusSlider.value = v
                b.txtFocusValue.text = focusLabel(focusDiopter)
                val now = System.currentTimeMillis()
                if (now - lastApply > 33 || anim.animatedFraction >= 1f) {
                    lastApply = now
                    pushShot()
                }
            }
            start()
        }
    }

    private fun resetFocus() {
        focusAnimator?.cancel()
        focusMode = FocusMode.CONTINUOUS
        focusPoint = null
        focusA = null
        focusB = null
        b.gridView.hideFocusBox()
    }

    private fun resetAll() {
        s.isoAuto = true
        s.shutterAuto = true
        s.evSteps = 0
        s.awbMode = CaptureRequest.CONTROL_AWB_MODE_AUTO
        s.awbCustom = false
        s.ba = 0
        s.gm = 0
        s.aeLock = false
        s.look = "Standar"
        s.zoom = 1f
        s.torch = false
        renderer.look = Looks.of(s.look)
        applyWbTint()
        resetFocus()
        pushShot()
    }

    // ================================================================ nilai

    private fun isoOptions(): List<Int> {
        val r = caps?.isoRange ?: return emptyList()
        return isoStops.filter { r.contains(it) }
    }

    private fun angleOptions(): List<Float> {
        val r = caps?.exposureRange ?: return emptyList()
        return shutterAngles.filter {
            val ns = (it / 360.0 / s.fps * 1e9).toLong()
            ns in r.lower..r.upper
        }
    }

    private fun shutterLabel(angle: Float): String {
        val denom = (s.fps * 360f / angle).roundToInt()
        return String.format(Locale.US, "%.1f  (1/%d)", angle, denom)
    }

    private fun fpsText(f: Float) =
        if (abs(f - f.roundToInt()) < 0.001f) "${f.roundToInt()}" else String.format(Locale.US, "%.2f", f)

    private fun fmt1(v: Float) =
        if (abs(v - v.roundToInt()) < 0.05f) "${v.roundToInt()}" else String.format(Locale.US, "%.1f", v)

    // ================================================================ rekam

    private fun toggleRecording() {
        if (stopping) return
        if (recorder != null) stopRecording(blocking = false) else startRecording()
    }

    private fun startRecording() {
        val f = format ?: return
        val l = lens ?: return
        if (!cameraReady) {
            toast("Kamera belum siap"); return
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P && !has(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
            permissionLauncher.launch(requiredPermissions().toTypedArray()); return
        }
        val (w, h) = encodeSize(f)
        val cfg = RecordConfig(
            width = w, height = h,
            captureFps = s.fps,
            projectFps = s.projectFps,
            mime = mime(),
            withAudio = audio.isRunning,
            folder = s.project,
            fileName = String.format(Locale.US, "%s_C%03d", s.project, clipNumber),
            cameraRealtimeClock = caps?.timestampRealtime == true,
        )
        val r = Recorder(this, cfg)
        try {
            r.prepare(audio.sampleRate, audio.channels)
            r.start()
            renderer.setEncoder(r.inputSurface, r.encodedWidth, r.encodedHeight) { ts -> r.ptsForCameraTimestamp(ts) }
            if (r.slowFactor == 1f && audio.isRunning) audio.sink = AudioEngine.PcmSink { d, n, pts -> r.onPcm(d, n, pts) }
        } catch (e: Exception) {
            renderer.setEncoder(null, 0, 0, null)
            audio.sink = null
            try { r.stop() } catch (x: Exception) {}
            toast("Gagal mulai rekam: ${e.message}")
            return
        }
        recorder = r
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LOCKED
        if (r.slowFactor > 1f) toast("S&Q: slow motion ${fmt1(r.slowFactor)}x (tanpa audio)")
        updateUi()
    }

    private fun stopRecording(blocking: Boolean) {
        val r = recorder ?: return
        stopping = true
        renderer.setEncoder(null, 0, 0, null)
        audio.sink = null
        val finish = {
            val ok = r.stop()
            handler.post {
                recorder = null
                stopping = false
                if (!rotLocked) requestedOrientation = orientationRequest()
                b.txtTimecode.text = "00:00:00:00"
                if (ok) {
                    toast("Tersimpan: Movies/CinemaVideoPro/${s.project}")
                    clipNumber++
                    r.outputUri?.let { showThumbnail(it) }
                } else toast("Rekaman gagal disimpan")
                updateUi()
            }
        }
        if (blocking) {
            finish()
            recorder = null
            stopping = false
        } else io.execute { finish() }
        updateUi()
    }

    /** Timecode HH:MM:SS:FF mengikuti Project FPS. */
    private fun timecode(nanos: Long): String {
        val base = s.projectFps.roundToInt().coerceAtLeast(1)
        val totalFrames = nanos * base / 1_000_000_000L
        val ff = totalFrames % base
        val sec = totalFrames / base
        return String.format(Locale.US, "%02d:%02d:%02d:%02d", sec / 3600, (sec % 3600) / 60, sec % 60, ff)
    }

    // ================================================================ Grab

    private fun grabFrame() {
        val bitmap = b.previewView.bitmap ?: run { toast("Preview belum siap"); return }
        io.execute {
            val ok = try {
                val name = "${s.project}_GRAB_" + SimpleDateFormat("HHmmss", Locale.US).format(Date())
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/CinemaVideoPro")
                    }
                }
                val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("insert gagal")
                contentResolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                true
            } catch (e: Exception) {
                false
            }
            handler.post { toast(if (ok) "Frame disimpan ke Pictures/CinemaVideoPro" else "Gagal menyimpan frame") }
        }
    }

    // ================================================================ file & thumbnail

    private fun loadLatestClip() {
        val project = s.project
        io.execute {
            var uri: Uri? = null
            var count = 0
            try {
                contentResolver.query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Video.Media._ID),
                    "${MediaStore.Video.Media.DISPLAY_NAME} LIKE ?",
                    arrayOf("${project}_C%"),
                    "${MediaStore.Video.Media.DATE_ADDED} DESC"
                )?.use { cursor ->
                    count = cursor.count
                    if (cursor.moveToFirst()) uri = ContentUris.withAppendedId(
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cursor.getLong(0)
                    )
                }
            } catch (e: Exception) {
            }
            handler.post {
                clipNumber = count + 1
                updateUi()
            }
            uri?.let { showThumbnail(it) }
        }
    }

    private fun showThumbnail(uri: Uri) {
        lastVideo = uri
        io.execute {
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
        if (recorder != null) { toast("Hentikan rekaman dulu"); return }
        val uri = lastVideo ?: run { openGallery(); return }
        startActivity(Intent(this, GalleryActivity::class.java)
            .putExtra(GalleryActivity.EXTRA_OPEN_URI, uri.toString()))
    }

    /** Galeri bawaan aplikasi (All files / Cinema Library). */
    private fun openGallery() {
        if (recorder != null) { toast("Hentikan rekaman dulu"); return }
        startActivity(Intent(this, GalleryActivity::class.java))
    }

    // ================================================================ sensor level

    override fun onSensorChanged(event: SensorEvent) {
        @Suppress("DEPRECATION")
        val rotationDeg = when (windowManager.defaultDisplay.rotation) {
            Surface.ROTATION_90 -> 90f
            Surface.ROTATION_180 -> 180f
            Surface.ROTATION_270 -> 270f
            else -> 0f
        }
        var tilt = Math.toDegrees(atan2(event.values[0].toDouble(), event.values[1].toDouble())).toFloat() - rotationDeg
        while (tilt > 180f) tilt -= 360f
        while (tilt < -180f) tilt += 360f
        smoothTilt += 0.15f * (tilt - smoothTilt)
        b.levelMini.setTilt(smoothTilt)
        if (s.level) b.levelView.setTilt(smoothTilt)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    // ================================================================ tampilan

    private fun updateInfoStrip() {
        b.infoMode.text = if (highSpeed || (recorder?.slowFactor ?: 1f) > 1f || s.fps > s.projectFps * 1.5f) "S&Q" else "SDR"
        b.infoFormat.text = if (s.hevc) "H.265" else "H.264"
        val bm = getSystemService(BATTERY_SERVICE) as? BatteryManager
        val level = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        b.infoBattery.text = if (level in 0..100) "$level %" else "—"
        b.infoMem.text = try {
            @Suppress("DEPRECATION")
            val path = Environment.getExternalStorageDirectory().path
            String.format(Locale.US, "%.1f GB", StatFs(path).availableBytes / 1e9)
        } catch (e: Exception) {
            "—"
        }
    }

    private fun updateUi() {
        val c = caps
        val rec = recorder != null
        val manual = isManual()
        val f = format

        b.txtProject.text = s.project
        b.valRes.text = f?.let {
            val (w, h) = encodeSize(it)
            if ((w to h) != fullSize(it)) "${it.label}*" else it.label
        } ?: "—"
        b.valProjectFps.text = fpsText(s.projectFps)
        b.valFps.text = "${s.fps}"
        b.valLook.text = s.look
        b.valLens.text = lensLabel()
        b.valIso.text = if (!s.isoAuto && manual) "${s.iso}" else "Auto"
        b.valShutter.text = if (!s.shutterAuto && manual) String.format(Locale.US, "%.1f", s.shutterAngle) else "Auto"
        b.valWb.text = if (s.awbCustom) "Custom" else awbShort(s.awbMode)
        b.valFocus.text = when (focusMode) {
            FocusMode.MANUAL -> focusLabel(focusDiopter)
            FocusMode.LOCKED -> "AF-L"
            else -> "Auto"
        }
        b.valAspect.text = if (s.aspect <= 0f) "Off" else aspectShort(s.aspect) + if (s.aspectCrop) " C" else ""
        b.txtClip.text = String.format(Locale.US, "%03d", clipNumber)

        val dim = 0.4f
        for (v in listOf(b.cellRes, b.cellFps, b.cellProjectFps, b.cellLens, b.cellAspect)) v.alpha = if (rec) dim else 1f
        b.cellIso.alpha = if (c?.manualSensor == true && !highSpeed) 1f else dim
        b.cellShutter.alpha = if (c?.manualSensor == true && !highSpeed) 1f else dim
        b.cellFocus.alpha = if ((c?.minFocusDiopter ?: 0f) > 0f) 1f else dim

        // Halaman fokus
        if (c != null && c.minFocusDiopter > 0f) {
            if (focusMode == FocusMode.MANUAL) b.focusSlider.value = focusDiopter / c.minFocusDiopter
            b.focusSlider.markA = focusA
            b.focusSlider.markB = focusB
            b.focusSlider.enabledManual = focusMode == FocusMode.MANUAL
        }
        b.txtFocusValue.text = when (focusMode) {
            FocusMode.MANUAL -> focusLabel(focusDiopter)
            FocusMode.LOCKED -> "AF-L"
            else -> "AF"
        }
        val afOn = focusMode == FocusMode.CONTINUOUS
        b.btnFocusAf.text = if (afOn || focusMode == FocusMode.LOCKED) "▸ AF" else "AF"
        b.btnFocusMf.text = if (focusMode == FocusMode.MANUAL) "▸ MF" else "MF"
        b.btnFocusAf.setTextColor(color(if (focusMode != FocusMode.MANUAL) R.color.accent_text else R.color.dim_text))
        b.btnFocusMf.setTextColor(color(if (focusMode == FocusMode.MANUAL) R.color.accent_text else R.color.dim_text))

        // Viewfinder
        val clean = s.clean
        b.gridView.showGrid = s.gridLines && !clean
        b.gridView.frameRatio = if (s.aspect > 0f && !s.aspectCrop && s.frameLines) s.aspect else 0f
        b.levelView.visibility = visible(s.level && !clean)
        b.histogram.visibility = visible(s.histogram && !clean)
        b.evRuler.visibility = visible(!clean)
        b.zoomRocker.alpha = if ((caps?.maxZoom ?: 1f) > (caps?.minZoom ?: 1f) + 0.01f) 1f else 0.3f
        updateMm()
        b.evRuler.setEv(
            when {
                manual && s.meteredManual -> meteredEv()
                manual -> 0f
                else -> s.evSteps * (c?.evStep ?: 0f)
            }
        )
        renderer.peaking = s.peaking
        renderer.zebra = s.zebra
        applyWbTint()

        val badge = mutableListOf<String>()
        if (s.fps > s.projectFps * 1.5f) badge += "S&Q ${s.fps}→${fpsText(s.projectFps)}"
        if (s.aeLock) badge += "AE-L"
        val stab = listOfNotNull(if (oisActual == true) "OIS" else null, if (eisActual == true) "EIS" else null)
        if (stab.isNotEmpty()) badge += "✋" + stab.joinToString("+")
        if (s.peaking) badge += "PEAK"
        b.txtBadge.text = badge.joinToString("   ")
        b.txtBadge.visibility = visible(badge.isNotEmpty() && !clean)

        b.recBorder.visibility = visible(rec)
        b.btnDisp.setTextColor(if (clean) Color.WHITE else color(R.color.accent_text))
        b.btnRecord.isSelected = rec
        b.txtRecLabel.setTextColor(if (rec) Color.WHITE else color(R.color.rec_red))
        b.txtRecLabel.text = if (rec) "STOP" else "REC"

        updatePortrait()
        updateInfoStrip()
    }

    // ================================================================ potret (gaya Video Pro)

    private fun setupPortraitControls() {
        b.zoomRockerH?.onSpeed = { v -> setZoomSpeed(v) }
        b.pShutter?.setOnClickListener { openList(ListKind.SHUTTER) }
        b.pIso?.setOnClickListener { openList(ListKind.ISO) }
        b.pAe?.setOnClickListener { openList(ListKind.EV) }
        b.pWb?.setOnClickListener { openList(ListKind.WB) }
        b.pPeaking?.setOnClickListener { s.peaking = !s.peaking; s.save(); updateUi() }
        b.btnAuto?.setOnClickListener { toggleAllAuto() }
        b.btnLock?.setOnClickListener {
            uiLocked = !uiLocked
            if (uiLocked && b.sheet?.visibility == View.VISIBLE) showGridPage()
            showNote(if (uiLocked) "🔒 Terkunci · tekan Lock lagi untuk membuka" else "🔓 Kunci dibuka")
            updateUi()
        }
        b.btnRotLock?.setOnClickListener {
            if (recorder != null) { toast("Tidak bisa diubah saat merekam"); return@setOnClickListener }
            rotLocked = !rotLocked
            requestedOrientation = if (rotLocked) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LOCKED
                else orientationRequest()
            toast(if (rotLocked) "Rotasi layar dikunci" else "Rotasi layar otomatis")
            updateUi()
        }
        b.btnLensId?.setOnClickListener { openList(ListKind.LENS) }
        b.btnSwitchCam?.setOnClickListener { switchFrontBack() }
        b.txtProjPort?.setOnClickListener { openList(ListKind.PROJECTS) }
        b.btnMenuPort?.setOnClickListener { openMenu(s.menuTab) }
        b.btnAfPort?.setOnClickListener { b.btnFocusAf.performClick() }
        b.btnMfPort?.setOnClickListener {
            if ((caps?.minFocusDiopter ?: 0f) <= 0f) { toast("Lensa ini fokus tetap (tidak bisa fokus manual)"); return@setOnClickListener }
            if (focusMode != FocusMode.MANUAL) setManualFocus(sliderValue())
            openFocusPage()
        }
    }

    /** Ganti kamera depan ↔ kamera utama belakang. */
    private fun switchFrontBack() {
        if (recorder != null) { toast("Tidak bisa diubah saat merekam"); return }
        val cur = lens ?: return
        val target = if (cur.front) {
            lenses.firstOrNull { it.type == "Wide (utama)" } ?: lenses.firstOrNull { !it.front }
        } else lenses.firstOrNull { it.front }
        if (target == null) { toast(if (cur.front) "Kamera belakang tidak ditemukan" else "Kamera depan tidak ditemukan"); return }
        s.lensId = target.id
        s.zoom = 1f
        zoomTarget = 1f
        resetFocus()
        s.awbCustom = false
        s.torch = false
        s.save()
        openCamera()
    }

    /** Auto On = ISO, shutter, WB auto dan AE ±0. Auto Off = manual dari nilai live, shutter 180°. */
    private fun toggleAllAuto() {
        val c = caps ?: return
        val allAuto = s.isoAuto && s.shutterAuto && !s.awbCustom && s.awbMode == CaptureRequest.CONTROL_AWB_MODE_AUTO
        if (allAuto) {
            if (!c.manualSensor || highSpeed) {
                toast(if (highSpeed) "ISO/shutter manual tidak tersedia di ${s.fps} fps" else "Kamera ini tidak mendukung ISO/shutter manual")
                return
            }
            val r = c.isoRange
            val iso = liveIso ?: s.iso
            s.iso = if (r != null) iso.coerceIn(r.lower, r.upper) else iso
            s.isoAuto = false
            s.shutterAuto = false
            s.shutterAngle = 180f
        } else {
            s.isoAuto = true
            s.shutterAuto = true
            s.awbCustom = false
            s.awbMode = CaptureRequest.CONTROL_AWB_MODE_AUTO
            s.ba = 0; s.gm = 0
            s.evSteps = 0
            applyWbTint()
        }
        s.save()
        pushShot()
        updateUi()
    }

    private fun updateMm() {
        b.txtZoomMm.text = zoomMmText()
        b.txtMmPort?.text = "${lens?.let { (it.eqFocal * s.zoom).roundToInt() } ?: "—"} mm"
        // tombol tengah gaya Video Pro: focal saat ini, ketuk = pilih lensa
        b.btnLensId?.text = lens?.let { if (it.front) "Depan" else "${(it.eqFocal * s.zoom).roundToInt()}mm" } ?: "—"
    }

    private fun updatePortParams() {
        if (b.pShutterV == null) return
        val c = caps
        val manual = isManual()
        val shutterTxt = if (!s.shutterAuto && manual) "1/${(s.fps * 360f / s.shutterAngle).roundToInt()}"
            else liveExpNs?.takeIf { it > 0 }?.let { "1/${(1e9 / it).roundToInt()}" } ?: "Auto"
        val isoTxt = if (!s.isoAuto && manual) "${s.iso}" else liveIso?.toString() ?: "Auto"
        b.pShutterV?.text = shutterTxt + if (s.shutterAuto || !manual) " A" else ""
        b.pIsoV?.text = isoTxt + if (s.isoAuto || !manual) " A" else ""
        b.pAeV?.text = if (c == null) "—" else if (manual) "M" else String.format(Locale.US, "%+.1f", s.evSteps * c.evStep)
        b.pWbV?.text = if (s.awbCustom) "Custom" else awbShort(s.awbMode)
        b.pPeakingV?.text = onOff(s.peaking)
    }

    private fun updatePortrait() {
        if (b.sheet == null) return
        val rec = recorder != null
        val f = format
        b.txtProjPort?.text = s.project
        b.txtStby?.text = if (rec) "● REC" else "Stby"
        b.txtStby?.setTextColor(if (rec) color(R.color.rec_red) else Color.WHITE)
        b.txtFmt?.text = f?.let { val (w, h) = encodeSize(it); "${w}x${h}P" } ?: "—"
        b.txtFps?.text = if (s.fps > s.projectFps * 1.5f) "${s.fps}→${fpsText(s.projectFps)}fps" else "${fpsText(s.projectFps)}fps"
        val allAuto = s.isoAuto && s.shutterAuto && !s.awbCustom && s.awbMode == CaptureRequest.CONTROL_AWB_MODE_AUTO
        b.btnAuto?.isActivated = allAuto
        b.btnRotLock?.setTextColor(if (rotLocked) color(R.color.accent_text) else Color.WHITE)
        val lockAlpha = if (uiLocked) 0.3f else 1f
        for (v in listOfNotNull<View>(b.pShutter, b.pIso, b.pAe, b.pWb, b.pPeaking, b.btnAuto,
                b.btnRotLock, b.btnSwitchCam, b.btnLensId, b.btnMenuPort, b.btnAfPort, b.btnMfPort)) v.alpha = lockAlpha
        b.btnLock?.isSelected = uiLocked
        val mf = focusMode == FocusMode.MANUAL
        b.btnAfPort?.text = if (!mf) "▸ AF" else "AF"
        b.btnMfPort?.text = if (mf) "▸ MF" else "MF"
        b.btnAfPort?.setTextColor(color(if (!mf) R.color.accent_text else R.color.dim_text))
        b.btnMfPort?.setTextColor(color(if (mf) R.color.accent_text else R.color.dim_text))
        b.zoomRockerH?.alpha = if ((caps?.maxZoom ?: 1f) > (caps?.minZoom ?: 1f) + 0.01f) 1f else 0.3f
        updateMm()
        updatePortParams()
    }

    private val hitRect = android.graphics.Rect()

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (uiLocked) {
            // koordinat jendela (sama dengan getGlobalVisibleRect), bukan layar:
            // rawX/rawY meleset setinggi status bar/notch sehingga Lock tak bisa ditekan
            val x = ev.x.toInt()
            val y = ev.y.toInt()
            if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                // Seperti Video Pro: pengaturan terkunci; REC, Grab, zoom, DISP dan Lock tetap aktif
                lockGestureAllowed = listOfNotNull<View>(
                    b.btnRecord, b.btnLock, b.btnGrab, b.btnDisp, b.zoomRockerH, b.zoomRocker
                ).any { it.isShown && it.getGlobalVisibleRect(hitRect) && hitRect.contains(x, y) }
                if (!lockGestureAllowed) showNote("🔒 Terkunci · tekan Lock lagi untuk membuka")
            }
            if (!lockGestureAllowed) return true
        }
        return super.dispatchTouchEvent(ev)
    }

    private var lockGestureAllowed = false
    private val hideNote = Runnable { b.txtNote?.visibility = View.GONE }

    /** Pemberitahuan kecil di bawah viewfinder (potret); toast di landscape. */
    private fun showNote(msg: String) {
        val note = b.txtNote ?: run { toast(msg); return }
        note.text = msg
        note.visibility = View.VISIBLE
        handler.removeCallbacks(hideNote)
        handler.postDelayed(hideNote, 1500)
    }

    private fun orientationRequest() = when (s.orient) {
        1 -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        2 -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        else -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    /** Urutan di daftar: Auto, Landscape, Portrait. */
    private val orientOrder = listOf(2, 0, 1)

    private fun orientLabel(o: Int = s.orient) = when (o) {
        1 -> "Portrait"
        2 -> "Auto"
        else -> "Landscape"
    }

    private val stabOrder = listOf(3, 1, 2, 0)

    private fun stabLabel(m: Int) = when (m) {
        3 -> "OIS + EIS"
        1 -> "OIS"
        2 -> "EIS"
        else -> "Off"
    }

    private fun stabAvailable(m: Int): Boolean {
        val c = caps ?: return m == 0
        return when (m) {
            3 -> c.oisAvailable && (c.eisAvailable || c.previewStabAvailable)
            1 -> c.oisAvailable
            2 -> c.eisAvailable || c.previewStabAvailable
            else -> true
        }
    }

    private fun zoomMmText() = "${lens?.let { (it.eqFocal * s.zoom).roundToInt() } ?: "—"}\nmm"

    private fun lensLabel(): String {
        val l = lens ?: return "—"
        val mm = (l.eqFocal * s.zoom).roundToInt()
        return (if (l.front) "F " else "") + "${mm}mm"
    }

    private fun aspectShort(r: Float) = when {
        abs(r - 4f / 3f) < 0.01f -> "4:3"
        abs(r - 1f) < 0.01f -> "1:1"
        abs(r - 9f / 16f) < 0.01f -> "9:16"
        else -> String.format(Locale.US, "%.2f", r)
    }

    private fun awbName(mode: Int) = when (mode) {
        CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT -> "Tungsten  3200K"
        CaptureRequest.CONTROL_AWB_MODE_WARM_FLUORESCENT -> "Warm fluor.  3500K"
        CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT -> "Fluorescent  4000K"
        CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT -> "Daylight  5600K"
        CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT -> "Cloudy  6500K"
        CaptureRequest.CONTROL_AWB_MODE_SHADE -> "Shade  7500K"
        CaptureRequest.CONTROL_AWB_MODE_TWILIGHT -> "Twilight"
        else -> "Auto"
    }

    private fun awbShort(mode: Int) = when (mode) {
        CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT -> "3200K"
        CaptureRequest.CONTROL_AWB_MODE_WARM_FLUORESCENT -> "3500K"
        CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT -> "4000K"
        CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT -> "5600K"
        CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT -> "6500K"
        CaptureRequest.CONTROL_AWB_MODE_SHADE -> "7500K"
        CaptureRequest.CONTROL_AWB_MODE_TWILIGHT -> "Twilight"
        else -> "Auto"
    }

    private fun focusLabel(diopter: Float) =
        if (diopter < 0.05f) "∞" else String.format(Locale.US, "%.2fm", 1f / diopter)

    private fun appVersion(): String = try {
        @Suppress("DEPRECATION")
        packageManager.getPackageInfo(packageName, 0).versionName ?: "-"
    } catch (e: Exception) {
        "-"
    }

    private fun color(id: Int) = ContextCompat.getColor(this, id)
    private fun visible(show: Boolean) = if (show) View.VISIBLE else View.GONE
    private fun onOff(on: Boolean) = if (on) "On" else "Off"
    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    // ================================================================ adapter daftar

    /** Daftar gaya "roda pilihan": baris terpilih disorot kuning. */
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
            value.setTextColor(
                when {
                    isSel -> Color.BLACK
                    r.value == "Off" -> Color.argb(150, 255, 255, 255)
                    else -> color(R.color.accent_text)
                }
            )
            row.setBackgroundColor(if (isSel) color(R.color.accent) else Color.BLACK)
            return row
        }

        private fun makeRow(): LinearLayout = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(38))
            setPadding(dp(12), 0, dp(12), 0)
            addView(
                TextView(context).apply { textSize = 13f; isSingleLine = true },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            )
            addView(
                TextView(context).apply { textSize = 10f },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            )
        }
    }

    companion object {
        /** Kunci rotasi dari tombol potret; bertahan selama proses berjalan. */
        private var rotLocked = false
    }
}
