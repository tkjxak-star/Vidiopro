package com.cinemapro.video

import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** Galeri bawaan: klip & Grab dari Movies/Pictures CinemaVideoPro, pemutar video sendiri. */
class GalleryActivity : AppCompatActivity() {

    private data class Item(
        val uri: Uri,
        val id: Long,
        val video: Boolean,
        val name: String,
        val project: String,
        val durationMs: Long,
        val width: Int,
        val height: Int,
        val size: Long,
        val dateSec: Long,
    )

    private val io = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private val thumbs = LruCache<Long, Bitmap>(80)

    private var all: List<Item> = emptyList()
    private var shown: List<Item> = emptyList()
    private var showVideos = true
    private var project: String? = null // null = semua

    private lateinit var grid: GridView
    private lateinit var tabVideo: TextView
    private lateinit var tabGrab: TextView
    private lateinit var txtProject: TextView
    private lateinit var txtCount: TextView
    private lateinit var empty: TextView
    private val adapter = GridAdapter()

    // pemutar
    private lateinit var viewer: FrameLayout
    private lateinit var videoView: VideoView
    private lateinit var imageView: ImageView
    private lateinit var seek: SeekBar
    private lateinit var txtTime: TextView
    private lateinit var btnPlay: TextView
    private lateinit var txtTitle: TextView
    private lateinit var controls: View
    private var current: Item? = null

    private val accent by lazy { ContextCompat.getColor(this, R.color.accent) }
    private val dim = Color.argb(140, 255, 255, 255)

