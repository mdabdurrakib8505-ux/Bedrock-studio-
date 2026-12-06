package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.database.StudioDatabase
import com.example.core.datastore.SettingsDataStore
import com.example.core.model.AddonProject
import com.example.core.model.DiffType
import com.example.core.model.MinecraftTargetVersion
import com.example.core.model.ProjectTemplate
import com.example.core.model.ValidationSeverity
import com.example.core.security.SecretStore
import com.example.data.ai.AgentOrchestrator
import com.example.data.ai.ProviderLlmClient
import com.example.data.archive.AddonArchiveManager
import com.example.data.github.GitHubActionsApi
import com.example.data.github.GitHubApi
import com.example.data.github.GitHubOAuthApi
import com.example.data.github.GitHubRepository
import com.example.data.history.DiffEngine
import com.example.data.history.VersionHistoryManager
import com.example.data.validation.AddonValidator
import com.example.data.workspace.ProjectTemplates
import com.example.data.workspace.ProjectWorkspaceManager
import com.example.feature.editor.CodeIntelligence
import com.example.feature.viewer.BedrockModelParser
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BedrockStudioUnitTests {

    private lateinit var context: Context
    private lateinit var db: StudioDatabase
    private lateinit var json: Json
    private lateinit var workspaceManager: ProjectWorkspaceManager
    private lateinit var validator: AddonValidator
    private lateinit var archiveManager: AddonArchiveManager

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        json = Json { ignoreUnknownKeys = true; isLenient = true }
        db = Room.inMemoryDatabaseBuilder(context, StudioDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val settingsStore = SettingsDataStore(context, json)
        workspaceManager = ProjectWorkspaceManager(context, db.projectDao(), db.filePinDao(), settingsStore, json)
        validator = AddonValidator(json)
        archiveManager = AddonArchiveManager(context, workspaceManager, validator, settingsStore, json)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `model parser parses valid geo json and reports line on error`() {
        val parser = BedrockModelParser(json)
        val ok = parser.parseGeometry(ProjectTemplates.sampleEntityGeoJson())
        assertNull(ok.errorMessage)
        val geo = requireNotNull(ok.geometry)
        assertEquals("geometry.studio.titan", geo.identifier)
        assertEquals(6, geo.bones.size)

        val bad = parser.parseGeometry("{\n  \"format_version\": \"1.12.0\",\n  \"bad\": [\n}")
        assertNotNull(bad.errorMessage)
    }

    @Test
    fun `validator detects duplicate UUIDs and missing header uuid`() {
        val dupJson = """
            {
              "format_version": 2,
              "header": { "name": "Test", "uuid": "11111111-1111-1111-1111-111111111111", "version": [1,0,0] },
              "modules": [{ "type": "data", "uuid": "11111111-1111-1111-1111-111111111111", "version": [1,0,0] }]
            }
        """.trimIndent()
        val issues = validator.lintManifest(json.parseToJsonElement(dupJson).jsonObject)
        assertTrue(issues.any { it.ruleCode == "UUID_CLASH" && it.severity == ValidationSeverity.ERROR })

        val missingUuid = """
            {
              "format_version": 2,
              "header": { "name": "Test", "version": [1,0,0] },
              "modules": [{ "type": "data", "uuid": "22222222-2222-2222-2222-222222222222", "version": [1,0,0] }]
            }
        """.trimIndent()
        val missingIssues = validator.lintManifest(json.parseToJsonElement(missingUuid).jsonObject)
        assertTrue(missingIssues.any { it.ruleCode == "MANIFEST_UUID_MISSING" })
    }

    @Test(expected = SecurityException::class)
    fun `unzipSafely blocks zip-slip path traversal`() {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("../../evil.txt"))
            zos.write("malicious".toByteArray())
            zos.closeEntry()
        }
        val dest = File(context.cacheDir, "zip_test_${System.nanoTime()}")
        try {
            archiveManager.unzipSafely(ByteArrayInputStream(baos.toByteArray()), dest)
        } finally {
            dest.deleteRecursively()
        }
    }

    @Test
    fun `diff engine computes added removed and unchanged lines`() {
        val oldText = "line1\nline2\nline3"
        val newText = "line1\nline2_edited\nline3\nline4"
        val diff = DiffEngine.computeLineDiff(oldText, newText)
        assertTrue(diff.any { it.type == DiffType.REMOVED && it.text == "line2" })
        assertTrue(diff.any { it.type == DiffType.ADDED && it.text == "line2_edited" })
        assertTrue(diff.any { it.type == DiffType.ADDED && it.text == "line4" })
        assertTrue(diff.any { it.type == DiffType.UNCHANGED && it.text == "line1" })
    }

    @Test
    fun `git blob sha1 matches canonical git hash`() {
        val retrofit = Retrofit.Builder()
            .baseUrl("https://api.github.com/")
            .addConverterFactory(MoshiConverterFactory.create())
            .build()
        val repo = GitHubRepository(
            context = context,
            gitHubApi = retrofit.create(GitHubApi::class.java),
            actionsApi = retrofit.create(GitHubActionsApi::class.java),
            oauthApi = retrofit.create(GitHubOAuthApi::class.java),
            secretStore = SecretStore(context),
            workspaceManager = workspaceManager,
            archiveManager = archiveManager,
            historyManager = VersionHistoryManager(db.snapshotDao(), workspaceManager, archiveManager),
            json = json
        )
        // Git object "hello\n" => e69de29... Wait: sha1("blob 6\0hello\n") = ce013625030ba8dba906f756967f9e9ca394464a
        val sha = repo.gitBlobSha1("hello\n".toByteArray())
        assertEquals("ce013625030ba8dba906f756967f9e9ca394464a", sha)
    }

    @Test
    fun `agent orchestrator stages write_file approval and runs read-only tools`() = runTest {
        val proj: AddonProject = workspaceManager.createProject(
            name = "AgentTest",
            description = "Test",
            template = ProjectTemplate.BLANK,
            mcVersion = MinecraftTargetVersion.MC_1_21_0
        )
        val settingsStore = SettingsDataStore(context, json)
        val historyManager = VersionHistoryManager(db.snapshotDao(), workspaceManager, archiveManager)
        val retrofit = Retrofit.Builder()
            .baseUrl("https://api.github.com/")
            .addConverterFactory(MoshiConverterFactory.create())
            .build()
        val ghRepo = GitHubRepository(
            context,
            retrofit.create(GitHubApi::class.java),
            retrofit.create(GitHubActionsApi::class.java),
            retrofit.create(GitHubOAuthApi::class.java),
            SecretStore(context),
            workspaceManager,
            archiveManager,
            historyManager,
            json
        )
        val orchestrator = AgentOrchestrator(
            llmClient = ProviderLlmClient(OkHttpClient(), json),
            profileDao = db.providerProfileDao(),
            messageDao = db.aiMessageDao(),
            secretStore = SecretStore(context),
            settingsDataStore = settingsStore,
            workspaceManager = workspaceManager,
            archiveManager = archiveManager,
            validator = validator,
            historyManager = historyManager,
            gitHubRepository = ghRepo,
            codeIntelligence = CodeIntelligence(),
            json = json
        )

        val (listOut, listPending) = orchestrator.executeReadOnlyToolOrStageWrite(proj, "list_files", "{}")
        assertNull(listPending)
        assertTrue(listOut.contains("manifest.json"))

        val (writeOut, writePending) = orchestrator.executeReadOnlyToolOrStageWrite(
            proj,
            "write_file",
            """{"path":"agenttest_bp/scripts/hello.js","content":"console.warn('hi');"}"""
        )
        assertNotNull(writePending)
        assertTrue(writeOut.contains("approval"))
        // File must not exist before approval
        assertFalseFile(File(proj.rootPath, "agenttest_bp/scripts/hello.js"))

        orchestrator.applyApprovedToolAction(proj, writePending!!, createSnapshotIfNeeded = true)
        assertTrue(File(proj.rootPath, "agenttest_bp/scripts/hello.js").exists())
    }

    private fun assertFalseFile(file: File) {
        assertTrue(!file.exists())
    }
}
