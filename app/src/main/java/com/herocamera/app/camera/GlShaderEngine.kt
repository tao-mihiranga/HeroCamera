package com.herocamera.app.camera

import android.opengl.GLES20
import android.util.Log

/** Immutable grading state handed to the GL renderer every frame (read on the GL thread). */
data class GlGradeState(
    val style: PhotographicStyle = PhotographicStyle.STANDARD,
    val intensity: Float = 0f,               // 0..1 user Photographic Style intensity
    val extraShadowLift: Float = 0f,         // dynamic AI light correction on top of the style
    val extraHighlightRecovery: Float = 0f,
    val extraGamma: Float = 1f,
    val eisOffsetX: Float = 0f,
    val eisOffsetY: Float = 0f,
    val eisZoom: Float = 1f,                 // >1 crops in for stabilisation headroom
    val isFrontCamera: Boolean = false,
    val sensorOrientationDegrees: Int = 90,
    val bufferAspect: Float = 4f / 3f,       // width / height of the CameraX preview buffer
    val viewAspect: Float = 3f / 4f          // width / height of the on-screen view
)

/**
 * Single-parameterised GLSL program for the live viewfinder.
 *
 * Colour pipeline (all on GPU — zero per-pixel Kotlin work, 30 fps on Mali-G52):
 *  exposure → gamma → AI shadow lift → highlight recovery → contrast/fade →
 *  saturation (with skin-tone protection) → temperature/tint → sepia/mono →
 *  warm-glow, vignette, animated grain → intensity mix against the untouched frame.
 *
 * Geometry pipeline: SurfaceTexture transform matrix (producer crop/rotation) →
 * quarter-turn rotation for sensor/display orientation → centre-crop to view aspect →
 * software-EIS crop/offset → optional selfie mirror.
 */
object GlShaderEngine {

    private const val TAG = "GlShaderEngine"

    const val VERTEX_SHADER = """
        attribute vec4 aPosition;
        attribute vec2 aUv;
        varying vec2 vUv;
        void main() {
            vUv = aUv;
            gl_Position = aPosition;
        }
    """

