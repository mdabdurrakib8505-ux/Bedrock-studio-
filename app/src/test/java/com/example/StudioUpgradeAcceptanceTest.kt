package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.database.StudioDatabase
import com.example.core.datastore.SettingsDataStore
import com.example.core.model.AddonProject
import com.example.core.model.MinecraftTargetVersion
import com.example.core.model.ProjectTemplate
import com.example.core.model.StudioSettings
import com.example.core.model.ValidationSeverity
import com.example.core.model.ValidationTargetMode
import com.example.data.history.VersionHistoryManager
import com.example.data.validation.AddonValidator
import com.example.data.workspace.ProjectWorkspaceManager
import com.example.feature.graph.DependencyGraphEngine
import com.example.feature.viewer.BakedModelMesh
import com.example.feature.viewer.BedrockModelGlRenderer
import com.example.feature.viewer.BedrockModelParser
import com.example.feature.viewer.EntityPreviewEngine
import com.example.feature.viewer.MolangContext
import com.example.feature.viewer.MolangEvaluator
import com.example.feature.viewer.MolangValue
import com.example.feature.viewer.StreamingModelLoader
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StudioUpgradeAcceptanceTest {

    private lateinit var context: Context
    private lateinit var db: StudioDatabase
    private lateinit var json: Json
    private lateinit var settingsStore: SettingsDataStore
    private lateinit var workspaceManager: ProjectWorkspaceManager
    private lateinit var validator: AddonValidator

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        json = Json { ignoreUnknownKeys = true; isLenient = true }
        db = Room.inMemoryDatabaseBuilder(context, StudioDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        settingsStore = SettingsDataStore(context, json)
        workspaceManager = ProjectWorkspaceManager(context, db.projectDao(), db.filePinDao(), settingsStore, json)
        validator = AddonValidator(json)
    }

    @After
    fun tearDown() {
        db.close()
    }

    // -------------------------------------------------------------------------
    // PART 1: Craft On Titan (poly_mesh, multi-geo, .geo.zip, stray client_entity)
    // -------------------------------------------------------------------------
    @Test
    fun `craft on titan poly_mesh zero cubes normalized and pixel UVs triangulate cleanly`() {
        val craftOnTitanPolyGeo = """
            {
              "format_version": "1.16.0",
              "minecraft:geometry": [
                {
                  "description": {
                    "identifier": "geometry.titan.attack",
                    "texture_width": 64,
                    "texture_height": 64
                  },
                  "bones": [
                    {
                      "name": "torso_poly",
                      "pivot": [0, 12, 0],
                      "locators": { "nape": [0, 22, 4] },
                      "poly_mesh": {
                        "normalized_uvs": true,
                        "positions": [
                          [-4, 10, -2], [4, 10, -2], [4, 24, -2], [-4, 24, -2], [0, 28, 0]
                        ],
                        "normals": [
                          [0, 0, -1], [0, 1, 0]
                        ],
                        "uvs": [
                          [0.0, 0.0], [0.5, 0.0], [0.5, 0.5], [0.0, 0.5], [0.25, 0.75]
                        ],
                        "polys": [
                          [[0, 0, 0], [1, 0, 1], [2, 0, 2], [3, 0, 3]],
                          [[3, 1, 3], [2, 1, 2], [4, 1, 4], [0, 1, 0], [1, 1, 1]]
                        ]
                      }
                    },
                    {
                      "name": "arm_mixed",
                      "parent": "torso_poly",
                      "pivot": [5, 22, 0],
                      "cubes": [
                        { "origin": [4, 12, -2], "size": [3, 10, 4], "uv": [16, 16] }
                      ],
                      "poly_mesh": {
                        "normalized_uvs": false,
                        "positions": [[4, 12, 2], [7, 12, 2], [5.5, 9, 2]],
                        "normals": [[0, 0, 1]],
                        "uvs": [[0, 0], [32, 0], [16, 32]],
                        "polys": [[[0, 0, 0], [1, 0, 1], [2, 0, 2]]]
                      }
                    }
                  ]
                },
                {
                  "description": { "identifier": "geometry.titan.attack:skeleton", "texture_width": 64, "texture_height": 64 },
                  "bones": [
                    { "name": "skel_root", "cubes": [{ "origin": [-1, 0, -1], "size": [2, 16, 2], "uv": [0, 0] }] }
                  ]
                }
              ]
            }
        """.trimIndent()

        val res = StreamingModelLoader.parseModelString(craftOnTitanPolyGeo)
        assertNull("Expected no parse error: ${res.errorMessage}", res.errorMessage)
        val mesh = requireNotNull(res.mesh)
        assertEquals(2, res.availableGeometries.size)
        assertEquals("geometry.titan.attack", res.selectedGeometryId)
        assertEquals(1, mesh.cubeCount)
        assertEquals(3, mesh.polyCount) // 1 quad + 1 pentagon + 1 triangle = 3 polys
        // quad=2 tris + pentagon=3 tris + tri=1 tri + 1 cube(12 tris) = 18 tris => 54 indices
        assertTrue("Expected non-zero triangles for poly_mesh + mixed cube", mesh.triangleIndexCount >= 54)
        assertEquals(1, res.locatorsCount)

        // Verify normalized_uvs=false converts pixel UV [32, 0] on 64x64 to u=0.5
        val hasHalfU = (0 until mesh.vertexCount).any { idx ->
            val u = mesh.vertices[idx * BakedModelMesh.FLOATS_PER_VERTEX + 6]
            kotlin.math.abs(u - 0.5f) < 0.01f
        }
        assertTrue("Expected pixel UV normalization on poly_mesh", hasHalfU)

        // Switch to secondary skeleton geometry variant
        val skelRes = StreamingModelLoader.parseModelString(craftOnTitanPolyGeo, targetGeometryId = "geometry.titan.attack:skeleton")
        assertNull(skelRes.errorMessage)
        assertEquals("geometry.titan.attack:skeleton", skelRes.selectedGeometryId)
        assertEquals(1, skelRes.mesh!!.cubeCount)
    }

    @Test
    fun `stray client_entity inside models folder reports friendly actionable message and geo zip loads`() {
        val strayClientEntity = """
            {
              "format_version": "1.10.0",
              "minecraft:client_entity": {
                "description": { "identifier": "titan:stray", "geometry": { "default": "geometry.titan" } }
              }
            }
        """.trimIndent()
        val strayRes = StreamingModelLoader.parseModelString(strayClientEntity)
        assertNotNull(strayRes.errorMessage)
        assertTrue(strayRes.errorMessage!!.contains("Entity Preview", ignoreCase = true))

        // .geo.zip fixture
        val zipFile = Files.createTempFile("craft_titan_", ".geo.zip").toFile()
        try {
            ZipOutputStream(zipFile.outputStream()).use { zos ->
                zos.putNextEntry(ZipEntry("titan_zip.geo.json"))
                zos.write(
                    """{"format_version":"1.12.0","minecraft:geometry":[{"description":{"identifier":"geometry.zipped.titan"},"bones":[{"name":"root","cubes":[{"origin":[-2,0,-2],"size":[4,8,4],"uv":[0,0]}]}]}]}"""
                        .toByteArray()
                )
                zos.closeEntry()
            }
            val parsedZip = StreamingModelLoader.parseModelFile(zipFile)
            assertNull(parsedZip.errorMessage)
            assertEquals("geometry.zipped.titan", parsedZip.selectedGeometryId)
            assertEquals(1, parsedZip.mesh!!.cubeCount)
        } finally {
            zipFile.delete()
        }
    }

    // -------------------------------------------------------------------------
    // PART 1 & 5: Pure Titans (200-unit scale framing, 1024x1024 texWidth, scale 0.7)
    // -------------------------------------------------------------------------
    @Test
    fun `pure titans 200u giant model auto-frames camera and scales bounds cleanly`() = runTest {
        val giantGeo = """
            {
              "format_version": "1.12.0",
              "minecraft:geometry": [
                {
                  "description": {
                    "identifier": "geometry.pure.colossal",
                    "texture_width": 1024,
                    "texture_height": 1024
                  },
                  "bones": [
                    {
                      "name": "colossal_torso",
                      "pivot": [0, 100, 0],
                      "cubes": [
                        { "origin": [-30, 0, -20], "size": [60, 200, 40], "uv": [0, 0] }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
        val res = StreamingModelLoader.parseModelString(giantGeo)
        assertNull(res.errorMessage)
        val mesh = requireNotNull(res.mesh)
        assertEquals(1024, mesh.textureWidth)

        val renderer = BedrockModelGlRenderer()
        renderer.setBakedMesh(mesh, resetCamera = true)
        assertTrue("Expected modelRadius > 90 for 200u titan, got ${renderer.modelRadius}", renderer.modelRadius > 90f)
        assertTrue("Expected auto-framed distance > 200, got ${renderer.distance}", renderer.distance > 200f)
        assertTrue("Expected dynamic maxZoomDistance > 1000, got ${renderer.maxZoomDistance}", renderer.maxZoomDistance > 1000f)
        assertEquals(100f, renderer.targetY, 1f)

        // EntityPreviewEngine evaluates client entity scale 0.7
        val proj = workspaceManager.createProject("PureTitans", "Test", ProjectTemplate.BLANK, MinecraftTargetVersion.MC_1_21_60)
        workspaceManager.writeText(proj, "${proj.rpDirName}/models/entity/colossal.geo.json", giantGeo)
        workspaceManager.writeText(
            proj,
            "${proj.rpDirName}/entity/colossal.entity.json",
            """
                {
                  "format_version": "1.10.0",
                  "minecraft:client_entity": {
                    "description": {
                      "identifier": "pure:colossal",
                      "geometry": { "default": "geometry.pure.colossal" },
                      "textures": { "default": "textures/entity/colossal" },
                      "scripts": { "scale": "0.7" }
                    }
                  }
                }
            """.trimIndent()
        )
        val catalog = EntityPreviewEngine(workspaceManager, BedrockModelParser(json), json).loadCatalog(proj)
        assertEquals(1, catalog.entities.size)
        val engine = EntityPreviewEngine(workspaceManager, BedrockModelParser(json), json)
        val frame = engine.evaluateEntityFrame(catalog.entities.first(), catalog, MolangContext(), emptyMap(), mesh)
        assertEquals(0.7f, frame.effectiveScale, 0.01f)
    }

    // -------------------------------------------------------------------------
    // PART 2: Zero False Version Warnings (AUTO vs LATEST vs PINNED)
    // -------------------------------------------------------------------------
    @Test
    fun `modern 1_26_60 and 1_21_90 addon produces zero warnings in AUTO and LATEST modes`() = runTest {
        val proj = workspaceManager.createProject("WheelAdaptation", "Test", ProjectTemplate.BLANK, MinecraftTargetVersion.MC_1_21_0)
        workspaceManager.writeText(
            proj,
            "${proj.bpDirName}/manifest.json",
            """
                {
                  "format_version": 2,
                  "header": {
                    "name": "Wheel BP",
                    "description": "Test",
                    "uuid": "aaaaaaaa-1111-4111-8111-111111111111",
                    "version": [1, 3, 1],
                    "min_engine_version": [1, 26, 60]
                  },
                  "modules": [{ "type": "data", "uuid": "bbbbbbbb-2222-4222-8222-222222222222", "version": [1, 3, 1] }]
                }
            """.trimIndent()
        )
        workspaceManager.writeText(
            proj,
            "${proj.bpDirName}/items/adaptation_config.json",
            """
                {
                  "format_version": "1.21.90",
                  "minecraft:item": {
                    "description": { "identifier": "wheel:config" },
                    "components": { "minecraft:custom_future_component": { "power": 99 } }
                  }
                }
            """.trimIndent()
        )

        // Default AUTO mode: 0 version warnings, 0 unknown component warnings
        val autoIssues = validator.validateProject(proj, StudioSettings(validationMode = ValidationTargetMode.AUTO))
        assertTrue(
            "Expected 0 version/component warnings in AUTO mode, got: ${autoIssues.map { it.ruleCode + ":" + it.message }}",
            autoIssues.none { it.ruleCode == "MC_VERSION_COMPAT" || it.message.contains("component", true) }
        )

        // LATEST mode: 0 version warnings
        val latestIssues = validator.validateProject(proj, StudioSettings(validationMode = ValidationTargetMode.LATEST))
        assertTrue(latestIssues.none { it.ruleCode == "MC_VERSION_COMPAT" })

        // PINNED 1.21.0 mode: emits INFO (not WARNING unless user elevates severity)
        val pinnedIssues = validator.validateProject(
            proj,
            StudioSettings(validationMode = ValidationTargetMode.PINNED, pinnedValidationVersion = "1.21.0")
        )
        val compat = pinnedIssues.filter { it.ruleCode == "MC_VERSION_COMPAT" }
        assertTrue("Expected INFO notice when pinned to 1.21.0", compat.isNotEmpty())
        assertTrue(compat.all { it.severity == ValidationSeverity.INFO })
    }

    // -------------------------------------------------------------------------
    // PART 3: Project Removal, Restore & 30-Day Trash Expiry
    // -------------------------------------------------------------------------
    @Test
    fun `project trash move restore remove-from-list and 30-day purge work reliably`() = runTest {
        val proj = workspaceManager.createProject("TrashTest", "Desc", ProjectTemplate.BLANK, MinecraftTargetVersion.MC_1_21_60)
        val history = VersionHistoryManager(db.snapshotDao(), workspaceManager, com.example.data.archive.AddonArchiveManager(context, workspaceManager, validator, settingsStore, json))
        history.createSnapshot(proj, "Snap1", isAuto = false)
        val rootDir = File(proj.rootPath)
        assertTrue(rootDir.exists())

        // 1. Move to Trash (preserve snapshots when deleteExtras = false)
        val trashEntry = workspaceManager.moveProjectToTrash(proj.id, deleteExtras = false)
        assertNotNull(trashEntry)
        assertFalse(rootDir.exists())
        assertTrue(File(trashEntry!!.trashDirPath).exists())
        assertNull(workspaceManager.getProject(proj.id))

        // 2. Restore from Trash -> restores files & Room project record
        val restored = workspaceManager.restoreFromTrash(trashEntry.trashId)
        assertNotNull(restored)
        assertTrue(File(restored!!.rootPath).exists())
        assertTrue(workspaceManager.trashItemsFlow.value.isEmpty())

        // 3. Remove from list only -> keeps files on device
        val listOnlyProj = workspaceManager.createProject("ListOnly", "Desc", ProjectTemplate.BLANK, MinecraftTargetVersion.MC_1_21_60)
        workspaceManager.removeProjectFromListOnly(listOnlyProj.id)
        assertNull(workspaceManager.getProject(listOnlyProj.id))
        assertTrue("Expected files preserved on disk after Remove From List Only", File(listOnlyProj.rootPath).exists())

        // 4. Purge expired entries (> 30 days)
        val expiredEntry = workspaceManager.moveProjectToTrash(restored.id, deleteExtras = true)!!
        val purged = workspaceManager.purgeExpiredTrash(nowMs = expiredEntry.expiresAt + 1000L)
        assertEquals(1, purged)
        assertFalse(File(expiredEntry.trashDirPath).exists())
    }

    // -------------------------------------------------------------------------
    // PART 6: Full Molang AST Evaluator
    // -------------------------------------------------------------------------
    @Test
    fun `molang AST evaluator handles strings arrays structs loops null coalescing ternary and errors`() {
        val ctx = MolangContext(animTime = 1.0f, groundSpeed = 2.0f)

        // Degree trig
        assertEquals(1f, MolangEvaluator.evaluate("math.sin(90)", ctx), 1e-4f)

        // Null coalescing & ternary + string literal
        val strRes = MolangEvaluator.evalFull("(v.mode ?? 0) == 0 ? 'titan:armored' : 'titan:normal'", ctx)
        assertNull(strRes.errorMessage)
        assertEquals(MolangValue.Str("titan:armored"), strRes.value)

        // Array literal + indexing
        val arrRes = MolangEvaluator.evalFull("[10, 20, 30][1]", ctx)
        assertEquals(20f, arrRes.asFloat, 1e-4f)

        // Nested struct assignment & lookup
        val structRes = MolangEvaluator.evalFull("v.titan.hp = 42; return v.titan.hp;", ctx)
        assertEquals(42f, structRes.asFloat, 1e-4f)

        // loop() + return
        val loopRes = MolangEvaluator.evalFull("t.sum = 0; loop(4, { t.sum = t.sum + 3; }); return t.sum", ctx)
        assertEquals(12f, loopRes.asFloat, 1e-4f)

        // for_each()
        val feRes = MolangEvaluator.evalFull("t.acc = 0; for_each(v.n, [2, 4, 6], { t.acc = t.acc + v.n; }); return t.acc", ctx)
        assertEquals(12f, feRes.asFloat, 1e-4f)

        // Syntax error offset
        val errRes = MolangEvaluator.evalFull("math.sin(90", ctx)
        assertNotNull(errRes.errorMessage)
        assertTrue(errRes.errorPosition >= 0)
    }

    // -------------------------------------------------------------------------
    // PART 7: Dependency Graph Engine (links, broken refs, orphans, impact, exports)
    // -------------------------------------------------------------------------
    @Test
    fun `dependency graph indexes pack links detects broken refs and computes delete impact`() = runTest {
        val proj = workspaceManager.createProject("GraphTest", "Test", ProjectTemplate.CUSTOM_ENTITY, MinecraftTargetVersion.MC_1_21_60)
        // Add an orphan unused texture and a broken reference inside client entity
        workspaceManager.writeBytes(proj, "${proj.rpDirName}/textures/entity/orphan_skin.png", byteArrayOf(1, 2, 3))
        val bpFiles = workspaceManager.listFiles(proj).filter { !it.isDirectory }.map { it.relativePath }
        val rpCe = bpFiles.first { it.contains("/entity/") }
        val orig = workspaceManager.readText(proj, rpCe)
        workspaceManager.writeText(
            proj,
            rpCe,
            orig.replace("textures/entity/", "textures/entity/missing_")
        )

        val engine = DependencyGraphEngine(workspaceManager, json)
        val graph = engine.buildOrGetGraph(proj)
        assertTrue(graph.nodes.isNotEmpty())
        assertTrue(graph.edges.isNotEmpty())
        assertTrue("Expected broken texture reference detected", graph.brokenEdges.isNotEmpty())
        assertTrue("Expected orphan_skin.png detected in orphans", graph.orphanNodes.any { it.label == "orphan_skin.png" })

        val geoNode = graph.nodes.first { it.filePath?.endsWith(".geo.json") == true }
        val impact = engine.analyzeDeleteImpact(graph, setOf(geoNode.filePath!!))
        assertTrue("Deleting geometry should impact client entity", impact.brokenEdgesCount > 0)
        assertTrue(impact.impactedNodes.isNotEmpty())

        assertTrue(engine.exportJson(graph).contains("\"nodes\""))
        assertTrue(engine.exportMermaid(graph).startsWith("flowchart LR"))
        assertTrue(engine.exportSvg(graph).contains("<svg"))
        assertTrue(engine.buildCompactAiSummary(graph).contains("DEPENDENCY GRAPH"))
    }
}
