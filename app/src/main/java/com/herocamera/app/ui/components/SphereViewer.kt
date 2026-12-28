package com.herocamera.app.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.util.AttributeSet
import android.util.Log
import android.view.MotionEvent
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.acos
import kotlin.math.atan2

/**
 * Interactive 360° viewer: the equirectangular stitch is texture-mapped onto the inside of a
 * sphere; drag to look around, (pinch handled by the caller screen as a plain drag viewer).
 * Falls back to a black quad of sky colour if the texture fails — never crashes the gallery.
 */
@Composable
fun SphereViewer(bitmap: Bitmap?, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    AndroidView(
        factory = { ctx -> SphereGLView(ctx).apply { setBitmap(bitmap) } },
        update = { view -> view.setBitmap(bitmap) },
        modifier = modifier
    )
}

class SphereGLView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : GLSurfaceView(context, attrs) {

    val renderer = SphereRenderer()
    private var lastX = 0f
    private var lastY = 0f

    init {
        setEGLContextClientVersion(2)
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun setBitmap(bitmap: Bitmap?) {
        queueEvent { renderer.setBitmap(bitmap) }
        requestRender()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> { lastX = event.x; lastY = event.y }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - lastX; val dy = event.y - lastY
                renderer.yawDegrees += dx * 0.25f
                renderer.pitchDegrees = (renderer.pitchDegrees + dy * 0.25f).coerceIn(-80f, 80f)
                lastX = event.x; lastY = event.y
                requestRender()
                return true
            }
        }
        return true
    }
}

class SphereRenderer : GLSurfaceView.Renderer {

    companion object {
        private const val TAG = "SphereRenderer"
        private const val VERTEX = """
            attribute vec3 aPos;
            varying vec2 vUv;
            uniform mat4 uMvp;
            void main() {
                vec3 p = normalize(aPos);
                float u = atan(p.z, p.x) / 6.2831853 + 0.5;
                float v = acos(clamp(p.y, -1.0, 1.0)) / 3.14159265;
                vUv = vec2(u, v);
                gl_Position = uMvp * vec4(aPos, 1.0);
            }
        """
        private const val FRAGMENT = """
            precision mediump float;
            varying vec2 vUv;
            uniform sampler2D uTex;
            void main() { gl_FragColor = texture2D(uTex, vUv); }
        """
    }

    @Volatile var yawDegrees = 0f
    @Volatile var pitchDegrees = 0f

    private var program = 0
    private var textureId = 0
    private var pendingBitmap: Bitmap? = null
    private var positionBuffer: FloatBuffer? = null
    private var indexBuffer: ShortBuffer? = null
    private var indexCount = 0
    private var locPos = -1; private var locMvp = -1; private var locTex = -1

    fun setBitmap(bitmap: Bitmap?) {
        pendingBitmap = bitmap
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        program = compileProgram()
        if (program == 0) return
        locPos = GLES20.glGetAttribLocation(program, "aPos")
        locMvp = GLES20.glGetUniformLocation(program, "uMvp")
        locTex = GLES20.glGetUniformLocation(program, "uTex")
        buildSphere(48, 32)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        if (program == 0) return
        pendingBitmap?.let { bmp ->
            uploadTexture(bmp)
            pendingBitmap = null
        }
        GLES20.glClearColor(0.05f, 0.08f, 0.12f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        GLES20.glUseProgram(program)

        val proj = FloatArray(16); val view = FloatArray(16); val model = FloatArray(16)
        val mvp = FloatArray(16); val rotY = FloatArray(16); val rotX = FloatArray(16)
        Matrix.perspectiveM(proj, 0, 75f, 0.1f, 100f, 1f)
        Matrix.setIdentityM(view, 0)
        Matrix.setRotateM(rotY, 0, yawDegrees, 0f, 1f, 0f)
        Matrix.setRotateM(rotX, 0, pitchDegrees, 1f, 0f, 0f)
        Matrix.multiplyMM(model, 0, rotY, 0, rotX, 0)
        Matrix.multiplyMM(mvp, 0, proj, 0, model, 0)

        GLES20.glUniformMatrix4fv(locMvp, 1, false, mvp, 0)
        if (textureId != 0) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            GLES20.glUniform1i(locTex, 0)
        }
        val posBuf = positionBuffer; val idxBuf = indexBuffer
        if (posBuf != null && idxBuf != null) {
            GLES20.glEnableVertexAttribArray(locPos)
            GLES20.glVertexAttribPointer(locPos, 3, GLES20.GL_FLOAT, false, 0, posBuf)
            GLES20.glDrawElements(GLES20.GL_TRIANGLES, indexCount, GLES20.GL_UNSIGNED_SHORT, idxBuf)
            GLES20.glDisableVertexAttribArray(locPos)
        }
    }

