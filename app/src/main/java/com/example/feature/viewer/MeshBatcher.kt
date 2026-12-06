package com.example.feature.viewer

import com.example.core.model.ModelAnimation
import com.example.core.model.ModelFaceDirection
import com.example.core.model.ModelUvFace
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Compact primitive GPU-ready mesh built in O(cubes) without retaining millions of heap objects.
 *
 * Vertex layout (STRIDE = 9 floats = 36 bytes):
 *   [x, y, z, nx, ny, nz, u, v, boneIndex]
 *
 * Indices use 32-bit unsigned ints ([IntBuffer]) so models with 25,000+ cubes (600,000+ vertices)
 * batch into ONE single OpenGL ES 3.0 `glDrawElements` call with zero 16-bit overflow.
 */
data class BakedLocatorMeta(
    val boneName: String,
    val boneIndex: Int,
    val name: String,
    val x: Float,
    val y: Float,
    val z: Float
)

data class BakedModelMesh(
    val identifier: String,
    val formatVersion: String,
    val textureWidth: Int,
    val textureHeight: Int,
    val visibleBoundsWidth: Float,
    val visibleBoundsHeight: Float,
    val vertexCount: Int,
    val triangleIndexCount: Int,
    val edgeIndexCount: Int,
    val cubeCount: Int,
    val vertices: FloatArray,
    val triangleIndices: IntArray,
    val edgeIndices: IntArray,
    val bones: List<BakedBoneMeta>,
    val boneColorsRgba: FloatArray,
    val boundingMin: FloatArray,
    val boundingMax: FloatArray,
    val warnings: List<String> = emptyList(),
    val parseBakeMs: Long = 0L,
    val isSimplified: Boolean = false,
    val polyCount: Int = 0,
    val locators: List<BakedLocatorMeta> = emptyList(),
    val diagnosticsNote: String = ""
) {
    val boneCount: Int get() = bones.size
    val primitiveCount: Int get() = cubeCount + polyCount
    val nativeBytesEstimate: Long
        get() = (vertices.size.toLong() * 4L) + (triangleIndices.size.toLong() * 4L) + (edgeIndices.size.toLong() * 4L)

    fun createDirectVertexBuffer(): FloatBuffer =
        ByteBuffer.allocateDirect(vertices.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(vertices)
            position(0)
        }

    fun createDirectTriangleIndexBuffer(): IntBuffer =
        ByteBuffer.allocateDirect(triangleIndices.size * 4).order(ByteOrder.nativeOrder()).asIntBuffer().apply {
            put(triangleIndices)
            position(0)
        }

    fun createDirectEdgeIndexBuffer(): IntBuffer =
        ByteBuffer.allocateDirect(edgeIndices.size * 4).order(ByteOrder.nativeOrder()).asIntBuffer().apply {
            put(edgeIndices)
            position(0)
        }

    /**
     * Computes world transform matrices for all bones in [outMatrices] (`boneCount * 16` floats)
     * cleanly in topological/name order without allocating temporary matrices per bone per frame.
     */
    fun computeBoneWorldMatrices(
        animation: ModelAnimation?,
        animTimeSec: Float,
        molangContext: MolangContext,
        hiddenBoneMask: BooleanArray?,
        outMatrices: FloatArray,
        scratchLocal: FloatArray = FloatArray(16),
        scratchRot: FloatArray = FloatArray(3),
        scratchPos: FloatArray = FloatArray(3),
        scratchScale: FloatArray = FloatArray(3),
        visited: IntArray = IntArray(bones.size),
        previousAnimation: ModelAnimation? = null,
        previousTimeSec: Float = 0f,
        blendWeight: Float = 1f
    ) {
        for (i in bones.indices) visited[i] = 0
        for (i in bones.indices) {
            if (visited[i] == 0) {
                resolveBone(
                    i, animation, animTimeSec, molangContext, hiddenBoneMask, outMatrices,
                    scratchLocal, scratchRot, scratchPos, scratchScale, visited,
                    previousAnimation, previousTimeSec, blendWeight
                )
            }
        }
    }

    private fun resolveBone(
        idx: Int,
        animation: ModelAnimation?,
        animTimeSec: Float,
        molangContext: MolangContext,
        hiddenBoneMask: BooleanArray?,
        outMatrices: FloatArray,
        scratchLocal: FloatArray,
        scratchRot: FloatArray,
        scratchPos: FloatArray,
        scratchScale: FloatArray,
        visited: IntArray,
        previousAnimation: ModelAnimation?,
        previousTimeSec: Float,
        blendWeight: Float
    ) {
        if (visited[idx] == 2) return
        if (visited[idx] == 1) {
            // Cycle guard
            setIdentity(outMatrices, idx * 16)
            visited[idx] = 2
            return
        }
        visited[idx] = 1
        val bone = bones[idx]
        val parentIdx = bone.parentIndex
        if (parentIdx in bones.indices && visited[parentIdx] != 2) {
            resolveBone(
                parentIdx, animation, animTimeSec, molangContext, hiddenBoneMask, outMatrices,
                scratchLocal, scratchRot, scratchPos, scratchScale, visited,
                previousAnimation, previousTimeSec, blendWeight
            )
        }

        val off = idx * 16
        val hidden = bone.neverRender || (hiddenBoneMask != null && idx < hiddenBoneMask.size && hiddenBoneMask[idx])
        if (hidden) {
            // Collapse hidden bone scale to 0 so a single batched draw call skips its triangles cleanly
            for (k in 0..15) outMatrices[off + k] = 0f
            visited[idx] = 2
            return
        }

        val ch = animation?.findBoneChannel(bone.name)
        scratchRot[0] = 0f; scratchRot[1] = 0f; scratchRot[2] = 0f
        scratchPos[0] = 0f; scratchPos[1] = 0f; scratchPos[2] = 0f
        scratchScale[0] = 1f; scratchScale[1] = 1f; scratchScale[2] = 1f

        val hasRot = MolangEvaluator.sampleChannel(ch, MolangEvaluator.ChannelKind.ROTATION, animTimeSec, molangContext, scratchRot)
        val hasPos = MolangEvaluator.sampleChannel(ch, MolangEvaluator.ChannelKind.POSITION, animTimeSec, molangContext, scratchPos)
        val hasScale = MolangEvaluator.sampleChannel(ch, MolangEvaluator.ChannelKind.SCALE, animTimeSec, molangContext, scratchScale)

        var rxDelta = if (hasRot) scratchRot[0] else 0f
        var ryDelta = if (hasRot) scratchRot[1] else 0f
        var rzDelta = if (hasRot) scratchRot[2] else 0f
        var tx = if (hasPos) scratchPos[0] else 0f
        var ty = if (hasPos) scratchPos[1] else 0f
        var tz = if (hasPos) scratchPos[2] else 0f
        var sx = if (hasScale) scratchScale[0] else 1f
        var sy = if (hasScale) scratchScale[1] else 1f
        var sz = if (hasScale) scratchScale[2] else 1f

        val w = blendWeight.coerceIn(0f, 1f)
        if (previousAnimation != null && w < 0.999f && !(animation?.overridePreviousAnimation == true)) {
            val prevCh = previousAnimation.findBoneChannel(bone.name)
            if (prevCh != null) {
                val pRot = FloatArray(3)
                val pPos = FloatArray(3)
                val pScale = floatArrayOf(1f, 1f, 1f)
                val pHasRot = MolangEvaluator.sampleChannel(prevCh, MolangEvaluator.ChannelKind.ROTATION, previousTimeSec, molangContext, pRot)
                val pHasPos = MolangEvaluator.sampleChannel(prevCh, MolangEvaluator.ChannelKind.POSITION, previousTimeSec, molangContext, pPos)
                val pHasScale = MolangEvaluator.sampleChannel(prevCh, MolangEvaluator.ChannelKind.SCALE, previousTimeSec, molangContext, pScale)
                val prx = if (pHasRot) pRot[0] else 0f
                val pry = if (pHasRot) pRot[1] else 0f
                val prz = if (pHasRot) pRot[2] else 0f
                rxDelta = prx + (rxDelta - prx) * w
                ryDelta = pry + (ryDelta - pry) * w
                rzDelta = prz + (rzDelta - prz) * w

                val ptx = if (pHasPos) pPos[0] else 0f
                val pty = if (pHasPos) pPos[1] else 0f
                val ptz = if (pHasPos) pPos[2] else 0f
                tx = ptx + (tx - ptx) * w
                ty = pty + (ty - pty) * w
                tz = ptz + (tz - ptz) * w

                val psx = if (pHasScale) pScale[0] else 1f
                val psy = if (pHasScale) pScale[1] else 1f
                val psz = if (pHasScale) pScale[2] else 1f
                sx = psx + (sx - psx) * w
                sy = psy + (sy - psy) * w
                sz = psz + (sz - psz) * w
            }
        }

        val rx = bone.rotX + bone.bindRotX + rxDelta
        val ry = bone.rotY + bone.bindRotY + ryDelta
        val rz = bone.rotZ + bone.bindRotZ + rzDelta

        buildPivotTrsMatrix(
            out = scratchLocal,
            px = bone.pivotX, py = bone.pivotY, pz = bone.pivotZ,
            tx = tx, ty = ty, tz = tz,
            rxDeg = rx, ryDeg = ry, rzDeg = rz,
            sx = sx, sy = sy, sz = sz
        )

        if (parentIdx in bones.indices) {
            multiplyMat4(outMatrices, off, outMatrices, parentIdx * 16, scratchLocal, 0)
        } else {
            System.arraycopy(scratchLocal, 0, outMatrices, off, 16)
        }
        visited[idx] = 2
    }

    companion object {
        const val FLOATS_PER_VERTEX = 9 // pos(3) + normal(3) + uv(2) + boneIdx(1)
        const val VERTEX_STRIDE_BYTES = FLOATS_PER_VERTEX * 4

        fun setIdentity(m: FloatArray, offset: Int) {
            for (i in 0..15) m[offset + i] = 0f
            m[offset + 0] = 1f
            m[offset + 5] = 1f
            m[offset + 10] = 1f
            m[offset + 15] = 1f
        }

        /** Pure Kotlin column-major 4x4 TRS around [px, py, pz] (also usable in JVM unit tests without android.opengl.Matrix!). */
        fun buildPivotTrsMatrix(
            out: FloatArray,
            px: Float, py: Float, pz: Float,
            tx: Float, ty: Float, tz: Float,
            rxDeg: Float, ryDeg: Float, rzDeg: Float,
            sx: Float = 1f, sy: Float = 1f, sz: Float = 1f
        ) {
            val ax = Math.toRadians(rxDeg.toDouble())
            val ay = Math.toRadians(ryDeg.toDouble())
            val az = Math.toRadians(rzDeg.toDouble())
            val cx = cos(ax).toFloat(); val sxr = sin(ax).toFloat()
            val cy = cos(ay).toFloat(); val syr = sin(ay).toFloat()
            val cz = cos(az).toFloat(); val szr = sin(az).toFloat()

            // Rotation order matching Bedrock: Z * Y * X
            val r00 = (cy * cz) * sx
            val r10 = (cy * szr) * sx
            val r20 = (-syr) * sx

            val r01 = (sxr * syr * cz - cx * szr) * sy
            val r11 = (sxr * syr * szr + cx * cz) * sy
            val r21 = (sxr * cy) * sy

            val r02 = (cx * syr * cz + sxr * szr) * sz
            val r12 = (cx * syr * szr - sxr * cz) * sz
            val r22 = (cx * cy) * sz

            out[0] = r00; out[1] = r10; out[2] = r20; out[3] = 0f
            out[4] = r01; out[5] = r11; out[6] = r21; out[7] = 0f
            out[8] = r02; out[9] = r12; out[10] = r22; out[11] = 0f
            // M = T(p + t) * R * S * T(-p) => translation column = p + t - (R*S)*p
            out[12] = (px + tx) - (r00 * px + r01 * py + r02 * pz)
            out[13] = (py + ty) - (r10 * px + r11 * py + r12 * pz)
            out[14] = (pz + tz) - (r20 * px + r21 * py + r22 * pz)
            out[15] = 1f
        }

        fun multiplyMat4(
            out: FloatArray, outOff: Int,
            a: FloatArray, aOff: Int,
            b: FloatArray, bOff: Int
        ) {
            for (col in 0..3) {
                val b0 = b[bOff + col * 4 + 0]
                val b1 = b[bOff + col * 4 + 1]
                val b2 = b[bOff + col * 4 + 2]
                val b3 = b[bOff + col * 4 + 3]
                out[outOff + col * 4 + 0] = a[aOff + 0] * b0 + a[aOff + 4] * b1 + a[aOff + 8] * b2 + a[aOff + 12] * b3
                out[outOff + col * 4 + 1] = a[aOff + 1] * b0 + a[aOff + 5] * b1 + a[aOff + 9] * b2 + a[aOff + 13] * b3
                out[outOff + col * 4 + 2] = a[aOff + 2] * b0 + a[aOff + 6] * b1 + a[aOff + 10] * b2 + a[aOff + 14] * b3
                out[outOff + col * 4 + 3] = a[aOff + 3] * b0 + a[aOff + 7] * b1 + a[aOff + 11] * b2 + a[aOff + 15] * b3
            }
        }
    }
}

