package com.example.data.github

import android.content.Context
import android.content.Intent
import android.util.Base64
import androidx.core.content.FileProvider
import com.example.core.model.AddonProject
import com.example.core.model.FileDiffSummary
import com.example.core.model.GitHubBranchInfo
import com.example.core.model.GitHubCommitInfo
import com.example.core.model.GitHubProjectConfig
import com.example.core.model.GitHubRepoInfo
import com.example.core.model.WorkflowArtifactInfo
import com.example.core.model.WorkflowRunInfo
import com.example.core.security.SecretStore
import com.example.data.archive.AddonArchiveManager
import com.example.data.history.DiffEngine
import com.example.data.history.VersionHistoryManager
import com.example.data.workspace.ProjectWorkspaceManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import retrofit2.HttpException
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipInputStream
import javax.inject.Inject
import javax.inject.Singleton

data class StagedPull(
    val tempRoot: File,
    val remoteSha: String,
    val diffs: List<FileDiffSummary>
)

data class LocalGitChange(
    val path: String,
    val status: String // ADDED, MODIFIED, DELETED
)

@Singleton
class GitHubRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val gitHubApi: GitHubApi,
    private val actionsApi: GitHubActionsApi,
    private val oauthApi: GitHubOAuthApi,
    private val secretStore: SecretStore,
    private val workspaceManager: ProjectWorkspaceManager,
    private val archiveManager: AddonArchiveManager,
    private val historyManager: VersionHistoryManager,
    private val json: Json
) {
    private val prettyJson = Json { prettyPrint = true; ignoreUnknownKeys = true }

    fun hasToken(): Boolean = !secretStore.getGitHubToken().isNullOrBlank()
    fun saveToken(token: String) = secretStore.saveGitHubToken(token)
    fun clearToken() = secretStore.clearGitHubToken()

    suspend fun verifyAuth(): Result<GhUser> = safeCall { gitHubApi.currentUser() }

    suspend fun requestDeviceCode(clientId: String): Result<GhDeviceCodeResponse> = safeCall {
        secretStore.saveGitHubOAuthClientId(clientId)
        oauthApi.requestDeviceCode(clientId)
    }

    suspend fun pollDeviceToken(clientId: String, deviceCode: String): Result<GhOAuthTokenResponse> = safeCall {
        val resp = oauthApi.pollAccessToken(clientId, deviceCode)
        if (!resp.accessToken.isNullOrBlank()) {
            secretStore.saveGitHubToken(resp.accessToken)
        }
        resp
    }

    suspend fun listRepos(): Result<List<GitHubRepoInfo>> = safeCall {
        gitHubApi.repos().map {
            GitHubRepoInfo(
                id = it.id,
                name = it.name,
                fullName = it.fullName,
                ownerLogin = it.owner.login,
                defaultBranch = it.defaultBranch,
                isPrivate = it.isPrivate,
                description = it.description
            )
        }
    }

    suspend fun createRepo(name: String, description: String, isPrivate: Boolean): Result<GitHubRepoInfo> = safeCall {
        val r = gitHubApi.createRepo(CreateRepoRequest(name = name, description = description, isPrivate = isPrivate))
        GitHubRepoInfo(r.id, r.name, r.fullName, r.owner.login, r.defaultBranch, r.isPrivate, r.description)
    }

    suspend fun listBranches(owner: String, repo: String): Result<List<GitHubBranchInfo>> = safeCall {
        gitHubApi.branches(owner, repo).map { GitHubBranchInfo(it.name, it.commit.sha) }
    }

    suspend fun createBranch(owner: String, repo: String, newBranch: String, fromBranch: String): Result<GitHubBranchInfo> = safeCall {
        val baseRef = gitHubApi.getRef(owner, repo, fromBranch)
        val created = gitHubApi.createRef(owner, repo, GhCreateRefRequest("refs/heads/$newBranch", baseRef.obj.sha))
        GitHubBranchInfo(newBranch, created.obj.sha)
    }

    suspend fun listCommits(owner: String, repo: String, branch: String): Result<List<GitHubCommitInfo>> = safeCall {
        gitHubApi.commits(owner, repo, branch).map {
            GitHubCommitInfo(
                sha = it.sha,
                message = it.commit.message,
                authorName = it.commit.author?.name ?: "Unknown",
                dateIso = it.commit.author?.date ?: ""
            )
        }
    }

    suspend fun getCommitChangedFiles(owner: String, repo: String, sha: String): Result<List<GhCommitFile>> = safeCall {
        gitHubApi.commitDetail(owner, repo, sha).files
    }

    fun readProjectConfig(project: AddonProject): GitHubProjectConfig? {
        val cfgFile = File(project.rootPath, ".studio/github.json")
        if (!cfgFile.exists()) return null
        return runCatching { json.decodeFromString<GitHubProjectConfig>(cfgFile.readText()) }.getOrNull()
    }

    suspend fun fetchFileAtRemoteHead(project: AddonProject, relativePath: String): Result<String> = safeCall {
        val cfg = readProjectConfig(project)
            ?: throw IllegalStateException("Project is not linked to a GitHub repository.")
        val cleanPath = relativePath.trimStart('/')
        gitHubApi.rawFileContent(cfg.owner, cfg.repo, cleanPath, cfg.branch).use { body ->
            body.string()
        }
    }

    suspend fun linkProjectToRepo(
        project: AddonProject,
        owner: String,
        repo: String,
        branch: String
    ) = withContext(Dispatchers.IO) {
        val existing = readProjectConfig(project)
        val cfg = GitHubProjectConfig(
            owner = owner,
            repo = repo,
            branch = branch,
            lastSyncedCommitSha = existing?.lastSyncedCommitSha,
            fileBlobShas = existing?.fileBlobShas ?: emptyMap()
        )
        writeProjectConfig(project, cfg)
        workspaceManager.updateProjectGitLink(project.id, owner, repo, branch, cfg.lastSyncedCommitSha)
    }

    fun generateDefaultGitignore(project: AddonProject) {
        val file = File(project.rootPath, ".gitignore")
        if (!file.exists()) {
            file.writeText(
                """
                # Bedrock Studio local state
                .studio/
                snapshots/
                *.mcaddon
                *.mcpack
                *.jks
                *.keystore
                .DS_Store
                """.trimIndent() + "\n"
            )
        }
    }

    suspend fun stagePull(project: AddonProject): Result<StagedPull> = safeCall {
        val cfg = readProjectConfig(project)
            ?: throw IllegalStateException("Project is not linked to a GitHub repository.")
        val ref = gitHubApi.getRef(cfg.owner, cfg.repo, cfg.branch)
        val body = gitHubApi.zipball(cfg.owner, cfg.repo, cfg.branch)
        val stageDir = File(context.cacheDir, "gh_pull_${UUID.randomUUID().toString().take(8)}")
        body.byteStream().use { archiveManager.unzipSafely(it, stageDir) }

        val topDirs = stageDir.listFiles()?.filter { it.isDirectory } ?: emptyList()
        val repoContentRoot = if (topDirs.size == 1) topDirs.first() else stageDir
        val projectRoot = File(project.rootPath)

        val incomingFiles = mutableMapOf<String, ByteArray>()
        repoContentRoot.walkTopDown()
            .onEnter { it.name != ".git" && it.name != ".studio" }
            .filter { it.isFile }
            .forEach { f ->
                incomingFiles[f.relativeTo(repoContentRoot).path.replace('\\', '/')] = f.readBytes()
            }

        val currentFiles = collectWorkspaceFiles(projectRoot)
        val allPaths = (incomingFiles.keys + currentFiles.keys).sorted()
        val diffs = mutableListOf<FileDiffSummary>()

        allPaths.forEach { rel ->
            val oldBytes = currentFiles[rel]
            val newBytes = incomingFiles[rel]
            if (oldBytes != null && newBytes != null && oldBytes.contentEquals(newBytes)) return@forEach
            val status = when {
                oldBytes == null -> "ADDED"
                newBytes == null -> "DELETED"
                else -> "MODIFIED"
            }
            val lines = if (isTextPath(rel)) {
                DiffEngine.computeLineDiff(oldBytes?.decodeToString() ?: "", newBytes?.decodeToString() ?: "")
            } else emptyList()
            diffs += FileDiffSummary(rel, status, lines)
        }

        StagedPull(repoContentRoot, ref.obj.sha, diffs)
    }

    suspend fun applyStagedPull(project: AddonProject, staged: StagedPull): Result<Int> = safeCall {
        val cfg = readProjectConfig(project)
            ?: throw IllegalStateException("Project is not linked to a GitHub repository.")
        historyManager.createSnapshot(project, "Auto before GitHub pull (${cfg.branch})", isAuto = true)

        val projectRoot = File(project.rootPath)
        var applied = 0
        val newShas = mutableMapOf<String, String>()

        staged.tempRoot.walkTopDown()
            .onEnter { it.name != ".git" && it.name != ".studio" }
            .filter { it.isFile }
            .forEach { f ->
                val rel = f.relativeTo(staged.tempRoot).path.replace('\\', '/')
                val dest = workspaceManager.resolveSafe(project, rel)
                dest.parentFile?.mkdirs()
                val bytes = f.readBytes()
                dest.writeBytes(bytes)
                newShas[rel] = gitBlobSha1(bytes)
                applied++
            }

        writeProjectConfig(
            project,
            cfg.copy(lastSyncedCommitSha = staged.remoteSha, fileBlobShas = newShas)
        )
        workspaceManager.updateProjectGitLink(project.id, cfg.owner, cfg.repo, cfg.branch, staged.remoteSha)
        staged.tempRoot.parentFile?.deleteRecursively()
        applied
    }

    fun computeLocalChanges(project: AddonProject): List<LocalGitChange> {
        val cfg = readProjectConfig(project) ?: return emptyList()
        val currentFiles = collectWorkspaceFiles(File(project.rootPath))
        val synced = cfg.fileBlobShas

        val changes = mutableListOf<LocalGitChange>()
        currentFiles.forEach { (rel, bytes) ->
            val sha = gitBlobSha1(bytes)
            val prevSha = synced[rel]
            when {
                prevSha == null -> changes += LocalGitChange(rel, "ADDED")
                prevSha != sha -> changes += LocalGitChange(rel, "MODIFIED")
            }
        }
        synced.keys.filter { it !in currentFiles }.forEach { deleted ->
            changes += LocalGitChange(deleted, "DELETED")
        }
        return changes.sortedBy { it.path }
    }

    suspend fun pushChanges(
        project: AddonProject,
        commitMessage: String,
        forceIfDiverged: Boolean = false
    ): Result<String> = safeCall {
        val cfg = readProjectConfig(project)
            ?: throw IllegalStateException("Project is not linked to a GitHub repository.")
        val changes = computeLocalChanges(project)
        if (changes.isEmpty()) throw IllegalStateException("No local changes to commit.")

        val headRef = gitHubApi.getRef(cfg.owner, cfg.repo, cfg.branch)
        val remoteHeadSha = headRef.obj.sha
        if (!forceIfDiverged && cfg.lastSyncedCommitSha != null && cfg.lastSyncedCommitSha != remoteHeadSha) {
            throw IllegalStateException("CONFLICT: Remote branch '${cfg.branch}' has newer commits. Pull first or force push.")
        }

        val headCommit = gitHubApi.getGitCommit(cfg.owner, cfg.repo, remoteHeadSha)
        val projectRoot = File(project.rootPath)
        val newShas = cfg.fileBlobShas.toMutableMap()
        val treeEntries = mutableListOf<GhTreeEntry>()

        changes.forEach { change ->
            if (change.status == "DELETED") {
                treeEntries += GhTreeEntry(path = change.path, sha = null)
                newShas.remove(change.path)
            } else {
                val file = workspaceManager.resolveSafe(project, change.path)
                val bytes = file.readBytes()
                val encoded = Base64.encodeToString(bytes, Base64.NO_WRAP)
                val blob = gitHubApi.createBlob(cfg.owner, cfg.repo, GhBlobRequest(encoded, "base64"))
                treeEntries += GhTreeEntry(path = change.path, sha = blob.sha)
                newShas[change.path] = gitBlobSha1(bytes)
            }
        }

        val newTree = gitHubApi.createTree(
            cfg.owner,
            cfg.repo,
            GhTreeRequest(baseTree = headCommit.tree.sha, tree = treeEntries)
        )
        val newCommit = gitHubApi.createCommit(
            cfg.owner,
            cfg.repo,
            GhCreateCommitRequest(
                message = commitMessage.ifBlank { "Update add-on via Bedrock Studio" },
                tree = newTree.sha,
                parents = listOf(remoteHeadSha)
            )
        )
        gitHubApi.updateRef(
            cfg.owner,
            cfg.repo,
            cfg.branch,
            GhUpdateRefRequest(sha = newCommit.sha, force = forceIfDiverged)
        )

        writeProjectConfig(
            project,
            cfg.copy(lastSyncedCommitSha = newCommit.sha, fileBlobShas = newShas)
        )
        workspaceManager.updateProjectGitLink(project.id, cfg.owner, cfg.repo, cfg.branch, newCommit.sha)
        newCommit.sha
    }

    suspend fun writeWorkflowFileToProject(project: AddonProject): String {
        val workflowRel = ".github/workflows/build.yml"
        workspaceManager.writeText(project, workflowRel, DEFAULT_WORKFLOW_YML)
        return workflowRel
    }

    suspend fun dispatchBuildWorkflow(owner: String, repo: String, branch: String): Result<Unit> = safeCall {
        val resp = actionsApi.dispatch(owner, repo, "build.yml", GhDispatchRequest(branch))
        if (!resp.isSuccessful) {
            throw IOException("Dispatch failed (${resp.code()}): ${resp.errorBody()?.string().orEmpty()}")
        }
    }

    suspend fun listWorkflowRuns(owner: String, repo: String, branch: String): Result<List<WorkflowRunInfo>> = safeCall {
        actionsApi.runs(owner, repo, branch).workflowRuns.map {
            WorkflowRunInfo(it.id, it.runNumber, it.status, it.conclusion, it.headBranch, it.headSha, it.createdAt, it.updatedAt)
        }
    }

    suspend fun listRunArtifacts(owner: String, repo: String, runId: Long): Result<List<WorkflowArtifactInfo>> = safeCall {
        actionsApi.artifacts(owner, repo, runId).artifacts.map {
            WorkflowArtifactInfo(it.id, it.name, it.sizeInBytes, it.expired)
        }
    }

    suspend fun fetchRunLogsSummary(owner: String, repo: String, runId: Long): Result<String> = safeCall {
        val body = actionsApi.runLogs(owner, repo, runId)
        val sb = StringBuilder()
        ZipInputStream(body.byteStream()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && entry.name.endsWith(".txt")) {
                    val content = zis.readBytes().decodeToString()
                    val tail = content.lines().takeLast(60).joinToString("\n")
                    if (tail.contains("error", ignoreCase = true) || tail.contains("FAILURE", ignoreCase = true)) {
                        sb.appendLine("=== ${entry.name} ===").appendLine(tail)
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        sb.toString().ifBlank { "Run completed with failure. Check full job logs on GitHub Actions." }
    }

    suspend fun downloadAndExtractApkArtifact(
        owner: String,
        repo: String,
        artifactId: Long
    ): Result<File> = safeCall {
        val body = actionsApi.downloadArtifact(owner, repo, artifactId)
        val outDir = File(context.filesDir, "apk_downloads/$artifactId").apply { mkdirs() }
        body.byteStream().use { archiveManager.unzipSafely(it, outDir) }
        outDir.walkTopDown().firstOrNull { it.isFile && it.extension.equals("apk", true) }
            ?: throw IOException("No .apk found inside downloaded artifact")
    }

    fun buildApkInstallIntent(apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun gitBlobSha1(bytes: ByteArray): String {
        val header = "blob ${bytes.size}\u0000".toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-1")
        digest.update(header)
        digest.update(bytes)
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun writeProjectConfig(project: AddonProject, cfg: GitHubProjectConfig) {
        val dir = File(project.rootPath, ".studio").apply { mkdirs() }
        File(dir, "github.json").writeText(prettyJson.encodeToString(cfg))
    }

    private fun collectWorkspaceFiles(root: File): Map<String, ByteArray> {
        val map = mutableMapOf<String, ByteArray>()
        if (!root.exists()) return map
        root.walkTopDown()
            .onEnter { it.name != ".git" && it.name != ".studio" && it.name != "snapshots" }
            .filter { it.isFile }
            .forEach { f ->
                map[f.relativeTo(root).path.replace('\\', '/')] = f.readBytes()
            }
        return map
    }

    private fun isTextPath(path: String): Boolean {
        val l = path.lowercase()
        return l.endsWith(".json") || l.endsWith(".js") || l.endsWith(".ts") ||
            l.endsWith(".lang") || l.endsWith(".mcfunction") || l.endsWith(".md") ||
            l.endsWith(".txt") || l.endsWith(".yml") || l.endsWith(".gitignore")
    }

    private suspend fun <T> safeCall(block: suspend () -> T): Result<T> = withContext(Dispatchers.IO) {
        try {
            Result.success(block())
        } catch (e: HttpException) {
            val code = e.code()
            val msg = when (code) {
                401 -> "GitHub authentication failed (401). Check your Personal Access Token."
                403, 422, 429 -> "GitHub permission denied or rate limited ($code). Ensure token has Contents, Actions, and Workflows (Read & Write) scopes."
                404 -> "Repository, branch, or workflow not found (404)."
                else -> "GitHub HTTP $code: ${e.message()}"
            }
            Result.failure(IOException(msg, e))
        } catch (e: IOException) {
            Result.failure(IOException("Network unavailable or GitHub error: ${e.message}", e))
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    companion object {
        val DEFAULT_WORKFLOW_YML = """
name: Android Build
on:
  push:
  pull_request:
  workflow_dispatch:

concurrency:
  group: build-${'$'}{{ github.ref }}
  cancel-in-progress: true

jobs:
  build-debug:
    permissions:
      contents: read
    runs-on: ubuntu-latest
    timeout-minutes: 30
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: 21
      - uses: gradle/actions/setup-gradle@v4
        with:
          gradle-version: "9.3.1"
      - name: Accept Android SDK licenses
        run: |
          if [ -n "${'$'}{ANDROID_HOME:-}" ] && [ -x "${'$'}ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" ]; then
            yes | "${'$'}ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --licenses > /dev/null 2>&1 || true
          fi
      - name: Prepare debug keystore and Gradle wrapper
        run: |
          if [ ! -f debug.keystore ]; then
            if [ -f debug.keystore.base64 ]; then
              base64 -d debug.keystore.base64 > debug.keystore
            else
              keytool -genkeypair -v -keystore debug.keystore -storepass android \
                -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 \
                -validity 10000 -dname "CN=Android Debug,O=Android,C=US"
            fi
          fi
          if [ -f gradlew ]; then chmod +x ./gradlew; fi
      - name: Run unit tests
        run: |
          if [ -f gradle/wrapper/gradle-wrapper.jar ]; then
            ./gradlew testDebugUnitTest --stacktrace
          else
            gradle testDebugUnitTest --stacktrace
          fi
      - name: Build debug APK
        run: |
          if [ -f gradle/wrapper/gradle-wrapper.jar ]; then
            ./gradlew assembleDebug --stacktrace
          else
            gradle assembleDebug --stacktrace
          fi
      - uses: actions/upload-artifact@v4
        with:
          name: bedrock-studio-debug-apk
          path: app/build/outputs/apk/debug/*.apk
          if-no-files-found: error
""".trimIndent() + "\n"
    }
}
