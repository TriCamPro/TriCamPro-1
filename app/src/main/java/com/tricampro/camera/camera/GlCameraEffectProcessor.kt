package com.tricampro.camera.camera

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface
import androidx.camera.core.CameraEffect
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight OpenGL ES 2.0 SurfaceProcessor tuned for Mali-G71 MP2 (Exynos 7904).
 * Renders real-time ColorMatrix LUTs, Hasselblad shadow-toe preservation, optical vignette,
 * simulated variable-aperture DOF bokeh blur (iPhone mode), and 0.5x wide projection fallback.
 */
class GlCameraEffectProcessor : SurfaceProcessor, SurfaceTexture.OnFrameAvailableListener {

    private val glThread = HandlerThread("TriCam-GL-Pipeline").apply { start() }
    val glHandler = Handler(glThread.looper)
    val glExecutor = Executor { runnable -> glHandler.post(runnable) }

    private val released = AtomicBoolean(false)

    // Volatile render state updated cleanly from UI/ViewModel without rebinding CameraX
    @Volatile var colorMatrixUniform = FloatArray(16) { i -> if (i % 5 == 0) 1f else 0f }
    @Volatile var colorOffsetUniform = FloatArray(3) { 0f }
    @Volatile var vignetteStrength: Float = 0f
    @Volatile var shadowPreserve: Float = 0f
    @Volatile var blurStrength: Float = 0f
    @Volatile var focusPoint: Pair<Float, Float> = 0.5f to 0.5f
    @Volatile var wideWarp: Float = 0f
    @Volatile var hybridScale: Float = 1.0f

    // EGL / GLES state (GL thread only)
    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var dummyPbuffer: EGLSurface = EGL14.EGL_NO_SURFACE
    private var outputEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var activeSurfaceOutput: SurfaceOutput? = null
    private var outputSize: Size = Size(1280, 960)

    private var oesTextureId: Int = -1
    private var inputSurfaceTexture: SurfaceTexture? = null
    private var inputSurface: Surface? = null

    private var glProgram: Int = 0
    private var aPositionLoc: Int = -1
    private var aTexCoordLoc: Int = -1
    private var uTexMatrixLoc: Int = -1
    private var uColorMatrixLoc: Int = -1
    private var uColorOffsetLoc: Int = -1
    private var uVignetteLoc: Int = -1
    private var uShadowPreserveLoc: Int = -1
    private var uBlurStrengthLoc: Int = -1
    private var uFocusPointLoc: Int = -1
    private var uAspectRatioLoc: Int = -1
    private var uWideWarpLoc: Int = -1
    private var uHybridScaleLoc: Int = -1

    private val texMatrix = FloatArray(16)
    private val stMatrix = FloatArray(16)

