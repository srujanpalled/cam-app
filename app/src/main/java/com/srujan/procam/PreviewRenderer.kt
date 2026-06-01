package com.srujan.procam

import android.content.Context
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.util.Log
import com.srujan.procam.util.LutLoader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * PreviewRenderer: OpenGL ES 3.0 multi-pass fragment shader pipeline.
 *
 * From spec Section 2 & 4–7, 10:
 * Implements a 5-pass GPU shader chain with ping-pong FBOs:
 *   Pass 1: 3D LUT skin tone / preset color correction (Section 4, 6)
 *   Pass 2: Zebra stripes highlight clipping warning (Section 5)
 *   Pass 3: Focus peaking via Sobel filter (Section 5)
 *   Pass 4: Frequency separation beauty mode (Section 7)
 *   Pass 5: Color Correction Matrix for ultrawide (Section 10)
 *
 * Each pass conditionally executes based on its enable flag, avoiding
 * unnecessary GPU work when features are disabled.
 */
class PreviewRenderer(private val context: Context) : GLSurfaceView.Renderer {

    companion object {
        private const val TAG = "PreviewRenderer"
    }

    // ── Fullscreen quad vertices: [x, y, u, v] ─────────────────────────────
    private val QUAD_VERTICES = floatArrayOf(
        -1f, -1f, 0f, 0f,   // Bottom-left
         1f, -1f, 1f, 0f,   // Bottom-right
        -1f,  1f, 0f, 1f,   // Top-left
         1f,  1f, 1f, 1f    // Top-right
    )

    // ── Shader program handles ──────────────────────────────────────────────
    private var lutProgram = 0
    private var zebraProgram = 0
    private var peakingProgram = 0
    private var freqSepProgram = 0
    private var ccmProgram = 0

    // ── Ping-pong FBOs for multi-pass rendering ─────────────────────────────
    private var fboA = 0; private var fboTexA = 0
    private var fboB = 0; private var fboTexB = 0

    // ── VAO/VBO for fullscreen quad ─────────────────────────────────────────
    private var vao = 0; private var vbo = 0

    // ── Camera texture (input from native pipeline) ─────────────────────────
    var cameraTextureId = 0
        private set

    // ── 3D LUT controls (spec Section 4) ────────────────────────────────────
    var activeLutTextureId = 0
    var lutIntensity = 1f

    // ── Zebra stripes controls (spec Section 5) ─────────────────────────────
    var zebraEnabled = false
    var zebraThreshold = 0.95f

    // ── Focus peaking controls (spec Section 5) ─────────────────────────────
    var focusPeakingEnabled = false
    var focusPeakingThreshold = 0.1f

    // ── Beauty mode controls (spec Section 7) ───────────────────────────────
    var beautyEnabled = false
    var beautySmoothIntensity = 0.5f
    var faceBBox = floatArrayOf(0f, 0f, 0f, 0f)  // Normalized (x, y, w, h)

    // ── CCM controls (spec Section 10) ──────────────────────────────────────
    var ccmEnabled = false
    var ccmIntensity = 1f
    var ccmMatrix = floatArrayOf(
        1f, 0f, 0f,   // D65 identity by default — calibrated per-device
        0f, 1f, 0f,
        0f, 0f, 1f
    )

    // ── Viewport and timing ─────────────────────────────────────────────────
    private var startTime = 0L
    private var viewportWidth = 1920
    private var viewportHeight = 1080

    // ── Frame callback (for histogram readback) ─────────────────────────────
    var onFrameRendered: (() -> Unit)? = null

    // ══════════════════════════════════════════════════════════════════════════
    //  GLSurfaceView.Renderer LIFECYCLE
    // ══════════════════════════════════════════════════════════════════════════

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        startTime = System.nanoTime()

        // Compile all shader programs using shared vertex shader
        val vertexSource = loadShaderAsset("shaders/passthrough.vert")
        lutProgram = buildShaderProgram(vertexSource, loadShaderAsset("shaders/lut3d.frag"))
        zebraProgram = buildShaderProgram(vertexSource, loadShaderAsset("shaders/zebra.frag"))
        peakingProgram = buildShaderProgram(vertexSource, loadShaderAsset("shaders/focus_peak.frag"))
        freqSepProgram = buildShaderProgram(vertexSource, loadShaderAsset("shaders/freq_sep.frag"))
        ccmProgram = buildShaderProgram(vertexSource, loadShaderAsset("shaders/ccm.frag"))

        // Setup fullscreen quad geometry
        setupFullscreenQuad()

        // Create camera input texture
        val texIds = IntArray(1)
        GLES30.glGenTextures(1, texIds, 0)
        cameraTextureId = texIds[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, cameraTextureId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        // Generate identity LUT as default
        activeLutTextureId = LutLoader.generateIdentityLut()

        Log.i(TAG, "Surface created — 5 shader programs compiled")
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewportWidth = width
        viewportHeight = height
        GLES30.glViewport(0, 0, width, height)

        // Recreate ping-pong FBOs at new size
        destroyFBOs()
        createFBO(width, height).let { fboA = it.first; fboTexA = it.second }
        createFBO(width, height).let { fboB = it.first; fboTexB = it.second }
    }

