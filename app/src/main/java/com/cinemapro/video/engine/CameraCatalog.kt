package com.cinemapro.video.engine

import android.content.Context
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.util.Range
import android.util.Size
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Satu kamera (Camera ID) yang bisa dibuka aplikasi. */
data class LensSpec(
    val id: String,
    val front: Boolean,
    val eqFocal: Int,
    val aperture: Float,
    /** Ultrawide / Wide / Tele / Macro / Depan / Multi. */
    val type: String = "",
    val megapixels: Float = 0f,
) {
    val label: String
        get() {
            val f = if (aperture > 0f) String.format(Locale.US, " f%.1f", aperture) else ""
            return "${eqFocal}mm$f"
        }
    /** Untuk daftar Lens: "ID 2 · Ultrawide". */
    val title: String get() = "ID $id · $type"
}

/** Ukuran video yang direkam (ukuran encoder). */
data class FormatOption(
    val width: Int,
    val height: Int,
    val label: String,
    val openGate: Boolean,
) {
    val key: String get() = "${width}x$height"
    val aspect: Float get() = width.toFloat() / height
    val pixels: Int get() = width * height
}

object CameraCatalog {

    /** Kandidat resolusi. Kamera dan encoder HP yang menentukan mana yang tampil. */
    private val CANDIDATES = listOf(
        FormatOption(3840, 2160, "4K UHD", false),
        FormatOption(2560, 1440, "2K QHD", false),
        FormatOption(1920, 1080, "FHD 1080p", false),
        FormatOption(1280, 720, "HD 720p", false),
        FormatOption(848, 480, "SD 480p", false),
        FormatOption(2880, 2160, "Open Gate 2.9K", true),
        FormatOption(2560, 1920, "Open Gate 2.5K", true),
        FormatOption(2048, 1536, "Open Gate 2K", true),
        FormatOption(1920, 1440, "Open Gate 1440", true),
        FormatOption(1440, 1080, "Open Gate 1080", true),
    )

    val FPS_CANDIDATES = listOf(24, 25, 30, 48, 50, 60, 120, 240)

    /**
     * Semua Camera ID: yang diumumkan sistem, kamera fisik di dalam kamera logis (Android 9+),
     * dan ID tersembunyi 0..9 yang dibuka sebagian HP (mis. Xiaomi: ultrawide/macro).
     */
    fun lenses(context: Context): List<LensSpec> {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val ids = LinkedHashSet<String>()
        try {
            ids += manager.cameraIdList
        } catch (e: Exception) {
        }
        val logical = HashSet<String>()
        if (Build.VERSION.SDK_INT >= 28) {
            for (id in ids.toList()) {
                try {
                    val phys = manager.getCameraCharacteristics(id).physicalCameraIds
                    if (phys.isNotEmpty()) logical += id
                } catch (e: Exception) {
                }
            }
        }
        for (i in 0..9) ids += i.toString()

        val raw = mutableListOf<Pair<LensSpec, Float>>() // spec + min focus diopter
        for (id in ids) {
            try {
                val c = manager.getCameraCharacteristics(id)
                val facing = c.get(CameraCharacteristics.LENS_FACING)
                if (facing == CameraMetadata.LENS_FACING_EXTERNAL) continue
                val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
                if (!caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE)) continue
                val focal = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 4.5f
                val sensor = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
                val diag = if (sensor != null) {
                    sqrt(sensor.width * sensor.width + sensor.height * sensor.height)
                } else 7.66f
                val eq = (focal * 43.27f / diag).roundToInt().coerceIn(8, 400)
                val ap = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.firstOrNull() ?: 0f
                val px = c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
                val mp = if (px != null) px.width * px.height / 1e6f else 0f
                val minFocus = c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
                val front = facing == CameraMetadata.LENS_FACING_FRONT
                raw += LensSpec(id, front, eq, ap, if (id in logical) "Multi" else "", mp) to minFocus
            } catch (e: Exception) {
                // ID tidak ada / tidak boleh dibuka
            }
        }
        // Tentukan jenis lensa. Kamera utama = belakang dengan megapiksel terbesar.
        val main = raw.filter { !it.first.front }.maxByOrNull { it.first.megapixels }?.first
        val result = raw.map { (l, minFocus) ->
            val type = when {
                l.front -> "Depan"
                l.type == "Multi" -> "Multi"
                l == main -> "Wide (utama)"
                main != null && l.eqFocal < main.eqFocal * 0.8f -> "Ultrawide"
                main != null && l.eqFocal > main.eqFocal * 1.6f -> "Tele"
                l.megapixels in 0.1f..5.5f && minFocus >= 10f -> "Macro"
                l.megapixels in 0.1f..5.5f -> "Macro/Depth"
                else -> "Wide"
            }
            l.copy(type = type)
        }
        return result.sortedWith(compareBy<LensSpec> { it.front }.thenBy { it.id.toIntOrNull() ?: 99 })
    }

    fun caps(context: Context, lens: LensSpec): CameraCaps {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        return CameraCaps(lens, manager.getCameraCharacteristics(lens.id))
    }

    // ------------------------------------------------------------ encoder

    private val encoderCache = HashMap<String, Boolean>()

    fun hasEncoder(mime: String): Boolean = encoderInfos(mime).isNotEmpty()

    private fun encoderInfos(mime: String): List<MediaCodecInfo.VideoCapabilities> {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        return list.filter { it.isEncoder && it.supportedTypes.any { t -> t.equals(mime, true) } }
            .mapNotNull {
                try {
                    it.getCapabilitiesForType(mime).videoCapabilities
                } catch (e: Exception) {
                    null
                }
            }
    }

    fun encoderSupports(mime: String, w: Int, h: Int, fps: Int): Boolean {
        val key = "$mime/$w/$h/$fps"
        encoderCache[key]?.let { return it }
        val ok = encoderInfos(mime).any { v ->
            try {
                // Banyak encoder (mis. MediaTek) melapor kelipatan 16, padahal 1080 tetap bisa
                // direkam (encoder menambah 8 baris internal). Jadi cek juga ukuran yang dibulatkan ke 16.
                val w16 = (w + 15) / 16 * 16
                val h16 = (h + 15) / 16 * 16
                if (fps <= 30) v.isSizeSupported(w, h) || v.isSizeSupported(w16, h16)
                else v.areSizeAndRateSupported(w, h, fps.toDouble()) ||
                    v.areSizeAndRateSupported(w16, h16, fps.toDouble())
            } catch (e: Exception) {
                false
            }
        }
        encoderCache[key] = ok
        return ok
    }

    internal fun candidates() = CANDIDATES

    const val MIME_AVC = MediaFormat.MIMETYPE_VIDEO_AVC
    const val MIME_HEVC = MediaFormat.MIMETYPE_VIDEO_HEVC
}

