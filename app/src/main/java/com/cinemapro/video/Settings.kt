package com.cinemapro.video

import android.content.Context
import android.hardware.camera2.CaptureRequest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Semua pengaturan pengguna, disimpan di SharedPreferences. */
class Settings(context: Context) {
    private val p = context.getSharedPreferences("cvp", Context.MODE_PRIVATE)

    var project = p.getString("project", null) ?: newProjectName()
    var projects: MutableSet<String> = p.getStringSet("projects", null)?.toMutableSet() ?: mutableSetOf(project)

    var lensId: String? = p.getString("lensId", null)
    var zoom = p.getFloat("zoom", 1f)
    var formatKey = p.getString("format", "1920x1080")!!
    var fps = p.getInt("fps", 30)
    var projectFps = p.getFloat("projectFps", 29.97f)
    var hevc = p.getBoolean("hevc", false)
    var look = p.getString("look", "Standar")!!

    var isoAuto = p.getBoolean("isoAuto", true)
    var iso = p.getInt("iso", 100)
    var shutterAuto = p.getBoolean("shutterAuto", true)
    var shutterAngle = p.getFloat("shutterAngle", 180f)
    var evSteps = p.getInt("ev", 0)
    var aeLock = false

    var awbMode = p.getInt("awb", CaptureRequest.CONTROL_AWB_MODE_AUTO)
    var awbCustom = false
    var ba = p.getInt("ba", 0)   // -9..9 (+ = amber)
    var gm = p.getInt("gm", 0)   // -9..9 (+ = magenta)

    var aspect = p.getFloat("aspect", 0f)       // 0 = off
    var aspectCrop = p.getBoolean("aspectCrop", false)

    var rackSeconds = p.getFloat("rack", 2f)
    /** 0 = Off, 1 = OIS saja, 2 = EIS saja, 3 = OIS + EIS. */
    var stabMode = p.getInt("stabMode", if (p.getBoolean("stab", true)) 3 else 0)
    var meteredManual = p.getBoolean("metered", true)
    var frameLines = p.getBoolean("frameLines", true)
    var gridLines = p.getBoolean("grid", false)
    var level = p.getBoolean("level", true)
    var histogram = p.getBoolean("hist", false)
    var peaking = p.getBoolean("peaking", false)
    var zebra = p.getBoolean("zebra", false)
    var micGain = p.getInt("micGain", 0)
    var rotate180 = p.getBoolean("rot180", false)
    var faceAf = p.getBoolean("faceAf", false)
    var aperture = 0f
    var menuTab = p.getInt("menuTab", 1)
    /** Orientasi layar: 0 = Landscape (default), 1 = Portrait, 2 = Auto (ikut sensor). */
    var orient = p.getInt("orient", 0)
    var torch = false
    var clean = false

    fun save() {
        projects.add(project)
        p.edit()
            .putString("project", project)
            .putStringSet("projects", projects)
            .putString("lensId", lensId)
            .putFloat("zoom", zoom)
            .putString("format", formatKey)
            .putInt("fps", fps)
            .putFloat("projectFps", projectFps)
            .putBoolean("hevc", hevc)
            .putString("look", look)
            .putBoolean("isoAuto", isoAuto)
            .putInt("iso", iso)
            .putBoolean("shutterAuto", shutterAuto)
            .putFloat("shutterAngle", shutterAngle)
            .putInt("ev", evSteps)
            .putInt("awb", awbMode)
            .putInt("ba", ba)
            .putInt("gm", gm)
            .putFloat("aspect", aspect)
            .putBoolean("aspectCrop", aspectCrop)
            .putFloat("rack", rackSeconds)
            .putInt("stabMode", stabMode)
            .putBoolean("metered", meteredManual)
            .putBoolean("frameLines", frameLines)
            .putBoolean("grid", gridLines)
            .putBoolean("level", level)
            .putBoolean("hist", histogram)
            .putBoolean("peaking", peaking)
            .putBoolean("zebra", zebra)
            .putInt("micGain", micGain)
            .putBoolean("rot180", rotate180)
            .putBoolean("faceAf", faceAf)
            .putInt("menuTab", menuTab)
            .putInt("orient", orient)
            .apply()
    }

    companion object {
        fun newProjectName(): String =
            SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US).format(Date())
    }
}