    const val FRAGMENT_SHADER = """
        #extension GL_OES_EGL_image_external : require
        precision mediump float;
        varying vec2 vUv;
        uniform samplerExternalOES uTexture;
        uniform mat4 uTexMatrix;
        uniform float uIntensity;
        uniform float uSaturation;
        uniform float uContrast;
        uniform float uBrightness;
        uniform float uExposure;
        uniform float uGamma;
        uniform float uShadowLift;
        uniform float uHighlightRecovery;
        uniform float uTemperature;
        uniform float uTint;
        uniform float uMonoMix;
        uniform float uSepiaMix;
        uniform float uFade;
        uniform float uVignette;
        uniform float uGrain;
        uniform float uWarmGlow;
        uniform vec2 uEisOffset;
        uniform float uEisZoom;
        uniform float uTime;
        uniform int uRotation;
        uniform float uBufferAspect;
        uniform float uViewAspect;
        uniform float uMirror;

        float lum(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }

        vec2 rotateUv(vec2 uv) {
            if (uRotation == 1) return vec2(uv.y, 1.0 - uv.x);
            if (uRotation == 2) return vec2(1.0 - uv.x, 1.0 - uv.y);
            if (uRotation == 3) return vec2(1.0 - uv.y, uv.x);
            return uv;
        }

        void main() {
            vec2 uv = (uTexMatrix * vec4(vUv, 0.0, 1.0)).xy;
            uv = rotateUv(uv);

            // Centre-crop the (rotated) buffer into the view aspect.
            float bufferAspect = (uRotation == 1 || uRotation == 3) ? (1.0 / uBufferAspect) : uBufferAspect;
            vec2 centred = uv - 0.5;
            if (bufferAspect > uViewAspect) {
                centred.x *= uViewAspect / bufferAspect;
            } else {
                centred.y *= bufferAspect / uViewAspect;
            }
            uv = centred + 0.5;

            // Software EIS: zoom in slightly then offset within the spare margin.
            uv = (uv - 0.5) / uEisZoom + 0.5 + uEisOffset;
            if (uMirror > 0.5) uv.x = 1.0 - uv.x;

            vec4 tex = texture2D(uTexture, uv);
            vec3 c = clamp(tex.rgb, 0.0, 1.0);

            // Exposure + gamma (AI light correction biases gamma/shadow lift from the histogram).
            c *= pow(2.0, uExposure);
            c = pow(clamp(c, 0.0, 1.0), vec3(uGamma));

            // Lift crushed shadows without touching brights much.
            float l0 = lum(c);
            c += vec3(1.0) * uShadowLift * (1.0 - l0) * (1.0 - l0);

            // Soft-compress blown highlights.
            float hl = smoothstep(0.72, 1.0, lum(c)) * uHighlightRecovery;
            c = mix(c, c * 0.82, hl);

            // Contrast around a faded pivot.
            c = (c - 0.5) * uContrast + 0.5;
            c += vec3(1.0) * uFade * (1.0 - c);

            c = clamp(c + uBrightness, 0.0, 1.0);

            // Saturation, damped where the colour looks like skin (keeps faces natural).
            float l1 = lum(c);
            float skin = smoothstep(0.45, 0.65, c.r) * smoothstep(0.18, 0.32, c.g)
                       * (1.0 - smoothstep(0.28, 0.45, c.b)) * step(c.b, c.g) * step(c.g, c.r);
            float effSat = uSaturation - skin * (uSaturation - 1.0) * 0.6;
            c = mix(vec3(l1), c, effSat);

            // Temperature / tint.
            c.r *= 1.0 + uTemperature * 0.16;
            c.g *= 1.0 + uTint * 0.05;
            c.b *= 1.0 - uTemperature * 0.16 + uTint * 0.03;

            // Sepia then monochrome mix.
            vec3 sepia = vec3(
                dot(c, vec3(0.393, 0.769, 0.189)),
                dot(c, vec3(0.349, 0.686, 0.168)),
                dot(c, vec3(0.272, 0.534, 0.131)));
            c = mix(c, sepia, uSepiaMix);
            c = mix(c, vec3(lum(c)), uMonoMix);

            // Warm highlight glow (Golden / Vivid Warm).
            float l2 = lum(c);
            c += vec3(0.10, 0.035, -0.05) * uWarmGlow * smoothstep(0.35, 1.0, l2);

            // Vignette based on display-space distance from centre.
            float dist = distance(vUv, vec2(0.5, 0.5)) * 1.45;
            float vig = smoothstep(1.0, 0.4, dist);
            c *= mix(1.0, vig, uVignette);

            // Animated film grain.
            float n = fract(sin(dot(gl_FragCoord.xy + vec2(uTime * 71.0), vec2(12.9898, 78.233))) * 43758.5453);
            c += vec3(1.0) * (n - 0.5) * uGrain;

            vec3 graded = clamp(c, 0.0, 1.0);
            gl_FragColor = vec4(mix(tex.rgb, graded, uIntensity), tex.a);
        }
    """

    fun compileProgram(): Int {
        val vertex = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fragment = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        if (vertex == 0 || fragment == 0) return 0
        val program = GLES20.glCreateProgram()
        if (program == 0) { Log.e(TAG, "glCreateProgram failed"); return 0 }
        GLES20.glAttachShader(program, vertex)
        GLES20.glAttachShader(program, fragment)
        GLES20.glLinkProgram(program)
        val status = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
        GLES20.glDeleteShader(vertex)
        GLES20.glDeleteShader(fragment)
        if (status[0] == 0) {
            Log.e(TAG, "Link failed: " + GLES20.glGetProgramInfoLog(program))
            GLES20.glDeleteProgram(program)
            return 0
        }
        return program
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        if (shader == 0) return 0
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            Log.e(TAG, "Shader compile failed: " + GLES20.glGetShaderInfoLog(shader))
            GLES20.glDeleteShader(shader)
            return 0
        }
        return shader
    }
}
