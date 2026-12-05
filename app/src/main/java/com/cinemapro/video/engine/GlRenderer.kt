package com.cinemapro.video.engine

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Size
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Warna "look" yang diterapkan di GPU, ikut terekam. */
data class LookParams(
    val sat: Float = 1f,
    val contrast: Float = 1f,
    val fade: Float = 0f,
    val shadow: FloatArray = floatArrayOf(0f, 0f, 0f),
    val high: FloatArray = floatArrayOf(0f, 0f, 0f),
    val mono: Boolean = false,
)

object Looks {
    val names = listOf(
        "Standar", "Cinema", "Hangat", "Dingin", "Film fade", "Bleach bypass", "Mono", "Flat", "Vivid"
    )

    fun of(name: String): LookParams = when (name) {
        "Cinema" -> LookParams(
            sat = 1.05f, contrast = 1.08f,
            shadow = floatArrayOf(-0.03f, 0.02f, 0.06f), high = floatArrayOf(0.06f, 0.02f, -0.04f)
        )
        "Hangat" -> LookParams(sat = 1.05f, shadow = floatArrayOf(0.02f, 0.01f, -0.02f), high = floatArrayOf(0.05f, 0.02f, -0.04f))
        "Dingin" -> LookParams(sat = 0.95f, shadow = floatArrayOf(-0.02f, 0f, 0.04f), high = floatArrayOf(-0.03f, 0.01f, 0.05f))
        "Film fade" -> LookParams(sat = 0.85f, contrast = 0.92f, fade = 0.06f, high = floatArrayOf(0.02f, 0.01f, -0.02f))
        "Bleach bypass" -> LookParams(sat = 0.45f, contrast = 1.25f)
        "Mono" -> LookParams(sat = 0f, contrast = 1.1f, mono = true)
        "Flat" -> LookParams(sat = 0.8f, contrast = 0.8f, fade = 0.04f)
        "Vivid" -> LookParams(sat = 1.3f, contrast = 1.1f)
        else -> LookParams()
    }
}

/**
 * Renderer OpenGL ES 2: kamera -> SurfaceTexture (OES) -> preview + encoder.
 * Semua pemanggilan GL terjadi di thread "gl".
 */
class GlRenderer {

    interface Listener {
        /** histogram 64 bin (0..1) dan rata-rata luma (0..1); dipanggil di main thread. */
        fun onAnalysis(histogram: FloatArray, meanLuma: Float)
    }

    private val thread = HandlerThread("gl").apply { start() }
    private val handler = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var pbuffer: EGLSurface = EGL14.EGL_NO_SURFACE
    private var previewSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var previewW = 0
    private var previewH = 0
    private var encoderSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var encW = 0
    private var encH = 0
    private var encoderSink: ((Long) -> Long?)? = null

    private var oesTex = 0
    private var cameraTexture: SurfaceTexture? = null
    private var cameraSurface: Surface? = null
    private var program = 0
    private var fbo = 0
    private var fboTex = 0
    private val stMatrix = FloatArray(16)

    // Pengaturan (ditulis dari main thread, dibaca di thread gl)
    @Volatile var displayRotation = 0
    @Volatile var extraRotation = 0
    @Volatile var front = false
    @Volatile var look = LookParams()
    @Volatile var wbGain = floatArrayOf(1f, 1f, 1f)
    @Volatile var peaking = false
    @Volatile var zebra = false
    /** Bagian lebar/tinggi frame yang dipakai (1 = penuh). Untuk rekam crop rasio sinema. */
    @Volatile var previewCrop = floatArrayOf(1f, 1f)
    @Volatile var encoderCrop = floatArrayOf(1f, 1f)
    @Volatile var listener: Listener? = null
    @Volatile var cameraSize = Size(1920, 1080)

    private var lastAnalysis = 0L
    private val analysisW = 64
    private val analysisH = 36
    private val pixelBuf: ByteBuffer =
        ByteBuffer.allocateDirect(analysisW * analysisH * 4).order(ByteOrder.nativeOrder())

