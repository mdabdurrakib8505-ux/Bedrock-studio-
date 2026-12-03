package com.example.ui.editor

import com.example.core.model.AddonProject
import com.example.core.model.ExportFormat
import com.example.data.archive.AddonArchiveManager
import com.example.data.github.GitHubRepository
import com.example.data.validation.AddonValidator
import com.example.feature.editor.CodeIntelligence
import com.example.feature.editor.EditorOperations
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class EditorTerminalRunner @Inject constructor(
    private val validator: AddonValidator,
    private val archiveManager: AddonArchiveManager,
    private val gitHubRepository: GitHubRepository,
    private val codeIntelligence: CodeIntelligence
) {
    suspend fun executeWhitelisted(
        rawCommand: String,
        project: AddonProject?,
        activeTab: EditorTab?,
        onFormatActive: () -> Unit
    ): List<String> {
        val cmd = rawCommand.trim().lowercase()
        return when {
            cmd == "help" -> listOf(
                "$ help",
                "Whitelisted commands:",
                "  validate   - Validate active Bedrock add-on + hygiene scan",
                "  format     - Format current active file",
                "  package    - Build & export .mcaddon package",
                "  git status - Inspect uncommitted GitHub changes",
                "  git pull   - Check remote commits via Git tab",
                "  logs       - Scan Script API console calls & warnings",
                "  clear      - Clear terminal output"
            )
            cmd == "validate" -> {
                if (project == null) return listOf("$ validate", "No active project.")
                val issues = validator.validateProject(project) + EditorOperations.detectProjectHygieneIssues(project)
                if (issues.isEmpty()) listOf("$ validate", "PASS: 0 issues detected.")
                else listOf("$ validate", "Found ${issues.size} issue(s):") +
                    issues.take(25).map { "  [${it.severity}] ${it.filePath}:${it.line} ${it.message}" }
            }
            cmd == "format" -> {
                onFormatActive()
                listOf("$ format", "Formatted ${activeTab?.fileName ?: "active buffer"}.")
            }
            cmd == "package" -> {
                if (project == null) return listOf("$ package", "No active project.")
                val res = archiveManager.exportPackToFile(project, ExportFormat.MCADDON, bumpPatchVersion = false)
                res.fold(
                    onSuccess = { listOf("$ package", "OK: Built ${it.name} (${it.length() / 1024} KB)") },
                    onFailure = { listOf("$ package", "ERROR: ${it.message}") }
                )
            }
            cmd == "git status" -> {
                if (project == null) return listOf("$ git status", "No active project.")
                val changes = gitHubRepository.computeLocalChanges(project)
                if (changes.isEmpty()) listOf("$ git status", "Working tree clean (or repository not linked).")
                else listOf("$ git status", "${changes.size} local change(s):") +
                    changes.take(30).map { "  ${it.status.padEnd(8)} ${it.path}" }
            }
            cmd == "git pull" -> {
                listOf("$ git pull", "Use Git tab -> Pull to review incoming diff and create an auto-snapshot first.")
            }
            cmd == "git push" -> {
                listOf("$ git push", "Use Git tab -> Commit & Push to confirm message and push atomically.")
            }
            cmd == "logs" -> {
                if (project == null) return listOf("$ logs", "No active project.")
                val scriptMatches = codeIntelligence.searchInProject(project, "console.", useRegex = false)
                if (scriptMatches.isEmpty()) listOf("$ logs", "No Script API console.* calls or debug logs found in scripts/.")
                else listOf("$ logs", "Script API console hooks (${scriptMatches.size}):") +
                    scriptMatches.take(25).map { "  ${it.filePath}:${it.line} -> ${it.preview}" }
            }
            cmd.startsWith("ls") -> {
                if (project == null) return listOf("$ ls", "No active project.")
                val root = File(project.rootPath)
                val children = root.listFiles()?.map { if (it.isDirectory) "${it.name}/" else it.name }?.sorted().orEmpty()
                listOf("$ ls") + children.map { "  $it" }
            }
            else -> listOf(
                "$ $rawCommand",
                "Blocked: only whitelisted in-app tasks are permitted (type 'help')."
            )
        }
    }
}
