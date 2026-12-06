package com.example.ui.git

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Commit
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.theme.StudioError
import com.example.ui.theme.StudioSuccess
import com.example.ui.theme.StudioWarning

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GitScreen(
    viewModel: GitViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var patInput by remember { mutableStateOf("") }
    var oauthClientId by remember { mutableStateOf("") }
    var showCreateRepo by remember { mutableStateOf(false) }
    var showNewBranch by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text("GitHub & Actions CI/CD", style = MaterialTheme.typography.headlineSmall)
        }

        if (state.isBusy || state.isPollingBuild) {
            item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
        }

        state.statusMessage?.let { msg ->
            item {
                Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Row(modifier = Modifier.padding(10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(msg, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = { viewModel.clearStatus() }) { Text("OK") }
                    }
                }
            }
        }

        // Auth Card
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Default.Key, null)
                        Text(
                            if (state.hasToken) "Authenticated${state.username?.let { " as @$it" } ?: ""}"
                            else "Connect GitHub (Encrypted PAT / OAuth)",
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Text(
                        "Required fine-grained PAT scopes: Contents (Read & Write), Actions (Read & Write), Workflows (Read & Write).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (!state.hasToken) {
                        OutlinedTextField(
                            value = patInput,
                            onValueChange = { patInput = it },
                            label = { Text("GitHub Personal Access Token") },
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth().testTag("github_pat_input"),
                            singleLine = true
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { viewModel.savePatToken(patInput); patInput = "" }) {
                                Text("Save Token")
                            }
                            OutlinedTextField(
                                value = oauthClientId,
                                onValueChange = { oauthClientId = it },
                                label = { Text("OAuth Client ID (opt)") },
                                modifier = Modifier.weight(1f),
                                singleLine = true
                            )
                            OutlinedButton(onClick = { if (oauthClientId.isNotBlank()) viewModel.startOAuthDeviceFlow(oauthClientId) }) {
                                Text("Device Flow")
                            }
                        }
                        state.deviceFlowCode?.let { dc ->
                            Text("Visit ${dc.verificationUri} and enter code: ${dc.userCode}", fontWeight = FontWeight.Bold, color = StudioSuccess)
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { viewModel.verifyAndLoadRepos() }) { Text("Refresh Repos") }
                            OutlinedButton(onClick = { viewModel.clearToken() }) { Text("Disconnect") }
                        }
                    }
                }
            }
        }

        // Repo Browser & Linking
        if (state.hasToken && state.activeProject != null) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                state.projectConfig?.let { "Linked: ${it.owner}/${it.repo} (${it.branch})" } ?: "Link Repository",
                                fontWeight = FontWeight.SemiBold
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(onClick = { viewModel.generateGitignore() }) { Text(".gitignore") }
                                TextButton(onClick = { showCreateRepo = true }) { Text("+ New Repo") }
                            }
                        }

                        if (state.repos.isNotEmpty()) {
                            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                state.repos.take(12).forEach { repo ->
                                    val linked = state.projectConfig?.repo == repo.name && state.projectConfig?.owner == repo.ownerLogin
                                    FilterChip(
                                        selected = linked,
                                        onClick = { viewModel.linkRepo(repo.ownerLogin, repo.name, repo.defaultBranch) },
                                        label = { Text(repo.name) }
                                    )
                                }
                            }
                        }

                        if (state.branches.isNotEmpty()) {
                            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("Branch:", style = MaterialTheme.typography.labelMedium)
                                state.branches.forEach { b ->
                                    FilterChip(
                                        selected = state.projectConfig?.branch == b.name,
                                        onClick = {
                                            val cfg = state.projectConfig ?: return@FilterChip
                                            viewModel.linkRepo(cfg.owner, cfg.repo, b.name)
                                        },
                                        label = { Text(b.name) }
                                    )
                                }
                                AssistChip(onClick = { showNewBranch = true }, label = { Text("+ Branch") })
                            }
                        }
                    }
                }
            }
        }

        // Pull / Push Sync Card
        if (state.projectConfig != null) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Sync (${state.localChanges.size} local change(s))", fontWeight = FontWeight.SemiBold)
                        state.localChanges.take(8).forEach { ch ->
                            Text("• [${ch.status}] ${ch.path}", style = MaterialTheme.typography.labelSmall)
                        }

                        state.conflictWarning?.let { warn ->
                            Surface(color = StudioWarning.copy(alpha = 0.2f), shape = RoundedCornerShape(8.dp)) {
                                Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(warn, style = MaterialTheme.typography.bodySmall, color = StudioWarning)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(onClick = { viewModel.stagePull() }) { Text("Pull First") }
                                        OutlinedButton(onClick = { viewModel.pushChanges(force = true) }) { Text("Force Push") }
                                    }
                                }
                            }
                        }

                        OutlinedTextField(
                            value = state.commitMessage,
                            onValueChange = { viewModel.updateCommitMessage(it) },
                            label = { Text("Commit message") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { viewModel.suggestCommitMessage() }) { Text("AI Suggest") }
                            OutlinedButton(onClick = { viewModel.stagePull() }) {
                                Icon(Icons.Default.CloudDownload, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.size(4.dp))
                                Text("Pull")
                            }
                            Button(onClick = { viewModel.pushChanges(force = false) }) {
                                Icon(Icons.Default.CloudUpload, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.size(4.dp))
                                Text("Push")
                            }
                        }
                    }
                }
            }

            // Build on GitHub (Actions CI/CD)
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Default.Build, null, tint = MaterialTheme.colorScheme.primary)
                            Text("Build APK on GitHub Actions", fontWeight = FontWeight.SemiBold)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { viewModel.addBuildWorkflow() }) { Text("Add build.yml") }
                            Button(onClick = { viewModel.triggerBuildApk() }, modifier = Modifier.testTag("build_apk_github_btn")) {
                                Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.size(4.dp))
                                Text("Build APK")
                            }
                        }

                        state.failureLogs?.let { logs ->
                            Surface(color = StudioError.copy(alpha = 0.16f), shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(logs.take(500), style = MaterialTheme.typography.labelSmall, color = StudioError)
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Button(onClick = { viewModel.askAiToFixBuildFailure() }) {
                                            Icon(Icons.Default.AutoFixHigh, null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.size(4.dp))
                                            Text("Fix with AI")
                                        }
                                        OutlinedButton(onClick = {
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                            cm.setPrimaryClip(ClipData.newPlainText("Build Failure Logs", logs))
                                        }) {
                                            Icon(Icons.Default.ContentCopy, null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.size(4.dp))
                                            Text("Copy details")
                                        }
                                    }
                                }
                            }
                        }

                        state.activeRunArtifacts.forEach { art ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("${art.name} (${art.sizeInBytes / 1024} KB)", style = MaterialTheme.typography.bodySmall)
                                Button(onClick = {
                                    viewModel.downloadApkArtifact(art) { installIntent ->
                                        runCatching { context.startActivity(Intent.createChooser(installIntent, "Install APK")) }
                                    }
                                }) {
                                    Icon(Icons.Default.Download, null, modifier = Modifier.size(16.dp))
                                    Text("Install APK")
                                }
                            }
                        }

                        state.workflowRuns.take(5).forEach { run ->
                            Row(
                                modifier = Modifier.fillMaxWidth().clickable { viewModel.loadArtifactsForRun(run) }.padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("#${run.runNumber} • ${run.headBranch}", style = MaterialTheme.typography.bodySmall)
                                Text(
                                    run.conclusion ?: run.status,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = when (run.conclusion) {
                                        "success" -> StudioSuccess
                                        "failure" -> StudioError
                                        else -> StudioWarning
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // Commit History
            item { Text("Commit History", style = MaterialTheme.typography.titleMedium) }
            items(state.commits.take(15), key = { it.sha }) { commit ->
                Card(modifier = Modifier.fillMaxWidth().clickable { viewModel.inspectCommit(commit.sha) }) {
                    Row(modifier = Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Commit, null, modifier = Modifier.size(18.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(commit.message.lineSequence().firstOrNull() ?: "", fontWeight = FontWeight.Medium)
                            Text("${commit.sha.take(7)} • ${commit.authorName}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }

    state.stagedPull?.let { staged ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissStagedPull() },
            title = { Text("Pull Diff Preview (${staged.diffs.size} file(s))") },
            text = {
                LazyColumn(modifier = Modifier.height(220.dp)) {
                    items(staged.diffs) { d ->
                        Text("[${d.status}] ${d.relativePath}", style = MaterialTheme.typography.labelSmall)
                    }
                }
            },
            confirmButton = { Button(onClick = { viewModel.applyPull() }) { Text("Snapshot & Apply Pull") } },
            dismissButton = { TextButton(onClick = { viewModel.dismissStagedPull() }) { Text("Cancel") } }
        )
    }

    state.selectedCommitFiles?.let { (sha, files) ->
        AlertDialog(
            onDismissRequest = { viewModel.closeCommitDetail() },
            title = { Text("Commit ${sha.take(7)} Files") },
            text = {
                LazyColumn(modifier = Modifier.height(220.dp)) {
                    items(files) { f ->
                        Text("[${f.status}] ${f.filename} (+${f.additions} -${f.deletions})", style = MaterialTheme.typography.labelSmall)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { viewModel.closeCommitDetail() }) { Text("Close") } }
        )
    }

    if (showCreateRepo) {
        var rName by remember { mutableStateOf(state.activeProject?.name?.lowercase()?.replace(" ", "-") ?: "my-bedrock-addon") }
        var isPriv by remember { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { showCreateRepo = false },
            title = { Text("Create GitHub Repository") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()).imePadding(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(value = rName, onValueChange = { rName = it }, label = { Text("Repo name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = isPriv, onCheckedChange = { isPriv = it })
                        Text("Private repository")
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.createRepoAndLink(rName, "Created in Bedrock Studio", isPriv)
                    showCreateRepo = false
                }) { Text("Create & Link") }
            },
            dismissButton = { TextButton(onClick = { showCreateRepo = false }) { Text("Cancel") } }
        )
    }

    if (showNewBranch) {
        var bName by remember { mutableStateOf("feature/update") }
        AlertDialog(
            onDismissRequest = { showNewBranch = false },
            title = { Text("Create Branch") },
            text = {
                OutlinedTextField(
                    value = bName,
                    onValueChange = { bName = it },
                    label = { Text("Branch name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().imePadding()
                )
            },
            confirmButton = { Button(onClick = { viewModel.createBranch(bName); showNewBranch = false }) { Text("Create") } },
            dismissButton = { TextButton(onClick = { showNewBranch = false }) { Text("Cancel") } }
        )
    }
}
