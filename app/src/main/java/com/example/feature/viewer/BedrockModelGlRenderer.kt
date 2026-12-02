package com.example.feature.viewer

import android.graphics.Bitmap
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import com.example.core.model.ModelAnimation
import com.example.core.model.ModelBone
import com.example.core.model.ModelCube
import com.example.core.model.ModelGeometry
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.sin

class BedrockModelGlRenderer : GLSurfaceView.Renderer {

    @Volatile var geometry: ModelGeometry? = null
    @Volatile var selectedBoneName: String? = null
    @Volatile var wireframeMode: Boolean = false
    @Volatile var showGrid: Boolean = true
    @Volatile var showSteveReference: Boolean = false
    @Volatile var yawDeg: Float = 35f
    @Volatile var pitchDeg: Float = 22f
    @Volatile var distance: Float = 38f
    @Volatile var panX: Float = 0f
    @Volatile var panY: Float = -10f
    @Volatile var activeAnimation: ModelAnimation? = null
    @Volatile var animationTimeSec: Float = 0f

    @Volatile private var pendingTextureBitmap: Bitmap? = null
    @Volatile var pendingScreenshotCallback: ((Bitmap) -> Unit)? = null

    private var program = 0
    private var uMvpLoc = 0
    private var uColorLoc = 0
    private var uUseTexLoc = 0
    private var uTexLoc = 0
    private var aPosLoc = 0
    private var aUvLoc = 0
    private var textureId = 0
    private var hasTexture = false

    private val projMatrix = FloatArray(16)
    private val viewMatrix = FloatArray(16)
    private val vpMatrix = FloatArray(16)
    private var viewportW = 1
    private var viewportH = 1

    fun setTextureBitmap(bmp: Bitmap?) {
        pendingTextureBitmap = bmp
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.043f, 0.063f, 0.078f, 1f)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        val vs = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        program = GLES20.glCreateProgram().also {
            GLES20.glAttachShader(it, vs)
            GLES20.glAttachShader(it, fs)
            GLES20.glLinkProgram(it)
        }
        aPosLoc = GLES20.glGetAttribLocation(program, "aPosition")
        aUvLoc = GLES20.glGetAttribLocation(program, "aTexCoord")
        uMvpLoc = GLES20.glGetUniformLocation(program, "uMVPMatrix")
        uColorLoc = GLES20.glGetUniformLocation(program, "uColor")
        uUseTexLoc = GLES20.glGetUniformLocation(program, "uUseTexture")
        uTexLoc = GLES20.glGetUniformLocation(program, "uTexture")

        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        textureId = ids[0]
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewportW = width.coerceAtLeast(1)
        viewportH = height.coerceAtLeast(1)
        GLES20.glViewport(0, 0, viewportW, viewportH)
        val ratio = viewportW.toFloat() / viewportH.toFloat()
        Matrix.perspectiveM(projMatrix, 0, 45f, ratio, 0.5f, 400f)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        GLES20.glUseProgram(program)

        pendingTextureBitmap?.let { bmp ->
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            hasTexture = true
            pendingTextureBitmap = null
        }

        val radYaw = Math.toRadians(yawDeg.toDouble())
        val radPitch = Math.toRadians(pitchDeg.toDouble())
        val eyeX = (distance * cos(radPitch) * sin(radYaw)).toFloat() - panX
        val eyeY = (distance * sin(radPitch)).toFloat() - panY
        val eyeZ = (distance * cos(radPitch) * cos(radYaw)).toFloat()
        Matrix.setLookAtM(viewMatrix, 0, eyeX, eyeY, eyeZ, -panX, -panY, 0f, 0f, 1f, 0f)
        Matrix.multiplyMM(vpMatrix, 0, projMatrix, 0, viewMatrix, 0)

        if (showGrid) drawGrid()
        if (showSteveReference) drawSteveGhost()

        val geo = geometry
        if (geo != null) {
            val boneMap = geo.bones.associateBy { it.name }
            geo.bones.forEach { bone ->
                val boneMatrix = computeBoneMatrix(bone, boneMap)
                val mvp = FloatArray(16)
                Matrix.multiplyMM(mvp, 0, vpMatrix, 0, boneMatrix, 0)
                val isSelected = bone.name == selectedBoneName
                bone.cubes.forEach { cube ->
                    drawCube(mvp, cube, geo.textureWidth, geo.textureHeight, isSelected)
                }
            }
        }