/** Kemampuan satu kamera, dibaca dari CameraCharacteristics. */
class CameraCaps(val lens: LensSpec, val chars: CameraCharacteristics) {

    val sensorOrientation: Int = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
    val activeArray: Rect = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        ?: Rect(0, 0, 4000, 3000)

    private val capabilities =
        chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)

    val isoRange: Range<Int>? = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
    val exposureRange: Range<Long>? =
        chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
    val manualSensor: Boolean =
        capabilities.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) &&
            isoRange != null && exposureRange != null

    val minFocusDiopter: Float =
        chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
    val hasFlash: Boolean = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true

    val evRange: Range<Int> =
        chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(0, 0)
    val evStep: Float =
        chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0f

    val awbModes: List<Int> =
        (chars.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)
            ?: intArrayOf(CaptureRequest.CONTROL_AWB_MODE_AUTO)).toList()

    val maxAfRegions: Int = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
    val maxAeRegions: Int = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
    val maxAwbRegions: Int = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AWB) ?: 0

    val eisAvailable: Boolean =
        chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
            ?.contains(CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON) == true
    /**
     * Preview stabilization (Android 13+): menstabilkan stream preview, yang juga
     * kami pakai untuk merekam. EIS mode ON biasa sering hanya berlaku di stream rekaman HAL.
     */
    val previewStabAvailable: Boolean = Build.VERSION.SDK_INT >= 33 &&
        chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
            ?.contains(2 /* CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION */) == true
    val oisAvailable: Boolean =
        chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
            ?.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON) == true

    /** Mode deteksi wajah terbaik (0 = tidak ada). */
    val faceDetectMode: Int =
        chars.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES)?.let { m ->
            when {
                m.contains(CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE) -> CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE
                m.contains(CameraMetadata.STATISTICS_FACE_DETECT_MODE_FULL) -> CameraMetadata.STATISTICS_FACE_DETECT_MODE_FULL
                else -> 0
            }
        } ?: 0

    val apertures: List<Float> =
        chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.toList().orEmpty()

    val maxDigitalZoom: Float =
        chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f

    val zoomRatioRange: Range<Float>? =
        if (Build.VERSION.SDK_INT >= 30) chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
        else null

    val minZoom: Float get() = zoomRatioRange?.lower ?: 1f
    val maxZoom: Float get() = zoomRatioRange?.upper ?: maxDigitalZoom

    val timestampRealtime: Boolean =
        chars.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) ==
            CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME

    private val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)

    private val streamSizes: List<Size> =
        map?.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()

    private val aeRanges: List<Range<Int>> =
        chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.toList().orEmpty()

    private val highSpeedSizes: List<Size> =
        if (capabilities.contains(
                CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO
            )
        ) {
            try {
                map?.highSpeedVideoSizes?.toList().orEmpty()
            } catch (e: Exception) {
                emptyList()
            }
        } else emptyList()

    private fun minFrameNs(size: Size): Long = try {
        map?.getOutputMinFrameDuration(SurfaceTexture::class.java, size) ?: 0L
    } catch (e: Exception) {
        0L
    }

    private fun hasFixedRange(fps: Int) = aeRanges.any { it.lower == fps && it.upper == fps }

    /** Rentang fps yang dipakai untuk sesi normal pada fps tertentu. */
    fun aeRangeFor(fps: Int): Range<Int> =
        aeRanges.firstOrNull { it.lower == fps && it.upper == fps }
            ?: aeRanges.filter { it.upper == fps }.maxByOrNull { it.lower }
            ?: aeRanges.filter { it.upper >= fps }.minByOrNull { it.upper }
            ?: Range(fps, fps)

    private fun highSpeedFps(size: Size): List<Int> = try {
        map?.getHighSpeedVideoFpsRangesFor(size)
            ?.filter { it.lower == it.upper }?.map { it.upper }.orEmpty()
    } catch (e: Exception) {
        emptyList()
    }

    /**
     * Ukuran stream kamera untuk format ini: ukuran terkecil dengan rasio sama
     * yang >= ukuran encoder dan sanggup fps tsb. GPU menurunkan skalanya.
     */
    fun cameraSizeFor(f: FormatOption, fps: Int): Size? {
        if (highSpeedFps(Size(f.width, f.height)).contains(fps) && !normalSupports(f, fps)) {
            return Size(f.width, f.height)
        }
        return streamSizes
            .filter { abs(it.width.toFloat() / it.height - f.aspect) < 0.02f }
            .filter { it.width >= f.width && it.height >= f.height }
            .filter { minFrameNs(it) <= 1_000_000_000L / fps + 50_000 }
            .minByOrNull { it.width * it.height }
    }

    private fun normalSupports(f: FormatOption, fps: Int): Boolean {
        if (!hasFixedRange(fps) && fps != 30) return false
        return streamSizes.any {
            abs(it.width.toFloat() / it.height - f.aspect) < 0.02f &&
                it.width >= f.width && it.height >= f.height &&
                minFrameNs(it) <= 1_000_000_000L / fps + 50_000
        }
    }

    /** Apakah kombinasi ini harus memakai sesi high-speed (120/240 fps). */
    fun isHighSpeed(f: FormatOption, fps: Int): Boolean =
        fps > 60 && !normalSupports(f, fps) &&
            highSpeedFps(Size(f.width, f.height)).contains(fps)

    /** Semua format yang bisa direkam kamera + encoder ini (pada 30 fps atau high-speed). */
    fun formats(mime: String): List<FormatOption> {
        val list = CameraCatalog.candidates().filter { f ->
            fpsOptions(f, mime).isNotEmpty()
        }.toMutableList()
        // Ukuran high-speed yang bukan kandidat standar (mis. 1280x720 sudah ada)
        // Hanya jika memberi fps yang tidak ada di format lain (mis. 240 fps di VGA)
        val known = list.flatMap { fpsOptions(it, mime) }.toSet()
        for (s in highSpeedSizes) {
            if (list.none { it.width == s.width && it.height == s.height }) {
                val f = FormatOption(s.width, s.height, "VGA ${s.width}x${s.height}", false)
                if (fpsOptions(f, mime).any { it !in known }) list += f
            }
        }
        return list.sortedWith(compareBy<FormatOption> { it.openGate }.thenByDescending { it.pixels })
    }

    fun fpsOptions(f: FormatOption, mime: String): List<Int> {
        val out = mutableListOf<Int>()
        for (fps in CameraCatalog.FPS_CANDIDATES) {
            val normal = normalSupports(f, fps) && (hasFixedRange(fps) || fps == 30)
            val hs = fps > 60 && highSpeedFps(Size(f.width, f.height)).contains(fps)
            if ((normal || hs) && CameraCatalog.encoderSupports(mime, f.width, f.height, fps)) {
                out += fps
            }
        }
        return out
    }

    /**
     * Format dengan resolusi tertinggi yang sanggup fps tsb.
     * Rasio yang sama dengan format sekarang diutamakan.
     */
    fun bestFormatFor(fps: Int, preferAspect: Float, mime: String): FormatOption? {
        val all = formats(mime).filter { fpsOptions(it, mime).contains(fps) }
        val same = all.filter { abs(it.aspect - preferAspect) < 0.02f }
        return (same.ifEmpty { all }).maxByOrNull { it.pixels }
    }
}