    private val vertexBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(VERTEX_COORDS.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply { put(VERTEX_COORDS).position(0) }

    private val texCoordBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(TEX_COORDS.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply { put(TEX_COORDS).position(0) }

    fun createCameraEffect(): CameraEffect {
        return object : CameraEffect(
            PREVIEW,
            glExecutor,
            this@GlCameraEffectProcessor,
            { /* Swallow non-fatal GL shutdown warnings on rapid lifecycle changes */ }
        ) {}
    }

    fun updateRenderParams(
        rowMajor4x5: FloatArray,
        vignette: Float,
        shadowToe: Float,
        dofBlur: Float,
        focusNormalized: Pair<Float, Float>,
        wideWarpAmount: Float,
        digitalZoomCrop: Float
    ) {
        if (rowMajor4x5.size == 20) {
            // Convert Android 4x5 row-major ColorMatrix to GLSL column-major mat4
            colorMatrixUniform = floatArrayOf(
                rowMajor4x5[0], rowMajor4x5[5], rowMajor4x5[10], 0f,
                rowMajor4x5[1], rowMajor4x5[6], rowMajor4x5[11], 0f,
                rowMajor4x5[2], rowMajor4x5[7], rowMajor4x5[12], 0f,
                0f, 0f, 0f, 1f
            )
            colorOffsetUniform = floatArrayOf(
                rowMajor4x5[4] / 255f,
                rowMajor4x5[9] / 255f,
                rowMajor4x5[14] / 255f
            )
        }
        vignetteStrength = vignette.coerceIn(0f, 0.7f)
        shadowPreserve = shadowToe.coerceIn(0f, 0.6f)
        blurStrength = dofBlur.coerceIn(0f, 1f)
        focusPoint = focusNormalized.first.coerceIn(0.05f, 0.95f) to
            (1f - focusNormalized.second.coerceIn(0.05f, 0.95f))
        wideWarp = wideWarpAmount.coerceIn(0f, 0.35f)
        hybridScale = digitalZoomCrop.coerceAtLeast(1.0f)
    }

    override fun onInputSurface(request: SurfaceRequest) {
        if (released.get()) {
            request.willNotProvideSurface()
            return
        }
        ensureEglInitialized()

        inputSurface?.release()
        inputSurfaceTexture?.setOnFrameAvailableListener(null)
        inputSurfaceTexture?.release()

        val res = request.resolution
        val st = SurfaceTexture(oesTextureId).apply {
            setDefaultBufferSize(res.width, res.height)
            setOnFrameAvailableListener(this@GlCameraEffectProcessor, glHandler)
        }
        val surface = Surface(st)
        inputSurfaceTexture = st
        inputSurface = surface

        request.provideSurface(surface, glExecutor) {
            st.setOnFrameAvailableListener(null)
            st.release()
            surface.release()
            if (inputSurfaceTexture === st) inputSurfaceTexture = null
            if (inputSurface === surface) inputSurface = null
        }
    }

    override fun onOutputSurface(surfaceOutput: SurfaceOutput) {
        if (released.get()) {
            surfaceOutput.close()
            return
        }
        ensureEglInitialized()

        destroyOutputEglSurface()
        activeSurfaceOutput?.close()
        activeSurfaceOutput = surfaceOutput
        outputSize = surfaceOutput.size

        val surface = surfaceOutput.getSurface(glExecutor) {
            destroyOutputEglSurface()
            if (activeSurfaceOutput === surfaceOutput) {
                activeSurfaceOutput = null
            }
            surfaceOutput.close()
        }

        val attribs = intArrayOf(EGL14.EGL_NONE)
        outputEglSurface = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, surface, attribs, 0)
    }

    override fun onFrameAvailable(surfaceTexture: SurfaceTexture) {
        if (released.get()) return
        val outSurface = outputEglSurface
        val surfaceOut = activeSurfaceOutput ?: return
        if (outSurface == EGL14.EGL_NO_SURFACE || eglDisplay == EGL14.EGL_NO_DISPLAY) return

        try {
            surfaceTexture.updateTexImage()
            surfaceTexture.getTransformMatrix(stMatrix)
            surfaceOut.updateTransformMatrix(texMatrix, stMatrix)
        } catch (_: Throwable) {
            return
        }

        if (!EGL14.eglMakeCurrent(eglDisplay, outSurface, outSurface, eglContext)) {
            return
        }

        GLES20.glViewport(0, 0, outputSize.width, outputSize.height)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        GLES20.glUseProgram(glProgram)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)

        GLES20.glUniformMatrix4fv(uTexMatrixLoc, 1, false, texMatrix, 0)
        GLES20.glUniformMatrix4fv(uColorMatrixLoc, 1, false, colorMatrixUniform, 0)
        val offset = colorOffsetUniform
        GLES20.glUniform3f(uColorOffsetLoc, offset[0], offset[1], offset[2])
        GLES20.glUniform1f(uVignetteLoc, vignetteStrength)
        GLES20.glUniform1f(uShadowPreserveLoc, shadowPreserve)
        GLES20.glUniform1f(uBlurStrengthLoc, blurStrength)
        val fp = focusPoint
        GLES20.glUniform2f(uFocusPointLoc, fp.first, fp.second)
        val aspect = outputSize.width.toFloat() / outputSize.height.coerceAtLeast(1).toFloat()
        GLES20.glUniform1f(uAspectRatioLoc, aspect)
        GLES20.glUniform1f(uWideWarpLoc, wideWarp)
        GLES20.glUniform1f(uHybridScaleLoc, hybridScale)

        vertexBuffer.position(0)
        GLES20.glEnableVertexAttribArray(aPositionLoc)
        GLES20.glVertexAttribPointer(aPositionLoc, 2, GLES20.GL_FLOAT, false, 0, vertexBuffer)

        texCoordBuffer.position(0)
        GLES20.glEnableVertexAttribArray(aTexCoordLoc)
        GLES20.glVertexAttribPointer(aTexCoordLoc, 2, GLES20.GL_FLOAT, false, 0, texCoordBuffer)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(aPositionLoc)
        GLES20.glDisableVertexAttribArray(aTexCoordLoc)

        EGL14.eglSwapBuffers(eglDisplay, outSurface)
    }

