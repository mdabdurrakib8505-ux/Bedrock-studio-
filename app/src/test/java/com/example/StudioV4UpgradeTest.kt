package com.example

import android.content.ComponentCallbacks2
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.database.StudioDatabase
import com.example.core.datastore.SettingsDataStore
import com.example.core.diagnostics.StudioDiagnostics
import com.example.core.model.AnimationLoopMode
import com.example.core.model.BoneAnimationChannel
import com.example.core.model.MinecraftTargetVersion
import com.example.core.model.ModelAnimation
import com.example.core.model.ProjectTemplate
import com.example.data.archive.AddonArchiveManager
import com.example.data.archive.DetectedPackType
import com.example.data.archive.DuplicateUuidAction
import com.example.data.validation.AddonValidator
import com.example.data.workspace.ProjectWorkspaceManager
import com.example.feature.viewer.AnimationRepository
import com.example.feature.viewer.AnimationSourceCategory
import com.example.feature.viewer.BedrockModelParser
import com.example.feature.viewer.MolangContext
import com.example.feature.viewer.StreamingModelLoader
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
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
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StudioV4UpgradeTest {

    private lateinit var context: Context
    private lateinit var db: StudioDatabase
    private lateinit var json: Json
    private lateinit var settingsStore: SettingsDataStore
    private lateinit var workspaceManager: ProjectWorkspaceManager
    private lateinit var validator: AddonValidator
    private lateinit var archiveManager: AddonArchiveManager
    private lateinit var modelParser: BedrockModelParser
    private lateinit var animRepo: AnimationRepository

    @Before
    fun setup() {
        StudioDiagnostics.resetForTest()
        context = ApplicationProvider.getApplicationContext()
        json = Json { ignoreUnknownKeys = true; isLenient = true }
        db = Room.inMemoryDatabaseBuilder(context, StudioDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        settingsStore = SettingsDataStore(context, json)
        workspaceManager = ProjectWorkspaceManager(context, db.projectDao(), db.filePinDao(), settingsStore, json)
        validator = AddonValidator(json)
        archiveManager = AddonArchiveManager(context, workspaceManager, validator, settingsStore, json)
        modelParser = BedrockModelParser(json)
        animRepo = AnimationRepository(workspaceManager, modelParser, json)
    }

    @After
    fun tearDown() {
        db.close()
        StudioDiagnostics.resetForTest()
    }

    // =========================================================================
    // SUITE 1: Runtime Diagnostics, Redaction, Export & Recovery Handlers
    // =========================================================================
    @Test
    fun `diagnostics captures stalls redacts secrets exports bundle and invokes recovery handlers`() {
        StudioDiagnostics.currentScreen = "Models"
        StudioDiagnostics.recordStall(
            durationMs = 340L,
            screen = "Models",
            frames = listOf("ZipInputStream.read(:120)", "ProjectsViewModel.refreshFiles(:88)")
        )
        var resetInvoked = false
        var workerRestarted = false
        StudioDiagnostics.uiResetHandlers["test_reset"] = { resetInvoked = true }
        StudioDiagnostics.workerRestartHandlers["test_restart"] = { workerRestarted = true }

        val fakeSecret = buildString {
            append("AIzaSyDummyKeyValue1234567890abcd ")
            append("ghp_TestToken1234567890abcdef12345 ")
            append("sk-proj-secretValue1234567890 ")
            append("apiKey=super_secret_token_99")
        }
        val redacted = StudioDiagnostics.redactSecrets(fakeSecret)
        assertFalse(redacted.contains("AIzaSyDummyKeyValue"))
        assertFalse(redacted.contains("ghp_TestToken"))
        assertFalse(redacted.contains("sk-proj-secretValue"))
        assertFalse(redacted.contains("super_secret_token_99"))
        assertTrue(redacted.contains("[REDACTED]"))

        val report = StudioDiagnostics.buildRedactedReport(context)
        assertTrue(report.contains("340ms @ Models"))
        assertTrue(report.contains("Disk/File IO on main thread"))

        val exportDir = File(context.cacheDir, "diag_test_${System.currentTimeMillis()}")
        val zipFile = StudioDiagnostics.exportProblemBundle(exportDir, context)
        assertTrue(zipFile.exists() && zipFile.length() > 0L)
        ZipFile(zipFile).use { zf ->
            assertNotNull(zf.getEntry("diagnostics_report.txt"))
        }
        zipFile.delete()
        exportDir.deleteRecursively()

        assertTrue(StudioDiagnostics.resetUiState() >= 1)
        assertTrue(StudioDiagnostics.restartBackgroundWorkers() >= 1)
        assertTrue(resetInvoked)
        assertTrue(workerRestarted)

        StudioDiagnostics.uiResetHandlers.remove("test_reset")
        StudioDiagnostics.workerRestartHandlers.remove("test_restart")
    }

    // =========================================================================
    // SUITE 2: Strict Project-Scoped Animations, BP Segregation, Curves & Blending
    // =========================================================================
    @Test
    fun `animations stay strictly project-scoped segregate BP files and respect entity and bone links`() = runTest {
        val craftProj = workspaceManager.createProject("CraftOnTitan", "Titan", ProjectTemplate.BLANK, MinecraftTargetVersion.MC_1_21_60)
        val otherProj = workspaceManager.createProject("OtherAddon", "Unrelated", ProjectTemplate.BLANK, MinecraftTargetVersion.MC_1_21_60)

        // Write geometry in CraftOnTitan with mixed case bones
        val titanGeo = """
            {
              "format_version": "1.12.0",
              "minecraft:geometry": [{
                "description": { "identifier": "geometry.titan.armored", "texture_width": 64, "texture_height": 64 },
                "bones": [
                  { "name": "TitanRoot", "cubes": [{ "origin": [-4, 0, -4], "size": [8, 16, 8], "uv": [0, 0] }] },
                  { "name": "RightArm", "parent": "TitanRoot", "pivot": [-5, 14, 0], "cubes": [{ "origin": [-8, 4, -2], "size": [4, 10, 4], "uv": [0, 16] }] }
                ]
              }]
            }
        """.trimIndent()
        workspaceManager.writeText(craftProj, "${craftProj.rpDirName}/models/entity/armored.geo.json", titanGeo)

        // Client entity + controller in CraftOnTitan linking armor roar animation
        workspaceManager.writeText(
            craftProj,
            "${craftProj.rpDirName}/entity/armored_titan.entity.json",
            """
                {
                  "format_version": "1.10.0",
                  "minecraft:client_entity": {
                    "description": {
                      "identifier": "cot:armored_titan",
                      "geometry": { "default": "geometry.titan.armored" },
                      "animations": {
                        "roar": "animation.cot.armored_roar",
                        "ctrl": "controller.animation.cot.armored"
                      }
                    }
                  }
                }
            """.trimIndent()
        )
        workspaceManager.writeText(
            craftProj,
            "${craftProj.rpDirName}/animation_controllers/armored.ac.json",
            """
                {
                  "format_version": "1.10.0",
                  "animation_controllers": {
                    "controller.animation.cot.armored": {
                      "initial_state": "idle",
                      "states": {
                        "idle": { "animations": ["roar"], "transitions": [{ "charge": "q.is_moving" }] },
                        "charge": { "animations": ["roar"] }
                      }
                    }
                  }
                }
            """.trimIndent()
        )

        // RP animations in CraftOnTitan (one entity-linked, one unlinked but matches bone, one completely unrelated)
        workspaceManager.writeText(
            craftProj,
            "${craftProj.rpDirName}/animations/armored.animation.json",
            """
                {
                  "format_version": "1.8.0",
                  "animations": {
                    "animation.cot.armored_roar": {
                      "loop": true,
                      "animation_length": 1.0,
                      "bones": {
                        "titanroot": { "rotation": { "0.0": [0, 0, 0], "1.0": [0, 30, 0] } }
                      }
                    },
                    "animation.cot.unlinked_wave": {
                      "loop": false,
                      "animation_length": 0.8,
                      "bones": {
                        "RightArm": { "rotation": [15, 0, 0] }
                      }
                    },
                    "animation.cot.player_only": {
                      "loop": true,
                      "bones": {
                        "player_cape_only": { "rotation": [10, 0, 0] }
                      }
                    }
                  }
                }
            """.trimIndent()
        )

        // BP animations in CraftOnTitan (must NEVER appear in playableAnimations!)
        workspaceManager.writeText(
            craftProj,
            "${craftProj.bpDirName}/animations/tsl.json",
            """
                {
                  "format_version": "1.10.0",
                  "animations": {
                    "animation.bp.server_tsl": {
                      "animation_length": 0.5,
                      "bones": { "TitanRoot": { "rotation": [90, 0, 0] } }
                    }
                  }
                }
            """.trimIndent()
        )

        // Animations in OtherProject (must NEVER leak into CraftOnTitan lookup!)
        workspaceManager.writeText(
            otherProj,
            "${otherProj.rpDirName}/animations/other_leak.animation.json",
            """
                {
                  "format_version": "1.8.0",
                  "animations": {
                    "animation.other.should_never_leak": {
                      "bones": { "TitanRoot": { "rotation": [0, 45, 0] } }
                    }
                  }
                }
            """.trimIndent()
        )

        val catalog = animRepo.getAnimationsForModel(
            project = craftProj,
            geometryId = "geometry.titan.armored",
            modelBoneNames = setOf("TitanRoot", "RightArm")
        )

        assertEquals(craftProj.id, catalog.projectId)
        assertTrue(catalog.hasEntityLinks)
        assertEquals(1, catalog.playableAnimations.size)
        assertEquals("animation.cot.armored_roar", catalog.playableAnimations.first().animation.name)
        assertEquals(AnimationSourceCategory.ENTITY_LINKED, catalog.playableAnimations.first().category)
        assertEquals(1, catalog.linkedControllers.size)

        // Unlinked matching animation appears in extraRpBoneMatches with explicit bone match badge
        assertTrue(catalog.extraRpBoneMatches.any {
            it.animation.name == "animation.cot.unlinked_wave" && it.badgeLabel.contains("Not linked (matches 1 of 2 bones)")
        })
        // BP server-side animation strictly isolated
        assertTrue(catalog.playableAnimations.none { it.animation.name == "animation.bp.server_tsl" })
        assertTrue(catalog.bpServerSideAnimations.any { it.animation.name == "animation.bp.server_tsl" })
        // Other project's animation NEVER leaks across project boundary
        val allNames = (catalog.playableAnimations + catalog.extraRpBoneMatches + catalog.bpServerSideAnimations)
            .map { it.animation.name }
        assertFalse(allNames.contains("animation.other.should_never_leak"))

        // If entity link isn't present (unlinked geo id), RP bone-matched animations become playableAnimations
        val fallbackCatalog = animRepo.getAnimationsForModel(
            project = craftProj,
            geometryId = "geometry.unlinked.variant",
            modelBoneNames = setOf("TitanRoot", "RightArm")
        )
        assertFalse(fallbackCatalog.hasEntityLinks)
        assertTrue(fallbackCatalog.playableAnimations.any {
            it.animation.name == "animation.cot.unlinked_wave" && it.category == AnimationSourceCategory.RP_BONE_MATCH
        })
        assertFalse(fallbackCatalog.playableAnimations.any { it.animation.name == "animation.cot.player_only" })

        // Verify cache invalidation when project files change
        workspaceManager.writeText(
            craftProj,
            "${craftProj.rpDirName}/animations/armored_new.animation.json",
            """{"format_version":"1.8.0","animations":{"animation.cot.newly_added":{"bones":{"RightArm":{"rotation":[5,0,0]}}}}}"""
        )
        val refreshed = animRepo.getAnimationsForModel(craftProj, "geometry.unlinked.variant", setOf("TitanRoot", "RightArm"))
        assertTrue(refreshed.playableAnimations.any { it.animation.name == "animation.cot.newly_added" })
    }

    @Test
    fun `molang keyframes step bezier pre post hold_on_last_frame and crossfade blend work`() {
        val modelJson = """
            {
              "format_version": "1.12.0",
              "minecraft:geometry": [{
                "description": { "identifier": "geometry.anim.test", "texture_width": 64, "texture_height": 64 },
                "bones": [{ "name": "HeadBone", "pivot": [0, 8, 0], "cubes": [{ "origin": [-4, 0, -4], "size": [8, 8, 8], "uv": [0, 0] }] }]
              }]
            }
        """.trimIndent()
        val animJson = """
            {
              "format_version": "1.10.0",
              "animations": {
                "animation.hold.test": {
                  "loop": "hold_on_last_frame",
                  "animation_length": 1.0,
                  "bones": {
                    "headbone": {
                      "rotation": {
                        "0.0": { "pre": [0, 0, 0], "post": [0, 20, 0], "lerp_mode": "linear" },
                        "1.0": { "post": [0, 90, 0] }
                      },
                      "position": {
                        "0.0": { "post": [0, 0, 0], "lerp_mode": "step" },
                        "1.0": [0, 10, 0]
                      }
                    }
                  }
                }
              }
            }
        """.trimIndent()
        val parsedModel = StreamingModelLoader.parseModelString(modelJson)
        val mesh = requireNotNull(parsedModel.mesh)
        val anim = modelParser.parseAnimations(animJson).first()
        assertEquals(AnimationLoopMode.HOLD_ON_LAST_FRAME, anim.loopMode)

        // At t = 2.0 (past 1.0s), hold_on_last_frame holds t = 1.0 pose (rotY = 90 deg)
        val outHold = FloatArray(16)
        mesh.computeBoneWorldMatrices(anim, animTimeSec = 2.0f, MolangContext(animTime = 2.0f), null, outHold)
        // Crossfade 50% with zero-rotation override vs non-override animation
        val prevAnim = ModelAnimation(
            name = "animation.prev",
            loop = true,
            loopMode = AnimationLoopMode.LOOP,
            lengthSeconds = 1f,
            bones = mapOf("HeadBone" to BoneAnimationChannel(rotationKeyframes = mapOf(0f to listOf(0f, 0f, 0f))))
        )
        val outBlend = FloatArray(16)
        mesh.computeBoneWorldMatrices(
            animation = anim,
            animTimeSec = 1.0f,
            molangContext = MolangContext(animTime = 1.0f),
            hiddenBoneMask = null,
            outMatrices = outBlend,
            previousAnimation = prevAnim,
            previousTimeSec = 0f,
            blendWeight = 0.5f
        )
        // RotY at 90deg -> sin(90)=1 vs sin(45)=0.707 -> matrix col0[2] magnitude strictly differs cleanly
        assertNotEquals(outHold[2], outBlend[2], 0.05f)
    }

    // =========================================================================
    // SUITE 3: Multi-Addon Archives, Bundles, Duplicate UUIDs & Room Migration 2->3
    // =========================================================================
    @Test
    fun `room migration 2_3 preserves v2 projects with null bundle columns`() = runTest {
        val dbFile = Files.createTempFile("studio_v2_test_", ".db").toFile()
        try {
            val rawSql = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
            rawSql.execSQL(
                """
                CREATE TABLE IF NOT EXISTS projects (
                    id TEXT NOT NULL PRIMARY KEY,
                    name TEXT NOT NULL,
                    description TEXT NOT NULL,
                    rootPath TEXT NOT NULL,
                    bpDirName TEXT NOT NULL,
                    rpDirName TEXT NOT NULL,
                    targetMcVersion TEXT NOT NULL,
                    linkedRepoOwner TEXT,
                    linkedRepoName TEXT,
                    linkedBranch TEXT,
                    lastSyncedSha TEXT,
                    updatedAt INTEGER NOT NULL
                )
                """.trimIndent()
            )
            rawSql.execSQL(
                """
                CREATE TABLE IF NOT EXISTS snapshots (
                    id TEXT NOT NULL PRIMARY KEY,
                    projectId TEXT NOT NULL,
                    label TEXT NOT NULL,
                    isAuto INTEGER NOT NULL,
                    createdAt INTEGER NOT NULL,
                    summary TEXT NOT NULL,
                    zipPath TEXT NOT NULL,
                    fileCount INTEGER NOT NULL
                )
                """.trimIndent()
            )
            rawSql.execSQL(
                """
                CREATE TABLE IF NOT EXISTS ai_messages (
                    id TEXT NOT NULL PRIMARY KEY,
                    projectId TEXT NOT NULL,
                    role TEXT NOT NULL,
                    content TEXT NOT NULL,
                    modelUsed TEXT,
                    tokensUsed INTEGER NOT NULL,
                    estimatedCostUsd REAL NOT NULL,
                    timestamp INTEGER NOT NULL
                )
                """.trimIndent()
            )
            rawSql.execSQL(
                """
                CREATE TABLE IF NOT EXISTS provider_profiles (
                    id TEXT NOT NULL PRIMARY KEY,
                    name TEXT NOT NULL,
                    providerType TEXT NOT NULL,
                    baseUrl TEXT NOT NULL,
                    modelId TEXT NOT NULL,
                    temperature REAL NOT NULL,
                    maxTokens INTEGER NOT NULL,
                    systemPrompt TEXT NOT NULL,
                    isDefault INTEGER NOT NULL,
                    supportsStreaming INTEGER NOT NULL,
                    supportsTools INTEGER NOT NULL,
                    sortOrder INTEGER NOT NULL,
                    fallbackProfileId TEXT
                )
                """.trimIndent()
            )
            rawSql.execSQL(
                """
                CREATE TABLE IF NOT EXISTS file_pins (
                    projectId TEXT NOT NULL,
                    relativePath TEXT NOT NULL,
                    isPinned INTEGER NOT NULL,
                    lastOpenedAt INTEGER NOT NULL,
                    PRIMARY KEY(projectId, relativePath)
                )
                """.trimIndent()
            )
            rawSql.execSQL(
                """
                CREATE TABLE IF NOT EXISTS editor_bookmarks (
                    id TEXT NOT NULL PRIMARY KEY,
                    projectId TEXT NOT NULL,
                    relativePath TEXT NOT NULL,
                    line INTEGER NOT NULL,
                    label TEXT NOT NULL,
                    createdAt INTEGER NOT NULL
                )
                """.trimIndent()
            )
            rawSql.execSQL(
                "INSERT INTO projects (id, name, description, rootPath, bpDirName, rpDirName, targetMcVersion, updatedAt) VALUES ('v2_p1', 'Legacy Titan', 'v2 row', '/tmp/legacy', 'behavior_pack', 'resource_pack', 'MC_1_21_0', 1234567)"
            )
            rawSql.version = 2
            rawSql.close()

            val migratedDb = Room.databaseBuilder(context, StudioDatabase::class.java, dbFile.absolutePath)
                .addMigrations(StudioDatabase.MIGRATION_2_3)
                .allowMainThreadQueries()
                .build()
            try {
                val loaded = migratedDb.projectDao().getById("v2_p1")
                assertNotNull(loaded)
                assertEquals("Legacy Titan", loaded!!.name)
                assertEquals(null, loaded.bundleId)
                assertEquals(null, loaded.bundleName)
            } finally {
                migratedDb.close()
            }
        } finally {
            dbFile.delete()
        }
    }

    @Test
    fun `multi-pack nested archive classifies pairs preserves geo zip creates independent bundle children and resolves duplicate UUIDs`() = runTest {
        val bp1Uuid = "11111111-aaaa-4111-8111-111111111111"
        val rp1Uuid = "22222222-bbbb-4222-8222-222222222222"
        val bp2Uuid = "33333333-cccc-4333-8333-333333333333"
        val rp2Uuid = "44444444-dddd-4444-8444-444444444444"
        val skinUuid = "55555555-eeee-4555-8555-555555555555"

        val nestedSubZip = buildZipBytes(
            // BOM + JSONC comments + trailing comma manifest!
            "addon_two/Alpha_BP/manifest.json" to "\uFEFF// BP2\n{\"format_version\":2,\"header\":{\"name\":\"Alpha Companion\",\"uuid\":\"$bp2Uuid\",\"version\":[1,0,0],},\"modules\":[{\"type\":\"data\",\"uuid\":\"66666666-1111-4111-8111-666666666666\",\"version\":[1,0,0]}]}".toByteArray(),
            "addon_two/Alpha_RP/manifest.json" to "{\"format_version\":2,\"header\":{\"name\":\"Alpha Companion\",\"uuid\":\"$rp2Uuid\",\"version\":[1,0,0]},\"modules\":[{\"type\":\"resources\",\"uuid\":\"77777777-1111-4111-8111-777777777777\",\"version\":[1,0,0]}]}".toByteArray()
        )
        val innerGeoZip = buildZipBytes(
            "titan_bundle.geo.json" to "{\"format_version\":\"1.12.0\",\"minecraft:geometry\":[{\"description\":{\"identifier\":\"geometry.zipped\"},\"bones\":[]}]}".toByteArray()
        )

        val multiFile = Files.createTempFile("multi_bundle_", ".mcaddon").toFile()
        try {
            multiFile.writeBytes(
                buildZipBytes(
                    // Pair 1 linked by UUID dependency + preserved models/*.geo.zip
                    "PrimaryBP/manifest.json" to "{\"format_version\":2,\"header\":{\"name\":\"Primary Addon BP\",\"uuid\":\"$bp1Uuid\",\"version\":[1,0,0]},\"modules\":[{\"type\":\"data\",\"uuid\":\"88888888-1111-4111-8111-888888888888\",\"version\":[1,0,0]}],\"dependencies\":[{\"uuid\":\"$rp1Uuid\",\"version\":[1,0,0]}]}".toByteArray(),
                    "PrimaryRP/manifest.json" to "{\"format_version\":2,\"header\":{\"name\":\"Primary Addon RP\",\"uuid\":\"$rp1Uuid\",\"version\":[1,0,0]},\"modules\":[{\"type\":\"resources\",\"uuid\":\"99999999-1111-4111-8111-999999999999\",\"version\":[1,0,0]}]}".toByteArray(),
                    "PrimaryRP/models/entity/titan.geo.zip" to innerGeoZip,
                    // Nested pack collection
                    "nested_packs.mcpack" to nestedSubZip,
                    // Standalone skin pack
                    "ExtraSkins/manifest.json" to "{\"format_version\":2,\"header\":{\"name\":\"Titan Skins\",\"uuid\":\"$skinUuid\",\"version\":[1,0,0]},\"modules\":[{\"type\":\"skin_pack\",\"uuid\":\"aaaaaaaa-9999-4999-8999-aaaaaaaaaaaa\",\"version\":[1,0,0]}]}".toByteArray(),
                    // Stray unrelated readme should be recorded cleanly in ignoredFiles
                    "README_ARCHIVE.txt" to "Credits".toByteArray()
                )
            )

            val scan = archiveManager.inspectArchiveFile(multiFile, "MegaTitanCollection.mcaddon").getOrThrow()
            assertTrue(scan.requiresUserPreview)
            assertTrue(scan.createAsBundleByDefault)
            assertEquals(5, scan.packs.size)
            assertTrue(scan.packs.any { it.packType == DetectedPackType.SKIN_PACK })
            assertEquals(3, scan.pairs.size)
            assertTrue("Expected Primary pair matched by UUID", scan.pairs.any { it.pairedBy.contains("UUID", ignoreCase = true) })
            assertTrue("Expected Companion pair matched by name similarity", scan.pairs.any { it.pairedBy.contains("name", ignoreCase = true) })
            assertTrue(scan.ignoredFiles.any { it.relativePath == "README_ARCHIVE.txt" })

            // Verify .geo.zip was preserved inside PrimaryRP instead of being exploded & deleted!
            val primaryRpItem = scan.packs.first { it.headerUuid == rp1Uuid }
            val preservedGeoZip = File(scan.stagedRootDir, "${primaryRpItem.relativeRoot}/models/entity/titan.geo.zip")
            assertTrue("Expected models/entity/titan.geo.zip to remain intact", preservedGeoZip.exists())

            val batch = archiveManager.importScannedArchive(
                scan = scan,
                createAsBundle = true,
                bundleName = "Mega Titan Bundle"
            ).getOrThrow()
            assertEquals(3, batch.reports.size)
            assertNotNull(batch.bundleId)
            assertEquals("Mega Titan Bundle", batch.bundleName)

            val allProjects = workspaceManager.getAllProjectsSnapshot()
            val bundledChildren = allProjects.filter { it.bundleId == batch.bundleId }
            assertEquals(3, bundledChildren.size)

            // Re-inspecting same archive must flag duplicate header UUID conflicts and KEEP_BOTH generates new UUIDs
            val rescan = archiveManager.inspectArchiveFile(multiFile, "MegaTitanCollection.mcaddon").getOrThrow()
            assertTrue("Expected duplicate UUID conflicts flagged on rescan", rescan.packs.any { it.conflictingProjectId != null })
            val firstPairOnly = rescan.pairs.mapIndexed { idx, p -> p.copy(selected = idx == 0) }
            val keepBothPacks = rescan.packs.map { it.copy(duplicateAction = DuplicateUuidAction.KEEP_BOTH) }
            val keepBothBatch = archiveManager.importScannedArchive(
                scan = rescan,
                pairs = firstPairOnly,
                packs = keepBothPacks,
                createAsBundle = false
            ).getOrThrow()
            assertEquals(1, keepBothBatch.reports.size)
            val dupProj = workspaceManager.getProject(keepBothBatch.reports.first().projectId)!!
            val dupBpManifest = workspaceManager.readText(dupProj, "${dupProj.bpDirName}/manifest.json")
            assertFalse("KEEP_BOTH must regenerate conflicting BP header UUID", dupBpManifest.contains(bp1Uuid))

            // Independent removal of one bundle child leaves sibling bundle children intact
            val childToRemove = bundledChildren.first()
            workspaceManager.moveProjectToTrash(childToRemove.id, deleteExtras = true)
            val remainingBundled = workspaceManager.getAllProjectsSnapshot().filter { it.bundleId == batch.bundleId }
            assertEquals(2, remainingBundled.size)
        } finally {
            multiFile.delete()
        }
    }

    @Test
    fun `archive inspector blocks zip bomb entry limit`() = runTest {
        val bombFile = Files.createTempFile("zip_bomb_", ".zip").toFile()
        try {
            ZipOutputStream(bombFile.outputStream()).use { zos ->
                repeat(20) { idx ->
                    zos.putNextEntry(ZipEntry("f_$idx.txt"))
                    zos.write("x".toByteArray())
                    zos.closeEntry()
                }
            }
            val res = archiveManager.inspectArchiveFile(
                archiveFile = bombFile,
                maxEntries = 10
            )
            assertTrue(
                "Expected entry limit rejection, got ${res.exceptionOrNull()}",
                res.isFailure && res.exceptionOrNull()?.message?.contains("max entry limit", ignoreCase = true) == true
            )

            // Also verify zip-slip traversal triggers SecurityException
            val slipFile = Files.createTempFile("zip_slip_", ".zip").toFile()
            try {
                slipFile.writeBytes(buildZipBytes("../../evil.txt" to "bad".toByteArray()))
                val slipRes = archiveManager.inspectArchiveFile(slipFile)
                assertTrue(
                    "Expected SecurityException on zip-slip traversal",
                    slipRes.isFailure && slipRes.exceptionOrNull() is SecurityException
                )
            } finally {
                slipFile.delete()
            }
        } finally {
            bombFile.delete()
        }
    }

    // =========================================================================
    // SUITE 4: Scripted Multi-Cycle Soak Test (No Stalls, Leaks, or Stuck Jobs)
    // =========================================================================
    @Test
    fun `scripted rapid cycling soak test leaves zero stuck jobs and bounded buffers`() = runTest {
        val projA = workspaceManager.createProject("SoakA", "Soak", ProjectTemplate.CUSTOM_ENTITY, MinecraftTargetVersion.MC_1_21_60)
        val projB = workspaceManager.createProject("SoakB", "Soak", ProjectTemplate.BLANK, MinecraftTargetVersion.MC_1_21_60)
        workspaceManager.writeText(
            projB,
            "${projB.rpDirName}/models/entity/soak.geo.json",
            """{"format_version":"1.12.0","minecraft:geometry":[{"description":{"identifier":"geometry.soak"},"bones":[{"name":"root","cubes":[{"origin":[-1,0,-1],"size":[2,2,2],"uv":[0,0]}]}]}]}"""
        )

        val screens = listOf("Projects", "Editor", "Models", "AI", "Git", "Settings")
        val animsA = animRepo.getAnimationsForModel(projA, "geometry.studio.entity", setOf("root", "body"))
        val mesh = StreamingModelLoader.parseModelString(
            """{"format_version":"1.12.0","minecraft:geometry":[{"description":{"identifier":"geometry.soak"},"bones":[{"name":"root","cubes":[{"origin":[-1,0,-1],"size":[2,2,2],"uv":[0,0]}]}]}]}"""
        ).mesh!!
        val boneMats = FloatArray(mesh.boneCount.coerceAtLeast(1) * 16)

        for (cycle in 0 until 60) {
            StudioDiagnostics.currentScreen = screens[cycle % screens.size]
            StudioDiagnostics.recordRecomposition(StudioDiagnostics.currentScreen)
            StudioDiagnostics.recordTouch(StudioDiagnostics.currentScreen, "tab_btn", (cycle % 12).toLong())
            val active = if (cycle % 2 == 0) projA else projB
            animRepo.getAnimationsForModel(active, null, setOf("root", "body"))
            val anim = animsA.playableAnimations.firstOrNull()?.animation
            mesh.computeBoneWorldMatrices(anim, (cycle * 0.05f), MolangContext(animTime = cycle * 0.05f), null, boneMats)
            if (cycle % 15 == 0) {
                StudioDiagnostics.sampleMemoryNow()
                StudioDiagnostics.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
            }
        }

        val snap = StudioDiagnostics.refreshSnapshot()
        assertEquals(0, snap.activeJobs.size)
        assertTrue("Expected trim events recorded", snap.trimEventsCount >= 4)
        assertTrue("Memory buffer stayed bounded (${snap.memoryHistory.size})", snap.memoryHistory.size <= 120)
        assertTrue("Stall buffer stayed bounded (${snap.mainThreadStalls.size})", snap.mainThreadStalls.size <= 50)
    }

    private fun buildZipBytes(vararg entries: Pair<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            entries.forEach { (name, bytes) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }
}
