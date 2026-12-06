package com.example.ui.projects

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.archive.ArchiveScanResult
import com.example.data.archive.DetectedPackItem
import com.example.data.archive.DetectedPackType
import com.example.data.archive.DuplicateUuidAction
import com.example.data.archive.ScannedArchivePair
import com.example.ui.theme.StudioWarning

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ArchiveContentsDialog(
    scan: ArchiveScanResult,
    onImport: (
        updatedPairs: List<ScannedArchivePair>,
        updatedPacks: List<DetectedPackItem>,
        createBundle: Boolean,
        bundleName: String
    ) -> Unit,
    onCancel: () -> Unit
) {
    var packsState by remember(scan.scanId) { mutableStateOf(scan.packs) }
    var pairsState by remember(scan.scanId) { mutableStateOf(scan.pairs) }
    var createBundle by remember(scan.scanId) { mutableStateOf(scan.createAsBundleByDefault) }
    var bundleName by remember(scan.scanId) {
        mutableStateOf(scan.sourceLabel.substringBeforeLast('.').ifBlank { "Addon Bundle" })
    }
    var query by remember { mutableStateOf("") }
    var ignoredExpanded by remember { mutableStateOf(false) }

    val packById = remember(packsState) { packsState.associateBy { it.id } }
    val allRpPacks = remember(packsState) { packsState.filter { it.packType == DetectedPackType.RESOURCE } }
    val visiblePairs = remember(pairsState, packById, query) {
        pairsState.filter { p ->
            if (query.isBlank()) true else {
                val bp = p.bpPackId?.let { packById[it] }
                val rp = p.rpPackId?.let { packById[it] }
                val st = p.standalonePackId?.let { packById[it] }
                p.title.contains(query, true) ||
                    bp?.name?.contains(query, true) == true ||
                    rp?.name?.contains(query, true) == true ||
                    st?.name?.contains(query, true) == true
            }
        }
    }
    val selectedCount = pairsState.count { it.selected }

    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .imePadding()
                .padding(14.dp),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 3.dp
        ) {
            Column(
                modifier = Modifier.fillMaxSize().padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Archive, null, tint = MaterialTheme.colorScheme.primary)
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Archive contents", style = MaterialTheme.typography.titleLarge)
                            Text(
                                "${scan.sourceLabel} • ${packsState.size} pack(s) • ${formatBytes(scan.totalUnpackedBytes)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    IconButton(onClick = onCancel) { Icon(Icons.Default.Close, "Cancel import") }
                }

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search detected packs...") },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (pairsState.size > 1) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Group into Bundle", style = MaterialTheme.typography.labelLarge)
                                    Text(
                                        "Imports ${pairsState.size} add-ons under an expandable Bundle header",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(checked = createBundle, onCheckedChange = { createBundle = it })
                            }
                            if (createBundle) {
                                OutlinedTextField(
                                    value = bundleName,
                                    onValueChange = { bundleName = it },
                                    label = { Text("Bundle Name") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(visiblePairs, key = { it.pairId }) { pair ->
                        val bp = pair.bpPackId?.let { packById[it] }
                        val rp = pair.rpPackId?.let { packById[it] }
                        val standalone = pair.standalonePackId?.let { packById[it] }
                        val packsInCard = listOfNotNull(bp, rp, standalone)
                        var rpMenuOpen by remember { mutableStateOf(false) }

                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = if (pair.selected) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                            )
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(
                                        checked = pair.selected,
                                        onCheckedChange = { checked ->
                                            pairsState = pairsState.map {
                                                if (it.pairId == pair.pairId) it.copy(selected = checked) else it
                                            }
                                        }
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            pair.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            "Pairing: ${pair.pairedBy}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }

                                packsInCard.forEach { pack ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(start = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                "${pack.packType.label}: ${pack.name}",
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                "${pack.relativeRoot} • ${pack.fileCount} files (${formatBytes(pack.totalBytes)}) • v${pack.versionString}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }

                                    // Duplicate UUID resolution controls if conflicting with an installed project
                                    if (pack.conflictingProjectId != null) {
                                        Surface(
                                            color = StudioWarning.copy(alpha = 0.14f),
                                            shape = RoundedCornerShape(8.dp),
                                            modifier = Modifier.fillMaxWidth().padding(start = 8.dp)
                                        ) {
                                            Column(
                                                modifier = Modifier.padding(8.dp),
                                                verticalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                Row(
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Icon(Icons.Default.Warning, null, tint = StudioWarning, modifier = Modifier.size(16.dp))
                                                    Text(
                                                        "UUID matches '${pack.conflictingProjectName}'",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = StudioWarning,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                }
                                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    DuplicateUuidAction.entries.forEach { action ->
                                                        FilterChip(
                                                            selected = pack.duplicateAction == action,
                                                            onClick = {
                                                                packsState = packsState.map {
                                                                    if (it.id == pack.id) it.copy(duplicateAction = action) else it
                                                                }
                                                            },
                                                            label = { Text(action.label) }
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                // Manual BP <-> RP re-pairing picker when multiple RP packs exist
                                if (bp != null && allRpPacks.isNotEmpty()) {
                                    Box(modifier = Modifier.padding(start = 8.dp)) {
                                        OutlinedButton(onClick = { rpMenuOpen = true }) {
                                            Icon(Icons.Default.Link, null, modifier = Modifier.size(15.dp))
                                            Spacer(Modifier.size(4.dp))
                                            Text(
                                                "RP: ${rp?.name ?: "None (BP only)"}",
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Icon(Icons.Default.KeyboardArrowDown, null, modifier = Modifier.size(16.dp))
                                        }
                                        DropdownMenu(expanded = rpMenuOpen, onDismissRequest = { rpMenuOpen = false }) {
                                            DropdownMenuItem(
                                                text = { Text("None (BP only)") },
                                                onClick = {
                                                    rpMenuOpen = false
                                                    pairsState = reAssignRpInPair(pairsState, pair.pairId, null, packById)
                                                }
                                            )
                                            allRpPacks.forEach { candRp ->
                                                DropdownMenuItem(
                                                    text = { Text("${candRp.name} (${candRp.relativeRoot})") },
                                                    onClick = {
                                                        rpMenuOpen = false
                                                        pairsState = reAssignRpInPair(pairsState, pair.pairId, candRp.id, packById)
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (scan.ignoredFiles.isNotEmpty()) {
                        item(key = "ignored_hdr") {
                            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { ignoredExpanded = !ignoredExpanded }
                                    .padding(vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "Ignored files (${scan.ignoredFiles.size})",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Icon(
                                    if (ignoredExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = "Toggle ignored files"
                                )
                            }
                        }
                        if (ignoredExpanded) {
                            items(scan.ignoredFiles, key = { it.relativePath }) { ig ->
                                Text(
                                    "• ${ig.relativePath} — ${ig.reason}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    TextButton(onClick = onCancel) { Text("Cancel") }
                    OutlinedButton(
                        onClick = { onImport(pairsState, packsState, createBundle, bundleName) },
                        enabled = selectedCount > 0
                    ) {
                        Text("Import Selected ($selectedCount)")
                    }
                    Button(
                        onClick = {
                            val allSel = pairsState.map { it.copy(selected = true) }
                            onImport(allSel, packsState, createBundle, bundleName)
                        }
                    ) {
                        Text("Import All (${pairsState.size})")
                    }
                }
            }
        }
    }
}

private fun reAssignRpInPair(
    pairs: List<ScannedArchivePair>,
    targetPairId: String,
    newRpPackId: String?,
    packById: Map<String, DetectedPackItem>
): List<ScannedArchivePair> {
    val updated = pairs.map { pair ->
        when {
            pair.pairId == targetPairId -> pair.copy(
                rpPackId = newRpPackId,
                pairedBy = if (newRpPackId == null) "Standalone" else "Manual"
            )
            // Detach newRpPackId from any other pair that previously claimed it
            newRpPackId != null && pair.rpPackId == newRpPackId -> pair.copy(
                rpPackId = null,
                pairedBy = if (pair.bpPackId != null) "Standalone" else pair.pairedBy
            )
            else -> pair
        }
    }.filter { it.bpPackId != null || it.rpPackId != null || it.standalonePackId != null }

    // If an orphan RP still exists after detaching from targetPairId, ensure no RP pack is lost
    val assignedRpIds = updated.mapNotNull { it.rpPackId }.toSet()
    val orphanRps = packById.values.filter { it.packType == DetectedPackType.RESOURCE && it.id !in assignedRpIds }
    return updated + orphanRps.mapIndexed { idx, rp ->
        ScannedArchivePair(
            pairId = "pair_orphan_${rp.id}_$idx",
            title = rp.name,
            rpPackId = rp.id,
            pairedBy = "Standalone",
            selected = false
        )
    }
}