    private fun ensureEglInitialized() {
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) return

        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        EGL14.eglInitialize(eglDisplay, version, 0, version, 1)

        val configAttribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0)
        eglConfig = configs[0]

        val contextAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, contextAttribs, 0)

        val pbufferAttribs = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
        dummyPbuffer = EGL14.eglCreatePbufferSurface(eglDisplay, eglConfig, pbufferAttribs, 0)
        EGL14.eglMakeCurrent(eglDisplay, dummyPbuffer, dummyPbuffer, eglContext)

        glProgram = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        aPositionLoc = GLES20.glGetAttribLocation(glProgram, "aPosition")
        aTexCoordLoc = GLES20.glGetAttribLocation(glProgram, "aTexCoord")
        uTexMatrixLoc = GLES20.glGetUniformLocation(glProgram, "uTexMatrix")
        uColorMatrixLoc = GLES20.glGetUniformLocation(glProgram, "uColorMatrix")
        uColorOffsetLoc = GLES20.glGetUniformLocation(glProgram, "uColorOffset")
        uVignetteLoc = GLES20.glGetUniformLocation(glProgram, "uVignette")
        uShadowPreserveLoc = GLES20.glGetUniformLocation(glProgram, "uShadowPreserve")
        uBlurStrengthLoc = GLES20.glGetUniformLocation(glProgram, "uBlurStrength")
        uFocusPointLoc = GLES20.glGetUniformLocation(glProgram, "uFocusPoint")
        uAspectRatioLoc = GLES20.glGetUniformLocation(glProgram, "uAspectRatio")
        uWideWarpLoc = GLES20.glGetUniformLocation(glProgram, "uWideWarp")
        uHybridScaleLoc = GLES20.glGetUniformLocation(glProgram, "uHybridScale")

        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        oesTextureId = textures[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    private fun destroyOutputEglSurface() {
        if (eglDisplay != EGL14.EGL_NO_DISPLAY && dummyPbuffer != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(eglDisplay, dummyPbuffer, dummyPbuffer, eglContext)
        }
        if (outputEglSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(eglDisplay, outputEglSurface)
            outputEglSurface = EGL14.EGL_NO_SURFACE
        }
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        glHandler.post {
            inputSurface?.release()
            inputSurfaceTexture?.setOnFrameAvailableListener(null)
            inputSurfaceTexture?.release()
            destroyOutputEglSurface()
            activeSurfaceOutput?.close()
            if (oesTextureId != -1) {
                GLES20.glDeleteTextures(1, intArrayOf(oesTextureId), 0)
                oesTextureId = -1
            }
            if (glProgram != 0) {
                GLES20.glDeleteProgram(glProgram)
                glProgram = 0
            }
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (dummyPbuffer != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, dummyPbuffer)
                if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
                EGL14.eglTerminate(eglDisplay)
                eglDisplay = EGL14.EGL_NO_DISPLAY
            }
            glThread.quitSafely()
        }
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            GLES20.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    private fun buildProgram(vertexSource: String, fragmentSource: String): Int {
        val v = compileShader(GLES20.GL_VERTEX_SHADER, vertexSource)
        val f = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, v)
        GLES20.glAttachShader(prog, f)
        GLES20.glLinkProgram(prog)
        GLES20.glDeleteShader(v)
        GLES20.glDeleteShader(f)
        return prog
    }

    companion object {
        private val VERTEX_COORDS = floatArrayOf(
            -1f, -1f,
            1f, -1f,
            -1f, 1f,
            1f, 1f
        )

        private val TEX_COORDS = floatArrayOf(
            0f, 0f,
            1f, 0f,
            0f, 1f,
            1f, 1f
        )

        private const val VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec4 aTexCoord;
            varying vec2 vScreenUv;
            void main() {
                gl_Position = aPosition;
                vScreenUv = aTexCoord.xy;
            }
        """

        private const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;

            uniform samplerExternalOES uTexture;
            uniform mat4 uTexMatrix;
            uniform mat4 uColorMatrix;
            uniform vec3 uColorOffset;
            uniform float uVignette;
            uniform float uShadowPreserve;
            uniform float uBlurStrength;
            uniform vec2 uFocusPoint;
            uniform float uAspectRatio;
            uniform float uWideWarp;
            uniform float uHybridScale;

            varying vec2 vScreenUv;

            vec2 sampleScreenUv(vec2 uv) {
                vec2 centered = (uv - 0.5) / max(uHybridScale, 1.0);
                if (uWideWarp > 0.001) {
                    float r2 = dot(centered, centered);
                    centered *= (1.0 + uWideWarp * r2);
                }
                return clamp(centered + 0.5, 0.002, 0.998);
            }

            vec3 sampleTransformed(vec2 screenUv) {
                vec4 mapped = uTexMatrix * vec4(sampleScreenUv(screenUv), 0.0, 1.0);
                return texture2D(uTexture, mapped.xy).rgb;
            }

            void main() {
                vec2 aspectVec = vec2(uAspectRatio, 1.0);
                float focusDist = length((vScreenUv - uFocusPoint) * aspectVec);
                float coc = smoothstep(0.16, 0.58, focusDist) * uBlurStrength;

                vec3 rgb;
                if (coc > 0.015) {
                    float r = coc * 0.018;
                    vec3 acc = sampleTransformed(vScreenUv) * 0.20;
                    acc += sampleTransformed(vScreenUv + vec2( r,  0.0) / aspectVec) * 0.10;
                    acc += sampleTransformed(vScreenUv + vec2(-r,  0.0) / aspectVec) * 0.10;
                    acc += sampleTransformed(vScreenUv + vec2( 0.0,  r) / aspectVec) * 0.10;
                    acc += sampleTransformed(vScreenUv + vec2( 0.0, -r) / aspectVec) * 0.10;
                    acc += sampleTransformed(vScreenUv + vec2( r * 0.7,  r * 0.7) / aspectVec) * 0.10;
                    acc += sampleTransformed(vScreenUv + vec2(-r * 0.7,  r * 0.7) / aspectVec) * 0.10;
                    acc += sampleTransformed(vScreenUv + vec2( r * 0.7, -r * 0.7) / aspectVec) * 0.10;
                    acc += sampleTransformed(vScreenUv + vec2(-r * 0.7, -r * 0.7) / aspectVec) * 0.10;
                    rgb = acc;
                } else {
                    rgb = sampleTransformed(vScreenUv);
                }

                // Apply 4x5 ColorMatrix LUT
                vec3 graded = (uColorMatrix * vec4(rgb, 1.0)).rgb + uColorOffset;
                graded = clamp(graded, 0.0, 1.0);

                // Hasselblad atmospheric shadow-toe preservation (deep rich blacks without washout)
                if (uShadowPreserve > 0.001) {
                    float luma = dot(graded, vec3(0.2126, 0.7152, 0.0722));
                    float shadowMask = 1.0 - smoothstep(0.0, 0.34, luma);
                    graded *= mix(1.0, 1.0 - uShadowPreserve * 0.35, shadowMask);
                }

                // Radial optical vignette
                if (uVignette > 0.001) {
                    float d = length((vScreenUv - 0.5) * vec2(1.0, 1.12));
                    float vig = smoothstep(0.32, 0.85, d) * uVignette;
                    graded *= (1.0 - vig);
                }

                gl_FragColor = vec4(clamp(graded, 0.0, 1.0), 1.0);
            }
        """
    }
}
