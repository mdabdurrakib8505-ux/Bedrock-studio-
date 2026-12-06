package com.example.core.model

import kotlinx.serialization.Serializable

enum class ProjectTemplate(
    val label: String,
    val subtitle: String,
    val includesScriptApi: Boolean
) {
    BLANK("Blank Add-on", "Clean BP + RP paired manifests and pack icons", false),
    CUSTOM_ENTITY("Custom Entity", "Entity behavior, client entity, geometry, texture & spawn egg", false),
    CUSTOM_ITEM("Custom Item", "Custom item JSON, icon texture, atlas entry & lang", false),
    CUSTOM_BLOCK("Custom Block", "Custom block JSON, terrain texture & geometry", false),
    SCRIPT_API("Script API Project", "BP with @minecraft/server 1.16.0 module & main.js", true)
}

enum class MinecraftTargetVersion(
    val displayName: String,
    val formatVersion: String,
    val minEngineVersion: List<Int>,
    val scriptServerVersion: String
) {
    MC_1_21_60("1.21.60+", "1.21.60", listOf(1, 21, 60), "1.17.0"),
    MC_1_21_0("1.21.0", "1.21.0", listOf(1, 21, 0), "1.16.0"),
    MC_1_20_80("1.20.80", "1.20.80", listOf(1, 20, 80), "1.11.0"),
    MC_1_19_80("1.19.80", "1.19.80", listOf(1, 19, 80), "1.2.0")
}

enum class FileType {
    FOLDER,
    JSON,
    SCRIPT,
    IMAGE,
    MODEL,
    LANG,
    MCFUNCTION,
    AUDIO,
    TEXT,
    OTHER;

    companion object {
        fun fromName(name: String, isDirectory: Boolean): FileType {
            if (isDirectory) return FOLDER
            val lower = name.lowercase()
            return when {
                lower.endsWith(".geo.json") || lower.endsWith(".bbmodel") || lower.endsWith(".geo.zip") -> MODEL
                lower.endsWith(".json") || lower.endsWith(".material") -> JSON
                lower.endsWith(".js") || lower.endsWith(".ts") || lower.endsWith(".mjs") -> SCRIPT
                lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".tga") -> IMAGE
                lower.endsWith(".lang") -> LANG
                lower.endsWith(".mcfunction") -> MCFUNCTION
                lower.endsWith(".ogg") || lower.endsWith(".wav") || lower.endsWith(".mp3") -> AUDIO
                lower.endsWith(".md") || lower.endsWith(".txt") || lower.endsWith(".yml") || lower.endsWith(".yaml") || lower.endsWith(".gitignore") -> TEXT
                else -> OTHER
            }
        }
    }
}

enum class PackSide { BP, RP, ROOT }

enum class ValidationTargetMode(val label: String) {
    AUTO("Auto (Project)"),
    LATEST("Latest"),
    PINNED("Pinned")
}

data class AddonProject(
    val id: String,
    val name: String,
    val description: String,
    val rootPath: String,
    val bpDirName: String,
    val rpDirName: String,
    val targetMcVersion: MinecraftTargetVersion,
    val linkedRepoOwner: String? = null,
    val linkedRepoName: String? = null,
    val linkedBranch: String? = null,
    val lastSyncedSha: String? = null,
    val updatedAt: Long = System.currentTimeMillis(),
    val storageBytes: Long = 0L,
    val detectedVersionLabel: String? = null,
    val validationModeOverride: ValidationTargetMode? = null,
    val pinnedVersionOverride: String? = null,
    val ignoredRuleCodes: Set<String> = emptySet(),
    val bundleId: String? = null,
    val bundleName: String? = null
)

@Serializable
data class TrashEntry(
    val trashId: String,
    val projectId: String,
    val name: String,
    val description: String,
    val bpDirName: String,
    val rpDirName: String,
    val targetMcVersion: String,
    val originalRootPath: String,
    val trashDirPath: String,
    val deletedAt: Long,
    val expiresAt: Long,
    val sizeBytes: Long,
    val fileCount: Int,
    val includesExtras: Boolean,
    val linkedRepoOwner: String? = null,
    val linkedRepoName: String? = null,
    val linkedBranch: String? = null,
    val lastSyncedSha: String? = null,
    val bundleId: String? = null,
    val bundleName: String? = null
)

