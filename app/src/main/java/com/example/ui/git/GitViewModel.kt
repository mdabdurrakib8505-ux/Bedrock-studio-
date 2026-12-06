package com.example.ui.git

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.diagnostics.StudioDiagnostics
import com.example.core.model.AddonProject
import com.example.core.model.GitHubBranchInfo
import com.example.core.model.GitHubCommitInfo
import com.example.core.model.GitHubProjectConfig
import com.example.core.model.GitHubRepoInfo
import com.example.core.model.WorkflowArtifactInfo
import com.example.core.model.WorkflowRunInfo
import com.example.data.github.GhCommitFile
import com.example.data.github.GhDeviceCodeResponse
import com.example.data.github.GitHubRepository
import com.example.data.github.LocalGitChange
import com.example.data.github.StagedPull
import com.example.ui.StudioSharedState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

data class GitUiState(
    val activeProject: AddonProject? = null,
    val hasToken: Boolean = false,
    val username: String? = null,
    val projectConfig: GitHubProjectConfig? = null,
    val repos: List<GitHubRepoInfo> = emptyList(),
    val branches: List<GitHubBranchInfo> = emptyList(),
    val commits: List<GitHubCommitInfo> = emptyList(),
    val selectedCommitFiles: Pair<String, List<GhCommitFile>>? = null,
    val localChanges: List<LocalGitChange> = emptyList(),
    val stagedPull: StagedPull? = null,
    val workflowRuns: List<WorkflowRunInfo> = emptyList(),
    val activeRunArtifacts: List<WorkflowArtifactInfo> = emptyList(),
    val failureLogs: String? = null,
    val downloadedApkFile: File? = null,
    val deviceFlowCode: GhDeviceCodeResponse? = null,
    val commitMessage: String = "",
    val isBusy: Boolean = false,
    val isPollingBuild: Boolean = false,
    val conflictWarning: String? = null,
    val statusMessage: String? = null
)

