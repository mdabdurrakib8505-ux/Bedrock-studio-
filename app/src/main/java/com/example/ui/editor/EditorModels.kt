package com.example.ui.editor

import com.example.core.database.EditorBookmarkEntity
import com.example.core.model.AddonProject
import com.example.core.model.AiMessage
import com.example.core.model.AiProviderProfile
import com.example.core.model.DiffLine
import com.example.core.model.FileNode
import com.example.core.model.FileType
import com.example.core.model.SnapshotRecord
import com.example.core.model.ValidationIssue
import com.example.feature.editor.FoldRegion
import com.example.feature.editor.OutlineItem
import com.example.feature.editor.PendingEditorDiff
import com.example.feature.editor.QuickDocInfo
import com.example.feature.editor.SearchMatch
import com.example.feature.editor.TodoItem

enum class EditorAiScope(val label: String) {
    SELECTION("Selection"),
    FILE("Current File"),
    PROJECT("Project Context")
}

data class NavLocation(val relativePath: String, val line: Int)

data class CompareDiffState(
    val leftLabel: String,
    val rightLabel: String,
    val lines: List<DiffLine>
)

data class PendingEditorAiAction(
    val prompt: String,
    val scope: EditorAiScope,
    val selectionText: String,
    val issue: ValidationIssue? = null
)

data class EditorTab(
    val relativePath: String,
    val content: String,
    val isDirty: Boolean = false,
    val targetLine: Int = 1,
    val cursorOffset: Int = 0,
    val eol: String = "LF",
    val encoding: String = "UTF-8",
    val isLargeFileMode: Boolean = false,
    val manualLargeFileOverride: Boolean? = null,
    val fileSizeBytes: Long = 0L,
    val lineCount: Int = 1,
    val documentVersion: Int = 0
) {
    val fileName: String get() = relativePath.substringAfterLast('/')
    val fileType: FileType get() = FileType.fromName(fileName, isDirectory = false)
    val effectiveLargeFileMode: Boolean get() = manualLargeFileOverride ?: isLargeFileMode
}

data class EditorUiState(
    val activeProject: AddonProject? = null,
    val projectFiles: List<FileNode> = emptyList(),
    val tabs: List<EditorTab> = emptyList(),
    val activeTabIndex: Int = -1,
    val secondaryTabIndex: Int = -1,
    val loadingFilePath: String? = null,
    val loadingProgress: Float = 0f,
    val issues: List<ValidationIssue> = emptyList(),
    val projectProblems: List<ValidationIssue> = emptyList(),
    val foldRegions: List<FoldRegion> = emptyList(),
    val collapsedLines: Set<Int> = emptySet(),
    val suggestions: List<String> = emptyList(),
    val outlineItems: List<OutlineItem> = emptyList(),
    val breadcrumb: String = "root",
    val stickyScopeHeader: String? = null,
    val activeCursorLine: Int = 1,
    val quickDocInfo: QuickDocInfo? = null,
    val bookmarks: List<EditorBookmarkEntity> = emptyList(),
    val todos: List<TodoItem> = emptyList(),
    val snapshots: List<SnapshotRecord> = emptyList(),
    val projectSearchResults: List<SearchMatch> = emptyList(),
    val largeSearchMatches: List<SearchMatch> = emptyList(),
    val isSearchingLargeFile: Boolean = false,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val canNavigateBack: Boolean = false,
    val canNavigateForward: Boolean = false,
    val jsonPathResult: String? = null,
    val compareDiff: CompareDiffState? = null,
    val showTaskRunner: Boolean = false,
    val terminalLogs: List<String> = listOf("Bedrock Studio Task Runner ready. Type 'help' for whitelisted commands."),
    val showAiSheet: Boolean = false,
    val profiles: List<AiProviderProfile> = emptyList(),
    val activeProfile: AiProviderProfile? = null,
    val keyReadyMap: Map<String, Boolean> = emptyMap(),
    val fileAiMessages: List<AiMessage> = emptyList(),
    val isAiBusy: Boolean = false,
    val aiErrorMessage: String? = null,
    val showApiKeyGate: Boolean = false,
    val showModelManager: Boolean = false,
    val editingProfile: AiProviderProfile? = null,
    val profileTestStatus: String? = null,
    val fetchedModels: List<String> = emptyList(),
    val fetchModelsError: String? = null,
    val isFetchingModels: Boolean = false,
    val pendingEditorDiff: PendingEditorDiff? = null,
    val ghostSuggestion: String? = null,
    val statusMessage: String? = null
) {
    val activeTab: EditorTab? get() = tabs.getOrNull(activeTabIndex)
    val secondaryTab: EditorTab? get() = tabs.getOrNull(secondaryTabIndex)
}