data class FileNode(
    val relativePath: String,
    val name: String,
    val isDirectory: Boolean,
    val fileType: FileType,
    val packSide: PackSide,
    val sizeBytes: Long,
    val lastModified: Long,
    val depth: Int = 0,
    val isPinned: Boolean = false
)

enum class FileSortMode(val label: String) {
    NAME_ASC("Name (A-Z)"),
    MODIFIED_DESC("Recently Modified"),
    TYPE("File Type"),
    SIZE_DESC("Size")
}

data class FileUndoAction(
    val label: String,
    val undoBlock: suspend () -> Unit
)

enum class ValidationSeverity { ERROR, WARNING, INFO }

data class ValidationIssue(
    val id: String,
    val severity: ValidationSeverity,
    val filePath: String,
    val line: Int = 1,
    val message: String,
    val ruleCode: String,
    val quickFixLabel: String? = null,
    val quickFixContent: String? = null
)

data class SnapshotRecord(
    val id: String,
    val projectId: String,
    val label: String,
    val isAuto: Boolean,
    val createdAt: Long,
    val summary: String,
    val zipPath: String,
    val fileCount: Int = 0
)

enum class DiffType { UNCHANGED, ADDED, REMOVED }

data class DiffLine(
    val oldLineNumber: Int?,
    val newLineNumber: Int?,
    val type: DiffType,
    val text: String
)

data class FileDiffSummary(
    val relativePath: String,
    val status: String, // ADDED, MODIFIED, DELETED
    val lines: List<DiffLine> = emptyList()
)

enum class ExportFormat(val extension: String, val label: String) {
    MCADDON(".mcaddon", "MCAddon (BP + RP)"),
    MCPACK_BP("_bp.mcpack", "Behavior Pack (.mcpack)"),
    MCPACK_RP("_rp.mcpack", "Resource Pack (.mcpack)"),
    ZIP(".zip", "Project Archive (.zip)")
}

enum class ConflictResolution { OVERWRITE, KEEP_BOTH, SKIP }

data class ImportConflict(
    val relativePath: String,
    val existingSize: Long,
    val incomingSize: Long
)

data class ImportDiagnosticGroup(
    val ruleCode: String,
    val severity: ValidationSeverity,
    val summary: String,
    val items: List<ValidationIssue>
) {
    val count: Int get() = items.size
}

data class ImportReport(
    val projectId: String,
    val projectName: String,
    val detectedBp: Boolean,
    val detectedRp: Boolean,
    val importedFilesCount: Int,
    val skippedFilesCount: Int,
    val warnings: List<String>,
    val missingFiles: List<String>,
    val detectedVersionLabel: String = "Auto",
    val bpPackName: String? = null,
    val rpPackName: String? = null,
    val uuidHealthy: Boolean = true,
    val entityCount: Int = 0,
    val modelCount: Int = 0,
    val textureCount: Int = 0,
    val scriptCount: Int = 0,
    val soundCount: Int = 0,
    val contentCounts: Map<String, Int> = emptyMap(),
    val issues: List<ValidationIssue> = emptyList(),
    val diagnosticGroups: List<ImportDiagnosticGroup> = emptyList(),
    val hasActionableProblems: Boolean = false
)

data class ArchiveProgress(
    val processedEntries: Int,
    val processedBytes: Long,
    val currentFile: String,
    val phase: String = "Unpacking"
)

enum class EditorTheme(val label: String) {
    DARK("Obsidian Dark"),
    LIGHT("Daylight"),
    AMOLED("AMOLED Black")
}

enum class AccentTheme(val label: String) {
    EMERALD("Emerald"),
    CYAN("Diamond Cyan"),
    AMBER("Blaze Amber"),
    VIOLET("Enderman Violet")
}

enum class AiProviderType(val label: String, val defaultBaseUrl: String, val defaultModel: String) {
    GEMINI("Google Gemini", "https://generativelanguage.googleapis.com/v1beta", "gemini-2.5-flash"),
    OPENAI("OpenAI", "https://api.openai.com/v1", "gpt-4o-mini"),
    ANTHROPIC("Anthropic", "https://api.anthropic.com/v1", "claude-3-7-sonnet-latest"),
    OPENROUTER("OpenRouter", "https://openrouter.ai/api/v1", "anthropic/claude-3.7-sonnet"),
    CUSTOM("Custom OpenAI-Compatible", "http://localhost:11434/v1", "llama3.1")
}