data class BakedBoneMeta(
    val index: Int,
    val name: String,
    val parentName: String?,
    var parentIndex: Int,
    val pivotX: Float,
    val pivotY: Float,
    val pivotZ: Float,
    val rotX: Float,
    val rotY: Float,
    val rotZ: Float,
    val bindRotX: Float,
    val bindRotY: Float,
    val bindRotZ: Float,
    val neverRender: Boolean,
    val cubeCount: Int,
    val jsonLine: Int,
    val minX: Float,
    val minY: Float,
    val minZ: Float,
    val maxX: Float,
    val maxY: Float,
    val maxZ: Float,
    val polyCount: Int = 0
)

/**
 * Growable primitive builder writing vertices and 32-bit indices straight into arrays
 * with exact Minecraft Bedrock Box-UV cross unwrapping + per-face UV + mirror + V-axis flip.
 */
class MeshBatchBuilder(
    initialCubeCapacity: Int = 256
) {
    private val capVerts = initialCubeCapacity.coerceAtLeast(16) * 24
    private var vertData = FloatArray(capVerts * BakedModelMesh.FLOATS_PER_VERTEX)
    private var vertFloatCount = 0
    private var vertexCursor = 0

    private var triIndices = IntArray(initialCubeCapacity.coerceAtLeast(16) * 36)
    private var triCount = 0

    private var edgeIndices = IntArray(initialCubeCapacity.coerceAtLeast(16) * 24)
    private var edgeCount = 0

    private val bonesMeta = ArrayList<BakedBoneMeta>(64)
    private val locatorsMeta = ArrayList<BakedLocatorMeta>(16)
    private var cubeTotal = 0
    private var polyTotal = 0
    val bakedCubeCount: Int get() = cubeTotal
    val bakedPolyCount: Int get() = polyTotal

    private var bbMinX = Float.POSITIVE_INFINITY
    private var bbMinY = Float.POSITIVE_INFINITY
    private var bbMinZ = Float.POSITIVE_INFINITY
    private var bbMaxX = Float.NEGATIVE_INFINITY
    private var bbMaxY = Float.NEGATIVE_INFINITY
    private var bbMaxZ = Float.NEGATIVE_INFINITY

    private val cubeTransformMat = FloatArray(16)

    fun addBone(
        name: String,
        parentName: String?,
        pivotX: Float, pivotY: Float, pivotZ: Float,
        rotX: Float, rotY: Float, rotZ: Float,
        bindRotX: Float, bindRotY: Float, bindRotZ: Float,
        neverRender: Boolean,
        cubeCount: Int,
        jsonLine: Int,
        minX: Float, minY: Float, minZ: Float,
        maxX: Float, maxY: Float, maxZ: Float,
        polyCount: Int = 0
    ): Int {
        val idx = bonesMeta.size
        bonesMeta += BakedBoneMeta(
            index = idx,
            name = name,
            parentName = parentName,
            parentIndex = -1,
            pivotX = pivotX, pivotY = pivotY, pivotZ = pivotZ,
            rotX = rotX, rotY = rotY, rotZ = rotZ,
            bindRotX = bindRotX, bindRotY = bindRotY, bindRotZ = bindRotZ,
            neverRender = neverRender,
            cubeCount = cubeCount,
            jsonLine = jsonLine,
            minX = minX, minY = minY, minZ = minZ,
            maxX = maxX, maxY = maxY, maxZ = maxZ,
            polyCount = polyCount
        )
        return idx
    }

    fun addLocator(boneName: String, boneIndex: Int, name: String, x: Float, y: Float, z: Float) {
        locatorsMeta += BakedLocatorMeta(boneName = boneName, boneIndex = boneIndex, name = name, x = x, y = y, z = z)
    }

    fun updateBoneBoundsAndCount(
        boneIndex: Int,
        cubeCount: Int,
        minX: Float, minY: Float, minZ: Float,
        maxX: Float, maxY: Float, maxZ: Float,
        polyCount: Int = 0
    ) {
        val old = bonesMeta[boneIndex]
        bonesMeta[boneIndex] = old.copy(
            cubeCount = cubeCount,
            minX = minX, minY = minY, minZ = minZ,
            maxX = maxX, maxY = maxY, maxZ = maxZ,
            polyCount = polyCount
        )
    }

    fun emitPolyMesh(
        boneIndex: Int,
        texW: Int,
        texH: Int,
        positions: List<FloatArray>,
        normals: List<FloatArray>,
        uvs: List<FloatArray>,
        normalizedUvs: Boolean,
        polys: List<List<IntArray>>
    ): Int {
        if (positions.isEmpty() || polys.isEmpty()) return 0
        val invW = 1f / texW.coerceAtLeast(1).toFloat()
        val invH = 1f / texH.coerceAtLeast(1).toFloat()
        var emittedPolys = 0

        for (poly in polys) {
            if (poly.size < 3) continue
            // Resolve polygon corner positions first so fallback normal works reliably
            val nVerts = poly.size
            val cornerBase = vertexCursor

            // Fallback face normal from first 3 vertices
            val p0 = positions.getOrNull(poly[0].getOrElse(0) { 0 }) ?: continue
            val p1 = positions.getOrNull(poly[1].getOrElse(0) { 0 }) ?: continue
            val p2 = positions.getOrNull(poly[2].getOrElse(0) { 0 }) ?: continue
            val ux = p1[0] - p0[0]; val uy = p1[1] - p0[1]; val uz = p1[2] - p0[2]
            val vx = p2[0] - p0[0]; val vy = p2[1] - p0[1]; val vz = p2[2] - p0[2]
            var fnx = uy * vz - uz * vy
            var fny = uz * vx - ux * vz
            var fnz = ux * vy - uy * vx
            val fLen = sqrt(fnx * fnx + fny * fny + fnz * fnz).coerceAtLeast(1e-5f)
            fnx /= fLen; fny /= fLen; fnz /= fLen

            var pushed = 0
            for (vi in 0 until nVerts) {
                val triple = poly[vi]
                val pIdx = triple.getOrElse(0) { -1 }
                val nIdx = triple.getOrElse(1) { -1 }
                val uIdx = triple.getOrElse(2) { -1 }
                val pos = positions.getOrNull(pIdx) ?: continue
                val rawNorm = normals.getOrNull(nIdx)
                val nx: Float
                val ny: Float
                val nz: Float
                if (rawNorm != null && (rawNorm[0] != 0f || rawNorm[1] != 0f || rawNorm[2] != 0f)) {
                    nx = rawNorm[0]; ny = rawNorm[1]; nz = rawNorm[2]
                } else {
                    nx = fnx; ny = fny; nz = fnz
                }
                val rawUv = uvs.getOrNull(uIdx)
                val u: Float
                val v: Float
                if (rawUv != null) {
                    if (normalizedUvs) {
                        u = rawUv[0]
                        v = 1f - rawUv[1]
                    } else {
                        u = rawUv[0] * invW
                        v = rawUv[1] * invH
                    }
                } else {
                    u = 0f; v = 0f
                }
                pushVertex(pos[0], pos[1], pos[2], nx, ny, nz, u, v, boneIndex, applyCubeRot = false)
                pushed++
            }
            if (pushed < 3) continue

            // Fan triangulate triangles, quads, and convex/general n-gons
            val triFans = pushed - 2
            ensureTriCapacity(triFans * 3)
            for (k in 1 until pushed - 1) {
                triIndices[triCount++] = cornerBase
                triIndices[triCount++] = cornerBase + k
                triIndices[triCount++] = cornerBase + k + 1
            }

            // Boundary wireframe lines
            ensureEdgeCapacity(pushed * 2)
            for (k in 0 until pushed) {
                edgeIndices[edgeCount++] = cornerBase + k
                edgeIndices[edgeCount++] = cornerBase + ((k + 1) % pushed)
            }

            emittedPolys++
            polyTotal++
        }
        return emittedPolys
    }

    fun emitCube(
        boneIndex: Int,
        texW: Int,
        texH: Int,
        ox: Float, oy: Float, oz: Float,
        sx: Float, sy: Float, sz: Float,
        inflate: Float,
        mirror: Boolean,
        boxU: Float,
        boxV: Float,
        faceUvs: Map<ModelFaceDirection, ModelUvFace>?,
        cubeRot: FloatArray?,
        cubePivot: FloatArray?
    ) {
        cubeTotal++
        val x0 = ox - inflate
        val y0 = oy - inflate
        val z0 = oz - inflate
        val x1 = ox + sx + inflate
        val y1 = oy + sy + inflate
        val z1 = oz + sz + inflate

        val hasCubeRot = cubeRot != null &&
            (cubeRot[0] != 0f || cubeRot[1] != 0f || cubeRot[2] != 0f)
        if (hasCubeRot) {
            val px = cubePivot?.getOrElse(0) { ox + sx * 0.5f } ?: (ox + sx * 0.5f)
            val py = cubePivot?.getOrElse(1) { oy + sy * 0.5f } ?: (oy + sy * 0.5f)
            val pz = cubePivot?.getOrElse(2) { oz + sz * 0.5f } ?: (oz + sz * 0.5f)
            BakedModelMesh.buildPivotTrsMatrix(
                cubeTransformMat, px, py, pz, 0f, 0f, 0f,
                cubeRot!![0], cubeRot[1], cubeRot[2]
            )
        }

        val invW = 1f / texW.coerceAtLeast(1).toFloat()
        val invH = 1f / texH.coerceAtLeast(1).toFloat()
        val w = sx.coerceAtLeast(0f)
        val h = sy.coerceAtLeast(0f)
        val d = sz.coerceAtLeast(0f)

        val baseVertexForCube = vertexCursor

        if (faceUvs != null && faceUvs.isNotEmpty()) {
            // Per-face UV mode: only emit explicitly defined faces (matching Bedrock spec)
            for (dir in ModelFaceDirection.entries) {
                val f = faceUvs[dir] ?: continue
                val fu0 = f.uv.getOrElse(0) { 0f }
                val fv0 = f.uv.getOrElse(1) { 0f }
                val defaultW = when (dir) {
                    ModelFaceDirection.NORTH, ModelFaceDirection.SOUTH, ModelFaceDirection.UP, ModelFaceDirection.DOWN -> w
                    ModelFaceDirection.EAST, ModelFaceDirection.WEST -> d
                }
                val defaultH = when (dir) {
                    ModelFaceDirection.UP, ModelFaceDirection.DOWN -> d
                    else -> h
                }
                val uw = f.uvSize?.getOrElse(0) { defaultW } ?: defaultW
                val vh = f.uvSize?.getOrElse(1) { defaultH } ?: defaultH
                emitFaceQuad(
                    dir = dir,
                    x0 = x0, y0 = y0, z0 = z0,
                    x1 = x1, y1 = y1, z1 = z1,
                    uLeft = fu0 * invW, vTop = fv0 * invH,
                    uRight = (fu0 + uw) * invW, vBottom = (fv0 + vh) * invH,
                    uvRotationDeg = f.rotation,
                    boneIndex = boneIndex,
                    applyCubeRot = hasCubeRot
                )
            }
        } else {
            // Canonical Minecraft Bedrock / Blockbench Box-UV cross layout
            // Top (+Y): [u+d, v] -> [u+d+w, v+d]
            val upU0 = (boxU + d) * invW
            val upU1 = (boxU + d + w) * invW
            val upV0 = boxV * invH
            val upV1 = (boxV + d) * invH
            emitFaceQuad(
                ModelFaceDirection.UP, x0, y0, z0, x1, y1, z1,
                uLeft = if (mirror) upU1 else upU0, vTop = upV0,
                uRight = if (mirror) upU0 else upU1, vBottom = upV1,
                uvRotationDeg = 0, boneIndex = boneIndex, applyCubeRot = hasCubeRot
            )

            // Bottom (-Y): [u+d+w, v+d] -> [u+d+2w, v] (flipped V matching Blockbench/Bedrock)
            val dnU0 = (boxU + d + w) * invW
            val dnU1 = (boxU + d + w + w) * invW
            val dnVTop = (boxV + d) * invH
            val dnVBot = boxV * invH
            emitFaceQuad(
                ModelFaceDirection.DOWN, x0, y0, z0, x1, y1, z1,
                uLeft = if (mirror) dnU1 else dnU0, vTop = dnVTop,
                uRight = if (mirror) dnU0 else dnU1, vBottom = dnVBot,
                uvRotationDeg = 0, boneIndex = boneIndex, applyCubeRot = hasCubeRot
            )

            // North (-Z front face): [u+d, v+d] -> [u+d+w, v+d+h]
            val nU0 = (boxU + d) * invW
            val nU1 = (boxU + d + w) * invW
            val midV0 = (boxV + d) * invH
            val midV1 = (boxV + d + h) * invH
            emitFaceQuad(
                ModelFaceDirection.NORTH, x0, y0, z0, x1, y1, z1,
                uLeft = if (mirror) nU1 else nU0, vTop = midV0,
                uRight = if (mirror) nU0 else nU1, vBottom = midV1,
                uvRotationDeg = 0, boneIndex = boneIndex, applyCubeRot = hasCubeRot
            )

            // South (+Z back face): [u+d+w+d, v+d] -> [u+d+w+d+w, v+d+h]
            val sU0 = (boxU + d + w + d) * invW
            val sU1 = (boxU + d + w + d + w) * invW
            emitFaceQuad(
                ModelFaceDirection.SOUTH, x0, y0, z0, x1, y1, z1,
                uLeft = if (mirror) sU1 else sU0, vTop = midV0,
                uRight = if (mirror) sU0 else sU1, vBottom = midV1,
                uvRotationDeg = 0, boneIndex = boneIndex, applyCubeRot = hasCubeRot
            )

            // West (-X) & East (+X): swap sides + flip horizontally when mirror=true
            val wU0 = boxU * invW
            val wU1 = (boxU + d) * invW
            val eU0 = (boxU + d + w) * invW
            val eU1 = (boxU + d + w + d) * invW
            emitFaceQuad(
                ModelFaceDirection.WEST, x0, y0, z0, x1, y1, z1,
                uLeft = if (mirror) eU1 else wU0, vTop = midV0,
                uRight = if (mirror) eU0 else wU1, vBottom = midV1,
                uvRotationDeg = 0, boneIndex = boneIndex, applyCubeRot = hasCubeRot
            )
            emitFaceQuad(
                ModelFaceDirection.EAST, x0, y0, z0, x1, y1, z1,
                uLeft = if (mirror) wU1 else eU0, vTop = midV0,
                uRight = if (mirror) wU0 else eU1, vBottom = midV1,
                uvRotationDeg = 0, boneIndex = boneIndex, applyCubeRot = hasCubeRot
            )
        }

        // Emit wireframe outline edges using the 8 cube corners if we emitted all 6 faces cleanly;
        // fallback: add 8 edge-corner vertices if per-face omitted some faces so wireframe always shows complete box
        if (vertexCursor - baseVertexForCube >= 8) {
            emitCubeWireframeEdges(x0, y0, z0, x1, y1, z1, boneIndex, hasCubeRot)
        } else {
            emitCubeWireframeEdges(x0, y0, z0, x1, y1, z1, boneIndex, hasCubeRot)
        }
    }

    private fun emitCubeWireframeEdges(
        x0: Float, y0: Float, z0: Float,
        x1: Float, y1: Float, z1: Float,
        boneIndex: Int,
        applyCubeRot: Boolean
    ) {
        val base = vertexCursor
        pushVertex(x0, y0, z0, 0f, -1f, 0f, 0f, 0f, boneIndex, applyCubeRot) // 0
        pushVertex(x1, y0, z0, 0f, -1f, 0f, 0f, 0f, boneIndex, applyCubeRot) // 1
        pushVertex(x1, y0, z1, 0f, -1f, 0f, 0f, 0f, boneIndex, applyCubeRot) // 2
        pushVertex(x0, y0, z1, 0f, -1f, 0f, 0f, 0f, boneIndex, applyCubeRot) // 3
        pushVertex(x0, y1, z0, 0f, 1f, 0f, 0f, 0f, boneIndex, applyCubeRot)  // 4
        pushVertex(x1, y1, z0, 0f, 1f, 0f, 0f, 0f, boneIndex, applyCubeRot)  // 5
        pushVertex(x1, y1, z1, 0f, 1f, 0f, 0f, 0f, boneIndex, applyCubeRot)  // 6
        pushVertex(x0, y1, z1, 0f, 1f, 0f, 0f, 0f, boneIndex, applyCubeRot)  // 7

        ensureEdgeCapacity(24)
        val e = edgeIndices
        var c = edgeCount
        // Bottom loop
        e[c++] = base + 0; e[c++] = base + 1
        e[c++] = base + 1; e[c++] = base + 2
        e[c++] = base + 2; e[c++] = base + 3
        e[c++] = base + 3; e[c++] = base + 0
        // Top loop
        e[c++] = base + 4; e[c++] = base + 5
        e[c++] = base + 5; e[c++] = base + 6
        e[c++] = base + 6; e[c++] = base + 7
        e[c++] = base + 7; e[c++] = base + 4
        // Vertical pillars
        e[c++] = base + 0; e[c++] = base + 4
        e[c++] = base + 1; e[c++] = base + 5
        e[c++] = base + 2; e[c++] = base + 6
        e[c++] = base + 3; e[c++] = base + 7
        edgeCount = c
    }

    private fun emitFaceQuad(
        dir: ModelFaceDirection,
        x0: Float, y0: Float, z0: Float,
        x1: Float, y1: Float, z1: Float,
        uLeft: Float, vTop: Float,
        uRight: Float, vBottom: Float,
        uvRotationDeg: Int,
        boneIndex: Int,
        applyCubeRot: Boolean
    ) {
        // Quad corners in CCW front-facing order: [BL, BR, TR, TL]
        var nx = 0f; var ny = 0f; var nz = 0f
        var p0x = 0f; var p0y = 0f; var p0z = 0f
        var p1x = 0f; var p1y = 0f; var p1z = 0f
        var p2x = 0f; var p2y = 0f; var p2z = 0f
        var p3x = 0f; var p3y = 0f; var p3z = 0f

        when (dir) {
            ModelFaceDirection.NORTH -> {
                nz = -1f
                p0x = x1; p0y = y0; p0z = z0
                p1x = x0; p1y = y0; p1z = z0
                p2x = x0; p2y = y1; p2z = z0
                p3x = x1; p3y = y1; p3z = z0
            }
            ModelFaceDirection.SOUTH -> {
                nz = 1f
                p0x = x0; p0y = y0; p0z = z1
                p1x = x1; p1y = y0; p1z = z1
                p2x = x1; p2y = y1; p2z = z1
                p3x = x0; p3y = y1; p3z = z1
            }
            ModelFaceDirection.WEST -> {
                nx = -1f
                p0x = x0; p0y = y0; p0z = z0
                p1x = x0; p1y = y0; p1z = z1
                p2x = x0; p2y = y1; p2z = z1
                p3x = x0; p3y = y1; p3z = z0
            }
            ModelFaceDirection.EAST -> {
                nx = 1f
                p0x = x1; p0y = y0; p0z = z1
                p1x = x1; p1y = y0; p1z = z0
                p2x = x1; p2y = y1; p2z = z0
                p3x = x1; p3y = y1; p3z = z1
            }
            ModelFaceDirection.UP -> {
                ny = 1f
                p0x = x0; p0y = y1; p0z = z1
                p1x = x1; p1y = y1; p1z = z1
                p2x = x1; p2y = y1; p2z = z0
                p3x = x0; p3y = y1; p3z = z0
            }
            ModelFaceDirection.DOWN -> {
                ny = -1f
                p0x = x0; p0y = y0; p0z = z0
                p1x = x1; p1y = y0; p1z = z0
                p2x = x1; p2y = y0; p2z = z1
                p3x = x0; p3y = y0; p3z = z1
            }
        }

        // Standard UV mapping for [BL, BR, TR, TL]: BL=(uLeft,vBottom), BR=(uRight,vBottom), TR=(uRight,vTop), TL=(uLeft,vTop)
        var u0 = uLeft; var v0 = vBottom
        var u1 = uRight; var v1 = vBottom
        var u2 = uRight; var v2 = vTop
        var u3 = uLeft; var v3 = vTop

        when (((uvRotationDeg % 360) + 360) % 360) {
            90 -> {
                val tu0 = u0; val tv0 = v0
                u0 = u3; v0 = v3; u3 = u2; v3 = v2; u2 = u1; v2 = v1; u1 = tu0; v1 = tv0
            }
            180 -> {
                val tu0 = u0; val tv0 = v0; val tu1 = u1; val tv1 = v1
                u0 = u2; v0 = v2; u2 = tu0; v2 = tv0
                u1 = u3; v1 = v3; u3 = tu1; v3 = tv1
            }
            270 -> {
                val tu0 = u0; val tv0 = v0
                u0 = u1; v0 = v1; u1 = u2; v1 = v2; u2 = u3; v2 = v3; u3 = tu0; v3 = tv0
            }
        }

        val vBase = vertexCursor
        pushVertex(p0x, p0y, p0z, nx, ny, nz, u0, v0, boneIndex, applyCubeRot)
        pushVertex(p1x, p1y, p1z, nx, ny, nz, u1, v1, boneIndex, applyCubeRot)
        pushVertex(p2x, p2y, p2z, nx, ny, nz, u2, v2, boneIndex, applyCubeRot)
        pushVertex(p3x, p3y, p3z, nx, ny, nz, u3, v3, boneIndex, applyCubeRot)

        ensureTriCapacity(6)
        triIndices[triCount++] = vBase + 0
        triIndices[triCount++] = vBase + 1
        triIndices[triCount++] = vBase + 2
        triIndices[triCount++] = vBase + 0
        triIndices[triCount++] = vBase + 2
        triIndices[triCount++] = vBase + 3
    }

    private fun pushVertex(
        x: Float, y: Float, z: Float,
        nx: Float, ny: Float, nz: Float,
        u: Float, v: Float,
        boneIndex: Int,
        applyCubeRot: Boolean
    ) {
        var fx = x; var fy = y; var fz = z
        var fnx = nx; var fny = ny; var fnz = nz
        if (applyCubeRot) {
            val m = cubeTransformMat
            fx = m[0] * x + m[4] * y + m[8] * z + m[12]
            fy = m[1] * x + m[5] * y + m[9] * z + m[13]
            fz = m[2] * x + m[6] * y + m[10] * z + m[14]
            val tx = m[0] * nx + m[4] * ny + m[8] * nz
            val ty = m[1] * nx + m[5] * ny + m[9] * nz
            val tz = m[2] * nx + m[6] * ny + m[10] * nz
            val len = sqrt(tx * tx + ty * ty + tz * tz).coerceAtLeast(1e-5f)
            fnx = tx / len; fny = ty / len; fnz = tz / len
        }
        if (fx < bbMinX) bbMinX = fx; if (fx > bbMaxX) bbMaxX = fx
        if (fy < bbMinY) bbMinY = fy; if (fy > bbMaxY) bbMaxY = fy
        if (fz < bbMinZ) bbMinZ = fz; if (fz > bbMaxZ) bbMaxZ = fz

        ensureVertCapacity(BakedModelMesh.FLOATS_PER_VERTEX)
        val vd = vertData
        var p = vertFloatCount
        vd[p++] = fx
        vd[p++] = fy
        vd[p++] = fz
        vd[p++] = fnx
        vd[p++] = fny
        vd[p++] = fnz
        vd[p++] = u
        vd[p++] = v
        vd[p++] = boneIndex.toFloat()
        vertFloatCount = p
        vertexCursor++
    }

    private fun ensureVertCapacity(neededFloats: Int) {
        if (vertFloatCount + neededFloats > vertData.size) {
            val nextSize = maxOf(vertData.size * 2, vertFloatCount + neededFloats)
            vertData = vertData.copyOf(nextSize)
        }
    }

    private fun ensureTriCapacity(neededInts: Int) {
        if (triCount + neededInts > triIndices.size) {
            val nextSize = maxOf(triIndices.size * 2, triCount + neededInts)
            triIndices = triIndices.copyOf(nextSize)
        }
    }

    private fun ensureEdgeCapacity(neededInts: Int) {
        if (edgeCount + neededInts > edgeIndices.size) {
            val nextSize = maxOf(edgeIndices.size * 2, edgeCount + neededInts)
            edgeIndices = edgeIndices.copyOf(nextSize)
        }
    }

    fun build(
        identifier: String,
        formatVersion: String,
        textureWidth: Int,
        textureHeight: Int,
        visibleBoundsWidth: Float,
        visibleBoundsHeight: Float,
        warnings: List<String>,
        parseBakeMs: Long,
        isSimplified: Boolean,
        diagnosticsNote: String = ""
    ): BakedModelMesh {
        // Resolve bone parent indices in O(bones)
        val nameToIdx = HashMap<String, Int>(bonesMeta.size * 2)
        for (i in bonesMeta.indices) {
            nameToIdx[bonesMeta[i].name] = i
        }
        for (i in bonesMeta.indices) {
            val pName = bonesMeta[i].parentName
            if (pName != null) {
                bonesMeta[i].parentIndex = nameToIdx[pName] ?: -1
            }
        }

        // Distinct vibrant per-bone color palette for PER_BONE debug mode
        val boneColors = FloatArray(bonesMeta.size.coerceAtLeast(1) * 4)
        for (i in 0 until bonesMeta.size.coerceAtLeast(1)) {
            val hue = (i * 137.508f) % 360f
            val rgb = hsvToRgb(hue, 0.72f, 0.92f)
            boneColors[i * 4 + 0] = rgb[0]
            boneColors[i * 4 + 1] = rgb[1]
            boneColors[i * 4 + 2] = rgb[2]
            boneColors[i * 4 + 3] = 1f
        }

        val hasGeometry = (cubeTotal > 0 || polyTotal > 0) && bbMinX.isFinite()
        val minArr = if (!hasGeometry) floatArrayOf(0f, 0f, 0f) else floatArrayOf(bbMinX, bbMinY, bbMinZ)
        val maxArr = if (!hasGeometry) floatArrayOf(0f, 0f, 0f) else floatArrayOf(bbMaxX, bbMaxY, bbMaxZ)

        return BakedModelMesh(
            identifier = identifier,
            formatVersion = formatVersion,
            textureWidth = textureWidth.coerceAtLeast(1),
            textureHeight = textureHeight.coerceAtLeast(1),
            visibleBoundsWidth = visibleBoundsWidth,
            visibleBoundsHeight = visibleBoundsHeight,
            vertexCount = vertexCursor,
            triangleIndexCount = triCount,
            edgeIndexCount = edgeCount,
            cubeCount = cubeTotal,
            vertices = if (vertFloatCount == vertData.size) vertData else vertData.copyOf(vertFloatCount),
            triangleIndices = if (triCount == triIndices.size) triIndices else triIndices.copyOf(triCount),
            edgeIndices = if (edgeCount == edgeIndices.size) edgeIndices else edgeIndices.copyOf(edgeCount),
            bones = bonesMeta.toList(),
            boneColorsRgba = boneColors,
            boundingMin = minArr,
            boundingMax = maxArr,
            warnings = warnings,
            parseBakeMs = parseBakeMs,
            isSimplified = isSimplified,
            polyCount = polyTotal,
            locators = locatorsMeta.toList(),
            diagnosticsNote = diagnosticsNote
        )
    }

    private fun hsvToRgb(h: Float, s: Float, v: Float): FloatArray {
        val c = v * s
        val x = c * (1f - kotlin.math.abs((h / 60f) % 2f - 1f))
        val m = v - c
        val (r1, g1, b1) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        return floatArrayOf(r1 + m, g1 + m, b1 + m)
    }
}