        pendingScreenshotCallback?.let { cb ->
            pendingScreenshotCallback = null
            cb(captureFrameBitmap())
        }
    }

    private fun computeBoneMatrix(bone: ModelBone, boneMap: Map<String, ModelBone>): FloatArray {
        val m = FloatArray(16)
        Matrix.setIdentityM(m, 0)
        val parentName = bone.parent
        val parentMat = if (parentName != null && boneMap.containsKey(parentName)) {
            computeBoneMatrix(boneMap.getValue(parentName), boneMap)
        } else null

        val px = bone.pivot.getOrElse(0) { 0f }
        val py = bone.pivot.getOrElse(1) { 0f }
        val pz = bone.pivot.getOrElse(2) { 0f }

        val animChannel = activeAnimation?.bones?.get(bone.name)
        val animRot = sampleKeyframe(animChannel?.rotationKeyframes, animationTimeSec)
        val animPos = sampleKeyframe(animChannel?.positionKeyframes, animationTimeSec)

        val rx = bone.rotation.getOrElse(0) { 0f } + (animRot?.getOrElse(0) { 0f } ?: 0f)
        val ry = bone.rotation.getOrElse(1) { 0f } + (animRot?.getOrElse(1) { 0f } ?: 0f)
        val rz = bone.rotation.getOrElse(2) { 0f } + (animRot?.getOrElse(2) { 0f } ?: 0f)

        val tx = animPos?.getOrElse(0) { 0f } ?: 0f
        val ty = animPos?.getOrElse(1) { 0f } ?: 0f
        val tz = animPos?.getOrElse(2) { 0f } ?: 0f

        Matrix.translateM(m, 0, px + tx, py + ty, pz + tz)
        Matrix.rotateM(m, 0, rz, 0f, 0f, 1f)
        Matrix.rotateM(m, 0, ry, 0f, 1f, 0f)
        Matrix.rotateM(m, 0, rx, 1f, 0f, 0f)
        Matrix.translateM(m, 0, -px, -py, -pz)

        return if (parentMat != null) {
            val out = FloatArray(16)
            Matrix.multiplyMM(out, 0, parentMat, 0, m, 0)
            out
        } else m
    }

    private fun sampleKeyframe(frames: Map<Float, List<Float>>?, time: Float): List<Float>? {
        if (frames.isNullOrEmpty()) return null
        val sorted = frames.entries.sortedBy { it.key }
        if (time <= sorted.first().key) return sorted.first().value
        if (time >= sorted.last().key) return sorted.last().value
        for (i in 0 until sorted.lastIndex) {
            val a = sorted[i]
            val b = sorted[i + 1]
            if (time in a.key..b.key) {
                val frac = (time - a.key) / (b.key - a.key).coerceAtLeast(0.0001f)
                return listOf(
                    a.value[0] + (b.value[0] - a.value[0]) * frac,
                    a.value[1] + (b.value[1] - a.value[1]) * frac,
                    a.value[2] + (b.value[2] - a.value[2]) * frac
                )
            }
        }
        return null
    }

    private fun drawCube(mvp: FloatArray, cube: ModelCube, texW: Int, texH: Int, isSelected: Boolean) {
        val ox = cube.origin.getOrElse(0) { 0f } - cube.inflate
        val oy = cube.origin.getOrElse(1) { 0f } - cube.inflate
        val oz = cube.origin.getOrElse(2) { 0f } - cube.inflate
        val sx = cube.size.getOrElse(0) { 1f } + cube.inflate * 2f
        val sy = cube.size.getOrElse(1) { 1f } + cube.inflate * 2f
        val sz = cube.size.getOrElse(2) { 1f } + cube.inflate * 2f
        val x2 = ox + sx
        val y2 = oy + sy
        val z2 = oz + sz

        val verts = floatArrayOf(
            // Front
            ox, oy, z2,  x2, oy, z2,  x2, y2, z2,  ox, oy, z2,  x2, y2, z2,  ox, y2, z2,
            // Back
            x2, oy, oz,  ox, oy, oz,  ox, y2, oz,  x2, oy, oz,  ox, y2, oz,  x2, y2, oz,
            // Top
            ox, y2, z2,  x2, y2, z2,  x2, y2, oz,  ox, y2, z2,  x2, y2, oz,  ox, y2, oz,
            // Bottom
            ox, oy, oz,  x2, oy, oz,  x2, oy, z2,  ox, oy, oz,  x2, oy, z2,  ox, oy, z2,
            // Right
            x2, oy, z2,  x2, oy, oz,  x2, y2, oz,  x2, oy, z2,  x2, y2, oz,  x2, y2, z2,
            // Left
            ox, oy, oz,  ox, oy, z2,  ox, y2, z2,  ox, oy, oz,  ox, y2, z2,  ox, y2, oz
        )

        val u0 = (cube.uv.getOrElse(0) { 0f }) / texW.coerceAtLeast(1)
        val v0 = (cube.uv.getOrElse(1) { 0f }) / texH.coerceAtLeast(1)
        val u1 = ((cube.uv.getOrElse(0) { 0f }) + sx) / texW.coerceAtLeast(1)
        val v1 = ((cube.uv.getOrElse(1) { 0f }) + sy) / texH.coerceAtLeast(1)
        val uvs = FloatArray(36 * 2) { idx ->
            when (idx % 12) {
                0, 6 -> u0; 1, 3, 7 -> v1
                2, 4, 8 -> u1; 5, 9, 11 -> v0
                else -> u0
            }
        }

        val vBuf = toFloatBuffer(verts)
        val uvBuf = toFloatBuffer(uvs)

        GLES20.glUniformMatrix4fv(uMvpLoc, 1, false, mvp, 0)
        GLES20.glEnableVertexAttribArray(aPosLoc)
        GLES20.glVertexAttribPointer(aPosLoc, 3, GLES20.GL_FLOAT, false, 0, vBuf)
        GLES20.glEnableVertexAttribArray(aUvLoc)
        GLES20.glVertexAttribPointer(aUvLoc, 2, GLES20.GL_FLOAT, false, 0, uvBuf)

        if (!wireframeMode) {
            GLES20.glUniform1i(uUseTexLoc, if (hasTexture) 1 else 0)
            if (hasTexture) {
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
                GLES20.glUniform1i(uTexLoc, 0)
            }
            if (isSelected) {
                GLES20.glUniform4f(uColorLoc, 0.18f, 0.90f, 0.62f, 0.85f)
            } else {
                GLES20.glUniform4f(uColorLoc, 0.25f, 0.72f, 0.95f, 0.88f)
            }
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 36)
        }

        // Outline edges
        GLES20.glUniform1i(uUseTexLoc, 0)
        if (isSelected) {
            GLES20.glUniform4f(uColorLoc, 0.18f, 0.95f, 0.65f, 1f)
        } else {
            GLES20.glUniform4f(uColorLoc, 0.65f, 0.88f, 1f, if (wireframeMode) 0.95f else 0.45f)
        }
        val edges = floatArrayOf(
            ox, oy, oz, x2, oy, oz, x2, oy, oz, x2, oy, z2, x2, oy, z2, ox, oy, z2, ox, oy, z2, ox, oy, oz,
            ox, y2, oz, x2, y2, oz, x2, y2, oz, x2, y2, z2, x2, y2, z2, ox, y2, z2, ox, y2, z2, ox, y2, oz,
            ox, oy, oz, ox, y2, oz, x2, oy, oz, x2, y2, oz, x2, oy, z2, x2, y2, z2, ox, oy, z2, ox, y2, z2
        )
        val eBuf = toFloatBuffer(edges)
        GLES20.glVertexAttribPointer(aPosLoc, 3, GLES20.GL_FLOAT, false, 0, eBuf)
        GLES20.glDrawArrays(GLES20.GL_LINES, 0, 24)
    }

    private fun drawGrid() {
        val lines = mutableListOf<Float>()
        for (i in -16..16 step 4) {
            lines.addAll(listOf(i.toFloat(), 0f, -16f, i.toFloat(), 0f, 16f))
            lines.addAll(listOf(-16f, 0f, i.toFloat(), 16f, 0f, i.toFloat()))
        }
        val buf = toFloatBuffer(lines.toFloatArray())
        GLES20.glUniformMatrix4fv(uMvpLoc, 1, false, vpMatrix, 0)
        GLES20.glUniform1i(uUseTexLoc, 0)
        GLES20.glUniform4f(uColorLoc, 0.16f, 0.25f, 0.33f, 0.8f)
        GLES20.glEnableVertexAttribArray(aPosLoc)
        GLES20.glVertexAttribPointer(aPosLoc, 3, GLES20.GL_FLOAT, false, 0, buf)
        GLES20.glDrawArrays(GLES20.GL_LINES, 0, lines.size / 3)
    }

    private fun drawSteveGhost() {
        val steveCubes = listOf(
            ModelCube("steve_head", listOf(-4f, 24f, -4f), listOf(8f, 8f, 8f)),
            ModelCube("steve_body", listOf(-4f, 12f, -2f), listOf(8f, 12f, 4f)),
            ModelCube("steve_larm", listOf(4f, 12f, -2f), listOf(4f, 12f, 4f)),
            ModelCube("steve_rarm", listOf(-8f, 12f, -2f), listOf(4f, 12f, 4f)),
            ModelCube("steve_lleg", listOf(0f, 0f, -2f), listOf(4f, 12f, 4f)),
            ModelCube("steve_rleg", listOf(-4f, 0f, -2f), listOf(4f, 12f, 4f))
        )
        steveCubes.forEach { c ->
            val ox = c.origin[0]; val oy = c.origin[1]; val oz = c.origin[2]
            val x2 = ox + c.size[0]; val y2 = oy + c.size[1]; val z2 = oz + c.size[2]
            val edges = floatArrayOf(
                ox, oy, oz, x2, oy, oz, x2, oy, oz, x2, oy, z2, x2, oy, z2, ox, oy, z2, ox, oy, z2, ox, oy, oz,
                ox, y2, oz, x2, y2, oz, x2, y2, oz, x2, y2, z2, x2, y2, z2, ox, y2, z2, ox, y2, z2, ox, y2, oz,
                ox, oy, oz, ox, y2, oz, x2, oy, oz, x2, y2, oz, x2, oy, z2, x2, y2, z2, ox, oy, z2, ox, y2, z2
            )
            GLES20.glUniformMatrix4fv(uMvpLoc, 1, false, vpMatrix, 0)
            GLES20.glUniform1i(uUseTexLoc, 0)
            GLES20.glUniform4f(uColorLoc, 0.98f, 0.75f, 0.14f, 0.55f)
            GLES20.glEnableVertexAttribArray(aPosLoc)
            GLES20.glVertexAttribPointer(aPosLoc, 3, GLES20.GL_FLOAT, false, 0, toFloatBuffer(edges))
            GLES20.glDrawArrays(GLES20.GL_LINES, 0, 24)
        }
    }

    private fun captureFrameBitmap(): Bitmap {
        val size = viewportW * viewportH
        val buf = ByteBuffer.allocateDirect(size * 4).order(ByteOrder.nativeOrder())
        GLES20.glReadPixels(0, 0, viewportW, viewportH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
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

    private fun toFloatBuffer(arr: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(arr.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(arr)
            position(0)
        }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        return shader
    }

    companion object {
        private const val VERTEX_SHADER = """
            uniform mat4 uMVPMatrix;
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = uMVPMatrix * aPosition;
                vTexCoord = aTexCoord;
            }
        """

        private const val FRAGMENT_SHADER = """
            precision mediump float;
            uniform vec4 uColor;
            uniform int uUseTexture;
            uniform sampler2D uTexture;
            varying vec2 vTexCoord;
            void main() {
                if (uUseTexture == 1) {
                    vec4 tex = texture2D(uTexture, vTexCoord);
                    gl_FragColor = tex.a > 0.05 ? tex : uColor;
                } else {
                    gl_FragColor = uColor;
                }
            }
        """
    }
}