    /**
     * Main render loop — executes the 5-pass shader chain.
     * Uses ping-pong FBOs: each pass reads from one FBO and writes to the other.
     * Only active passes execute, avoiding unnecessary GPU work.
     */
    override fun onDrawFrame(gl: GL10?) {
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        val time = (System.nanoTime() - startTime) / 1e9f
        val texelSize = floatArrayOf(1f / viewportWidth, 1f / viewportHeight)

        var inputTexture = cameraTextureId
        var useBufferA = true

        /**
         * Execute a single shader pass with ping-pong FBO swap.
         * Reads from inputTexture, writes to the next FBO, then updates inputTexture
         * to point to the output texture of this pass.
         */
        fun executePass(program: Int, setupUniforms: (Int) -> Unit) {
            val targetFbo = if (useBufferA) fboA else fboB
            val outputTex = if (useBufferA) fboTexA else fboTexB
            useBufferA = !useBufferA

            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targetFbo)
            GLES30.glUseProgram(program)

            // Bind input texture to unit 0
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, inputTexture)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "u_CameraTexture"), 0)

            // Set pass-specific uniforms
            setupUniforms(program)

            // Draw fullscreen quad
            drawFullscreenQuad()

            // Output becomes input for next pass
            inputTexture = outputTex
        }

        // ── Pass 1: 3D LUT Color Correction (Section 4) ────────────────────
        if (activeLutTextureId != 0 && lutIntensity > 0f) {
            executePass(lutProgram) { prog ->
                GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, activeLutTextureId)
                GLES30.glUniform1i(GLES30.glGetUniformLocation(prog, "u_3DLutTexture"), 1)
                GLES30.glUniform1f(GLES30.glGetUniformLocation(prog, "u_LutIntensity"), lutIntensity)
            }
        }

        // ── Pass 2: Zebra Stripes (Section 5) ───────────────────────────────
        if (zebraEnabled) {
            executePass(zebraProgram) { prog ->
                GLES30.glUniform1f(GLES30.glGetUniformLocation(prog, "u_ZebraThreshold"), zebraThreshold)
                GLES30.glUniform1f(GLES30.glGetUniformLocation(prog, "u_Time"), time)
                GLES30.glUniform1i(GLES30.glGetUniformLocation(prog, "u_ZebraEnabled"), 1)
            }
        }

        // ── Pass 3: Focus Peaking (Section 5) ───────────────────────────────
        if (focusPeakingEnabled) {
            executePass(peakingProgram) { prog ->
                GLES30.glUniform1f(
                    GLES30.glGetUniformLocation(prog, "u_PeakingThreshold"),
                    focusPeakingThreshold
                )
                GLES30.glUniform1i(GLES30.glGetUniformLocation(prog, "u_PeakingEnabled"), 1)
                GLES30.glUniform2fv(
                    GLES30.glGetUniformLocation(prog, "u_TexelSize"), 1, texelSize, 0
                )
            }
        }

        // ── Pass 4: Frequency Separation Beauty (Section 7) ─────────────────
        if (beautyEnabled) {
            executePass(freqSepProgram) { prog ->
                GLES30.glUniform1i(GLES30.glGetUniformLocation(prog, "u_BeautyEnabled"), 1)
                GLES30.glUniform1f(
                    GLES30.glGetUniformLocation(prog, "u_SmoothIntensity"),
                    beautySmoothIntensity
                )
                GLES30.glUniform4fv(
                    GLES30.glGetUniformLocation(prog, "u_FaceBBox"), 1, faceBBox, 0
                )
                GLES30.glUniform2fv(
                    GLES30.glGetUniformLocation(prog, "u_TexelSize"), 1, texelSize, 0
                )
            }
        }

        // ── Pass 5: Color Correction Matrix for ultrawide (Section 10) ──────
        if (ccmEnabled) {
            executePass(ccmProgram) { prog ->
                GLES30.glUniform1i(GLES30.glGetUniformLocation(prog, "u_CCMEnabled"), 1)
                GLES30.glUniform1f(
                    GLES30.glGetUniformLocation(prog, "u_CCMIntensity"), ccmIntensity
                )
                GLES30.glUniformMatrix3fv(
                    GLES30.glGetUniformLocation(prog, "u_CCMatrix"), 1, false, ccmMatrix, 0
                )
            }
        }

        // ── Final output to screen (passthrough) ────────────────────────────
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glUseProgram(lutProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, inputTexture)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(lutProgram, "u_CameraTexture"), 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, activeLutTextureId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(lutProgram, "u_3DLutTexture"), 1)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(lutProgram, "u_LutIntensity"), 0f) // Bypass LUT on final blit
        drawFullscreenQuad()

        // Notify histogram readback
        onFrameRendered?.invoke()
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  CAMERA FRAME UPLOAD
    // ══════════════════════════════════════════════════════════════════════════

    /**
     * Upload RGBA pixel data from the native pipeline to the camera texture.
     * Called from the native YUV→RGBA conversion output.
     */
    fun uploadCameraFrame(rgba: IntArray, width: Int, height: Int) {
        val buffer = ByteBuffer.allocateDirect(rgba.size * 4)
            .order(ByteOrder.nativeOrder())
            .asIntBuffer()
            .put(rgba)
        buffer.position(0)

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, cameraTextureId)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA,
            width, height, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buffer
        )
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  GEOMETRY SETUP
    // ══════════════════════════════════════════════════════════════════════════

    private fun setupFullscreenQuad() {
        val vertexBuffer = ByteBuffer.allocateDirect(QUAD_VERTICES.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(QUAD_VERTICES)
        vertexBuffer.position(0)

        // Create VAO
        val vaos = IntArray(1)
        GLES30.glGenVertexArrays(1, vaos, 0)
        vao = vaos[0]

        // Create VBO
        val vbos = IntArray(1)
        GLES30.glGenBuffers(1, vbos, 0)
        vbo = vbos[0]

        GLES30.glBindVertexArray(vao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, QUAD_VERTICES.size * 4, vertexBuffer, GLES30.GL_STATIC_DRAW)

        // Position attribute (location 0): 2 floats, stride 16 bytes, offset 0
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, 0)
        GLES30.glEnableVertexAttribArray(0)

        // TexCoord attribute (location 1): 2 floats, stride 16 bytes, offset 8
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, 8)
        GLES30.glEnableVertexAttribArray(1)

        GLES30.glBindVertexArray(0)
    }

    private fun drawFullscreenQuad() {
        GLES30.glBindVertexArray(vao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  FBO MANAGEMENT (Ping-Pong)
    // ══════════════════════════════════════════════════════════════════════════

    private fun createFBO(width: Int, height: Int): Pair<Int, Int> {
        val fboIds = IntArray(1)
        GLES30.glGenFramebuffers(1, fboIds, 0)

        val texIds = IntArray(1)
        GLES30.glGenTextures(1, texIds, 0)

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texIds[0])
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA,
            width, height, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null as ByteBuffer?
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboIds[0])
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, texIds[0], 0
        )
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

        return Pair(fboIds[0], texIds[0])
    }

    private fun destroyFBOs() {
        if (fboA != 0) { GLES30.glDeleteFramebuffers(1, intArrayOf(fboA), 0); fboA = 0 }
        if (fboB != 0) { GLES30.glDeleteFramebuffers(1, intArrayOf(fboB), 0); fboB = 0 }
        if (fboTexA != 0) { GLES30.glDeleteTextures(1, intArrayOf(fboTexA), 0); fboTexA = 0 }
        if (fboTexB != 0) { GLES30.glDeleteTextures(1, intArrayOf(fboTexB), 0); fboTexB = 0 }
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  SHADER COMPILATION
    // ══════════════════════════════════════════════════════════════════════════

    private fun loadShaderAsset(path: String): String {
        return try {
            context.assets.open(path).bufferedReader().readText()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load shader asset: $path", e)
            ""
        }
    }

    private fun buildShaderProgram(vertexSource: String, fragmentSource: String): Int {
        val vertexShader = compileShader(GLES30.GL_VERTEX_SHADER, vertexSource)
        val fragmentShader = compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentSource)
        if (vertexShader == 0 || fragmentShader == 0) return 0

        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vertexShader)
        GLES30.glAttachShader(program, fragmentShader)
        GLES30.glLinkProgram(program)

        val status = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            Log.e(TAG, "Program link failed: ${GLES30.glGetProgramInfoLog(program)}")
            GLES30.glDeleteProgram(program)
            return 0
        }

        GLES30.glDeleteShader(vertexShader)
        GLES30.glDeleteShader(fragmentShader)
        return program
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)

        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val typeName = if (type == GLES30.GL_VERTEX_SHADER) "vertex" else "fragment"
            Log.e(TAG, "Shader compile failed ($typeName): ${GLES30.glGetShaderInfoLog(shader)}")
            GLES30.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  CLEANUP
    // ══════════════════════════════════════════════════════════════════════════

    /**
     * Release all GPU resources. Must be called when the renderer is no longer needed.
     */
    fun release() {
        destroyFBOs()
        LutLoader.releaseAll()

        listOf(lutProgram, zebraProgram, peakingProgram, freqSepProgram, ccmProgram).forEach {
            if (it != 0) GLES30.glDeleteProgram(it)
        }

        if (cameraTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(cameraTextureId), 0)
        }
        if (vao != 0) {
            GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
        }
        if (vbo != 0) {
            GLES30.glDeleteBuffers(1, intArrayOf(vbo), 0)
        }

        Log.i(TAG, "PreviewRenderer released — all GPU resources freed")
    }
}
