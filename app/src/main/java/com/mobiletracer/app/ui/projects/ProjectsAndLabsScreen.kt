package com.mobiletracer.app.ui.projects

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mobiletracer.app.storage.LabProgressEntity
import com.mobiletracer.app.storage.SavedLabInfo
import com.mobiletracer.app.viewmodel.WorkspaceUiState
import com.mobiletracer.engine.labs.BuiltInLabCatalog
import com.mobiletracer.engine.labs.LabTrack

/**
 * Dedicated Project Management & Guided Cisco Learning Labs Hub:
 * - **Projects tab**: Active workspace telemetry, Save / Duplicate / Delete / Export / Import `.mtr` v2 archives
 *   (including logical zones & notes), Auto-Save recovery, Starter LAN, and Enterprise Hotel Blueprint.
 * - **Cisco Labs tab**: All 26 built-in CCNA 200-301, CCNP ENCOR, CCNP ENARSI & CCIE Mega-Labs with live progress.
 */
@Composable
fun ProjectsAndLabsScreen(
    state: WorkspaceUiState,
    onSaveProject: (String) -> Unit,
    onLoadProject: (String) -> Unit,
    onDuplicateProject: (String) -> Unit,
    onDeleteProject: (String) -> Unit,
    onExportMtr: () -> Unit,
    onImportMtr: () -> Unit,
    onRestoreAutoSave: () -> Unit,
    onLoadStarter: () -> Unit,
    onLoadEnterpriseBlueprint: () -> Unit,
    onCreateEmptyProject: (String) -> Unit,
    onStartGuidedLab: (String) -> Unit,
    onOpenActiveGrader: () -> Unit,
    modifier: Modifier = Modifier
) {
    var activeTab by remember { mutableIntStateOf(0) }
    var projectNameInput by remember(state.labName) { mutableStateOf(state.labName) }
    var selectedTrack by remember { mutableStateOf<LabTrack?>(null) }

    val allLabs = remember { BuiltInLabCatalog.allLabs }
    val filteredLabs = remember(selectedTrack, allLabs) {
        if (selectedTrack == null) allLabs else allLabs.filter { it.track == selectedTrack }
    }
    val completedCount = state.labProgressMap.values.count { it.isCompleted }

    Column(modifier = modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = activeTab) {
            Tab(
                selected = activeTab == 0,
                onClick = { activeTab = 0 },
                text = { Text("Projects (${state.savedLabs.size})", fontSize = 12.sp) }
            )
            Tab(
                selected = activeTab == 1,
                onClick = { activeTab = 1 },
                text = { Text("Cisco Labs ($completedCount/${allLabs.size})", fontSize = 12.sp) }
            )
        }

        if (activeTab == 0) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Active Workspace Project",
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "${state.devices.size} devices • ${state.links.size} links • ${state.canvasZones.size} zones • ${state.canvasNotes.size} notes • ${state.capturedTraces.size} frames",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = projectNameInput,
                                    onValueChange = { projectNameInput = it },
                                    label = { Text("Project Name (.mtr)") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                Button(onClick = { onSaveProject(projectNameInput) }) {
                                    Icon(Icons.Default.Save, null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Save", fontSize = 12.sp)
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                OutlinedButton(onClick = onExportMtr, modifier = Modifier.weight(1f)) {
                                    Icon(Icons.Default.Upload, null, modifier = Modifier.size(15.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Export .mtr", fontSize = 11.sp)
                                }
                                OutlinedButton(onClick = onImportMtr, modifier = Modifier.weight(1f)) {
                                    Icon(Icons.Default.Download, null, modifier = Modifier.size(15.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Import .mtr", fontSize = 11.sp)
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { onCreateEmptyProject("New Topology ${(System.currentTimeMillis() / 1000L) % 1000}") },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(Icons.Default.Add, null, modifier = Modifier.size(15.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("New Empty", fontSize = 11.sp)
                                }
                                OutlinedButton(onClick = onLoadStarter, modifier = Modifier.weight(1f)) {
                                    Icon(Icons.Default.Hub, null, modifier = Modifier.size(15.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Starter LAN", fontSize = 11.sp)
                                }
                            }
                            Button(
                                onClick = onLoadEnterpriseBlueprint,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Default.School, null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Deploy 9-Device Enterprise Hotel Blueprint (C9300 + ASA 5506-X)", fontSize = 11.sp)
                            }
                            if (state.hasAutoSaveSnapshot) {
                                OutlinedButton(
                                    onClick = onRestoreAutoSave,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Default.Restore, null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Restore Latest Room DB Auto-Save Snapshot", fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }

                item {
                    HorizontalDivider()
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Saved Offline Projects (${state.savedLabs.size})",
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }

                if (state.savedLabs.isEmpty()) {
                    item {
                        Text(
                            text = "No saved .mtr project archives yet. Enter a name above and tap Save.",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    items(state.savedLabs, key = { it.fileName }) { saved ->
                        SavedProjectCard(
                            saved = saved,
                            onLoad = { onLoadProject(saved.fileName) },
                            onDuplicate = { onDuplicateProject(saved.fileName) },
                            onDelete = { onDeleteProject(saved.fileName) }
                        )
                    }
                }
            }
        } else {
            Column(modifier = Modifier.fillMaxSize()) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    item {
                        FilterChip(
                            selected = selectedTrack == null,
                            onClick = { selectedTrack = null },
                            label = { Text("All (${allLabs.size})", fontSize = 11.sp) }
                        )
                    }
                    items(LabTrack.entries) { track ->
                        FilterChip(
                            selected = selectedTrack == track,
                            onClick = { selectedTrack = if (selectedTrack == track) null else track },
                            label = { Text(track.displayName, fontSize = 11.sp) }
                        )
                    }
                }

                if (state.activeGuidedLabId != null) {
                    Surface(
                        onClick = onOpenActiveGrader,
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 2.dp),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Active Lab Progress: ${state.activeLabGrade?.percentComplete ?: 0}% — Tap to view Objectives & Auto-Grader",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filteredLabs, key = { it.id }) { lab ->
                        val progress: LabProgressEntity? = state.labProgressMap[lab.id]
                        val isActive = state.activeGuidedLabId == lab.id
                        val isDone = progress?.isCompleted == true
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(
                                width = if (isActive) 1.5.dp else 1.dp,
                                color = when {
                                    isActive -> MaterialTheme.colorScheme.primary
                                    isDone -> Color(0xFF22C55E).copy(alpha = 0.65f)
                                    else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
                                }
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = "#${lab.number.toString().padStart(2, '0')} ${lab.title}",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (isDone) {
                                        Icon(
                                            imageVector = Icons.Default.CheckCircle,
                                            contentDescription = "Completed",
                                            tint = Color(0xFF22C55E),
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = "${lab.track.displayName} • ${lab.difficulty.label} • ${lab.objectives.size} objectives • Best: ${progress?.bestPercent ?: 0}%",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = lab.summary,
                                    fontSize = 11.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    Button(
                                        onClick = { onStartGuidedLab(lab.id) },
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                                    ) {
                                        Text(if (isActive) "Reload Lab" else "Launch Lab", fontSize = 11.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SavedProjectCard(
    saved: SavedLabInfo,
    onLoad: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(saved.labName, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    text = "${saved.fileName} • ${saved.sizeBytes} bytes",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = onLoad) {
                Icon(Icons.Default.FolderOpen, contentDescription = "Open project", tint = MaterialTheme.colorScheme.primary)
            }
            IconButton(onClick = onDuplicate) {
                Icon(Icons.Default.ContentCopy, contentDescription = "Duplicate project")
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Default.Delete, contentDescription = "Delete project", tint = MaterialTheme.colorScheme.error)
            }
        }
    }
}