data class AiProviderProfile(
    val id: String,
    val name: String,
    val providerType: AiProviderType,
    val baseUrl: String,
    val modelId: String,
    val temperature: Float = 0.2f,
    val maxTokens: Int = 4096,
    val systemPrompt: String = DEFAULT_AI_SYSTEM_PROMPT,
    val isDefault: Boolean = false,
    val supportsStreaming: Boolean = true,
    val supportsTools: Boolean = true,
    val sortOrder: Int = 0,
    val fallbackProfileId: String? = null
) {
    companion object {
        const val DEFAULT_AI_SYSTEM_PROMPT =
            "You are Bedrock Studio's expert Minecraft Bedrock Add-on engineer. " +
                "Write valid Minecraft Bedrock JSON (entities, items, blocks, recipes, loot tables, geometry, animations) " +
                "and @minecraft/server Script API JavaScript. Always plan concisely before file edits."
    }
}

data class AiDiagnosticsState(
    val providerName: String = "",
    val modelId: String = "",
    val endpointUrl: String = "",
    val httpStatus: Int? = null,
    val latencyMs: Long = 0L,
    val success: Boolean = false,
    val detail: String = "No requests executed yet",
    val timestamp: Long = System.currentTimeMillis()
)

enum class AiMode(val label: String) {
    CHAT("Chat"),
    EDIT("Edit File"),
    AGENT("Agent")
}

data class AiMessage(
    val id: String,
    val projectId: String,
    val role: String, // user, assistant, tool, system
    val content: String,
    val modelUsed: String? = null,
    val tokensUsed: Int = 0,
    val estimatedCostUsd: Double = 0.0,
    val timestamp: Long = System.currentTimeMillis()
)

data class PendingToolAction(
    val id: String,
    val toolName: String,
    val path: String,
    val oldContent: String?,
    val newContent: String?,
    val description: String
)

data class PendingAiRequest(
    val prompt: String,
    val chatScopeId: String? = null,
    val onReadyCallback: (() -> Unit)? = null
)

@Serializable
data class GitHubProjectConfig(
    val owner: String,
    val repo: String,
    val branch: String,
    val lastSyncedCommitSha: String? = null,
    val fileBlobShas: Map<String, String> = emptyMap()
)

data class GitHubRepoInfo(
    val id: Long,
    val name: String,
    val fullName: String,
    val ownerLogin: String,
    val defaultBranch: String,
    val isPrivate: Boolean,
    val description: String?
)

data class GitHubBranchInfo(
    val name: String,
    val commitSha: String
)

data class GitHubCommitInfo(
    val sha: String,
    val message: String,
    val authorName: String,
    val dateIso: String
)

data class WorkflowRunInfo(
    val id: Long,
    val runNumber: Int,
    val status: String,
    val conclusion: String?,
    val headBranch: String,
    val headSha: String,
    val createdAt: String,
    val updatedAt: String
)

data class WorkflowArtifactInfo(
    val id: Long,
    val name: String,
    val sizeInBytes: Long,
    val expired: Boolean
)

enum class ModelFaceDirection(val jsonKey: String) {
    NORTH("north"),
    SOUTH("south"),
    EAST("east"),
    WEST("west"),
    UP("up"),
    DOWN("down")
}

data class ModelUvFace(
    val uv: List<Float>,
    val uvSize: List<Float>? = null,
    val rotation: Int = 0
)

data class ModelCube(
    val id: String,
    val origin: List<Float>,
    val size: List<Float>,
    val uv: List<Float> = listOf(0f, 0f),
    val rotation: List<Float>? = null,
    val pivot: List<Float>? = null,
    val inflate: Float = 0f,
    val mirror: Boolean = false,
    val faceUvs: Map<ModelFaceDirection, ModelUvFace>? = null
)

data class ModelLocator(
    val name: String,
    val position: List<Float>
)

data class ModelBone(
    val name: String,
    val parent: String? = null,
    val pivot: List<Float> = listOf(0f, 0f, 0f),
    val rotation: List<Float> = listOf(0f, 0f, 0f),
    val bindPoseRotation: List<Float> = listOf(0f, 0f, 0f),
    val mirror: Boolean = false,
    val inflate: Float = 0f,
    val neverRender: Boolean = false,
    val cubes: List<ModelCube> = emptyList(),
    val polyCount: Int = 0,
    val locators: List<ModelLocator> = emptyList(),
    val jsonLine: Int = 1
)

