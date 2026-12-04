package com.cinemapro.video

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.util.Range
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraInfo
import androidx.camera.core.DynamicRange
import androidx.camera.video.Quality
import androidx.camera.video.Recorder

/**
 * Membaca kemampuan kamera di HP yang sedang dipakai.
 * Fitur yang tidak didukung otomatis disembunyikan, bukan membuat aplikasi crash.
 */
@OptIn(ExperimentalCamera2Interop::class)
class CameraCaps(info: CameraInfo) {

    val hasFlash: Boolean = info.hasFlashUnit()
    val evRange: Range<Int> = info.exposureState.exposureCompensationRange
    val evStep: Float = info.exposureState.exposureCompensationStep.toFloat()

    val manualSensor: Boolean
    val isoRange: Range<Int>?
    val exposureRange: Range<Long>?
    val minFocusDiopter: Float
    val fpsOptions: List<Int>
    val awbModes: List<Int>
    val qualities: List<Quality>
    val hasStabilization: Boolean
    val effects: List<Int>

    init {
        val c2 = Camera2CameraInfo.from(info)
        val capabilities =
            c2.getCameraCharacteristic(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                ?: IntArray(0)

        isoRange = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        exposureRange =
            c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        manualSensor =
            capabilities.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) &&
                isoRange != null && exposureRange != null

        minFocusDiopter =
            c2.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f

        val ranges =
            c2.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                ?: emptyArray()
        fpsOptions = listOf(24, 25, 30, 48, 60).filter { f ->
            ranges.any { it.lower == f && it.upper == f }
        }

        val awb = c2.getCameraCharacteristic(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)
            ?: intArrayOf(CaptureRequest.CONTROL_AWB_MODE_AUTO)
        awbModes = awb.filter { it != CaptureRequest.CONTROL_AWB_MODE_OFF }
            .ifEmpty { listOf(CaptureRequest.CONTROL_AWB_MODE_AUTO) }

        val stab = c2.getCameraCharacteristic(
            CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES
        ) ?: IntArray(0)
        hasStabilization =
            stab.contains(CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON)

        effects = (c2.getCameraCharacteristic(CameraCharacteristics.CONTROL_AVAILABLE_EFFECTS)
            ?: intArrayOf(CaptureRequest.CONTROL_EFFECT_MODE_OFF)).toList()
            .ifEmpty { listOf(CaptureRequest.CONTROL_EFFECT_MODE_OFF) }

        val supported = Recorder.getVideoCapabilities(info).getSupportedQualities(DynamicRange.SDR)
        qualities = listOf(Quality.UHD, Quality.FHD, Quality.HD, Quality.SD)
            .filter { it in supported }
    }
}
