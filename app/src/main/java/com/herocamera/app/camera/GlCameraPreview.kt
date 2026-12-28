package com.herocamera.app.camera

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.SystemClock
import android.util.AttributeSet
import android.util.Log
import android.view.Surface
import androidx.camera.core.Preview
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import java.util.concurrent.Executor

/**
 * GLSurfaceView that owns the CameraX preview [SurfaceTexture].
 *
 * CameraX renders frames into our external texture; our GL thread draws a fullscreen quad
 * through [GlShaderEngine] every frame. This is the "attach a shader to the preview surface"
 * pipeline: colour grading and software-EIS crop happen on the GPU in the swap chain, so the
 * 30 fps viewfinder on a Galaxy M13 never loops over pixels in Kotlin.
 *
 * If anything in this chain fails (creation, compile, surface request) the owner is notified
 * via [onError] and the UI falls back to a plain CameraX PreviewView — a working ungraded
 * viewfinder always beats a black screen.
 */
class GlCameraPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : GLSurfaceView(context, attrs) {

    val renderer = GlRenderer(
        displayRotationDegrees = {
            when (display?.rotation ?: Surface.ROTATION_0) {
                Surface.ROTATION_90 -> 90
                Surface.ROTATION_180 -> 180
                Surface.ROTATION_270 -> 270
                else -> 0
            }
        },
        onSurfaceTextureCreated = { surfaceTexture ->
            surfaceTexture.setOnFrameAvailableListener { requestRender() }
        }
    )

    /** Called (on the main thread) with a ready-to-bind CameraX surface provider. */
    var onProviderReady: ((Preview.SurfaceProvider) -> Unit)? = null
    /** Called (on the main thread) if the GL path fails irrecoverably. */
    var onError: ((Throwable) -> Unit)? = null

    @Volatile
    var gradeState: GlGradeState = GlGradeState()
        set(value) {
            field = value
            // Buffer/view aspects are measured by the renderer (surface request + onSurfaceChanged);
            // preserve them across UI-driven grade updates or the centre-crop math would drift.
            renderer.grade = value.copy(
                bufferAspect = renderer.grade.bufferAspect,
                viewAspect = renderer.grade.viewAspect
            )
        }

    init {
        setEGLContextClientVersion(2)
        setRenderer(renderer)
        renderMode = RENDERMODE_CONTINUOUSLY
        renderer.onReady = { provider -> post { onProviderReady?.invoke(provider) } }
        renderer.onError = { error -> post { onError?.invoke(error) } }
    }

    override fun onDetachedFromWindow() {
        queueEvent {
            renderer.release()
        }
        super.onDetachedFromWindow()
    }
}