    private val deleteLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
            if (it.resultCode == RESULT_OK) {
                closeViewer(); load()
            }
        }

    private val progress = object : Runnable {
        override fun run() {
            if (viewer.visibility == View.VISIBLE && current?.video == true) {
                val d = videoView.duration
                if (d > 0) {
                    seek.max = d
                    seek.progress = videoView.currentPosition
                    txtTime.text = "${mmss(videoView.currentPosition.toLong())} / ${mmss(d.toLong())}"
                }
                btnPlay.text = if (videoView.isPlaying) "❚❚" else "▶"
            }
            main.postDelayed(this, 200)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        project = intent.getStringExtra(EXTRA_PROJECT)
        setContentView(buildUi())
        load()
        intent.getStringExtra(EXTRA_OPEN_URI)?.let { pendingOpen = Uri.parse(it) }
    }

    private var pendingOpen: Uri? = null
    private var fullscreen = false
    private lateinit var top: View
    private lateinit var btnFull: TextView
    private var videoAspect = 0f
    private var videoW = 0
    private var videoH = 0
    private lateinit var btnRotateFs: TextView
    private lateinit var btnFill: TextView
    private val prefs by lazy { getSharedPreferences("cvp", MODE_PRIVATE) }
    /** Layar penuh untuk video landscape: true = putar ke landscape, false = tetap potret. */
    private var fsRotate: Boolean
        get() = prefs.getBoolean("galFsRotate", true)
        set(v) { prefs.edit().putBoolean("galFsRotate", v).apply() }
    /** true = isi layar (potong tepi), false = pas (seluruh gambar terlihat). */
    private var fsFill: Boolean
        get() = prefs.getBoolean("galFsFill", false)
        set(v) { prefs.edit().putBoolean("galFsFill", v).apply() }

    override fun onResume() {
        super.onResume()
        main.post(progress)
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(progress)
        if (::videoView.isInitialized && videoView.isPlaying) videoView.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdownNow()
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        when {
            fullscreen -> setFullscreen(false)
            viewer.visibility == View.VISIBLE -> closeViewer()
            else -> super.onBackPressed()
        }
    }

    // ================================================================ UI

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    private fun text(s: String, size: Float, color: Int = Color.WHITE) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color); gravity = Gravity.CENTER_VERTICAL
    }

    private fun buildUi(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(ContextCompat.getColor(context, R.color.pane)) }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(8), 0)
        }
        header.addView(text("‹  All files", 16f).apply {
            setPadding(dp(6), 0, dp(16), 0)
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        tabVideo = tab("Video") { showVideos = true; filter() }
        tabGrab = tab("Grab") { showVideos = false; filter() }
        header.addView(tabVideo)
        header.addView(tabGrab)
        txtProject = text("", 13f, accent).apply {
            setPadding(dp(16), 0, dp(8), 0)
            setOnClickListener { pickProject() }
        }
        header.addView(txtProject, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        txtCount = text("", 12f, dim)
        header.addView(txtCount, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        col.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)))

        val body = FrameLayout(this)
        grid = GridView(this).apply {
            numColumns = GridView.AUTO_FIT
            columnWidth = dp(176)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            horizontalSpacing = dp(4)
            verticalSpacing = dp(4)
            setPadding(dp(6), dp(2), dp(6), dp(6))
            clipToPadding = false
            selector = GradientDrawable().apply { setColor(Color.TRANSPARENT) }
            adapter = this@GalleryActivity.adapter
            setOnItemClickListener { _, _, pos, _ -> shown.getOrNull(pos)?.let { open(it) } }
            setOnItemLongClickListener { _, _, pos, _ -> shown.getOrNull(pos)?.let { showInfo(it) }; true }
        }
        body.addView(grid)
        empty = text("Belum ada file", 14f, dim).apply { gravity = Gravity.CENTER; visibility = View.GONE }
        body.addView(empty, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        col.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(col)

        root.addView(buildViewer())
        return root
    }

    private fun tab(label: String, onClick: () -> Unit) = text(label, 13f).apply {
        gravity = Gravity.CENTER
        setPadding(dp(14), 0, dp(14), 0)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(4) }
    }

    private fun buildViewer(): View {
        viewer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
            isClickable = true
        }
        videoView = VideoView(this)
        viewer.addView(videoView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        imageView = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; visibility = View.GONE }
        viewer.addView(imageView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        viewer.setOnClickListener { controls.visibility = if (controls.visibility == View.VISIBLE) View.GONE else View.VISIBLE }

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.argb(150, 0, 0, 0))
            setPadding(dp(10), 0, dp(10), 0)
        }
        top.addView(text("✕", 18f, accent).apply { setPadding(dp(4), 0, dp(14), 0); setOnClickListener { closeViewer() } })
        txtTitle = text("", 13f)
        top.addView(txtTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        top.addView(barButton("Info") { current?.let { showInfo(it) } })
        top.addView(barButton("Share") { current?.let { share(it) } })
        top.addView(barButton("Hapus") { current?.let { confirmDelete(it) } })
        box.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)))
        this.top = top
        box.addView(View(this), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.argb(150, 0, 0, 0))
            setPadding(dp(10), 0, dp(14), 0)
        }
        btnPlay = text("▶", 18f, accent).apply {
            gravity = Gravity.CENTER
            setOnClickListener { if (videoView.isPlaying) videoView.pause() else videoView.start() }
        }
        bottom.addView(btnPlay, LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.MATCH_PARENT))
        seek = SeekBar(this).apply {
            progressTintList = android.content.res.ColorStateList.valueOf(accent)
            thumbTintList = android.content.res.ColorStateList.valueOf(accent)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    if (fromUser) videoView.seekTo(p)
                }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) {}
            })
        }
        bottom.addView(seek, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        txtTime = text("00:00 / 00:00", 12f).apply { typeface = android.graphics.Typeface.MONOSPACE }
        bottom.addView(txtTime)
        btnFull = text("⛶", 20f, accent).apply {
            gravity = Gravity.CENTER
            contentDescription = "Layar penuh"
            setOnClickListener { setFullscreen(!fullscreen) }
        }
        btnRotateFs = text("⟳", 18f, accent).apply {
            gravity = Gravity.CENTER
            contentDescription = "Putar / tetap potret"
            visibility = View.GONE
            setOnClickListener {
                fsRotate = !fsRotate
                toast(if (fsRotate) "Layar penuh: diputar ke landscape" else "Layar penuh: tetap potret")
                setFullscreen(true)
            }
        }
        bottom.addView(btnRotateFs, LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.MATCH_PARENT))
        btnFill = text("Pas", 13f, accent).apply {
            gravity = Gravity.CENTER
            contentDescription = "Pas / isi layar"
            visibility = View.GONE
            setOnClickListener {
                fsFill = !fsFill
                applyVideoScale()
                text = if (fsFill) "Isi" else "Pas"
            }
        }
        bottom.addView(btnFill, LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.MATCH_PARENT))
        bottom.addView(btnFull, LinearLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.MATCH_PARENT))
        viewer.addOnLayoutChangeListener { _, l, t, r, bt, ol, ot, or_, ob ->
            if (r - l != or_ - ol || bt - t != ob - ot) viewer.post { applyVideoScale() }
        }
        box.addView(bottom, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))
        controls = box
        viewer.addView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        videoView.setOnCompletionListener { btnPlay.text = "▶" }
        videoView.setOnErrorListener { _, _, _ -> toast("Klip tidak bisa diputar"); true }
        return viewer
    }

    private fun barButton(label: String, onClick: () -> Unit) = text(label, 13f, accent).apply {
        gravity = Gravity.CENTER
        setPadding(dp(14), 0, dp(14), 0)
        setOnClickListener { onClick() }
    }

    // ================================================================ data

    private fun load() {
        io.execute {
            val list = mutableListOf<Item>()
            list += query(true)
            list += query(false)
            list.sortByDescending { it.dateSec }
            main.post {
                all = list
                filter()
                pendingOpen?.let { u ->
                    pendingOpen = null
                    val id = u.lastPathSegment?.toLongOrNull()
                    all.firstOrNull { it.video && it.id == id }?.let { open(it) }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun query(video: Boolean): List<Item> {
        val out = mutableListOf<Item>()
        val base = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val folder = if (video) "Movies/CinemaVideoPro/" else "Pictures/CinemaVideoPro/"
        val q29 = Build.VERSION.SDK_INT >= 29
        val pathCol = if (q29) MediaStore.MediaColumns.RELATIVE_PATH else MediaStore.MediaColumns.DATA
        val cols = mutableListOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, pathCol,
            MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT,
        )
        if (video) cols += MediaStore.Video.VideoColumns.DURATION
        val sel = "$pathCol LIKE ?"
        val arg = if (q29) "$folder%" else "%/$folder%"
        try {
            contentResolver.query(base, cols.toTypedArray(), sel, arrayOf(arg), null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val path = c.getString(2) ?: ""
                    val after = path.substringAfter(folder, "")
                    val proj = after.substringBefore('/').ifEmpty { "-" }
                    out += Item(
                        uri = ContentUris.withAppendedId(base, id),
                        id = if (video) id else -id - 1,
                        video = video,
                        name = c.getString(1) ?: "",
                        project = proj,
                        durationMs = if (video) c.getLong(7) else 0L,
                        width = c.getInt(5),
                        height = c.getInt(6),
                        size = c.getLong(3),
                        dateSec = c.getLong(4),
                    )
                }
            }
        } catch (e: Exception) {
        }
        return out
    }

    private fun filter() {
        shown = all.filter { it.video == showVideos && (project == null || it.project == project) }
        tabVideo.background = tabBg(showVideos)
        tabGrab.background = tabBg(!showVideos)
        tabVideo.setTextColor(if (showVideos) Color.BLACK else Color.WHITE)
        tabGrab.setTextColor(if (!showVideos) Color.BLACK else Color.WHITE)
        txtProject.text = "Project: " + (project ?: "Semua") + "  ▾"
        val totalMs = shown.sumOf { it.durationMs }
        txtCount.text = if (showVideos) "${shown.size} klip · ${mmss(totalMs)}" else "${shown.size} gambar"
        empty.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
    }

    private fun tabBg(on: Boolean) = GradientDrawable().apply {
        cornerRadius = dp(15).toFloat()
        if (on) setColor(accent) else { setColor(Color.TRANSPARENT); setStroke(dp(1), dim) }
    }

    private fun pickProject() {
        val names = listOf("Semua") + all.map { it.project }.distinct().sortedDescending()
        AlertDialog.Builder(this)
            .setTitle("Pilih project")
            .setItems(names.toTypedArray()) { _, i ->
                project = if (i == 0) null else names[i]
                filter()
            }
            .show()
    }

    // ================================================================ grid

    private inner class GridAdapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int): Any = shown[position]
        override fun getItemId(position: Int) = shown[position].id

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val cell = convertView as? FrameLayout ?: makeCell()
            val img = cell.getChildAt(0) as ImageView
            val badge = cell.getChildAt(1) as TextView
            val name = cell.getChildAt(2) as TextView
            val it = shown[position]
            img.tag = it.id
            img.setImageBitmap(thumbs.get(it.id))
            if (thumbs.get(it.id) == null) loadThumb(it, img)
            badge.text = if (it.video) mmss(it.durationMs) else "GRAB"
            name.text = it.name.substringBeforeLast('.')
            return cell
        }

        private fun makeCell(): FrameLayout = FrameLayout(this@GalleryActivity).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(108))
            setBackgroundColor(Color.rgb(30, 30, 30))
            addView(ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP },
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(text("", 10f).apply {
                setBackgroundColor(Color.argb(170, 0, 0, 0)); setPadding(dp(5), dp(1), dp(5), dp(1))
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
                setMargins(0, dp(4), dp(4), 0)
            })
            addView(text("", 10f).apply {
                setBackgroundColor(Color.argb(150, 0, 0, 0)); setPadding(dp(6), dp(2), dp(6), dp(2)); isSingleLine = true
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        }
    }

    @Suppress("DEPRECATION")
    private fun loadThumb(item: Item, target: ImageView) {
        io.execute {
            val bmp: Bitmap? = try {
                if (Build.VERSION.SDK_INT >= 29) {
                    contentResolver.loadThumbnail(item.uri, Size(352, 198), null)
                } else if (item.video) {
                    MediaStore.Video.Thumbnails.getThumbnail(contentResolver, item.id, MediaStore.Video.Thumbnails.MINI_KIND, null)
                } else {
                    MediaStore.Images.Thumbnails.getThumbnail(contentResolver, -item.id - 1, MediaStore.Images.Thumbnails.MINI_KIND, null)
                }
            } catch (e: Exception) {
                null
            }
            if (bmp != null) {
                thumbs.put(item.id, bmp)
                main.post { if (target.tag == item.id) target.setImageBitmap(bmp) }
            }
        }
    }

    // ================================================================ pemutar

    private fun open(item: Item) {
        current = item
        txtTitle.text = item.name
        viewer.visibility = View.VISIBLE
        controls.visibility = View.VISIBLE
        if (item.video) {
            imageView.visibility = View.GONE
            videoView.visibility = View.VISIBLE
            seek.visibility = View.VISIBLE
            btnPlay.visibility = View.VISIBLE
            txtTime.visibility = View.VISIBLE
            videoView.setVideoURI(item.uri)
            videoView.setOnPreparedListener { mp ->
                seek.max = mp.duration
                videoAspect = if (mp.videoHeight > 0) mp.videoWidth.toFloat() / mp.videoHeight else 0f
                videoW = mp.videoWidth
                videoH = mp.videoHeight
                applyVideoScale()
                if (fullscreen) setFullscreen(true)
                videoView.start()
                main.postDelayed({ if (videoView.isPlaying) controls.visibility = View.GONE }, 2500)
            }
        } else {
            videoView.stopPlayback()
            videoView.visibility = View.GONE
            seek.visibility = View.GONE
            btnPlay.visibility = View.GONE
            txtTime.visibility = View.GONE
            imageView.visibility = View.VISIBLE
            imageView.setImageURI(item.uri)
        }
    }

    /**
     * Layar penuh: layar diputar mengikuti video (landscape/potret), bar atas disembunyikan,
     * kontrol muncul saat layar disentuh. Tombol ⛶ atau Back untuk keluar.
     */
    private fun setFullscreen(on: Boolean) {
        fullscreen = on
        requestedOrientation = when {
            !on -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
            current?.video == true && videoAspect >= 1f ->
                if (fsRotate) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            current?.video == true && videoAspect > 0f -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            else -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        }
        top.visibility = if (on) View.GONE else View.VISIBLE
        val vid = current?.video == true
        btnRotateFs.visibility = if (on && vid && videoAspect >= 1f) View.VISIBLE else View.GONE
        btnFill.visibility = if (on && vid) View.VISIBLE else View.GONE
        btnFill.text = if (fsFill) "Isi" else "Pas"
        applyVideoScale()
        btnFull.text = if (on) "✕⛶" else "⛶"
        btnFull.textSize = if (on) 15f else 20f
        if (on) main.postDelayed({ if (fullscreen && videoView.isPlaying) controls.visibility = View.GONE }, 1500)
        else controls.visibility = View.VISIBLE
    }

    /** Pas = seluruh video terlihat; Isi (hanya layar penuh) = memenuhi layar, tepi terpotong. */
    private fun applyVideoScale() {
        val lp = videoView.layoutParams as FrameLayout.LayoutParams
        val pw = viewer.width
        val ph = viewer.height
        if (fullscreen && fsFill && videoW > 0 && videoH > 0 && pw > 0 && ph > 0) {
            val sc = maxOf(pw.toFloat() / videoW, ph.toFloat() / videoH)
            lp.width = (videoW * sc).roundToInt()
            lp.height = (videoH * sc).roundToInt()
        } else {
            lp.width = ViewGroup.LayoutParams.WRAP_CONTENT
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
        }
        lp.gravity = Gravity.CENTER
        videoView.layoutParams = lp
    }

    private fun closeViewer() {
        if (fullscreen) setFullscreen(false)
        videoView.stopPlayback()
        imageView.setImageDrawable(null)
        viewer.visibility = View.GONE
        current = null
    }

    private fun showInfo(item: Item) {
        io.execute {
            var fps = ""
            var codec = ""
            var audio = "Tidak ada"
            if (item.video) {
                val ex = MediaExtractor()
                try {
                    ex.setDataSource(this, item.uri, null)
                    for (i in 0 until ex.trackCount) {
                        val f = ex.getTrackFormat(i)
                        val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                        if (mime.startsWith("video/")) {
                            codec = when (mime) {
                                MediaFormat.MIMETYPE_VIDEO_HEVC -> "H.265"
                                MediaFormat.MIMETYPE_VIDEO_AVC -> "H.264"
                                else -> mime
                            }
                            if (f.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                                fps = try { "${f.getInteger(MediaFormat.KEY_FRAME_RATE)}" } catch (e: Exception) {
                                    String.format(Locale.US, "%.2f", f.getFloat(MediaFormat.KEY_FRAME_RATE))
                                }
                            }
                        } else if (mime.startsWith("audio/")) {
                            val ch = if (f.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) f.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 0
                            audio = "AAC " + if (ch == 2) "stereo" else "mono"
                        }
                    }
                } catch (e: Exception) {
                } finally {
                    ex.release()
                }
            }
            val lines = mutableListOf(
                "Nama: ${item.name}",
                "Project: ${item.project}",
                "Resolusi: ${item.width}×${item.height}",
            )
            if (item.video) {
                lines += "Durasi: ${mmss(item.durationMs)}"
                if (fps.isNotEmpty()) lines += "FPS: $fps"
                if (codec.isNotEmpty()) lines += "Codec: $codec"
                lines += "Audio: $audio"
            }
            lines += String.format(Locale.US, "Ukuran: %.1f MB", item.size / 1e6)
            lines += "Tanggal: " + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(item.dateSec * 1000))
            main.post {
                AlertDialog.Builder(this).setTitle("Info").setMessage(lines.joinToString("\n"))
                    .setPositiveButton("OK", null).show()
            }
        }
    }

    private fun share(item: Item) {
        try {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = if (item.video) "video/mp4" else "image/jpeg"
                putExtra(Intent.EXTRA_STREAM, item.uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }, "Bagikan"))
        } catch (e: Exception) {
            toast("Tidak bisa membagikan")
        }
    }

    private fun confirmDelete(item: Item) {
        AlertDialog.Builder(this)
            .setTitle("Hapus file?")
            .setMessage(item.name)
            .setNegativeButton("Batal", null)
            .setPositiveButton("Hapus") { _, _ -> delete(item) }
            .show()
    }

    private fun delete(item: Item) {
        try {
            val n = contentResolver.delete(item.uri, null, null)
            if (n > 0) {
                toast("Dihapus"); closeViewer(); load()
            } else toast("Gagal menghapus")
        } catch (e: SecurityException) {
            // File dari instalasi sebelumnya: minta izin hapus ke sistem
            val sender = when {
                Build.VERSION.SDK_INT >= 30 ->
                    MediaStore.createDeleteRequest(contentResolver, listOf(item.uri)).intentSender
                Build.VERSION.SDK_INT == 29 && e is RecoverableSecurityException ->
                    e.userAction.actionIntent.intentSender
                else -> null
            }
            if (sender != null) deleteLauncher.launch(IntentSenderRequest.Builder(sender).build())
            else toast("Tidak punya izin menghapus file ini")
        }
    }

    private fun mmss(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
        else String.format(Locale.US, "%02d:%02d", s / 60, s % 60)
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    companion object {
        const val EXTRA_PROJECT = "project"
        const val EXTRA_OPEN_URI = "open"
    }
}