data class ModelGeometry(
    val identifier: String,
    val formatVersion: String,
    val textureWidth: Int,
    val textureHeight: Int,
    val visibleBoundsWidth: Float = 2f,
    val visibleBoundsHeight: Float = 2f,
    val bones: List<ModelBone> = emptyList()
)

enum class AnimationLoopMode(val label: String) {
    NONE("Once"),
    LOOP("Loop"),
    HOLD_ON_LAST_FRAME("Hold Last")
}

data class MolangKeyframe(
    val timeSec: Float,
    val xExpr: String? = null,
    val yExpr: String? = null,
    val zExpr: String? = null,
    val constX: Float = 0f,
    val constY: Float = 0f,
    val constZ: Float = 0f,
    val lerpMode: String = "linear",
    val hasPre: Boolean = false,
    val preXExpr: String? = null,
    val preYExpr: String? = null,
    val preZExpr: String? = null,
    val preConstX: Float = constX,
    val preConstY: Float = constY,
    val preConstZ: Float = constZ
)

data class BoneAnimationChannel(
    val rotationKeyframes: Map<Float, List<Float>> = emptyMap(),
    val positionKeyframes: Map<Float, List<Float>> = emptyMap(),
    val scaleKeyframes: Map<Float, List<Float>> = emptyMap(),
    val molangRotation: List<MolangKeyframe> = emptyList(),
    val molangPosition: List<MolangKeyframe> = emptyList(),
    val molangScale: List<MolangKeyframe> = emptyList()
)

data class ModelAnimation(
    val name: String,
    val loop: Boolean,
    val lengthSeconds: Float,
    val bones: Map<String, BoneAnimationChannel>,
    val sourceFile: String = "",
    val loopMode: AnimationLoopMode = if (loop) AnimationLoopMode.LOOP else AnimationLoopMode.NONE,
    val overridePreviousAnimation: Boolean = false,
    val blendWeightExpr: String? = null,
    val animTimeUpdateExpr: String? = null,
    val warnings: List<String> = emptyList()
) {
    private val lowerBones: Map<String, BoneAnimationChannel> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        bones.entries.associate { it.key.lowercase() to it.value }
    }

    fun findBoneChannel(boneName: String): BoneAnimationChannel? =
        bones[boneName] ?: lowerBones[boneName.lowercase()]
}

data class StudioSettings(
    val editorTheme: EditorTheme = EditorTheme.DARK,
    val accentTheme: AccentTheme = AccentTheme.EMERALD,
    val dynamicColor: Boolean = false,
    val fontSizeSp: Float = 13f,
    val lineSpacingMultiplier: Float = 1.45f,
    val ligaturesEnabled: Boolean = true,
    val wordWrap: Boolean = false,
    val autoSaveEnabled: Boolean = true,
    val formatOnSave: Boolean = false,
    val defaultEol: String = "LF",
    val defaultEncoding: String = "UTF-8",
    val largeFileThresholdBytes: Long = 512 * 1024L,
    val indentGuidesEnabled: Boolean = true,
    val rainbowBracketsEnabled: Boolean = true,
    val whitespaceMarkersEnabled: Boolean = false,
    val inlineAiSuggestions: Boolean = false,
    val autoFallbackModelEnabled: Boolean = true,
    val showPerformanceHud: Boolean = false,
    val targetMinecraftVersion: MinecraftTargetVersion = MinecraftTargetVersion.MC_1_21_0,
    val validationMode: ValidationTargetMode = ValidationTargetMode.AUTO,
    val pinnedValidationVersion: String = "1.21.0",
    val ruleSeverityOverrides: Map<String, ValidationSeverity> = emptyMap(),
    val ignoredRulesEverywhere: Set<String> = emptySet(),
    val languageCode: String = "en",
    val telemetryEnabled: Boolean = false,
    val onboardingCompleted: Boolean = false,
    val showToolbarActions: List<String> = listOf("save", "format", "validate", "find", "ai_fix"),
    val customPromptTemplates: List<String> = listOf(
        "Create a custom boss entity with melee + ranged phase",
        "Add a custom sword item with Script API ability",
        "Fix all validation errors in the current add-on"
    )
)