@HiltViewModel
class GitViewModel @Inject constructor(
    private val gitHubRepo: GitHubRepository,
    private val sharedState: StudioSharedState
) : ViewModel() {

    private val _uiState = MutableStateFlow(GitUiState(hasToken = gitHubRepo.hasToken()))
    val uiState: StateFlow<GitUiState> = _uiState.asStateFlow()

    private var pollJob: Job? = null
    private var devicePollJob: Job? = null
    private var repoDetailsJob: Job? = null
    private var localChangesJob: Job? = null

    init {
        StudioDiagnostics.uiResetHandlers["git"] = {
            pollJob?.cancel()
            devicePollJob?.cancel()
            repoDetailsJob?.cancel()
            localChangesJob?.cancel()
            _uiState.update {
                it.copy(
                    isBusy = false,
                    isPollingBuild = false,
                    stagedPull = null,
                    selectedCommitFiles = null,
                    deviceFlowCode = null,
                    conflictWarning = null,
                    statusMessage = null
                )
            }
        }
        StudioDiagnostics.workerRestartHandlers["git"] = {
            refreshLocalChanges()
            val cfg = _uiState.value.projectConfig
            if (cfg != null && gitHubRepo.hasToken()) {
                loadRepoDetails(cfg.owner, cfg.repo, cfg.branch)
            }
        }
        viewModelScope.launch {
            sharedState.activeProjectFlow.collect { proj ->
                val (cfg, changes) = withContext(Dispatchers.IO) {
                    val c = proj?.let { gitHubRepo.readProjectConfig(it) }
                    val ch = proj?.let { gitHubRepo.computeLocalChanges(it) } ?: emptyList()
                    c to ch
                }
                _uiState.update {
                    it.copy(
                        activeProject = proj,
                        projectConfig = cfg,
                        localChanges = changes
                    )
                }
                if (cfg != null && gitHubRepo.hasToken()) {
                    loadRepoDetails(cfg.owner, cfg.repo, cfg.branch)
                }
            }
        }
        if (gitHubRepo.hasToken()) verifyAndLoadRepos()
    }

    fun savePatToken(token: String) {
        gitHubRepo.saveToken(token)
        _uiState.update { it.copy(hasToken = gitHubRepo.hasToken()) }
        verifyAndLoadRepos()
    }

    fun clearToken() {
        gitHubRepo.clearToken()
        _uiState.update { it.copy(hasToken = false, username = null, repos = emptyList()) }
    }

    fun startOAuthDeviceFlow(clientId: String) {
        viewModelScope.launch {
            StudioDiagnostics.trackJob("git_oauth")
            _uiState.update { it.copy(isBusy = true) }
            try {
                val res = gitHubRepo.requestDeviceCode(clientId)
                res.fold(
                    onSuccess = { code ->
                        _uiState.update { it.copy(isBusy = false, deviceFlowCode = code) }
                        pollDeviceFlow(clientId, code)
                    },
                    onFailure = { err ->
                        _uiState.update { it.copy(isBusy = false, statusMessage = err.message) }
                    }
                )
            } finally {
                _uiState.update { it.copy(isBusy = false) }
                StudioDiagnostics.finishJob("git_oauth")
            }
        }
    }

    private fun pollDeviceFlow(clientId: String, code: GhDeviceCodeResponse) {
        devicePollJob?.cancel()
        devicePollJob = viewModelScope.launch {
            repeat(24) {
                delay((code.interval.coerceAtLeast(5)) * 1000L)
                val res = gitHubRepo.pollDeviceToken(clientId, code.deviceCode).getOrNull()
                if (!res?.accessToken.isNullOrBlank()) {
                    _uiState.update { it.copy(deviceFlowCode = null, hasToken = true, statusMessage = "OAuth connected!") }
                    verifyAndLoadRepos()
                    return@launch
                }
            }
        }
    }

    fun verifyAndLoadRepos() {
        viewModelScope.launch {
            StudioDiagnostics.trackJob("git_verify_repos")
            _uiState.update { it.copy(isBusy = true) }
            try {
                val userRes = gitHubRepo.verifyAuth()
                val reposRes = gitHubRepo.listRepos()
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        username = userRes.getOrNull()?.login,
                        repos = reposRes.getOrDefault(emptyList()),
                        statusMessage = userRes.exceptionOrNull()?.message ?: reposRes.exceptionOrNull()?.message
                    )
                }
            } finally {
                _uiState.update { it.copy(isBusy = false) }
                StudioDiagnostics.finishJob("git_verify_repos")
            }
        }
    }

    fun createRepoAndLink(name: String, description: String, isPrivate: Boolean) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            StudioDiagnostics.trackJob("git_create_repo")
            _uiState.update { it.copy(isBusy = true) }
            try {
                val res = gitHubRepo.createRepo(name, description, isPrivate)
                res.fold(
                    onSuccess = { repo ->
                        withContext(Dispatchers.IO) { gitHubRepo.generateDefaultGitignore(proj) }
                        linkRepo(repo.ownerLogin, repo.name, repo.defaultBranch)
                    },
                    onFailure = { err ->
                        _uiState.update { it.copy(isBusy = false, statusMessage = err.message) }
                    }
                )
            } finally {
                _uiState.update { it.copy(isBusy = false) }
                StudioDiagnostics.finishJob("git_create_repo")
            }
        }
    }

    fun linkRepo(owner: String, repo: String, branch: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            val cfg = withContext(Dispatchers.IO) {
                gitHubRepo.linkProjectToRepo(proj, owner, repo, branch)
                gitHubRepo.readProjectConfig(proj)
            }
            _uiState.update { it.copy(projectConfig = cfg, isBusy = false, statusMessage = "Linked $owner/$repo ($branch)") }
            loadRepoDetails(owner, repo, branch)
        }
    }

    fun generateGitignore() {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { gitHubRepo.generateDefaultGitignore(proj) }
            refreshLocalChanges()
            _uiState.update { it.copy(statusMessage = "Generated .gitignore") }
        }
    }

    fun loadRepoDetails(owner: String, repo: String, branch: String) {
        repoDetailsJob?.cancel()
        repoDetailsJob = viewModelScope.launch {
            StudioDiagnostics.trackJob("git_repo_details")
            try {
                val branches = gitHubRepo.listBranches(owner, repo).getOrDefault(emptyList())
                val commits = gitHubRepo.listCommits(owner, repo, branch).getOrDefault(emptyList())
                val runs = gitHubRepo.listWorkflowRuns(owner, repo, branch).getOrDefault(emptyList())
                _uiState.update { it.copy(branches = branches, commits = commits, workflowRuns = runs) }
            } finally {
                StudioDiagnostics.finishJob("git_repo_details")
            }
        }
    }

    fun createBranch(newBranch: String) {
        val cfg = _uiState.value.projectConfig ?: return
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            StudioDiagnostics.trackJob("git_create_branch")
            _uiState.update { it.copy(isBusy = true) }
            try {
                val res = gitHubRepo.createBranch(cfg.owner, cfg.repo, newBranch, cfg.branch)
                res.fold(
                    onSuccess = { b ->
                        val updatedCfg = withContext(Dispatchers.IO) {
                            gitHubRepo.linkProjectToRepo(proj, cfg.owner, cfg.repo, b.name)
                            gitHubRepo.readProjectConfig(proj)
                        }
                        _uiState.update { it.copy(isBusy = false, projectConfig = updatedCfg, statusMessage = "Switched to branch ${b.name}") }
                        loadRepoDetails(cfg.owner, cfg.repo, b.name)
                    },
                    onFailure = { err ->
                        _uiState.update { it.copy(isBusy = false, statusMessage = err.message) }
                    }
                )
            } finally {
                _uiState.update { it.copy(isBusy = false) }
                StudioDiagnostics.finishJob("git_create_branch")
            }
        }
    }

    fun inspectCommit(sha: String) {
        val cfg = _uiState.value.projectConfig ?: return
        viewModelScope.launch {
            val files = gitHubRepo.getCommitChangedFiles(cfg.owner, cfg.repo, sha).getOrDefault(emptyList())
            _uiState.update { it.copy(selectedCommitFiles = sha to files) }
        }
    }

    fun closeCommitDetail() = _uiState.update { it.copy(selectedCommitFiles = null) }

    fun stagePull() {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            StudioDiagnostics.trackJob("git_stage_pull")
            _uiState.update { it.copy(isBusy = true) }
            try {
                val res = gitHubRepo.stagePull(proj)
                res.fold(
                    onSuccess = { staged ->
                        _uiState.update { it.copy(isBusy = false, stagedPull = staged) }
                    },
                    onFailure = { err ->
                        _uiState.update { it.copy(isBusy = false, statusMessage = err.message) }
                    }
                )
            } finally {
                _uiState.update { it.copy(isBusy = false) }
                StudioDiagnostics.finishJob("git_stage_pull")
            }
        }
    }

    fun applyPull() {
        val proj = _uiState.value.activeProject ?: return
        val staged = _uiState.value.stagedPull ?: return
        viewModelScope.launch {
            StudioDiagnostics.trackJob("git_apply_pull")
            _uiState.update { it.copy(isBusy = true) }
            try {
                val res = gitHubRepo.applyStagedPull(proj, staged)
                res.fold(
                    onSuccess = { count ->
                        val (cfg, ch) = withContext(Dispatchers.IO) {
                            gitHubRepo.readProjectConfig(proj) to gitHubRepo.computeLocalChanges(proj)
                        }
                        _uiState.update {
                            it.copy(
                                isBusy = false,
                                stagedPull = null,
                                projectConfig = cfg,
                                localChanges = ch,
                                statusMessage = "Pulled $count file(s) from GitHub"
                            )
                        }
                    },
                    onFailure = { err ->
                        _uiState.update { it.copy(isBusy = false, statusMessage = err.message) }
                    }
                )
            } finally {
                _uiState.update { it.copy(isBusy = false) }
                StudioDiagnostics.finishJob("git_apply_pull")
            }
        }
    }

    fun dismissStagedPull() = _uiState.update { it.copy(stagedPull = null) }

    fun updateCommitMessage(msg: String) = _uiState.update { it.copy(commitMessage = msg) }

    fun suggestCommitMessage() {
        val changes = _uiState.value.localChanges
        if (changes.isEmpty()) return
        val added = changes.count { it.status == "ADDED" }
        val mod = changes.count { it.status == "MODIFIED" }
        val del = changes.count { it.status == "DELETED" }
        val sample = changes.take(2).joinToString(", ") { it.path.substringAfterLast('/') }
        val msg = "chore(addon): update $sample (+$added ~$mod -$del)"
        _uiState.update { it.copy(commitMessage = msg) }
    }

    fun refreshLocalChanges() {
        val proj = _uiState.value.activeProject ?: return
        localChangesJob?.cancel()
        localChangesJob = viewModelScope.launch(Dispatchers.IO) {
            val ch = gitHubRepo.computeLocalChanges(proj)
            _uiState.update { it.copy(localChanges = ch) }
        }
    }

    fun pushChanges(force: Boolean = false) {
        val proj = _uiState.value.activeProject ?: return
        val cfg = _uiState.value.projectConfig ?: return
        viewModelScope.launch {
            StudioDiagnostics.trackJob("git_push")
            _uiState.update { it.copy(isBusy = true, conflictWarning = null) }
            try {
                val res = gitHubRepo.pushChanges(proj, _uiState.value.commitMessage, forceIfDiverged = force)
                res.fold(
                    onSuccess = { sha ->
                        val (updatedCfg, ch) = withContext(Dispatchers.IO) {
                            gitHubRepo.readProjectConfig(proj) to gitHubRepo.computeLocalChanges(proj)
                        }
                        _uiState.update {
                            it.copy(
                                isBusy = false,
                                commitMessage = "",
                                projectConfig = updatedCfg,
                                localChanges = ch,
                                statusMessage = "Pushed commit ${sha.take(7)}"
                            )
                        }
                        loadRepoDetails(cfg.owner, cfg.repo, cfg.branch)
                    },
                    onFailure = { err ->
                        val isConflict = err.message?.startsWith("CONFLICT:") == true
                        _uiState.update {
                            it.copy(
                                isBusy = false,
                                conflictWarning = if (isConflict) err.message else null,
                                statusMessage = if (!isConflict) err.message else null
                            )
                        }
                    }
                )
            } finally {
                _uiState.update { it.copy(isBusy = false) }
                StudioDiagnostics.finishJob("git_push")
            }
        }
    }

    fun addBuildWorkflow() {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            val path = withContext(Dispatchers.IO) { gitHubRepo.writeWorkflowFileToProject(proj) }
            refreshLocalChanges()
            _uiState.update {
                it.copy(
                    commitMessage = "ci: add Android GitHub Actions build workflow",
                    statusMessage = "Wrote $path — tap Push to commit!"
                )
            }
        }
    }

    fun triggerBuildApk() {
        val cfg = _uiState.value.projectConfig ?: return
        viewModelScope.launch {
            StudioDiagnostics.trackJob("git_trigger_build")
            _uiState.update { it.copy(isBusy = true, failureLogs = null, activeRunArtifacts = emptyList()) }
            try {
                val res = gitHubRepo.dispatchBuildWorkflow(cfg.owner, cfg.repo, cfg.branch)
                res.fold(
                    onSuccess = {
                        _uiState.update { it.copy(isBusy = false, statusMessage = "Build dispatched on ${cfg.branch}") }
                        startPollingBuilds(cfg.owner, cfg.repo, cfg.branch)
                    },
                    onFailure = { err ->
                        _uiState.update { it.copy(isBusy = false, statusMessage = err.message) }
                    }
                )
            } finally {
                _uiState.update { it.copy(isBusy = false) }
                StudioDiagnostics.finishJob("git_trigger_build")
            }
        }
    }

    private fun startPollingBuilds(owner: String, repo: String, branch: String) {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            StudioDiagnostics.trackJob("git_poll_build")
            _uiState.update { it.copy(isPollingBuild = true) }
            try {
                repeat(60) {
                    delay(5000)
                    val runs = gitHubRepo.listWorkflowRuns(owner, repo, branch).getOrDefault(emptyList())
                    _uiState.update { it.copy(workflowRuns = runs) }
                    val latest = runs.firstOrNull()
                    if (latest != null && latest.status == "completed") {
                        _uiState.update { it.copy(isPollingBuild = false) }
                        if (latest.conclusion == "success") {
                            val arts = gitHubRepo.listRunArtifacts(owner, repo, latest.id).getOrDefault(emptyList())
                            _uiState.update { it.copy(activeRunArtifacts = arts) }
                        } else {
                            val logs = gitHubRepo.fetchRunLogsSummary(owner, repo, latest.id).getOrNull()
                            _uiState.update { it.copy(failureLogs = logs) }
                        }
                        return@launch
                    }
                }
            } finally {
                _uiState.update { it.copy(isPollingBuild = false) }
                StudioDiagnostics.finishJob("git_poll_build")
            }
        }
    }

    fun loadArtifactsForRun(run: WorkflowRunInfo) {
        val cfg = _uiState.value.projectConfig ?: return
        viewModelScope.launch {
            if (run.conclusion == "success") {
                val arts = gitHubRepo.listRunArtifacts(cfg.owner, cfg.repo, run.id).getOrDefault(emptyList())
                _uiState.update { it.copy(activeRunArtifacts = arts, failureLogs = null) }
            } else {
                val logs = gitHubRepo.fetchRunLogsSummary(cfg.owner, cfg.repo, run.id).getOrNull()
                _uiState.update { it.copy(failureLogs = logs, activeRunArtifacts = emptyList()) }
            }
        }
    }

    fun downloadApkArtifact(artifact: WorkflowArtifactInfo, onPromptInstall: (Intent) -> Unit) {
        val cfg = _uiState.value.projectConfig ?: return
        viewModelScope.launch {
            StudioDiagnostics.trackJob("git_download_apk")
            _uiState.update { it.copy(isBusy = true) }
            try {
                val res = gitHubRepo.downloadAndExtractApkArtifact(cfg.owner, cfg.repo, artifact.id)
                _uiState.update { it.copy(isBusy = false) }
                res.fold(
                    onSuccess = { apk ->
                        _uiState.update { it.copy(downloadedApkFile = apk, statusMessage = "Downloaded ${apk.name}") }
                        onPromptInstall(gitHubRepo.buildApkInstallIntent(apk))
                    },
                    onFailure = { err ->
                        _uiState.update { it.copy(statusMessage = err.message) }
                    }
                )
            } finally {
                _uiState.update { it.copy(isBusy = false) }
                StudioDiagnostics.finishJob("git_download_apk")
            }
        }
    }

    fun askAiToFixBuildFailure() {
        val proj = _uiState.value.activeProject ?: return
        val logs = _uiState.value.failureLogs ?: return
        sharedState.triggerAiFix(proj.id, "Analyze and fix this GitHub Actions Android build error:\n$logs")
    }

    fun clearStatus() = _uiState.update { it.copy(statusMessage = null) }

    override fun onCleared() {
        pollJob?.cancel()
        devicePollJob?.cancel()
        repoDetailsJob?.cancel()
        localChangesJob?.cancel()
        StudioDiagnostics.uiResetHandlers.remove("git")
        StudioDiagnostics.workerRestartHandlers.remove("git")
        super.onCleared()
    }
}
