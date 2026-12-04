package com.example

import com.example.core.model.BoneAnimationChannel
import com.example.core.model.ModelAnimation
import com.example.core.model.ModelFaceDirection
import com.example.core.model.ModelUvFace
import com.example.core.model.MolangKeyframe
import com.example.feature.viewer.BakedModelMesh
import com.example.feature.viewer.MeshBatchBuilder
import com.example.feature.viewer.MolangContext
import com.example.feature.viewer.MolangEvaluator
import com.example.feature.viewer.StreamingModelLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.nio.file.Files
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ModelViewerAcceptanceTest {

    private fun generateProceduralModelFile(totalCubes: Int, boneCount: Int): File {
        val file = Files.createTempFile("model_bench_${totalCubes}c_", ".geo.json").toFile()
        BufferedWriter(OutputStreamWriter(FileOutputStream(file), Charsets.UTF_8), 65536).use { w ->
            w.write("""{"format_version":"1.12.0","minecraft:geometry":[{"description":{"identifier":"geometry.bench.$totalCubes","texture_width":128,"texture_height":128},"bones":[""")
            val cubesPerBone = (totalCubes / boneCount).coerceAtLeast(1)
            var emitted = 0
            for (b in 0 until boneCount) {
                if (b > 0) w.write(",")
                val parentPart = if (b > 0) "\"parent\":\"bone_${b - 1}\"," else ""
                w.write("""{"name":"bone_$b",$parentPart"pivot":[0,${b * 2},0],"cubes":[""")
                val countForThisBone = if (b == boneCount - 1) (totalCubes - emitted).coerceAtLeast(0) else cubesPerBone
                for (c in 0 until countForThisBone) {
                    if (c > 0) w.write(",")
                    val ox = (emitted % 32) - 16
                    val oy = (emitted / 32) % 32
                    val oz = ((emitted / 1024) % 16) - 8
                    w.write("""{"origin":[$ox,$oy,$oz],"size":[1,1,1],"uv":[0,0]}""")
                    emitted++
                }
                w.write("]}")
            }
            w.write("]}]}")
        }
        return file
    }

    private fun usedHeapMb(): Double {
        System.gc()
        Thread.sleep(20)
        val rt = Runtime.getRuntime()
        return (rt.totalMemory() - rt.freeMemory()) / (1024.0 * 1024.0)
    }

    private fun runCubeScaleBenchmark(cubeTarget: Int, bones: Int = 32) {
        val file = generateProceduralModelFile(cubeTarget, bones)
        try {
            val heapBefore = usedHeapMb()
            val res = StreamingModelLoader.parseModelFile(file)
            assertNull("Unexpected error: ${res.errorMessage}", res.errorMessage)
            val mesh = requireNotNull(res.mesh)
            assertEquals(cubeTarget, mesh.cubeCount)
            assertEquals(bones, mesh.boneCount)
            assertEquals(cubeTarget * 36, mesh.triangleIndexCount)
            assertEquals(cubeTarget * 32, mesh.vertexCount)
            // Native VBO/EBO buffer builders allocate cleanly without 16-bit index overflow
            assertEquals(mesh.vertexCount * BakedModelMesh.FLOATS_PER_VERTEX, mesh.createDirectVertexBuffer().capacity())
            assertEquals(mesh.triangleIndexCount, mesh.createDirectTriangleIndexBuffer().capacity())
            val heapAfter = usedHeapMb()
            val delta = (heapAfter - heapBefore).coerceAtLeast(0.0)
            println(
                "[MODEL ${cubeTarget}c] verts=${mesh.vertexCount}, triIdx=${mesh.triangleIndexCount}, " +
                    "bakeMs=${mesh.parseBakeMs}ms, nativeMb=${"%.2f".format(mesh.nativeBytesEstimate / (1024.0 * 1024.0))}, heapDelta=${"%.2f".format(delta)}MB"
            )
            if (cubeTarget > StreamingModelLoader.SIMPLIFY_RECOMMEND_THRESHOLD) {
                assertTrue("Expected recommendSimplified=true for $cubeTarget cubes", res.recommendSimplified)
                val simpleRes = StreamingModelLoader.parseModelFile(file, simplifiedView = true)
                val simpleMesh = requireNotNull(simpleRes.mesh)
                assertTrue("Expected simplified cube count < $cubeTarget", simpleMesh.cubeCount < cubeTarget)
                assertTrue(simpleMesh.isSimplified)
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun `benchmark 500 cube model streaming parse and batch`() = runCubeScaleBenchmark(500, 16)

    @Test
    fun `benchmark 2500 cube model streaming parse and batch`() = runCubeScaleBenchmark(2500, 24)

    @Test
    fun `benchmark 10000 cube model streaming parse and batch`() = runCubeScaleBenchmark(10_000, 48)

    @Test
    fun `benchmark 25000 cube model streaming parse and batch`() = runCubeScaleBenchmark(25_000, 64)

    @Test
    fun `test 250 bone hierarchy and Molang animation matrix evaluation`() {
        val builder = MeshBatchBuilder(256)
        for (i in 0 until 250) {
            builder.addBone(
                name = "bone_$i",
                parentName = if (i == 0) null else "bone_${i - 1}",
                pivotX = 0f, pivotY = i.toFloat(), pivotZ = 0f,
                rotX = 0f, rotY = 0f, rotZ = 0f,
                bindRotX = 0f, bindRotY = 0f, bindRotZ = 0f,
                neverRender = (i == 249),
                cubeCount = 1,
                jsonLine = i + 1,
                minX = -1f, minY = 0f, minZ = -1f, maxX = 1f, maxY = 2f, maxZ = 1f
            )
            builder.emitCube(i, 64, 64, -1f, i.toFloat(), -1f, 2f, 2f, 2f, 0f, false, 0f, 0f, null, null, null)
        }
        val mesh = builder.build("geometry.deep_bones", "1.12.0", 64, 64, 2f, 2f, emptyList(), 1L, false)
        assertEquals(250, mesh.boneCount)

        val anim = ModelAnimation(
            name = "animation.deep.walk",
            loop = true,
            lengthSeconds = 2f,
            bones = mapOf(
                "bone_0" to BoneAnimationChannel(
                    molangRotation = listOf(
                        MolangKeyframe(0f, xExpr = "math.sin(query.anim_time * 180) * 30", yExpr = "0", zExpr = "0", lerpMode = "catmullrom"),
                        MolangKeyframe(0.5f, constX = 30f, constY = 0f, constZ = 0f, lerpMode = "catmullrom"),
                        MolangKeyframe(1.0f, constX = 0f, constY = 0f, constZ = 0f, lerpMode = "catmullrom")
                    )
                )
            )
        )
        val out = FloatArray(mesh.boneCount * 16)
        val hiddenMask = BooleanArray(mesh.boneCount) { it == 100 }
        mesh.computeBoneWorldMatrices(anim, 0.5f, MolangContext(animTime = 0.5f), hiddenMask, out)

        // Check root bone has valid rotation, hidden bone 100 & neverRender bone 249 collapsed to zero
        assertFalse(out[0].isNaN())
        for (k in 0..15) {
            assertEquals(0f, out[100 * 16 + k], 1e-6f)
            assertEquals(0f, out[249 * 16 + k], 1e-6f)
        }
        // Molang math unit assertion: math.sin(0.5 * 180) * 30 = sin(90 deg) * 30 = 30
        val evalVal = MolangEvaluator.evaluate("math.sin(query.anim_time * 180) * 30", MolangContext(animTime = 0.5f))
        assertEquals(30f, evalVal, 1e-3f)
    }

    @Test
    fun `test exact Bedrock box-UV cross per-face UV mirror and format fallbacks`() {
        // Test canonical Bedrock Box-UV cross on (w=8, h=8, d=8), tex=64x64 at uv=[0, 0]
        val builder = MeshBatchBuilder(4)
        val b0 = builder.addBone("head", null, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, false, 1, 1, -4f, 0f, -4f, 4f, 8f, 4f)
        builder.emitCube(b0, 64, 64, -4f, 0f, -4f, 8f, 8f, 8f, 0f, false, 0f, 0f, null, null, null)
        val mesh = builder.build("geometry.boxuv", "1.12.0", 64, 64, 2f, 2f, emptyList(), 1L, false)

        // Vertex 0..3 is UP face: [u+d, v] -> [u+d+w, v+d] = [8/64..16/64, 0..8/64] = [0.125..0.25, 0..0.125]
        val v = mesh.vertices
        val upBlU = v[0 * BakedModelMesh.FLOATS_PER_VERTEX + 6]
        val upBlV = v[0 * BakedModelMesh.FLOATS_PER_VERTEX + 7]
        val upBrU = v[1 * BakedModelMesh.FLOATS_PER_VERTEX + 6]
        val upTrV = v[2 * BakedModelMesh.FLOATS_PER_VERTEX + 7]
        assertEquals(8f / 64f, upBlU, 1e-5f)
        assertEquals(16f / 64f, upBrU, 1e-5f)
        assertEquals(8f / 64f, upBlV, 1e-5f)
        assertEquals(0f, upTrV, 1e-5f)

        // Per-face UV with rotation 90 & legacy 1.8.0 + multi-geometry + locators skip
        val complexJson = """
            {
              "format_version": "1.16.0",
              "minecraft:geometry": [
                {
                  "description": { "identifier": "geometry.first", "texture_width": 0, "texture_height": 0 },
                  "bones": [{ "name": "root", "cubes": [{ "origin": [0,0,0], "size": [4,4,4], "uv": [0,0] }] }]
                },
                {
                  "description": { "identifier": "geometry.second", "texture_width": 32, "texture_height": 32 },
                  "bones": [{
                    "name": "body",
                    "bind_pose_rotation": [0, 15, 0],
                    "locators": { "lead": [0, 8, 0] },
                    "poly_mesh": {},
                    "cubes": [{
                      "origin": [-2,0,-2], "size": [4,8,4], "mirror": true,
                      "uv": {
                        "north": { "uv": [4, 4], "uv_size": [4, 8], "rotation": 90 }
                      }
                    }]
                  }]
                }
              ]
            }
        """.trimIndent()

        val firstRes = StreamingModelLoader.parseModelString(complexJson)
        assertNull(firstRes.errorMessage)
        assertEquals(listOf("geometry.first", "geometry.second"), firstRes.availableGeometries)
        assertEquals("geometry.first", firstRes.selectedGeometryId)
        assertEquals(64, firstRes.mesh!!.textureWidth) // Fallback from 0 -> 64

        val secondRes = StreamingModelLoader.parseModelString(complexJson, targetGeometryId = "geometry.second")
        assertNull(secondRes.errorMessage)
        assertEquals("geometry.second", secondRes.selectedGeometryId)
        assertEquals(15f, secondRes.mesh!!.bones.first().bindRotY, 1e-4f)
        assertEquals(6, secondRes.mesh!!.triangleIndexCount) // Only 1 explicit face quad (2 tris = 6 indices)
        assertTrue(secondRes.warnings.any { it.contains("locators", true) })
        assertTrue(secondRes.warnings.any { it.contains("poly_mesh", true) })

        // Verify animation Molang + catmullrom streaming parser
        val animJson = """
            {
              "format_version": "1.8.0",
              "animations": {
                "animation.titan.slam": {
                  "loop": true,
                  "bones": {
                    "arm_r": {
                      "rotation": {
                        "0.0": ["math.sin(q.anim_time * 90) * 15", 0, 0],
                        "0.5": { "post": [45, 0, 0], "lerp_mode": "catmullrom" }
                      }
                    }
                  }
                }
              }
            }
        """.trimIndent()
        val anims = StreamingModelLoader.parseAnimationsString(animJson)
        assertEquals(1, anims.size)
        assertTrue(anims.first().loop)
        assertEquals(2, anims.first().bones["arm_r"]!!.molangRotation.size)
    }

    @Test
    fun `test 20 sequential model swaps without memory growth`() {
        val file = generateProceduralModelFile(2500, 24)
        try {
            val heapBaseline = usedHeapMb()
            var lastMesh: BakedModelMesh? = null
            for (i in 0 until 20) {
                val res = StreamingModelLoader.parseModelFile(file)
                assertNull(res.errorMessage)
                lastMesh = res.mesh
            }
            assertNotNull(lastMesh)
            lastMesh = null
            val heapAfter = usedHeapMb()
            val delta = abs(heapAfter - heapBaseline)
            println("[MODEL 20-SWAPS] baseline=${"%.2f".format(heapBaseline)}MB, after=${"%.2f".format(heapAfter)}MB")
            assertTrue("Heap grew unexpectedly over 20 swaps: ${delta}MB", delta < 32.0)
        } finally {
            file.delete()
        }
    }
}
