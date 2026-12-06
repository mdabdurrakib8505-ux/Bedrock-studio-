package com.example.feature.viewer

import android.graphics.Bitmap
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import com.example.BuildConfig
import com.example.core.diagnostics.StudioDiagnostics
import com.example.core.model.ModelAnimation
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicReference
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

enum class ViewerDisplayMode(val shaderId: Int, val label: String) {
    TEXTURED(0, "Textured"),
    SOLID(1, "Solid"),
    PER_BONE(2, "Bones"),
    UV_CHECKER(3, "UV Checker"),
    NORMALS(4, "Normals"),
    WIREFRAME(5, "Wireframe")
}

enum class ViewerBackgroundPreset(
    val r: Float,
    val g: Float,
    val b: Float,
    val label: String
) {
    OBSIDIAN(0.043f, 0.063f, 0.078f, "Obsidian"),
    SLATE(0.118f, 0.149f, 0.192f, "Slate"),
    CHARCOAL(0.082f, 0.086f, 0.098f, "Charcoal"),
    STUDIO_LIGHT(0.86f, 0.89f, 0.93f, "Light")
}

data class ViewerStatsSnapshot(
    val fps: Int = 0,
    val parseBakeMs: Long = 0L,
    val drawCalls: Int = 0,
    val cubeCount: Int = 0,
    val polyCount: Int = 0,
    val locatorCount: Int = 0,
    val vertexCount: Int = 0,
    val triangleCount: Int = 0,
    val boneCount: Int = 0,
    val textureWidth: Int = 0,
    val textureHeight: Int = 0,
    val downsampledInfo: String? = null,
    val boundsSpanText: String = "0×0×0",
    val nativeGpuMb: Float = 0f,
    val heapUsedMb: Float = 0f,
    val gpuSkinningActive: Boolean = true,
    val isSimplified: Boolean = false
)

data class DecodedTexturePayload(
    val bitmap: Bitmap,
    val sourceWidth: Int,
    val sourceHeight: Int
)

/**
 * High-performance OpenGL ES 3.0 Bedrock renderer using:
 * - Single batched VBO + 32-bit EBO (`GL_UNSIGNED_INT`) for 1 triangle draw call across cubes & poly_mesh
 * - `GL_RGBA32F` bone-matrix texture + `texelFetch` GPU skinning (plus CPU fallback)
 * - Exact box-UV cross, per-face UV, and poly_mesh UV rendering with optional mipmaps & cutout alpha
 * - Adaptive bounding-sphere camera framing, near/far planes, ground grid, and 3D bone locators
 */