    private fun uploadTexture(bitmap: Bitmap) {
        try {
            val w = bitmap.width; val h = bitmap.height
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            val buffer = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            for (p in pixels) {
                buffer.put((android.graphics.Color.red(p)).toByte())
                buffer.put((android.graphics.Color.green(p)).toByte())
                buffer.put((android.graphics.Color.blue(p)).toByte())
                buffer.put((android.graphics.Color.alpha(p)).toByte())
            }
            buffer.position(0)
            if (textureId == 0) {
                val ids = IntArray(1)
                GLES20.glGenTextures(1, ids, 0)
                textureId = ids[0]
            }
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buffer)
        } catch (t: Throwable) {
            Log.w(TAG, "Sphere texture upload failed", t)
        }
    }

    private fun buildSphere(segments: Int, rings: Int) {
        val vertexCount = (segments + 1) * (rings + 1)
        val positions = FloatArray(vertexCount * 3)
        var vi = 0
        for (ring in 0..rings) {
            val phi = Math.PI * ring / rings
            for (seg in 0..segments) {
                val theta = 2 * Math.PI * seg / segments
                val x = kotlin.math.sin(phi) * kotlin.math.cos(theta)
                val y = kotlin.math.cos(phi)
                val z = kotlin.math.sin(phi) * kotlin.math.sin(theta)
                positions[vi++] = x.toFloat(); positions[vi++] = y.toFloat(); positions[vi++] = z.toFloat()
            }
        }
        val indices = mutableListOf<Short>()
        for (ring in 0 until rings) {
            for (seg in 0 until segments) {
                val a = (ring * (segments + 1) + seg).toShort()
                val b = (ring * (segments + 1) + seg + 1).toShort()
                val c = ((ring + 1) * (segments + 1) + seg).toShort()
                val d = ((ring + 1) * (segments + 1) + seg + 1).toShort()
                indices += listOf(a, c, b, b, c, d)
            }
        }
        positionBuffer = ByteBuffer.allocateDirect(positions.size * 4).order(ByteOrder.nativeOrder())
            .asFloatBuffer().apply { put(positions); position(0) }
        indexBuffer = ByteBuffer.allocateDirect(indices.size * 2).order(ByteOrder.nativeOrder())
            .asShortBuffer().apply { put(indices.toShortArray()); position(0) }
        indexCount = indices.size
    }

    private fun compileProgram(): Int {
        fun compile(type: Int, src: String): Int {
            val sh = GLES20.glCreateShader(type)
            if (sh == 0) return 0
            GLES20.glShaderSource(sh, src)
            GLES20.glCompileShader(sh)
            val st = IntArray(1)
            GLES20.glGetShaderiv(sh, GLES20.GL_COMPILE_STATUS, st, 0)
            if (st[0] == 0) { Log.e(TAG, GLES20.glGetShaderInfoLog(sh)); GLES20.glDeleteShader(sh); return 0 }
            return sh
        }
        val v = compile(GLES20.GL_VERTEX_SHADER, VERTEX)
        val f = compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT)
        if (v == 0 || f == 0) return 0
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, v); GLES20.glAttachShader(prog, f)
        GLES20.glLinkProgram(prog)
        GLES20.glDeleteShader(v); GLES20.glDeleteShader(f)
        val st = IntArray(1)
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, st, 0)
        if (st[0] == 0) { Log.e(TAG, GLES20.glGetProgramInfoLog(prog)); GLES20.glDeleteProgram(prog); return 0 }
        return prog
    }
}