class GlRenderer(
    private val displayRotationDegrees: () -> Int,
    private val onSurfaceTextureCreated: (SurfaceTexture) -> Unit = {}
) : GLSurfaceView.Renderer {

    companion object {
        private const val TAG = "GlRenderer"
        // Fullscreen quad: position + uv (uv.y flipped for SurfaceTexture convention).
        private val POSITIONS = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        private val UVMAP = floatArrayOf(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f)
        private val INDICES = shortArrayOf(0, 1, 2, 2, 1, 3)
    }

    @Volatile var grade: GlGradeState = GlGradeState()
    @Volatile var onReady: ((Preview.SurfaceProvider) -> Unit)? = null
    @Volatile var onError: ((Throwable) -> Unit)? = null

    private var program = 0
    private var textureId = 0
    private var surfaceTexture: SurfaceTexture? = null
    private var cameraSurface: Surface? = null
    private var released = false

    private val positionBuffer: FloatBuffer =
        ByteBuffer.allocateDirect(POSITIONS.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(POSITIONS); position(0) }
    private val uvBuffer: FloatBuffer =
        ByteBuffer.allocateDirect(UVMAP.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(UVMAP); position(0) }
    private val indexBuffer: ShortBuffer =
        ByteBuffer.allocateDirect(INDICES.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer().apply { put(INDICES); position(0) }
    private val texMatrix = FloatArray(16)

    // Uniform locations, resolved once per program creation.
    private var locTexMatrix = -1; private var locIntensity = -1; private var locSaturation = -1
    private var locContrast = -1; private var locBrightness = -1; private var locExposure = -1
    private var locGamma = -1; private var locShadowLift = -1; private var locHighlightRecovery = -1
    private var locTemperature = -1; private var locTint = -1; private var locMonoMix = -1
    private var locSepiaMix = -1; private var locFade = -1; private var locVignette = -1
    private var locGrain = -1; private var locWarmGlow = -1; private var locEisOffset = -1
    private var locEisZoom = -1; private var locTime = -1; private var locRotation = -1
    private var locBufferAspect = -1; private var locViewAspect = -1; private var locMirror = -1
    private var locPosition = -1; private var locUv = -1

    fun provider(executor: Executor): Preview.SurfaceProvider {
        return object : Preview.SurfaceProvider {
            override fun onSurfaceRequested(request: Preview.SurfaceRequest) {
                val surface = cameraSurface
                val texture = surfaceTexture
                if (surface == null || texture == null || released) {
                    Log.w(TAG, "Surface requested before GL texture ready; declining")
                    return
                }
                val resolution = request.resolution
                texture.setDefaultBufferSize(resolution.width, resolution.height)
                grade = grade.copy(bufferAspect = resolution.width.toFloat() / resolution.height.coerceAtLeast(1))
                request.provideSurface(surface, executor) { result ->
                    Log.d(TAG, "Preview surface result: ${result.resultCode}")
                }
            }
        }
    }

    override fun onSurfaceCreated(gl: javax.microedition.khronos.opengles.GL10?, config: javax.microedition.khronos.egl.EGLConfig?) {
        try {
            released = false
            program = GlShaderEngine.compileProgram()
            if (program == 0) {
                onError?.invoke(IllegalStateException("GL shader program failed to compile/link"))
                return
            }
            resolveLocations()
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            textureId = ids[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            val texture = SurfaceTexture(textureId)
            surfaceTexture = texture
            cameraSurface = Surface(texture)
            onSurfaceTextureCreated(texture)
            // The executor is only used for the result callback; create the provider here and
            // hand it out. CameraController installs its own executor-aware provider via
            // provider() when low-latency callbacks matter, this path covers first bind.
            onReady?.invoke(provider(object : Executor { override fun execute(command: Runnable) = command.run() }))
        } catch (t: Throwable) {
            Log.e(TAG, "GL surface creation failed", t)
            onError?.invoke(t)
        }
    }

    override fun onSurfaceChanged(gl: javax.microedition.khronos.opengles.GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
        if (height > 0) grade = grade.copy(viewAspect = width.toFloat() / height)
    }

    override fun onDrawFrame(gl: javax.microedition.khronos.opengles.GL10?) {
        val texture = surfaceTexture ?: return
        if (program == 0 || released) return
        try {
            texture.updateTexImage()
            texture.getTransformMatrix(texMatrix)
        } catch (t: Throwable) {
            Log.w(TAG, "updateTexImage failed", t)
            return
        }
        val state = grade
        val p = state.style.params
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glUseProgram(program)

        val displayDeg = displayRotationDegrees()
        val quarter = quarterTurn(state.sensorOrientationDegrees, displayDeg, state.isFrontCamera)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        if (locTexMatrix >= 0) GLES20.glUniformMatrix4fv(locTexMatrix, 1, false, texMatrix, 0)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "uTexture"), 0)

        GLES20.glUniform1f(locIntensity, state.intensity)
        GLES20.glUniform1f(locSaturation, p.saturation)
        GLES20.glUniform1f(locContrast, p.contrast)
        GLES20.glUniform1f(locBrightness, p.brightness)
        GLES20.glUniform1f(locExposure, p.exposure)
        // Effective gamma/shadow/highlight combine the style with live AI light correction.
        GLES20.glUniform1f(locGamma, (p.gamma * state.extraGamma).coerceIn(0.4f, 2.2f))
        GLES20.glUniform1f(locShadowLift, (p.shadowLift + state.extraShadowLift).coerceIn(0f, 0.6f))
        GLES20.glUniform1f(locHighlightRecovery, (p.highlightRecovery + state.extraHighlightRecovery).coerceIn(0f, 1f))
        GLES20.glUniform1f(locTemperature, p.temperature)
        GLES20.glUniform1f(locTint, p.tint)
        GLES20.glUniform1f(locMonoMix, p.monoMix)
        GLES20.glUniform1f(locSepiaMix, p.sepiaMix)
        GLES20.glUniform1f(locFade, p.fade)
        GLES20.glUniform1f(locVignette, p.vignette)
        GLES20.glUniform1f(locGrain, p.grain)
        GLES20.glUniform1f(locWarmGlow, p.warmGlow)
        GLES20.glUniform2f(locEisOffset, state.eisOffsetX, state.eisOffsetY)
        GLES20.glUniform1f(locEisZoom, state.eisZoom.coerceIn(1f, 1.3f))
        GLES20.glUniform1f(locTime, SystemClock.uptimeMillis() / 1000f)
        GLES20.glUniform1i(locRotation, quarter)
        GLES20.glUniform1f(locBufferAspect, state.bufferAspect.coerceAtLeast(0.01f))
        GLES20.glUniform1f(locViewAspect, state.viewAspect.coerceAtLeast(0.01f))
        GLES20.glUniform1f(locMirror, if (state.isFrontCamera) 1f else 0f)

        GLES20.glEnableVertexAttribArray(locPosition)
        GLES20.glEnableVertexAttribArray(locUv)
        GLES20.glVertexAttribPointer(locPosition, 2, GLES20.GL_FLOAT, false, 0, positionBuffer)
        GLES20.glVertexAttribPointer(locUv, 2, GLES20.GL_FLOAT, false, 0, uvBuffer)
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, INDICES.size, GLES20.GL_UNSIGNED_SHORT, indexBuffer)
        GLES20.glDisableVertexAttribArray(locPosition)
        GLES20.glDisableVertexAttribArray(locUv)
    }

    fun release() {
        released = true
        try { cameraSurface?.release() } catch (t: Throwable) { Log.w(TAG, "surface release", t) }
        try { surfaceTexture?.release() } catch (t: Throwable) { Log.w(TAG, "texture release", t) }
        cameraSurface = null
        surfaceTexture = null
        if (program != 0) { GLES20.glDeleteProgram(program); program = 0 }
        if (textureId != 0) {
            val ids = intArrayOf(textureId)
            GLES20.glDeleteTextures(1, ids, 0)
            textureId = 0
        }
    }

    private fun quarterTurn(sensorOrientation: Int, displayDegrees: Int, isFront: Boolean): Int {
        val relative = if (isFront) {
            (sensorOrientation + displayDegrees) % 360
        } else {
            ((sensorOrientation - displayDegrees) % 360 + 360) % 360
        }
        return ((relative / 90) % 4 + 4) % 4
    }

    private fun resolveLocations() {
        fun loc(name: String) = GLES20.glGetUniformLocation(program, name)
        locTexMatrix = loc("uTexMatrix"); locIntensity = loc("uIntensity"); locSaturation = loc("uSaturation")
        locContrast = loc("uContrast"); locBrightness = loc("uBrightness"); locExposure = loc("uExposure")
        locGamma = loc("uGamma"); locShadowLift = loc("uShadowLift"); locHighlightRecovery = loc("uHighlightRecovery")
        locTemperature = loc("uTemperature"); locTint = loc("uTint"); locMonoMix = loc("uMonoMix")
        locSepiaMix = loc("uSepiaMix"); locFade = loc("uFade"); locVignette = loc("uVignette")
        locGrain = loc("uGrain"); locWarmGlow = loc("uWarmGlow"); locEisOffset = loc("uEisOffset")
        locEisZoom = loc("uEisZoom"); locTime = loc("uTime"); locRotation = loc("uRotation")
        locBufferAspect = loc("uBufferAspect"); locViewAspect = loc("uViewAspect"); locMirror = loc("uMirror")
        locPosition = GLES20.glGetAttribLocation(program, "aPosition")
        locUv = GLES20.glGetAttribLocation(program, "aUv")
    }
}