    private val quad: FloatBuffer = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder())
        .asFloatBuffer().apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }

    init {
        runSync { initGl() }
    }

    private fun runSync(block: () -> Unit) {
        if (Looper.myLooper() == thread.looper) {
            block(); return
        }
        val latch = CountDownLatch(1)
        var err: Throwable? = null
        handler.post {
            try {
                block()
            } catch (t: Throwable) {
                err = t
            } finally {
                latch.countDown()
            }
        }
        latch.await(3, TimeUnit.SECONDS)
        err?.let { throw RuntimeException(it) }
    }

    private fun initGl() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) { "eglInitialize" }
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val num = IntArray(1)
        EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, 1, num, 0)
        if (num[0] == 0) {
            // tanpa pbuffer bit
            attribs[attribs.size - 3] = EGL14.EGL_WINDOW_BIT
            EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, 1, num, 0)
        }
        check(num[0] > 0) { "Tidak ada EGL config" }
        eglConfig = configs[0]
        eglContext = EGL14.eglCreateContext(
            eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
        )
        pbuffer = EGL14.eglCreatePbufferSurface(
            eglDisplay, eglConfig, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0
        )
        EGL14.eglMakeCurrent(eglDisplay, pbuffer, pbuffer, eglContext)

        program = buildProgram(VERTEX, FRAGMENT)

        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        oesTex = tex[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        // FBO kecil untuk histogram
        GLES20.glGenTextures(1, tex, 0)
        fboTex = tex[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTex)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, analysisW, analysisH, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null
        )
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        val fb = IntArray(1)
        GLES20.glGenFramebuffers(1, fb, 0)
        fbo = fb[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, fboTex, 0
        )
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)

        val st = SurfaceTexture(oesTex)
        st.setOnFrameAvailableListener({ onFrame() }, handler)
        cameraTexture = st
        cameraSurface = Surface(st)
    }

    /** Surface tujuan kamera. Ukuran buffer diatur sesuai stream kamera. */
    fun cameraSurface(size: Size): Surface {
        runSync {
            cameraSize = size
            cameraTexture?.setDefaultBufferSize(size.width, size.height)
        }
        return cameraSurface!!
    }

    fun setPreview(target: SurfaceTexture?, width: Int, height: Int) {
        runSync {
            if (previewSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglMakeCurrent(eglDisplay, pbuffer, pbuffer, eglContext)
                EGL14.eglDestroySurface(eglDisplay, previewSurface)
                previewSurface = EGL14.EGL_NO_SURFACE
            }
            if (target != null) {
                previewSurface = EGL14.eglCreateWindowSurface(
                    eglDisplay, eglConfig, target, intArrayOf(EGL14.EGL_NONE), 0
                )
                previewW = width
                previewH = height
            }
        }
    }

    fun setPreviewSize(width: Int, height: Int) {
        handler.post { previewW = width; previewH = height }
    }

    /**
     * Pasang surface encoder. [ptsFor] menerima timestamp kamera (ns) dan
     * mengembalikan pts encoder (ns) atau null untuk membuang frame.
     */
    fun setEncoder(surface: Surface?, width: Int, height: Int, ptsFor: ((Long) -> Long?)?) {
        runSync {
            if (encoderSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglMakeCurrent(eglDisplay, pbuffer, pbuffer, eglContext)
                EGL14.eglDestroySurface(eglDisplay, encoderSurface)
                encoderSurface = EGL14.EGL_NO_SURFACE
            }
            encoderSink = null
            if (surface != null && ptsFor != null) {
                encoderSurface = EGL14.eglCreateWindowSurface(
                    eglDisplay, eglConfig, surface, intArrayOf(EGL14.EGL_NONE), 0
                )
                encW = width
                encH = height
                encoderSink = ptsFor
            }
        }
    }

    private fun onFrame() {
        val st = cameraTexture ?: return
        try {
            EGL14.eglMakeCurrent(eglDisplay, pbuffer, pbuffer, eglContext)
            st.updateTexImage()
        } catch (e: Exception) {
            return
        }
        st.getTransformMatrix(stMatrix)
        val ts = st.timestamp

        if (previewSurface != EGL14.EGL_NO_SURFACE && previewW > 0) {
            EGL14.eglMakeCurrent(eglDisplay, previewSurface, previewSurface, eglContext)
            draw(previewW, previewH, previewCrop, encoder = false)
            EGL14.eglSwapBuffers(eglDisplay, previewSurface)
        }

        val sink = encoderSink
        if (encoderSurface != EGL14.EGL_NO_SURFACE && sink != null) {
            val pts = sink(ts)
            if (pts != null) {
                EGL14.eglMakeCurrent(eglDisplay, encoderSurface, encoderSurface, eglContext)
                draw(encW, encH, encoderCrop, encoder = true)
                EGLExt.eglPresentationTimeANDROID(eglDisplay, encoderSurface, pts)
                EGL14.eglSwapBuffers(eglDisplay, encoderSurface)
            }
        }

        val now = System.currentTimeMillis()
        if (now - lastAnalysis > 150 && listener != null) {
            lastAnalysis = now
            analyse()
        }
    }

    private fun analyse() {
        EGL14.eglMakeCurrent(eglDisplay, pbuffer, pbuffer, eglContext)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        draw(analysisW, analysisH, encoderCrop, encoder = true)
        pixelBuf.position(0)
        GLES20.glReadPixels(0, 0, analysisW, analysisH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixelBuf)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        val hist = FloatArray(64)
        var sum = 0f
        val n = analysisW * analysisH
        // pengukuran berbobot tengah: separuh area tengah dihitung 3x
        var wsum = 0f
        var wtot = 0f
        val x0 = analysisW / 4; val x1 = analysisW * 3 / 4
        val y0 = analysisH / 4; val y1 = analysisH * 3 / 4
        for (i in 0 until n) {
            val r = pixelBuf.get(i * 4).toInt() and 0xff
            val g = pixelBuf.get(i * 4 + 1).toInt() and 0xff
            val b = pixelBuf.get(i * 4 + 2).toInt() and 0xff
            val l = (0.2126f * r + 0.7152f * g + 0.0722f * b) / 255f
            sum += l
            val px = i % analysisW
            val py = i / analysisW
            val wt = if (px in x0 until x1 && py in y0 until y1) 3f else 1f
            wsum += l * wt
            wtot += wt
            hist[(l * 63.99f).toInt().coerceIn(0, 63)] += 1f
        }
        val max = hist.maxOrNull()?.takeIf { it > 0 } ?: 1f
        for (i in hist.indices) hist[i] /= max
        val mean = if (wtot > 0f) wsum / wtot else sum / n
        val l = listener ?: return
        main.post { l.onAnalysis(hist, mean) }
    }

    /**
     * Gambar frame kamera ke viewport w x h.
     * uMap memetakan uv keluaran (u kanan, v atas) ke koordinat "natural" kamera.
     */
    private fun draw(w: Int, h: Int, crop: FloatArray, encoder: Boolean) {
        GLES20.glViewport(0, 0, w, h)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glUseProgram(program)

        val map = buildMap(crop, encoder)
        GLES20.glUniformMatrix3fv(loc("uMap"), 1, false, map, 0)
        GLES20.glUniformMatrix4fv(loc("uSt"), 1, false, stMatrix, 0)

        val lk = look
        val g = wbGain
        GLES20.glUniform3f(loc("uGain"), g[0], g[1], g[2])
        GLES20.glUniform3f(loc("uShadow"), lk.shadow[0], lk.shadow[1], lk.shadow[2])
        GLES20.glUniform3f(loc("uHigh"), lk.high[0], lk.high[1], lk.high[2])
        GLES20.glUniform1f(loc("uSat"), lk.sat)
        GLES20.glUniform1f(loc("uCon"), lk.contrast)
        GLES20.glUniform1f(loc("uFade"), lk.fade)
        val mode = if (encoder) 0 else (if (peaking) 1 else 0) + (if (zebra) 2 else 0)
        GLES20.glUniform1i(loc("uMode"), mode)
        GLES20.glUniform2f(loc("uTexel"), 1.5f / cameraSize.width, 1.5f / cameraSize.height)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
        GLES20.glUniform1i(loc("sTex"), 0)

        val aPos = GLES20.glGetAttribLocation(program, "aPos")
        GLES20.glEnableVertexAttribArray(aPos)
        quad.position(0)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPos)
    }

    private fun loc(name: String) = GLES20.glGetUniformLocation(program, name)

    /** Matriks 3x3 (column-major) : crop -> unmirror depan -> rotasi layar. */
    private fun buildMap(crop: FloatArray, encoder: Boolean): FloatArray {
        // 1) crop di tengah
        val sx = crop[0].coerceIn(0.05f, 1f)
        val sy = crop[1].coerceIn(0.05f, 1f)
        var m = mat(sx, 0f, (1f - sx) / 2f, 0f, sy, (1f - sy) / 2f)
        // 2) kamera depan: preview tetap cermin, rekaman tidak
        if (front && encoder) m = mul(mat(-1f, 0f, 1f, 0f, 1f, 0f), m)
        // 3) rotasi
        var d = (displayRotation + extraRotation) % 360
        if (front) d = (360 - d) % 360
        val r = when (d) {
            90 -> mat(0f, 1f, 0f, -1f, 0f, 1f)      // (v, 1-u)
            180 -> mat(-1f, 0f, 1f, 0f, -1f, 1f)    // (1-u, 1-v)
            270 -> mat(0f, -1f, 1f, 1f, 0f, 0f)     // (1-v, u)
            else -> mat(1f, 0f, 0f, 0f, 1f, 0f)     // (u, v)
        }
        m = mul(r, m)
        // ke column-major 3x3
        return floatArrayOf(m[0], m[3], 0f, m[1], m[4], 0f, m[2], m[5], 1f)
    }

    /** Affine 2D: x' = a*x + b*y + c ; y' = d*x + e*y + f. */
    private fun mat(a: Float, b: Float, c: Float, d: Float, e: Float, f: Float) =
        floatArrayOf(a, b, c, d, e, f)

    /** hasil = p ∘ q (q dulu, lalu p). */
    private fun mul(p: FloatArray, q: FloatArray): FloatArray = floatArrayOf(
        p[0] * q[0] + p[1] * q[3],
        p[0] * q[1] + p[1] * q[4],
        p[0] * q[2] + p[1] * q[5] + p[2],
        p[3] * q[0] + p[4] * q[3],
        p[3] * q[1] + p[4] * q[4],
        p[3] * q[2] + p[4] * q[5] + p[5],
    )

    private fun buildProgram(vs: String, fs: String): Int {
        fun compile(type: Int, src: String): Int {
            val sh = GLES20.glCreateShader(type)
            GLES20.glShaderSource(sh, src)
            GLES20.glCompileShader(sh)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(sh, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "Shader: " + GLES20.glGetShaderInfoLog(sh) }
            return sh
        }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, compile(GLES20.GL_VERTEX_SHADER, vs))
        GLES20.glAttachShader(p, compile(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glLinkProgram(p)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "Link: " + GLES20.glGetProgramInfoLog(p) }
        return p
    }

    fun release() {
        runSync {
            setEncoder(null, 0, 0, null)
            setPreview(null, 0, 0)
            cameraSurface?.release()
            cameraTexture?.release()
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(eglDisplay, pbuffer)
            EGL14.eglDestroyContext(eglDisplay, eglContext)
            EGL14.eglTerminate(eglDisplay)
        }
        thread.quitSafely()
    }

    companion object {
        private const val EGL_RECORDABLE_ANDROID = 0x3142

        private const val VERTEX = """
attribute vec2 aPos;
uniform mat3 uMap;
uniform mat4 uSt;
varying vec2 vTex;
void main() {
    vec2 uv = (aPos + 1.0) * 0.5;
    vec3 t = uMap * vec3(uv, 1.0);
    vTex = (uSt * vec4(t.xy, 0.0, 1.0)).xy;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

        private const val FRAGMENT = """
#extension GL_OES_EGL_image_external : require
precision mediump float;
varying vec2 vTex;
uniform samplerExternalOES sTex;
uniform vec3 uGain;
uniform vec3 uShadow;
uniform vec3 uHigh;
uniform float uSat;
uniform float uCon;
uniform float uFade;
uniform int uMode;
uniform vec2 uTexel;
const vec3 W = vec3(0.2126, 0.7152, 0.0722);

vec3 grade(vec3 c) {
    c = c * uGain;
    float l = dot(c, W);
    c = mix(vec3(l), c, uSat);
    c = (c - 0.5) * uCon + 0.5;
    float lc = clamp(l, 0.0, 1.0);
    c += uShadow * (1.0 - lc) * (1.0 - lc) + uHigh * lc * lc;
    c = uFade + c * (1.0 - uFade * 1.5);
    return clamp(c, 0.0, 1.0);
}

void main() {
    vec3 c = grade(texture2D(sTex, vTex).rgb);
    if (uMode == 1 || uMode == 3) {
        float a = dot(texture2D(sTex, vTex + vec2(uTexel.x, 0.0)).rgb, W);
        float b = dot(texture2D(sTex, vTex - vec2(uTexel.x, 0.0)).rgb, W);
        float d = dot(texture2D(sTex, vTex + vec2(0.0, uTexel.y)).rgb, W);
        float e = dot(texture2D(sTex, vTex - vec2(0.0, uTexel.y)).rgb, W);
        float edge = abs(a - b) + abs(d - e);
        if (edge > 0.22) c = mix(c, vec3(1.0, 0.882, 0.0), 0.85);
    }
    if (uMode >= 2) {
        float l = dot(c, W);
        if (l > 0.95) {
            float s = mod(gl_FragCoord.x + gl_FragCoord.y, 12.0);
            if (s < 6.0) c = vec3(0.0);
        }
    }
    gl_FragColor = vec4(c, 1.0);
}
"""
    }
}