class BedrockModelGlRenderer(
    private val onGlError: (String?) -> Unit = {},
    private val onStatsUpdate: (ViewerStatsSnapshot) -> Unit = {}
) : GLSurfaceView.Renderer {

    @Volatile var displayMode: ViewerDisplayMode = ViewerDisplayMode.TEXTURED
    @Volatile var backgroundPreset: ViewerBackgroundPreset = ViewerBackgroundPreset.OBSIDIAN
    @Volatile var doubleSided: Boolean = true
    @Volatile var alphaCutout: Boolean = true
    @Volatile var showGrid: Boolean = true
    @Volatile var showSteveReference: Boolean = false
    @Volatile var showLocators: Boolean = true
    @Volatile var useMipmaps: Boolean = false
    @Volatile var wireframeOverlay: Boolean = false

    @Volatile var selectedBoneIndex: Int = -1
    @Volatile var hiddenBoneMask: BooleanArray? = null

    @Volatile var yawDeg: Float = 35f
    @Volatile var pitchDeg: Float = 22f
    @Volatile var distance: Float = 38f
    @Volatile var targetX: Float = 0f
    @Volatile var targetY: Float = 10f
    @Volatile var targetZ: Float = 0f
    @Volatile var velYaw: Float = 0f
    @Volatile var velPitch: Float = 0f

    @Volatile var activeAnimation: ModelAnimation? = null
    @Volatile var animationTimeSec: Float = 0f
    @Volatile var previousAnimation: ModelAnimation? = null
    @Volatile var previousTimeSec: Float = 0f
    @Volatile var blendWeight: Float = 1f
    @Volatile var pendingScreenshotCallback: ((Bitmap) -> Unit)? = null

    @Volatile var modelRadius: Float = 18f
        private set

    val minZoomDistance: Float
        get() = (modelRadius * 0.14f).coerceIn(0.15f, 8f)

    val maxZoomDistance: Float
        get() = (modelRadius * 14f).coerceAtLeast(240f)

    val panSensitivity: Float
        get() = (distance * 0.002f).coerceAtLeast(0.004f)

    private val pendingMesh = AtomicReference<BakedModelMesh?>(null)
    private var uploadedMesh: BakedModelMesh? = null
    private var meshNeedsUpload = false

    @Volatile private var textureReloadProvider: ((maxTexDim: Int) -> DecodedTexturePayload?)? = null
    @Volatile private var textureDirty = false
    @Volatile private var clearTextureRequested = false
    private var lastAppliedMipmaps = false

    private val molangContext = MolangContext()
    @Volatile private var externalMolangVars: Map<String, Float> = emptyMap()

    fun updateMolangVariables(vars: Map<String, Float>) {
        externalMolangVars = HashMap(vars)
    }

    // GL handles
    private var modelProgram = 0
    private var lineProgram = 0
    private var vao = 0
    private var vbo = 0
    private var triEbo = 0
    private var edgeEbo = 0
    private var modelTextureId = 0
    private var boneTexId = 0
    private var boneColorTexId = 0
    private var gridVbo = 0
    private var gridVertexCount = 0
    private var gridDirty = true
    private var currentGridExtent = 16
    private var steveVbo = 0
    private var steveVertexCount = 0
    private var locatorVbo = 0
    private var locatorVertexCount = 0

    // Shader uniform locations (modelProgram)
    private var uVpLoc = -1
    private var uModeLoc = -1
    private var uHasTexLoc = -1
    private var uTexLoc = -1
    private var uBoneTexLoc = -1
    private var uBoneColorTexLoc = -1
    private var uUseGpuSkinLoc = -1
    private var uSelectedBoneLoc = -1
    private var uCutoutLoc = -1
    private var uTexSizeLoc = -1

    // Line shader locations
    private var uLineVpLoc = -1
    private var uLineColorLoc = -1
    private var uLineBoneTexLoc = -1
    private var uLineUseSkinLoc = -1
    private var uLineSelectedBoneLoc = -1
    private var uLineHighlightColorLoc = -1

    private var hasTexture = false
    private var uploadedTexWidth = 0
    private var uploadedTexHeight = 0
    private var downsampledNotice: String? = null
    private var maxGlTextureSize = 2048
    private var gpuSkinningSupported = true

    // Reusable per-frame CPU buffers (zero allocation during draw loop)
    private val projMatrix = FloatArray(16)
    private val viewMatrix = FloatArray(16)
    private val vpMatrix = FloatArray(16)
    private var boneMatrices = FloatArray(16)
    private var boneMatrixDirectBuffer: FloatBuffer? = null
    private val scratchLocal = FloatArray(16)
    private val scratchRot = FloatArray(3)
    private val scratchPos = FloatArray(3)
    private val scratchScale = FloatArray(3)
    private var scratchVisited = IntArray(1)
    private var cpuSkinnedVerts: FloatArray? = null
    private var cpuSkinnedBuffer: FloatBuffer? = null

    private var viewportW = 1
    private var viewportH = 1
    private var frameCounter = 0
    private var fpsWindowStartNs = System.nanoTime()
    private var lastStatsPushNs = 0L
    private var currentFps = 0
    private var lastDrawCalls = 0
    private var glInitError: String? = null

    fun setBakedMesh(mesh: BakedModelMesh?, resetCamera: Boolean = false) {
        pendingMesh.set(mesh)
        meshNeedsUpload = true
        if (mesh != null) {
            updateBoundsRadius(mesh)
            if (resetCamera) {
                fitCameraToBounds(mesh)
            }
        }
    }

    private fun updateBoundsRadius(mesh: BakedModelMesh) {
        if (mesh.primitiveCount <= 0) {
            modelRadius = 18f
            gridDirty = true
            return
        }
        val min = mesh.boundingMin
        val max = mesh.boundingMax
        val dx = (max[0] - min[0]).coerceAtLeast(0.25f)
        val dy = (max[1] - min[1]).coerceAtLeast(0.25f)
        val dz = (max[2] - min[2]).coerceAtLeast(0.25f)
        modelRadius = (sqrt(dx * dx + dy * dy + dz * dz) * 0.5f).coerceAtLeast(0.25f)
        gridDirty = true
    }

    fun fitCameraToBounds(mesh: BakedModelMesh? = uploadedMesh ?: pendingMesh.get()) {
        if (mesh == null || mesh.primitiveCount == 0) {
            modelRadius = 18f
            yawDeg = 35f; pitchDeg = 22f; distance = 38f
            targetX = 0f; targetY = 10f; targetZ = 0f
            velYaw = 0f; velPitch = 0f
            gridDirty = true
            return
        }
        updateBoundsRadius(mesh)
        val min = mesh.boundingMin
        val max = mesh.boundingMax
        targetX = (min[0] + max[0]) * 0.5f
        targetY = (min[1] + max[1]) * 0.5f
        targetZ = (min[2] + max[2]) * 0.5f
        distance = (modelRadius * 2.5f).coerceIn(minZoomDistance, maxZoomDistance)
        yawDeg = 35f
        pitchDeg = 20f
        velYaw = 0f
        velPitch = 0f
    }

    fun setTextureLoader(loader: ((maxTexDim: Int) -> DecodedTexturePayload?)?) {
        textureReloadProvider = loader
        if (loader == null) {
            clearTextureRequested = true
            textureDirty = false
        } else {
            clearTextureRequested = false
            textureDirty = true
        }
    }

    fun stepCameraInertia(): Boolean {
        if (abs(velYaw) < 0.04f && abs(velPitch) < 0.04f) {
            velYaw = 0f
            velPitch = 0f
            return false
        }
        yawDeg += velYaw
        pitchDeg = (pitchDeg + velPitch).coerceIn(-86f, 86f)
        velYaw *= 0.88f
        velPitch *= 0.88f
        return true
    }

    /**
     * Projects transformed bone bounding boxes into screen coordinates to pick the tapped bone cleanly
     * without allocating GPU picking FBOs.
     */
    fun pickBoneAtScreen(touchX: Float, touchY: Float): Int? {
        val mesh = uploadedMesh ?: return null
        if (mesh.bones.isEmpty() || viewportW <= 0 || viewportH <= 0) return null
        val matrices = boneMatrices
        val worldPt = FloatArray(4)
        val clipPt = FloatArray(4)
        var bestBone: Int? = null
        var bestDistSq = 95f * 95f // 95px forgiving touch radius around projected bone center/corners

        for (b in mesh.bones) {
            if (b.neverRender || (b.cubeCount == 0 && b.polyCount == 0)) continue
            val mOff = b.index * 16
            if (mOff + 15 >= matrices.size) continue
            // Hidden bones have zeroed matrices
            if (matrices[mOff] == 0f && matrices[mOff + 5] == 0f && matrices[mOff + 10] == 0f) continue

            val cx = (b.minX + b.maxX) * 0.5f
            val cy = (b.minY + b.maxY) * 0.5f
            val cz = (b.minZ + b.maxZ) * 0.5f
            val tx = matrices[mOff + 0] * cx + matrices[mOff + 4] * cy + matrices[mOff + 8] * cz + matrices[mOff + 12]
            val ty = matrices[mOff + 1] * cx + matrices[mOff + 5] * cy + matrices[mOff + 9] * cz + matrices[mOff + 13]
            val tz = matrices[mOff + 2] * cx + matrices[mOff + 6] * cy + matrices[mOff + 10] * cz + matrices[mOff + 14]
            worldPt[0] = tx; worldPt[1] = ty; worldPt[2] = tz; worldPt[3] = 1f

            Matrix.multiplyMV(clipPt, 0, vpMatrix, 0, worldPt, 0)
            if (clipPt[3] <= 0.001f) continue
            val ndcX = clipPt[0] / clipPt[3]
            val ndcY = clipPt[1] / clipPt[3]
            val sx = (ndcX * 0.5f + 0.5f) * viewportW
            val sy = (1f - (ndcY * 0.5f + 0.5f)) * viewportH
            val ddx = sx - touchX
            val ddy = sy - touchY
            val dSq = ddx * ddx + ddy * ddy
            if (dSq < bestDistSq) {
                bestDistSq = dSq
                bestBone = b.index
            }
        }
        return bestBone
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        glInitError = null
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        val maxTex = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, maxTex, 0)
        maxGlTextureSize = maxTex[0].coerceAtLeast(1024)

        val vs = compileShader(GLES30.GL_VERTEX_SHADER, VERTEX_SHADER_ES3)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, FRAGMENT_SHADER_ES3)
        modelProgram = linkProgram(vs, fs)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)

        val lvs = compileShader(GLES30.GL_VERTEX_SHADER, LINE_VERTEX_SHADER_ES3)
        val lfs = compileShader(GLES30.GL_FRAGMENT_SHADER, LINE_FRAGMENT_SHADER_ES3)
        lineProgram = linkProgram(lvs, lfs)
        GLES30.glDeleteShader(lvs)
        GLES30.glDeleteShader(lfs)

        if (modelProgram == 0 || lineProgram == 0) {
            onGlError(glInitError ?: "Failed to compile OpenGL ES 3.0 shaders")
            return
        }

        uVpLoc = GLES30.glGetUniformLocation(modelProgram, "uViewProj")
        uModeLoc = GLES30.glGetUniformLocation(modelProgram, "uDisplayMode")
        uHasTexLoc = GLES30.glGetUniformLocation(modelProgram, "uHasTexture")
        uTexLoc = GLES30.glGetUniformLocation(modelProgram, "uTexture")
        uBoneTexLoc = GLES30.glGetUniformLocation(modelProgram, "uBoneTex")
        uBoneColorTexLoc = GLES30.glGetUniformLocation(modelProgram, "uBoneColorTex")
        uUseGpuSkinLoc = GLES30.glGetUniformLocation(modelProgram, "uUseGpuSkinning")
        uSelectedBoneLoc = GLES30.glGetUniformLocation(modelProgram, "uSelectedBone")
        uCutoutLoc = GLES30.glGetUniformLocation(modelProgram, "uAlphaCutout")
        uTexSizeLoc = GLES30.glGetUniformLocation(modelProgram, "uTexSize")

        uLineVpLoc = GLES30.glGetUniformLocation(lineProgram, "uViewProj")
        uLineColorLoc = GLES30.glGetUniformLocation(lineProgram, "uColor")
        uLineBoneTexLoc = GLES30.glGetUniformLocation(lineProgram, "uBoneTex")
        uLineUseSkinLoc = GLES30.glGetUniformLocation(lineProgram, "uUseGpuSkinning")
        uLineSelectedBoneLoc = GLES30.glGetUniformLocation(lineProgram, "uSelectedBone")
        uLineHighlightColorLoc = GLES30.glGetUniformLocation(lineProgram, "uHighlightColor")

        val texIds = IntArray(3)
        GLES30.glGenTextures(3, texIds, 0)
        modelTextureId = texIds[0]
        boneTexId = texIds[1]
        boneColorTexId = texIds[2]

        val vaoArr = IntArray(1)
        GLES30.glGenVertexArrays(1, vaoArr, 0)
        vao = vaoArr[0]

        val bufs = IntArray(6)
        GLES30.glGenBuffers(6, bufs, 0)
        vbo = bufs[0]
        triEbo = bufs[1]
        edgeEbo = bufs[2]
        gridVbo = bufs[3]
        steveVbo = bufs[4]
        locatorVbo = bufs[5]

        uploadStaticHelpers()
        gridDirty = true
        reportGlResourceCounts()

        // Mark mesh + texture dirty so backgrounding / EGL context recreation cleanly re-uploads both
        if (pendingMesh.get() != null || uploadedMesh != null) {
            if (pendingMesh.get() == null) pendingMesh.set(uploadedMesh)
            meshNeedsUpload = true
        }
        if (textureReloadProvider != null) {
            textureDirty = true
        }
        onGlError(glInitError)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewportW = width.coerceAtLeast(1)
        viewportH = height.coerceAtLeast(1)
        GLES30.glViewport(0, 0, viewportW, viewportH)
        updateProjectionMatrix()
    }

    private fun updateProjectionMatrix() {
        val ratio = viewportW.toFloat() / viewportH.toFloat().coerceAtLeast(1f)
        val farPlane = maxOf(800f, modelRadius * 18f, distance * 6f)
        val nearPlane = (farPlane / 3000f).coerceIn(0.05f, 2.0f)
        Matrix.perspectiveM(projMatrix, 0, 45f, ratio, nearPlane, farPlane)
    }

    override fun onDrawFrame(gl: GL10?) {
        val bg = backgroundPreset
        GLES30.glClearColor(bg.r, bg.g, bg.b, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

        if (modelProgram == 0) return

        // Handle double-sided culling state cleanly
        if (doubleSided) {
            GLES30.glDisable(GLES30.GL_CULL_FACE)
        } else {
            GLES30.glEnable(GLES30.GL_CULL_FACE)
            GLES30.glCullFace(GLES30.GL_BACK)
            GLES30.glFrontFace(GLES30.GL_CCW)
        }

        // Upload mesh buffers only when mesh changes
        if (meshNeedsUpload) {
            val next = pendingMesh.get()
            uploadedMesh = next
            meshNeedsUpload = false
            if (next != null) {
                uploadMeshBuffers(next)
            }
        }

        if (gridDirty) {
            uploadDynamicGrid()
            gridDirty = false
        }

        // Upload or clear texture cleanly & recycle Bitmap immediately after texImage2D
        if (clearTextureRequested) {
            clearTextureRequested = false
            hasTexture = false
            uploadedTexWidth = 0
            uploadedTexHeight = 0
            downsampledNotice = null
        } else if (textureDirty || (hasTexture && lastAppliedMipmaps != useMipmaps)) {
            textureDirty = false
            val payload = runCatching {
                textureReloadProvider?.invoke(min(4096, maxGlTextureSize))
            }.getOrNull()
            if (payload != null) {
                uploadTextureBitmap(payload)
            } else {
                hasTexture = false
                uploadedTexWidth = 0
                uploadedTexHeight = 0
                downsampledNotice = null
            }
        }

        // Camera matrices with adaptive near/far clipping
        updateProjectionMatrix()
        val radYaw = Math.toRadians(yawDeg.toDouble())
        val radPitch = Math.toRadians(pitchDeg.toDouble())
        val eyeX = targetX + (distance * cos(radPitch) * sin(radYaw)).toFloat()
        val eyeY = targetY + (distance * sin(radPitch)).toFloat()
        val eyeZ = targetZ + (distance * cos(radPitch) * cos(radYaw)).toFloat()
        Matrix.setLookAtM(viewMatrix, 0, eyeX, eyeY, eyeZ, targetX, targetY, targetZ, 0f, 1f, 0f)
        Matrix.multiplyMM(vpMatrix, 0, projMatrix, 0, viewMatrix, 0)

        var drawCallsThisFrame = 0

        if (showGrid && gridVertexCount > 0) {
            drawStaticLines(gridVbo, gridVertexCount, 0.20f, 0.30f, 0.38f, 0.85f)
            drawCallsThisFrame++
        }
        if (showSteveReference && steveVertexCount > 0) {
            drawStaticLines(steveVbo, steveVertexCount, 0.98f, 0.75f, 0.14f, 0.65f)
            drawCallsThisFrame++
        }

        val mesh = uploadedMesh
        if (mesh != null && mesh.vertexCount > 0) {
            val boneCount = mesh.boneCount.coerceAtLeast(1)
            if (mesh.bones.isNotEmpty()) {
                molangContext.animTime = animationTimeSec
                val ext = externalMolangVars
                if (ext.isNotEmpty()) {
                    molangContext.variables.clear()
                    molangContext.variables.putAll(ext)
                }
                val effBlend = activeAnimation?.blendWeightExpr?.takeIf { it.isNotBlank() }?.let { expr ->
                    (blendWeight * MolangEvaluator.evaluate(expr, molangContext).coerceIn(0f, 1f))
                } ?: blendWeight
                mesh.computeBoneWorldMatrices(
                    animation = activeAnimation,
                    animTimeSec = animationTimeSec,
                    molangContext = molangContext,
                    hiddenBoneMask = hiddenBoneMask,
                    outMatrices = boneMatrices,
                    scratchLocal = scratchLocal,
                    scratchRot = scratchRot,
                    scratchPos = scratchPos,
                    scratchScale = scratchScale,
                    visited = scratchVisited,
                    previousAnimation = previousAnimation,
                    previousTimeSec = previousTimeSec,
                    blendWeight = effBlend
                )
            } else {
                BakedModelMesh.setIdentity(boneMatrices, 0)
            }

            val useGpuSkin = gpuSkinningSupported && boneCount <= maxGlTextureSize
            if (useGpuSkin) {
                boneMatrixDirectBuffer?.let { bBuf ->
                    bBuf.clear()
                    bBuf.put(boneMatrices, 0, boneCount * 16)
                    bBuf.position(0)
                    GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, boneTexId)
                    GLES30.glTexSubImage2D(
                        GLES30.GL_TEXTURE_2D, 0, 0, 0, 4, boneCount,
                        GLES30.GL_RGBA, GLES30.GL_FLOAT, bBuf
                    )
                }
            } else {
                applyCpuSkinningToVbo(mesh)
            }

            // 1 SINGLE triangle draw call for the entire model!
            if (displayMode != ViewerDisplayMode.WIREFRAME && mesh.triangleIndexCount > 0) {
                GLES30.glUseProgram(modelProgram)
                GLES30.glUniformMatrix4fv(uVpLoc, 1, false, vpMatrix, 0)
                GLES30.glUniform1i(uModeLoc, displayMode.shaderId)
                GLES30.glUniform1i(uHasTexLoc, if (hasTexture) 1 else 0)
                GLES30.glUniform1i(uUseGpuSkinLoc, if (useGpuSkin) 1 else 0)
                GLES30.glUniform1i(uSelectedBoneLoc, selectedBoneIndex)
                GLES30.glUniform1i(uCutoutLoc, if (alphaCutout) 1 else 0)
                GLES30.glUniform2f(
                    uTexSizeLoc,
                    (if (uploadedTexWidth > 0) uploadedTexWidth else mesh.textureWidth).toFloat(),
                    (if (uploadedTexHeight > 0) uploadedTexHeight else mesh.textureHeight).toFloat()
                )

                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, modelTextureId)
                GLES30.glUniform1i(uTexLoc, 0)

                GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, boneTexId)
                GLES30.glUniform1i(uBoneTexLoc, 1)

                GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, boneColorTexId)
                GLES30.glUniform1i(uBoneColorTexLoc, 2)

                GLES30.glBindVertexArray(vao)
                GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, triEbo)
                GLES30.glDrawElements(GLES30.GL_TRIANGLES, mesh.triangleIndexCount, GLES30.GL_UNSIGNED_INT, 0)
                GLES30.glBindVertexArray(0)
                drawCallsThisFrame++
            }

            // Optional 1-draw-call wireframe overlay / pure wireframe mode
            if ((displayMode == ViewerDisplayMode.WIREFRAME || wireframeOverlay) && mesh.edgeIndexCount > 0) {
                GLES30.glUseProgram(lineProgram)
                GLES30.glUniformMatrix4fv(uLineVpLoc, 1, false, vpMatrix, 0)
                GLES30.glUniform1i(uLineUseSkinLoc, if (useGpuSkin) 1 else 0)
                GLES30.glUniform1i(uLineSelectedBoneLoc, selectedBoneIndex)
                if (displayMode == ViewerDisplayMode.WIREFRAME) {
                    GLES30.glUniform4f(uLineColorLoc, 0.45f, 0.85f, 1.0f, 0.95f)
                } else {
                    GLES30.glUniform4f(uLineColorLoc, 0.72f, 0.90f, 1.0f, 0.30f)
                }
                GLES30.glUniform4f(uLineHighlightColorLoc, 0.18f, 0.95f, 0.65f, 1.0f)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, boneTexId)
                GLES30.glUniform1i(uLineBoneTexLoc, 1)

                GLES30.glBindVertexArray(vao)
                GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, edgeEbo)
                GLES30.glDrawElements(GLES30.GL_LINES, mesh.edgeIndexCount, GLES30.GL_UNSIGNED_INT, 0)
                GLES30.glBindVertexArray(0)
                drawCallsThisFrame++
            }

            // 3D bone locator cross markers (skinned in world space via lineProgram)
            if (showLocators && locatorVertexCount > 0) {
                GLES30.glDisable(GLES30.GL_DEPTH_TEST)
                drawSkinnedLocators(useGpuSkin)
                GLES30.glEnable(GLES30.GL_DEPTH_TEST)
                drawCallsThisFrame++
            }
        }

        lastDrawCalls = drawCallsThisFrame
        checkGlError("onDrawFrame")

        pendingScreenshotCallback?.let { cb ->
            pendingScreenshotCallback = null
            cb(captureFrameBitmap())
        }

        // Throttled live Stats HUD snapshot every ~500ms
        frameCounter++
        val now = System.nanoTime()
        if (now - fpsWindowStartNs >= 500_000_000L) {
            val dtSec = (now - fpsWindowStartNs) / 1_000_000_000.0
            currentFps = (frameCounter / dtSec).toInt().coerceAtLeast(1)
            frameCounter = 0
            fpsWindowStartNs = now
            pushStatsSnapshot(now)
        } else if (now - lastStatsPushNs >= 650_000_000L) {
            pushStatsSnapshot(now)
        }
    }

    private fun pushStatsSnapshot(nowNs: Long) {
        lastStatsPushNs = nowNs
        val m = uploadedMesh
        val rt = Runtime.getRuntime()
        val heapMb = (rt.totalMemory() - rt.freeMemory()) / (1024f * 1024f)
        val texMemBytes = uploadedTexWidth.toLong() * uploadedTexHeight.toLong() * 4L
        val nativeMb = ((m?.nativeBytesEstimate ?: 0L) + texMemBytes) / (1024f * 1024f)
        val spanText = if (m != null && m.primitiveCount > 0) {
            val sx = (m.boundingMax[0] - m.boundingMin[0]).toInt()
            val sy = (m.boundingMax[1] - m.boundingMin[1]).toInt()
            val sz = (m.boundingMax[2] - m.boundingMin[2]).toInt()
            "${sx}×${sy}×${sz}"
        } else {
            "0×0×0"
        }
        onStatsUpdate(
            ViewerStatsSnapshot(
                fps = currentFps,
                parseBakeMs = m?.parseBakeMs ?: 0L,
                drawCalls = lastDrawCalls,
                cubeCount = m?.cubeCount ?: 0,
                polyCount = m?.polyCount ?: 0,
                locatorCount = m?.locators?.size ?: 0,
                vertexCount = m?.vertexCount ?: 0,
                triangleCount = (m?.triangleIndexCount ?: 0) / 3,
                boneCount = m?.boneCount ?: 0,
                textureWidth = uploadedTexWidth,
                textureHeight = uploadedTexHeight,
                downsampledInfo = downsampledNotice,
                boundsSpanText = spanText,
                nativeGpuMb = nativeMb,
                heapUsedMb = heapMb,
                gpuSkinningActive = gpuSkinningSupported,
                isSimplified = m?.isSimplified ?: false
            )
        )
    }

    private fun uploadMeshBuffers(mesh: BakedModelMesh) {
        val boneCount = mesh.boneCount.coerceAtLeast(1)
        if (boneMatrices.size < boneCount * 16) {
            boneMatrices = FloatArray(boneCount * 16)
        }
        if (scratchVisited.size < boneCount) {
            scratchVisited = IntArray(boneCount)
        }
        for (i in 0 until boneCount) BakedModelMesh.setIdentity(boneMatrices, i * 16)

        val neededBoneBufFloats = boneCount * 16
        if (boneMatrixDirectBuffer == null || boneMatrixDirectBuffer!!.capacity() < neededBoneBufFloats) {
            boneMatrixDirectBuffer = ByteBuffer.allocateDirect(neededBoneBufFloats * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
        }

        // Allocate GL_RGBA32F bone matrix texture (4 pixels wide x boneCount rows)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, boneTexId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA32F, 4, boneCount, 0,
            GLES30.GL_RGBA, GLES30.GL_FLOAT, null
        )
        val err = GLES30.glGetError()
        gpuSkinningSupported = (err == GLES30.GL_NO_ERROR)
        if (!gpuSkinningSupported) {
            cpuSkinnedVerts = FloatArray(mesh.vertices.size)
            cpuSkinnedBuffer = ByteBuffer.allocateDirect(mesh.vertices.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
        }

        // Upload per-bone colors texture
        val colorBuf = ByteBuffer.allocateDirect(boneCount * 4)
        for (i in 0 until boneCount) {
            val base = i * 4
            val r = (mesh.boneColorsRgba.getOrElse(base) { 0.5f } * 255f).toInt().coerceIn(0, 255).toByte()
            val g = (mesh.boneColorsRgba.getOrElse(base + 1) { 0.8f } * 255f).toInt().coerceIn(0, 255).toByte()
            val b = (mesh.boneColorsRgba.getOrElse(base + 2) { 0.9f } * 255f).toInt().coerceIn(0, 255).toByte()
            colorBuf.put(r); colorBuf.put(g); colorBuf.put(b); colorBuf.put(255.toByte())
        }
        colorBuf.position(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, boneColorTexId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, boneCount, 1, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, colorBuf
        )

        // Bind VAO & upload interleaved VBO + 32-bit EBOs
        GLES30.glBindVertexArray(vao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        val vBuf = mesh.createDirectVertexBuffer()
        val usage = if (gpuSkinningSupported) GLES30.GL_STATIC_DRAW else GLES30.GL_DYNAMIC_DRAW
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, mesh.vertices.size * 4, vBuf, usage)

        val stride = BakedModelMesh.VERTEX_STRIDE_BYTES
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, stride, 3 * 4)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, stride, 6 * 4)
        GLES30.glEnableVertexAttribArray(3)
        GLES30.glVertexAttribPointer(3, 1, GLES30.GL_FLOAT, false, stride, 8 * 4)

        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, triEbo)
        val tBuf = mesh.createDirectTriangleIndexBuffer()
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, mesh.triangleIndexCount * 4, tBuf, GLES30.GL_STATIC_DRAW)

        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, edgeEbo)
        val eBuf = mesh.createDirectEdgeIndexBuffer()
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, mesh.edgeIndexCount * 4, eBuf, GLES30.GL_STATIC_DRAW)

        GLES30.glBindVertexArray(0)

        // Upload skinned 3D locator cross vertices: 6 vertices per locator (X/Y/Z axis ticks)
        // Format: [x, y, z, boneIdx] (4 floats = 16 bytes)
        val locs = mesh.locators
        if (locs.isEmpty()) {
            locatorVertexCount = 0
        } else {
            val tick = (modelRadius * 0.045f).coerceIn(0.45f, 5.5f)
            val lData = FloatArray(locs.size * 6 * 4)
            var p = 0
            for (loc in locs) {
                val b = loc.boneIndex.toFloat()
                // X axis tick
                lData[p++] = loc.x - tick; lData[p++] = loc.y; lData[p++] = loc.z; lData[p++] = b
                lData[p++] = loc.x + tick; lData[p++] = loc.y; lData[p++] = loc.z; lData[p++] = b
                // Y axis tick
                lData[p++] = loc.x; lData[p++] = loc.y - tick; lData[p++] = loc.z; lData[p++] = b
                lData[p++] = loc.x; lData[p++] = loc.y + tick; lData[p++] = loc.z; lData[p++] = b
                // Z axis tick
                lData[p++] = loc.x; lData[p++] = loc.y; lData[p++] = loc.z - tick; lData[p++] = b
                lData[p++] = loc.x; lData[p++] = loc.y; lData[p++] = loc.z + tick; lData[p++] = b
            }
            locatorVertexCount = locs.size * 6
            val lBuf = ByteBuffer.allocateDirect(lData.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(lData); position(0)
            }
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, locatorVbo)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, lData.size * 4, lBuf, GLES30.GL_STATIC_DRAW)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        }

        checkGlError("uploadMeshBuffers")
        reportGlResourceCounts()
        StudioDiagnostics.setDirectBufferBytes(
            (mesh.nativeBytesEstimate) +
                ((boneMatrixDirectBuffer?.capacity() ?: 0) * 4L) +
                ((cpuSkinnedBuffer?.capacity() ?: 0) * 4L)
        )
        pushStatsSnapshot(System.nanoTime())
    }

    private fun applyCpuSkinningToVbo(mesh: BakedModelMesh) {
        val src = mesh.vertices
        val dst = cpuSkinnedVerts ?: FloatArray(src.size).also { cpuSkinnedVerts = it }
        val bBuf = cpuSkinnedBuffer ?: ByteBuffer.allocateDirect(src.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().also { cpuSkinnedBuffer = it }
        val mats = boneMatrices
        val vCount = mesh.vertexCount
        for (i in 0 until vCount) {
            val p = i * BakedModelMesh.FLOATS_PER_VERTEX
            val boneIdx = src[p + 8].toInt().coerceIn(0, mesh.boneCount.coerceAtLeast(1) - 1)
            val m = boneIdx * 16
            val x = src[p]; val y = src[p + 1]; val z = src[p + 2]
            val nx = src[p + 3]; val ny = src[p + 4]; val nz = src[p + 5]
            dst[p] = mats[m] * x + mats[m + 4] * y + mats[m + 8] * z + mats[m + 12]
            dst[p + 1] = mats[m + 1] * x + mats[m + 5] * y + mats[m + 9] * z + mats[m + 13]
            dst[p + 2] = mats[m + 2] * x + mats[m + 6] * y + mats[m + 10] * z + mats[m + 14]
            dst[p + 3] = mats[m] * nx + mats[m + 4] * ny + mats[m + 8] * nz
            dst[p + 4] = mats[m + 1] * nx + mats[m + 5] * ny + mats[m + 9] * nz
            dst[p + 5] = mats[m + 2] * nx + mats[m + 6] * ny + mats[m + 10] * nz
            dst[p + 6] = src[p + 6]
            dst[p + 7] = src[p + 7]
            dst[p + 8] = src[p + 8]
        }
        bBuf.clear()
        bBuf.put(dst, 0, vCount * BakedModelMesh.FLOATS_PER_VERTEX)
        bBuf.position(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, vCount * BakedModelMesh.VERTEX_STRIDE_BYTES, bBuf)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    private fun uploadTextureBitmap(payload: DecodedTexturePayload) {
        val bmp = payload.bitmap
        val mip = useMipmaps
        lastAppliedMipmaps = mip
        try {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, modelTextureId)
            GLES30.glTexParameteri(
                GLES30.GL_TEXTURE_2D,
                GLES30.GL_TEXTURE_MIN_FILTER,
                if (mip) GLES30.GL_NEAREST_MIPMAP_LINEAR else GLES30.GL_NEAREST
            )
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
            if (mip) {
                GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
            }
            hasTexture = true
            uploadedTexWidth = bmp.width
            uploadedTexHeight = bmp.height
            downsampledNotice = if (bmp.width < payload.sourceWidth || bmp.height < payload.sourceHeight) {
                "Downsampled ${payload.sourceWidth}×${payload.sourceHeight} → ${bmp.width}×${bmp.height} for GPU budget"
            } else {
                null
            }
            checkGlError("uploadTextureBitmap")
            reportGlResourceCounts()
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
        pushStatsSnapshot(System.nanoTime())
    }

    private fun uploadDynamicGrid() {
        val (extent, step) = when {
            modelRadius <= 24f -> 16 to 4
            modelRadius <= 72f -> 64 to 16
            modelRadius <= 180f -> 160 to 32
            else -> 288 to 48
        }
        currentGridExtent = extent
        val gridList = ArrayList<Float>((extent / step * 2 + 1) * 12)
        for (i in -extent..extent step step) {
            val f = i.toFloat()
            val ef = extent.toFloat()
            gridList += f; gridList += 0f; gridList += -ef
            gridList += f; gridList += 0f; gridList += ef
            gridList += -ef; gridList += 0f; gridList += f
            gridList += ef; gridList += 0f; gridList += f
        }
        val gArr = gridList.toFloatArray()
        gridVertexCount = gArr.size / 3
        val gBuf = ByteBuffer.allocateDirect(gArr.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(gArr); position(0)
        }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, gridVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, gArr.size * 4, gBuf, GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    private fun uploadStaticHelpers() {
        uploadDynamicGrid()

        // Steve scale reference wireframe (1.8m / 32px tall)
        val boxes = arrayOf(
            floatArrayOf(-4f, 24f, -4f, 4f, 32f, 4f),   // Head
            floatArrayOf(-4f, 12f, -2f, 4f, 24f, 2f),   // Body
            floatArrayOf(4f, 12f, -2f, 8f, 24f, 2f),    // Left arm
            floatArrayOf(-8f, 12f, -2f, -4f, 24f, 2f),  // Right arm
            floatArrayOf(0f, 0f, -2f, 4f, 12f, 2f),     // Left leg
            floatArrayOf(-4f, 0f, -2f, 0f, 12f, 2f)     // Right leg
        )
        val sArr = FloatArray(boxes.size * 24 * 3)
        var p = 0
        for (b in boxes) {
            val x0 = b[0]; val y0 = b[1]; val z0 = b[2]
            val x1 = b[3]; val y1 = b[4]; val z1 = b[5]
            val pts = floatArrayOf(
                x0, y0, z0, x1, y0, z0, x1, y0, z0, x1, y0, z1, x1, y0, z1, x0, y0, z1, x0, y0, z1, x0, y0, z0,
                x0, y1, z0, x1, y1, z0, x1, y1, z0, x1, y1, z1, x1, y1, z1, x0, y1, z1, x0, y1, z1, x0, y1, z0,
                x0, y0, z0, x0, y1, z0, x1, y0, z0, x1, y1, z0, x1, y0, z1, x1, y1, z1, x0, y0, z1, x0, y1, z1
            )
            System.arraycopy(pts, 0, sArr, p, pts.size)
            p += pts.size
        }
        steveVertexCount = sArr.size / 3
        val sBuf = ByteBuffer.allocateDirect(sArr.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(sArr); position(0)
        }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, steveVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, sArr.size * 4, sBuf, GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    private fun drawStaticLines(bufId: Int, vertCount: Int, r: Float, g: Float, b: Float, a: Float) {
        GLES30.glUseProgram(lineProgram)
        GLES30.glUniformMatrix4fv(uLineVpLoc, 1, false, vpMatrix, 0)
        GLES30.glUniform1i(uLineUseSkinLoc, 0)
        GLES30.glUniform1i(uLineSelectedBoneLoc, -999)
        GLES30.glUniform4f(uLineColorLoc, r, g, b, a)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, bufId)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, 0)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glDisableVertexAttribArray(2)
        GLES30.glDisableVertexAttribArray(3)
        GLES30.glVertexAttrib1f(3, 0f)
        GLES30.glDrawArrays(GLES30.GL_LINES, 0, vertCount)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    private fun drawSkinnedLocators(useGpuSkin: Boolean) {
        GLES30.glUseProgram(lineProgram)
        GLES30.glUniformMatrix4fv(uLineVpLoc, 1, false, vpMatrix, 0)
        GLES30.glUniform1i(uLineUseSkinLoc, if (useGpuSkin) 1 else 0)
        GLES30.glUniform1i(uLineSelectedBoneLoc, selectedBoneIndex)
        GLES30.glUniform4f(uLineColorLoc, 1.0f, 0.85f, 0.15f, 1.0f)
        GLES30.glUniform4f(uLineHighlightColorLoc, 0.18f, 0.95f, 0.65f, 1.0f)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, boneTexId)
        GLES30.glUniform1i(uLineBoneTexLoc, 1)

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, locatorVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 16, 0)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glDisableVertexAttribArray(2)
        GLES30.glEnableVertexAttribArray(3)
        GLES30.glVertexAttribPointer(3, 1, GLES30.GL_FLOAT, false, 16, 12)
        GLES30.glDrawArrays(GLES30.GL_LINES, 0, locatorVertexCount)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    fun releaseGlResources() {
        val texArr = intArrayOf(modelTextureId, boneTexId, boneColorTexId).filter { it != 0 }.toIntArray()
        if (texArr.isNotEmpty()) GLES30.glDeleteTextures(texArr.size, texArr, 0)
        modelTextureId = 0; boneTexId = 0; boneColorTexId = 0

        if (vao != 0) {
            GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
            vao = 0
        }
        val bufArr = intArrayOf(vbo, triEbo, edgeEbo, gridVbo, steveVbo, locatorVbo).filter { it != 0 }.toIntArray()
        if (bufArr.isNotEmpty()) GLES30.glDeleteBuffers(bufArr.size, bufArr, 0)
        vbo = 0; triEbo = 0; edgeEbo = 0; gridVbo = 0; steveVbo = 0; locatorVbo = 0

        if (modelProgram != 0) { GLES30.glDeleteProgram(modelProgram); modelProgram = 0 }
        if (lineProgram != 0) { GLES30.glDeleteProgram(lineProgram); lineProgram = 0 }
        boneMatrixDirectBuffer = null
        cpuSkinnedBuffer = null
        cpuSkinnedVerts = null
        reportGlResourceCounts()
        StudioDiagnostics.setDirectBufferBytes(0L)
    }

    private fun reportGlResourceCounts() {
        val vbos = listOf(vbo, gridVbo, steveVbo, locatorVbo).count { it != 0 }
        val ebos = listOf(triEbo, edgeEbo).count { it != 0 }
        val textures = listOf(modelTextureId, boneTexId, boneColorTexId).count { it != 0 }
        val vaos = if (vao != 0) 1 else 0
        StudioDiagnostics.setGlHandles(vbos = vbos, ebos = ebos, textures = textures, vaos = vaos)
    }

    private fun captureFrameBitmap(): Bitmap {
        val size = viewportW * viewportH
        val buf = ByteBuffer.allocateDirect(size * 4).order(ByteOrder.nativeOrder())
        GLES30.glReadPixels(0, 0, viewportW, viewportH, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        val raw = IntArray(size)
        buf.asIntBuffer().get(raw)
        val flipped = IntArray(size)
        for (y in 0 until viewportH) {
            for (x in 0 until viewportW) {
                val rgba = raw[y * viewportW + x]
                val abgr = (rgba and -0xff0100) or ((rgba shl 16) and 0x00ff0000) or ((rgba ushr 16) and 0x000000ff)
                flipped[(viewportH - 1 - y) * viewportW + x] = abgr
            }
        }
        return Bitmap.createBitmap(flipped, viewportW, viewportH, Bitmap.Config.ARGB_8888)
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            glInitError = "Shader compile error: $log"
            GLES30.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    private fun linkProgram(vs: Int, fs: Int): Int {
        if (vs == 0 || fs == 0) return 0
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        val status = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(prog)
            glInitError = "Shader link error: $log"
            GLES30.glDeleteProgram(prog)
            return 0
        }
        return prog
    }

    private fun checkGlError(tag: String) {
        if (!BuildConfig.DEBUG) return
        var err = GLES30.glGetError()
        if (err != GLES30.GL_NO_ERROR) {
            val msg = "OpenGL error 0x${err.toString(16)} at $tag"
            onGlError(msg)
            while (err != GLES30.GL_NO_ERROR) {
                err = GLES30.glGetError()
            }
        }
    }

    companion object {
        private const val VERTEX_SHADER_ES3 = """#version 300 es
            layout(location = 0) in vec3 aPosition;
            layout(location = 1) in vec3 aNormal;
            layout(location = 2) in vec2 aTexCoord;
            layout(location = 3) in float aBoneIndex;

            uniform mat4 uViewProj;
            uniform sampler2D uBoneTex;
            uniform int uUseGpuSkinning;

            out vec3 vNormal;
            out vec2 vTexCoord;
            out float vBoneIndex;

            mat4 fetchBoneMatrix(int idx) {
                vec4 c0 = texelFetch(uBoneTex, ivec2(0, idx), 0);
                vec4 c1 = texelFetch(uBoneTex, ivec2(1, idx), 0);
                vec4 c2 = texelFetch(uBoneTex, ivec2(2, idx), 0);
                vec4 c3 = texelFetch(uBoneTex, ivec2(3, idx), 0);
                return mat4(c0, c1, c2, c3);
            }

            void main() {
                int bIdx = max(0, int(aBoneIndex + 0.5));
                vec4 worldPos;
                vec3 worldNormal;
                if (uUseGpuSkinning == 1) {
                    mat4 m = fetchBoneMatrix(bIdx);
                    worldPos = m * vec4(aPosition, 1.0);
                    worldNormal = mat3(m) * aNormal;
                } else {
                    worldPos = vec4(aPosition, 1.0);
                    worldNormal = aNormal;
                }
                gl_Position = uViewProj * worldPos;
                vNormal = worldNormal;
                vTexCoord = aTexCoord;
                vBoneIndex = aBoneIndex;
            }
        """

        private const val FRAGMENT_SHADER_ES3 = """#version 300 es
            precision highp float;

            in vec3 vNormal;
            in vec2 vTexCoord;
            in float vBoneIndex;

            uniform int uDisplayMode;
            uniform int uHasTexture;
            uniform sampler2D uTexture;
            uniform sampler2D uBoneColorTex;
            uniform int uSelectedBone;
            uniform int uAlphaCutout;
            uniform vec2 uTexSize;

            out vec4 fragColor;

            float computeLight(vec3 n) {
                vec3 keyDir = normalize(vec3(0.45, 0.85, 0.55));
                vec3 fillDir = normalize(vec3(-0.55, 0.30, -0.65));
                float key = max(dot(n, keyDir), 0.0) * 0.52;
                float fill = max(dot(n, fillDir), 0.0) * 0.22;
                float hemi = (n.y * 0.5 + 0.5) * 0.22;
                return clamp(0.40 + key + fill + hemi, 0.36, 1.05);
            }

            vec3 uvCheckerColor(vec2 uv, vec2 texSize) {
                vec2 px = uv * max(texSize, vec2(16.0));
                float cx = floor(px.x / 4.0);
                float cy = floor(px.y / 4.0);
                float checker = mod(cx + cy, 2.0);
                vec3 a = vec3(clamp(uv.x, 0.15, 0.95), clamp(uv.y, 0.15, 0.95), 0.85);
                vec3 b = a * 0.62;
                return mix(b, a, checker);
            }

            void main() {
                vec3 n = length(vNormal) > 0.0001 ? normalize(vNormal) : vec3(0.0, 1.0, 0.0);
                float light = computeLight(n);
                int bIdx = max(0, int(vBoneIndex + 0.5));
                vec4 boneCol = texelFetch(uBoneColorTex, ivec2(bIdx, 0), 0);

                vec4 baseColor;
                if (uDisplayMode == 0) {
                    // TEXTURED
                    if (uHasTexture == 1) {
                        vec4 tex = texture(uTexture, vTexCoord);
                        if (uAlphaCutout == 1 && tex.a < 0.05) {
                            discard;
                        }
                        baseColor = vec4(tex.rgb * light, tex.a);
                    } else {
                        // Graceful UV-checker + bone tint fallback when no texture is bound
                        vec3 chk = uvCheckerColor(vTexCoord, uTexSize);
                        vec3 mixed = mix(chk, boneCol.rgb, 0.28);
                        baseColor = vec4(mixed * light, 1.0);
                    }
                } else if (uDisplayMode == 1) {
                    // SOLID studio clay
                    vec3 clay = mix(vec3(0.76, 0.81, 0.86), boneCol.rgb, 0.12);
                    baseColor = vec4(clay * light, 1.0);
                } else if (uDisplayMode == 2) {
                    // PER_BONE
                    baseColor = vec4(boneCol.rgb * light, 1.0);
                } else if (uDisplayMode == 3) {
                    // UV_CHECKER
                    baseColor = vec4(uvCheckerColor(vTexCoord, uTexSize) * light, 1.0);
                } else {
                    // NORMALS (4)
                    vec3 nc = n * 0.5 + 0.5;
                    baseColor = vec4(nc, 1.0);
                }

                if (bIdx == uSelectedBone) {
                    baseColor.rgb = mix(baseColor.rgb, vec3(0.18, 0.95, 0.65), 0.30);
                }
                fragColor = baseColor;
            }
        """

        private const val LINE_VERTEX_SHADER_ES3 = """#version 300 es
            layout(location = 0) in vec3 aPosition;
            layout(location = 3) in float aBoneIndex;

            uniform mat4 uViewProj;
            uniform sampler2D uBoneTex;
            uniform int uUseGpuSkinning;

            out float vBoneIndex;

            void main() {
                int bIdx = max(0, int(aBoneIndex + 0.5));
                vec4 worldPos;
                if (uUseGpuSkinning == 1) {
                    vec4 c0 = texelFetch(uBoneTex, ivec2(0, bIdx), 0);
                    vec4 c1 = texelFetch(uBoneTex, ivec2(1, bIdx), 0);
                    vec4 c2 = texelFetch(uBoneTex, ivec2(2, bIdx), 0);
                    vec4 c3 = texelFetch(uBoneTex, ivec2(3, bIdx), 0);
                    worldPos = mat4(c0, c1, c2, c3) * vec4(aPosition, 1.0);
                } else {
                    worldPos = vec4(aPosition, 1.0);
                }
                gl_Position = uViewProj * worldPos;
                vBoneIndex = aBoneIndex;
            }
        """

        private const val LINE_FRAGMENT_SHADER_ES3 = """#version 300 es
            precision mediump float;
            in float vBoneIndex;
            uniform vec4 uColor;
            uniform vec4 uHighlightColor;
            uniform int uSelectedBone;
            out vec4 fragColor;
            void main() {
                int bIdx = max(0, int(vBoneIndex + 0.5));
                fragColor = (bIdx == uSelectedBone) ? uHighlightColor : uColor;
            }
        """
    }
}
