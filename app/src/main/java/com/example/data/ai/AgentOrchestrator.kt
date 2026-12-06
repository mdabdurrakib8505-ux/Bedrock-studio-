package com.example.data.ai

import com.example.core.database.AiMessageDao
import com.example.core.database.AiMessageEntity
import com.example.core.database.ProviderProfileDao
import com.example.core.database.ProviderProfileEntity
import com.example.core.datastore.SettingsDataStore
import com.example.core.model.AddonProject
import com.example.core.model.AiDiagnosticsState
import com.example.core.model.AiMessage
import com.example.core.model.AiMode
import com.example.core.model.AiProviderProfile
import com.example.core.model.AiProviderType
import com.example.core.model.ExportFormat
import com.example.core.model.PendingToolAction
import com.example.core.model.ValidationIssue
import com.example.core.security.SecretStore
import com.example.data.archive.AddonArchiveManager
import com.example.data.github.GitHubRepository
import com.example.data.history.VersionHistoryManager
import com.example.data.validation.AddonValidator
import com.example.data.workspace.ProjectWorkspaceManager
import com.example.feature.editor.CodeIntelligence
import com.example.feature.graph.DependencyGraphEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AgentOrchestrator @Inject constructor(
    private val llmClient: ProviderLlmClient,
    private val profileDao: ProviderProfileDao,
    private val messageDao: AiMessageDao,
    private val secretStore: SecretStore,
    private val settingsDataStore: SettingsDataStore,
    private val workspaceManager: ProjectWorkspaceManager,
    private val archiveManager: AddonArchiveManager,
    private val validator: AddonValidator,
    private val historyManager: VersionHistoryManager,
    private val gitHubRepository: GitHubRepository,
    private val codeIntelligence: CodeIntelligence,
    private val json: Json,
    private val dependencyGraphEngine: DependencyGraphEngine
) {

    constructor(
        llmClient: ProviderLlmClient,
        profileDao: ProviderProfileDao,
        messageDao: AiMessageDao,
        secretStore: SecretStore,
        settingsDataStore: SettingsDataStore,
        workspaceManager: ProjectWorkspaceManager,
        archiveManager: AddonArchiveManager,
        validator: AddonValidator,
        historyManager: VersionHistoryManager,
        gitHubRepository: GitHubRepository,
        codeIntelligence: CodeIntelligence,
        json: Json
    ) : this(
        llmClient, profileDao, messageDao, secretStore, settingsDataStore,
        workspaceManager, archiveManager, validator, historyManager,
        gitHubRepository, codeIntelligence, json,
        DependencyGraphEngine(workspaceManager, json)
    )

    val diagnosticsFlow: StateFlow<AiDiagnosticsState?> = llmClient.diagnosticsFlow

    val toolSpecs: List<ToolSpec> = listOf(
        tool("list_files", "List all files in the active add-on project.") {},
        tool("read_file", "Read a project file's text contents.") {
            put("path", prop("string", "Relative path inside project"))
        },
        tool("write_file", "Create or overwrite a project file. Requires user approval.") {
            put("path", prop("string", "Relative path inside project"))
            put("content", prop("string", "Complete file content"))
        },
        tool("create_file", "Create a new file in the project. Requires user approval.") {
            put("path", prop("string", "Relative path inside project"))
            put("content", prop("string", "Initial file content"))
        },
        tool("delete_file", "Delete a file from the project. Requires user approval.") {
            put("path", prop("string", "Relative path inside project"))
        },
        tool("search_in_project", "Search text across all files in the project.") {
            put("query", prop("string", "Search query"))
        },
        tool("validate_project", "Validate manifests, UUIDs, JSON syntax, and references.") {},
        tool("build_pack", "Export and validate the add-on into a .mcaddon package.") {},
        tool("git_status", "Show uncommitted local changes against linked GitHub repo.") {},
        tool("git_commit", "Commit and push local changes to GitHub.") {
            put("message", prop("string", "Commit message"))
        }
    )

    fun observeProfiles(): Flow<List<AiProviderProfile>> =
        profileDao.observeAll().map { list -> list.map { it.toDomain() } }

    fun hasRequiredApiKey(profile: AiProviderProfile?): Boolean {
        if (profile == null) return false
        if (profile.providerType == AiProviderType.CUSTOM) return true
        return !secretStore.getAiKey(profile.id).isNullOrBlank()
    }

    suspend fun ensureDefaultProfiles() {
        if (profileDao.getAll().isEmpty()) {
            profileDao.upsert(
                ProviderProfileEntity(
                    id = "prof_gemini",
                    name = "Gemini 2.5 Flash",
                    providerType = AiProviderType.GEMINI.name,
                    baseUrl = AiProviderType.GEMINI.defaultBaseUrl,
                    modelId = AiProviderType.GEMINI.defaultModel,
                    temperature = 0.2f,
                    maxTokens = 4096,
                    systemPrompt = AiProviderProfile.DEFAULT_AI_SYSTEM_PROMPT,
                    isDefault = true,
                    supportsStreaming = true,
                    supportsTools = true,
                    sortOrder = 0
                )
            )
            profileDao.upsert(
                ProviderProfileEntity(
                    id = "prof_openai",
                    name = "OpenAI GPT-4o Mini",
                    providerType = AiProviderType.OPENAI.name,
                    baseUrl = AiProviderType.OPENAI.defaultBaseUrl,
                    modelId = AiProviderType.OPENAI.defaultModel,
                    temperature = 0.2f,
                    maxTokens = 4096,
                    systemPrompt = AiProviderProfile.DEFAULT_AI_SYSTEM_PROMPT,
                    isDefault = false,
                    supportsStreaming = true,
                    supportsTools = true,
                    sortOrder = 1
                )
            )
        }
    }

    suspend fun saveProfile(profile: AiProviderProfile, apiKey: String?) {
        if (profile.isDefault) profileDao.clearDefault()
        val existingCount = profileDao.getAll().size
        val resolvedSort = if (profile.sortOrder == 0 && profileDao.getAll().none { it.id == profile.id }) {
            existingCount
        } else profile.sortOrder

        profileDao.upsert(
            ProviderProfileEntity(
                id = profile.id,
                name = profile.name,
                providerType = profile.providerType.name,
                baseUrl = profile.baseUrl,
                modelId = profile.modelId,
                temperature = profile.temperature,
                maxTokens = profile.maxTokens,
                systemPrompt = profile.systemPrompt,
                isDefault = profile.isDefault,
                supportsStreaming = profile.supportsStreaming,
                supportsTools = profile.supportsTools,
                sortOrder = resolvedSort,
                fallbackProfileId = profile.fallbackProfileId
            )
        )
        if (apiKey != null) {
            secretStore.saveAiKey(profile.id, apiKey)
        }
    }

    suspend fun duplicateProfile(source: AiProviderProfile): AiProviderProfile {
        val copyId = "prof_${UUID.randomUUID().toString().take(6)}"
        val duplicated = source.copy(
            id = copyId,
            name = "${source.name} Copy",
            isDefault = false,
            sortOrder = profileDao.getAll().size
        )
        val sourceKey = secretStore.getAiKey(source.id)
        saveProfile(duplicated, sourceKey)
        return duplicated
    }

    suspend fun reorderProfile(profileId: String, moveUp: Boolean) {
        val list = profileDao.getAll().sortedWith(compareBy({ it.sortOrder }, { !it.isDefault }, { it.name })).toMutableList()
        val idx = list.indexOfFirst { it.id == profileId }
        if (idx < 0) return
        val target = if (moveUp) idx - 1 else idx + 1
        if (target !in list.indices) return
        val swapped = list[idx]
        list[idx] = list[target]
        list[target] = swapped
        list.forEachIndexed { index, entity ->
            profileDao.upsert(entity.copy(sortOrder = index))
        }
    }

    suspend fun setDefaultProfile(profileId: String) {
        profileDao.clearDefault()
        profileDao.getAll().firstOrNull { it.id == profileId }?.let {
            profileDao.upsert(it.copy(isDefault = true))
        }
    }

    suspend fun deleteProfile(profileId: String) {
        profileDao.deleteById(profileId)
        secretStore.deleteAiKey(profileId)
    }

    fun observeMessages(chatScopeId: String): Flow<List<AiMessage>> =
        messageDao.observeForProject(chatScopeId).map { list ->
            list.map {
                AiMessage(
                    id = it.id,
                    projectId = it.projectId,
                    role = it.role,
                    content = it.content,
                    modelUsed = it.modelUsed,
                    tokensUsed = it.tokensUsed,
                    estimatedCostUsd = it.estimatedCostUsd,
                    timestamp = it.timestamp
                )
            }
        }

    suspend fun saveMessage(message: AiMessage) {
        messageDao.insert(
            AiMessageEntity(
                id = message.id,
                projectId = message.projectId,
                role = message.role,
                content = message.content,
                modelUsed = message.modelUsed,
                tokensUsed = message.tokensUsed,
                estimatedCostUsd = message.estimatedCostUsd,
                timestamp = message.timestamp
            )
        )
        if (message.tokensUsed > 0) {
            settingsDataStore.addTokenUsage(message.tokensUsed, message.estimatedCostUsd)
        }
    }

    suspend fun clearHistory(chatScopeId: String) {
        messageDao.clearForProject(chatScopeId)
    }

    suspend fun buildSystemContext(
        project: AddonProject?,
        mode: AiMode,
        activeFilePath: String?,
        activeFileContent: String?,
        issues: List<ValidationIssue>,
        baseSystemPrompt: String
    ): String {
        val sb = StringBuilder(baseSystemPrompt).append("\n\n")
        sb.append("MODE: ${mode.label}\n")
        if (mode == AiMode.AGENT) {
            sb.append("PROTOCOL: Plan concisely first, then invoke tools step by step. Always inspect tool outputs before claiming completion.\n")
        }
        if (project != null) {
            sb.append("PROJECT: ${project.name} (Target Minecraft ${project.targetMcVersion.displayName}, BP=${project.bpDirName}, RP=${project.rpDirName})\n")
            val files = workspaceManager.listFiles(project).filter { !it.isDirectory }.take(40)
            sb.append("FILES:\n").append(files.joinToString("\n") { "- ${it.relativePath}" }).append("\n")
            runCatching {
                val graph = dependencyGraphEngine.buildOrGetGraph(project)
                if (graph.nodes.isNotEmpty()) {
                    sb.append(dependencyGraphEngine.buildCompactAiSummary(graph)).append("\n")
                }
            }
        }
        if (!activeFilePath.isNullOrBlank() && activeFileContent != null) {
            sb.append("OPEN FILE ($activeFilePath):\n```\n")
                .append(activeFileContent.take(6000))
                .append("\n```\n")
        }
        if (issues.isNotEmpty()) {
            sb.append("CURRENT VALIDATION ISSUES:\n")
            issues.take(15).forEach {
                sb.append("- [${it.severity}] ${it.filePath}:${it.line} ${it.message}\n")
            }
        }
        return sb.toString()
    }

    fun streamPrompt(
        profile: AiProviderProfile,
        history: List<AiMessage>,
        systemPrompt: String,
        mode: AiMode
    ): Flow<LlmEvent> {
        val key = secretStore.getAiKey(profile.id).orEmpty()
        val trimmedHistory = trimHistoryToBudget(history, maxChars = 24_000)
        val tools = if (mode == AiMode.AGENT && profile.supportsTools) toolSpecs else emptyList()
        return llmClient.stream(profile, key, trimmedHistory, systemPrompt, tools)
    }

    suspend fun completeSingleTurn(
        profile: AiProviderProfile,
        prompt: String,
        systemPrompt: String
    ): Result<String> {
        val key = secretStore.getAiKey(profile.id).orEmpty()
        return llmClient.completeSingleTurn(profile, key, prompt, systemPrompt)
    }

    suspend fun testProfileConnection(profile: AiProviderProfile): Result<String> {
        val key = secretStore.getAiKey(profile.id).orEmpty()
        return llmClient.testConnection(profile, key)
    }

    suspend fun fetchModelsForProfile(profile: AiProviderProfile, apiKey: String): Result<List<String>> =
        llmClient.fetchAvailableModels(profile, apiKey)

    suspend fun executeReadOnlyToolOrStageWrite(
        project: AddonProject,
        toolName: String,
        argsJson: String
    ): Pair<String, PendingToolAction?> {
        val args = runCatching { json.parseToJsonElement(argsJson).jsonObject }.getOrNull() ?: JsonObject(emptyMap())
        val path = args["path"]?.jsonPrimitive?.content.orEmpty()

        return when (toolName) {
            "list_files" -> {
                val files = workspaceManager.listFiles(project).filter { !it.isDirectory }
                files.joinToString("\n") { it.relativePath }.ifBlank { "(empty project)" } to null
            }
            "read_file" -> {
                val content = runCatching { workspaceManager.readText(project, path) }.getOrElse { "Error: ${it.message}" }
                content.take(8000) to null
            }
            "search_in_project" -> {
                val q = args["query"]?.jsonPrimitive?.content.orEmpty()
                val matches = codeIntelligence.searchInProject(project, q)
                matches.take(30).joinToString("\n") { "${it.filePath}:${it.line}: ${it.preview}" }
                    .ifBlank { "No matches for '$q'" } to null
            }
            "validate_project" -> {
                val issues = validator.validateProject(project)
                if (issues.isEmpty()) "Validation passed with 0 errors and 0 warnings." to null
                else issues.joinToString("\n") { "[${it.severity}] ${it.filePath}:${it.line} ${it.message}" } to null
            }
            "build_pack" -> {
                val res = archiveManager.exportPackToFile(project, ExportFormat.MCADDON, bumpPatchVersion = false)
                res.fold(
                    onSuccess = { "Built package successfully: ${it.name} (${it.length()} bytes)" },
                    onFailure = { "Build failed: ${it.message}" }
                ) to null
            }
            "git_status" -> {
                val changes = gitHubRepository.computeLocalChanges(project)
                if (changes.isEmpty()) "Working tree clean (or repo not linked)." to null
                else changes.joinToString("\n") { "${it.status}: ${it.path}" } to null
            }
            "git_commit" -> {
                val msg = args["message"]?.jsonPrimitive?.content ?: "AI Agent commit"
                val res = gitHubRepository.pushChanges(project, msg)
                res.fold(
                    onSuccess = { "Committed & pushed SHA $it" },
                    onFailure = { "Git push error: ${it.message}" }
                ) to null
            }
            "write_file", "create_file" -> {
                val newContent = args["content"]?.jsonPrimitive?.content ?: ""
                val oldContent = runCatching { workspaceManager.readText(project, path) }.getOrNull()
                val action = PendingToolAction(
                    id = UUID.randomUUID().toString(),
                    toolName = toolName,
                    path = path,
                    oldContent = oldContent,
                    newContent = newContent,
                    description = "${if (oldContent.isNullOrEmpty()) "Create" else "Update"} $path"
                )
                "Awaiting user approval to write $path" to action
            }
            "delete_file" -> {
                val oldContent = runCatching { workspaceManager.readText(project, path) }.getOrNull()
                val action = PendingToolAction(
                    id = UUID.randomUUID().toString(),
                    toolName = toolName,
                    path = path,
                    oldContent = oldContent,
                    newContent = null,
                    description = "Delete $path"
                )
                "Awaiting user approval to delete $path" to action
            }
            else -> "Unknown tool: $toolName" to null
        }
    }

    suspend fun applyApprovedToolAction(
        project: AddonProject,
        action: PendingToolAction,
        createSnapshotIfNeeded: Boolean
    ): String {
        if (createSnapshotIfNeeded) {
            historyManager.createSnapshot(project, "Auto before AI edit (${action.path})", isAuto = true)
        }
        return when (action.toolName) {
            "write_file", "create_file" -> {
                workspaceManager.writeText(project, action.path, action.newContent ?: "")
                "Applied write to ${action.path}"
            }
            "delete_file" -> {
                workspaceManager.deleteFiles(project, listOf(action.path))
                "Deleted ${action.path}"
            }
            else -> "No-op"
        }
    }

    private fun trimHistoryToBudget(history: List<AiMessage>, maxChars: Int): List<AiMessage> {
        var acc = 0
        val kept = mutableListOf<AiMessage>()
        for (msg in history.asReversed()) {
            if (acc + msg.content.length > maxChars && kept.isNotEmpty()) break
            kept += msg
            acc += msg.content.length
        }
        return kept.reversed()
    }

    private fun tool(
        name: String,
        description: String,
        propsBuilder: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit
    ): ToolSpec {
        val props = buildJsonObject(propsBuilder)
        val schema = buildJsonObject {
            put("type", JsonPrimitive("object"))
            put("properties", props)
            if (props.isNotEmpty()) {
                put("required", buildJsonArray { props.keys.forEach { add(JsonPrimitive(it)) } })
            }
        }
        return ToolSpec(name, description, schema)
    }

    private fun prop(type: String, description: String): JsonObject = buildJsonObject {
        put("type", JsonPrimitive(type))
        put("description", JsonPrimitive(description))
    }

    private fun ProviderProfileEntity.toDomain(): AiProviderProfile {
        val type = runCatching { AiProviderType.valueOf(providerType) }.getOrElse { AiProviderType.GEMINI }
        return AiProviderProfile(
            id = id,
            name = name,
            providerType = type,
            baseUrl = baseUrl,
            modelId = modelId,
            temperature = temperature,
            maxTokens = maxTokens,
            systemPrompt = systemPrompt,
            isDefault = isDefault,
            supportsStreaming = supportsStreaming,
            supportsTools = supportsTools,
            sortOrder = sortOrder,
            fallbackProfileId = fallbackProfileId
        )
    }
}
