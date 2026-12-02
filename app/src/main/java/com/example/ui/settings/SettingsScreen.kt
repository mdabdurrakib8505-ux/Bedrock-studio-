package com.example.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.model.EditorTheme
import com.example.core.model.MinecraftTargetVersion

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val settings by viewModel.settingsFlow.collectAsStateWithLifecycle()
    val status by viewModel.statusMessage.collectAsStateWithLifecycle()

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? -> if (uri != null) viewModel.exportSettings(uri) }

    val restoreLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? -> if (uri != null) viewModel.restoreSettings(uri) }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Settings & Preferences", style = MaterialTheme.typography.headlineSmall)

        status?.let {
            Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Appearance & Theme", fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EditorTheme.entries.forEach { t ->
                        FilterChip(
                            selected = settings.editorTheme == t,
                            onClick = { viewModel.setTheme(t) },
                            label = { Text(t.label) },
                            modifier = Modifier.testTag("theme_chip_${t.name}")
                        )
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Material You Dynamic Color (Android 12+)")
                    Switch(checked = settings.dynamicColor, onCheckedChange = { viewModel.setDynamicColor(it) })
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Code Editor", fontWeight = FontWeight.SemiBold)
                Text("Font Size: ${settings.fontSizeSp.toInt()}sp")
                Slider(value = settings.fontSizeSp, onValueChange = { viewModel.setFontSize(it) }, valueRange = 10f..22f)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Word Wrap")
                    Switch(checked = settings.wordWrap, onCheckedChange = { viewModel.setWordWrap(it) })
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Crash-safe Autosave")
                    Switch(checked = settings.autoSaveEnabled, onCheckedChange = { viewModel.setAutoSave(it) })
                }
                Text("Customizable Toolbar Actions", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("save", "format", "validate", "find", "ai_fix").forEach { act ->
                        FilterChip(
                            selected = act in settings.showToolbarActions,
                            onClick = { viewModel.toggleToolbarAction(act) },
                            label = { Text(act) }
                        )
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Default Minecraft Target Version", fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MinecraftTargetVersion.entries.forEach { v ->
                        FilterChip(
                            selected = settings.targetMinecraftVersion == v,
                            onClick = { viewModel.setTargetMcVersion(v) },
                            label = { Text(v.displayName) }
                        )
                    }
                }
                Text("Language", fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("en" to "English", "es" to "Español", "ja" to "日本語", "pt" to "Português").forEach { (code, label) ->
                        FilterChip(
                            selected = settings.languageCode == code,
                            onClick = { viewModel.setLanguage(code) },
                            label = { Text(label) }
                        )
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Offline-First & Privacy", fontWeight = FontWeight.SemiBold)
                Text(
                    "Telemetry is disabled by default. API keys and GitHub tokens stay encrypted in Android Keystore and are never logged or exported.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { exportLauncher.launch("bedrock_studio_settings.json") }) {
                        Text("Backup Settings")
                    }
                    OutlinedButton(onClick = { restoreLauncher.launch(arrayOf("application/json", "*/*")) }) {
                        Text("Restore Settings")
                    }
                }
            }
        }
    }
}
