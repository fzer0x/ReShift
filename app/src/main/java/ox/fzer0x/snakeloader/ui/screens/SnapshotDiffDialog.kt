package ox.fzer0x.snakeloader.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import ox.fzer0x.snakeloader.data.DiffChangeKind
import ox.fzer0x.snakeloader.data.DiffEntryFilter
import ox.fzer0x.snakeloader.data.Il2CppSnapshotMeta
import ox.fzer0x.snakeloader.data.ScriptAuditSeverity
import ox.fzer0x.snakeloader.data.ScriptAuditVerdict
import ox.fzer0x.snakeloader.ui.viewmodels.Il2CppViewModel
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SeniorSnapshotDiffDialog(
    viewModel: Il2CppViewModel,
    onDismiss: () -> Unit,
    onResolveBrokenWithAi: ((ox.fzer0x.snakeloader.data.ScriptAuditReport, ox.fzer0x.snakeloader.data.ScriptAuditFinding?) -> Unit)? = null
) {
    val context = LocalContext.current
    val snapshots = viewModel.snapshots.value
    val diffReport = viewModel.diffReport.value
    val isDiffing = viewModel.isDiffing.value
    val selectedApp = viewModel.selectedApp.value
    val diffKindFilter = viewModel.diffKindFilter.value
    val availableModules = viewModel.availableModules.value
    val selectedAuditScript = viewModel.selectedAuditScript.value
    val scriptAuditReport = viewModel.scriptAuditReport.value
    val isAuditingScript = viewModel.isAuditingScript.value

    var activeTab by remember { mutableIntStateOf(0) }
    var snapshotLabelInput by remember { mutableStateOf("") }
    var diffFilter by remember { mutableStateOf("") }
    var selectedBaseline by remember(snapshots) { mutableStateOf(snapshots.firstOrNull()) }
    // null target means "Current DB"
    var selectedTarget by remember(snapshots) { mutableStateOf<Il2CppSnapshotMeta?>(null) }
    var expandedClassKeys by remember { mutableStateOf(setOf<String>()) }
    var showModulePicker by remember { mutableStateOf(false) }
    var moduleSearchQuery by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        viewModel.loadSnapshots(context)
        viewModel.loadAvailableModules()
    }

    fun runActiveDiff(overrideFilter: DiffEntryFilter = diffKindFilter) {
        val base = selectedBaseline ?: return
        val target = selectedTarget
        if (target != null && target.id != base.id) {
            viewModel.compareTwoSnapshots(context, base, target, diffFilter, overrideFilter)
        } else {
            viewModel.compareSnapshotWithCurrent(context, base, diffFilter, overrideFilter)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.96f)
                .fillMaxHeight(0.91f),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "IL2CPP / UE4 Snapshot Diff & Audit",
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                        Text(
                            text = selectedApp?.packageName ?: "No target app selected",
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, "Close")
                    }
                }

                // 3-Tab Switcher
                PrimaryTabRow(
                    selectedTabIndex = activeTab,
                    containerColor = MaterialTheme.colorScheme.surface,
                    divider = {}
                ) {
                    Tab(
                        selected = activeTab == 0,
                        onClick = { activeTab = 0 },
                        text = { Text("Snapshots (${snapshots.size})", fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1) }
                    )
                    Tab(
                        selected = activeTab == 1,
                        onClick = { activeTab = 1 },
                        text = { Text("Diff Explorer", fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1) }
                    )
                    Tab(
                        selected = activeTab == 2,
                        onClick = {
                            viewModel.loadAvailableModules()
                            activeTab = 2
                        },
                        text = { Text("Script Audit", fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1) }
                    )
                }

                when (activeTab) {
                    // ============================================================
                    // TAB 0: SNAPSHOTS & BASELINE/TARGET SELECTION
                    // ============================================================
                    0 -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = snapshotLabelInput,
                                onValueChange = { snapshotLabelInput = it },
                                label = { Text("Snapshot Label (optional)", fontSize = 11.sp) },
                                placeholder = { Text("e.g. v1.4.0 baseline", fontSize = 11.sp) },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp)
                            )
                            Button(
                                onClick = {
                                    viewModel.saveCurrentSnapshot(context, snapshotLabelInput) { id ->
                                        Toast.makeText(
                                            context,
                                            if (id > 0L) "Snapshot #$id saved!" else "No classes in DB to snapshot",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                        if (id > 0L) snapshotLabelInput = ""
                                    }
                                },
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.height(48.dp)
                            ) {
                                Icon(Icons.Default.Save, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Save", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }

                        // Active Comparison Summary Card
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "Comparison Pair",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "Baseline: ${selectedBaseline?.label ?: "None selected"}",
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Target: ${selectedTarget?.label ?: "Current Live DB"}",
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (selectedTarget != null) {
                                        TextButton(
                                            onClick = { selectedTarget = null },
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                            modifier = Modifier.height(26.dp)
                                        ) {
                                            Text("Use Current DB", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }

                        if (snapshots.isEmpty()) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "No snapshots saved yet. Save the current dump before a game update, then dump again to inspect shifted method RVAs, field offsets, and audit your Module scripts.",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                items(snapshots, key = { it.id }) { snap ->
                                    val isBase = selectedBaseline?.id == snap.id
                                    val isTgt = selectedTarget?.id == snap.id
                                    Surface(
                                        color = when {
                                            isBase -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                                            isTgt -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.5f)
                                            else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                                        },
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(10.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        text = snap.label,
                                                        fontWeight = FontWeight.Bold,
                                                        fontSize = 12.sp,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    Text(
                                                        text = "${snap.engineType} • ${snap.classCount} classes • ${snap.appVersion.ifBlank { "n/a" }}",
                                                        fontSize = 10.sp,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                                IconButton(
                                                    onClick = {
                                                        if (selectedBaseline?.id == snap.id) selectedBaseline = null
                                                        if (selectedTarget?.id == snap.id) selectedTarget = null
                                                        viewModel.deleteSnapshot(context, snap.id)
                                                    },
                                                    modifier = Modifier.size(28.dp)
                                                ) {
                                                    Icon(
                                                        Icons.Default.Delete,
                                                        "Delete Snapshot",
                                                        tint = MaterialTheme.colorScheme.error,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                FilterChip(
                                                    selected = isBase,
                                                    onClick = {
                                                        selectedBaseline = snap
                                                        if (selectedTarget?.id == snap.id) selectedTarget = null
                                                    },
                                                    label = { Text(if (isBase) "Baseline ✓" else "Set Baseline", fontSize = 10.sp) },
                                                    modifier = Modifier.height(28.dp)
                                                )
                                                FilterChip(
                                                    selected = isTgt,
                                                    onClick = {
                                                        selectedTarget = if (isTgt) null else snap
                                                        if (selectedBaseline?.id == snap.id) {
                                                            selectedBaseline = snapshots.firstOrNull { it.id != snap.id }
                                                        }
                                                    },
                                                    label = { Text(if (isTgt) "Target ✓" else "Set Target", fontSize = 10.sp) },
                                                    modifier = Modifier.height(28.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    runActiveDiff()
                                    activeTab = 1
                                },
                                enabled = selectedBaseline != null && !isDiffing,
                                modifier = Modifier.weight(1f).height(42.dp),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Icon(Icons.Default.Difference, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Compare Diff", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                            FilledTonalButton(
                                onClick = {
                                    viewModel.loadAvailableModules()
                                    activeTab = 2
                                },
                                modifier = Modifier.weight(1f).height(42.dp),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Icon(Icons.Default.FactCheck, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Audit Script", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    // ============================================================
                    // TAB 1: DIFF EXPLORER (CLASS / METHOD / FIELD / OFFSET SEARCH)
                    // ============================================================
                    1 -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = diffFilter,
                                onValueChange = { diffFilter = it },
                                placeholder = { Text("Class, method, field, or 0xOffset...", fontSize = 11.sp) },
                                leadingIcon = { Icon(Icons.Default.Search, null, modifier = Modifier.size(16.dp)) },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp)
                            )
                            Button(
                                onClick = { runActiveDiff() },
                                enabled = selectedBaseline != null && !isDiffing,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.height(48.dp)
                            ) {
                                Text("Run", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }

                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            items(DiffEntryFilter.entries) { filter ->
                                FilterChip(
                                    selected = diffKindFilter == filter,
                                    onClick = {
                                        viewModel.setDiffKindFilter(filter)
                                        runActiveDiff(overrideFilter = filter)
                                    },
                                    label = { Text(filter.label, fontSize = 10.sp, fontWeight = FontWeight.SemiBold) },
                                    modifier = Modifier.height(30.dp)
                                )
                            }
                        }

                        if (isDiffing) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }

                        diffReport?.let { report ->
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "${report.baselineLabel} → ${report.targetLabel}",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        IconButton(
                                            onClick = {
                                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                                cm.setPrimaryClip(ClipData.newPlainText("ReShift Diff", report.formatMarkdownSummary()))
                                                Toast.makeText(context, "Diff Markdown copied!", Toast.LENGTH_SHORT).show()
                                            },
                                            modifier = Modifier.size(26.dp)
                                        ) {
                                            Icon(Icons.Default.ContentCopy, "Copy Diff Markdown", modifier = Modifier.size(15.dp))
                                        }
                                    }
                                    Text(
                                        text = "+${report.addedClassesCount} Added | -${report.removedClassesCount} Removed | ~${report.modifiedClassesCount} Modified | ${report.shiftedMethodsCount} Method RVAs | ${report.shiftedFieldsCount} Fields",
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    if (report.totalMatchingEntries > report.entries.size) {
                                        Text(
                                            text = "Showing top ${report.entries.size} of ${report.totalMatchingEntries} matching classes — narrow search to inspect more.",
                                            fontSize = 10.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }

                            if (report.entries.isEmpty()) {
                                Box(
                                    modifier = Modifier.fillMaxWidth().weight(1f),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "No differences matched your current filter.",
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            } else {
                                LazyColumn(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    items(report.entries, key = { "${it.changeKind}:${it.fullName}" }) { entry ->
                                        val isExpanded = entry.fullName in expandedClassKeys
                                        val badgeColor = when (entry.changeKind) {
                                            DiffChangeKind.ADDED -> Color(0xFF3FB950)
                                            DiffChangeKind.REMOVED -> Color(0xFFF85149)
                                            DiffChangeKind.MODIFIED -> Color(0xFF58A6FF)
                                        }
                                        Surface(
                                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                            shape = RoundedCornerShape(10.dp),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    expandedClassKeys = if (isExpanded) {
                                                        expandedClassKeys - entry.fullName
                                                    } else {
                                                        expandedClassKeys + entry.fullName
                                                    }
                                                }
                                        ) {
                                            Column(
                                                modifier = Modifier.padding(10.dp),
                                                verticalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    Surface(
                                                        color = badgeColor.copy(alpha = 0.2f),
                                                        shape = RoundedCornerShape(4.dp)
                                                    ) {
                                                        Text(
                                                            text = entry.changeKind.name,
                                                            fontSize = 9.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            color = badgeColor,
                                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                                        )
                                                    }
                                                    Text(
                                                        text = entry.fullName,
                                                        fontSize = 12.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        fontFamily = FontFamily.Monospace,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f)
                                                    )
                                                    Icon(
                                                        if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }

                                                if (entry.oldSize != entry.newSize && entry.changeKind == DiffChangeKind.MODIFIED) {
                                                    val sizeDelta = entry.newSize - entry.oldSize
                                                    val sign = if (sizeDelta >= 0) "+" else "-"
                                                    Text(
                                                        text = "Size: 0x${Integer.toHexString(entry.oldSize)} → 0x${Integer.toHexString(entry.newSize)} (${sign}0x${Integer.toHexString(abs(sizeDelta))})",
                                                        fontSize = 10.sp,
                                                        fontFamily = FontFamily.Monospace,
                                                        color = Color(0xFFD29922)
                                                    )
                                                }

                                                val methodLimit = if (isExpanded) entry.shiftedMethods.size else 5
                                                entry.shiftedMethods.take(methodLimit).forEach { m ->
                                                    val sigNote = if (m.signatureChanged) " [sig]" else ""
                                                    Text(
                                                        text = "M ${m.methodName}: ${m.oldOffsetHex} → ${m.newOffsetHex} (${m.formatDelta()})$sigNote",
                                                        fontSize = 10.sp,
                                                        fontFamily = FontFamily.Monospace,
                                                        color = Color(0xFF58A6FF)
                                                    )
                                                }

                                                val fieldLimit = if (isExpanded) entry.shiftedFields.size else 5
                                                entry.shiftedFields.take(fieldLimit).forEach { f ->
                                                    val typeNote = if (f.oldFieldType != null && f.oldFieldType != f.fieldType) " [${f.oldFieldType}→${f.fieldType}]" else ""
                                                    Text(
                                                        text = "F ${f.fieldName}: ${f.oldOffsetHex} → ${f.newOffsetHex} (${f.formatDelta()})$typeNote",
                                                        fontSize = 10.sp,
                                                        fontFamily = FontFamily.Monospace,
                                                        color = Color(0xFFD29922)
                                                    )
                                                }

                                                if (isExpanded) {
                                                    entry.addedMethods.take(15).forEach { m ->
                                                        Text(
                                                            text = "+ M ${m.returnType} ${m.name} @ ${m.offset}",
                                                            fontSize = 10.sp,
                                                            fontFamily = FontFamily.Monospace,
                                                            color = Color(0xFF3FB950)
                                                        )
                                                    }
                                                    entry.removedMethods.take(15).forEach { m ->
                                                        Text(
                                                            text = "- M ${m.returnType} ${m.name} @ ${m.offset}",
                                                            fontSize = 10.sp,
                                                            fontFamily = FontFamily.Monospace,
                                                            color = Color(0xFFF85149)
                                                        )
                                                    }
                                                    entry.addedFields.take(15).forEach { f ->
                                                        Text(
                                                            text = "+ F ${f.type} ${f.name} @ ${f.offset}",
                                                            fontSize = 10.sp,
                                                            fontFamily = FontFamily.Monospace,
                                                            color = Color(0xFF3FB950)
                                                        )
                                                    }
                                                    entry.removedFields.take(15).forEach { f ->
                                                        Text(
                                                            text = "- F ${f.type} ${f.name} @ ${f.offset}",
                                                            fontSize = 10.sp,
                                                            fontFamily = FontFamily.Monospace,
                                                            color = Color(0xFFF85149)
                                                        )
                                                    }
                                                } else if (entry.addedMethods.isNotEmpty() || entry.removedMethods.isNotEmpty() || entry.shiftedMethods.size > 5 || entry.shiftedFields.size > 5) {
                                                    Text(
                                                        text = "Tap to expand (+${entry.addedMethods.size}/-${entry.removedMethods.size} methods, +${entry.addedFields.size}/-${entry.removedFields.size} fields)",
                                                        fontSize = 10.sp,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        } ?: Box(
                            modifier = Modifier.fillMaxWidth().weight(1f),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (selectedBaseline == null) "Save or select a Baseline snapshot in Tab 1 first." else "Tap 'Run' to compute the diff.",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    // ============================================================
                    // TAB 2: MODULE SCRIPT AUDIT (OLD SCRIPT vs CURRENT DUMP)
                    // ============================================================
                    2 -> {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            item {
                                Surface(
                                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = if (selectedBaseline == null) {
                                                    "Mode: Old Module Script → Current Dump"
                                                } else {
                                                    "Mode: Old Script (${selectedBaseline?.label} → ${selectedTarget?.label ?: "Current Dump"})"
                                                },
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                            Text(
                                                text = "Tests your saved (old) Module script directly against the newly dumped metadata.",
                                                fontSize = 10.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        if (selectedBaseline != null) {
                                            TextButton(
                                                onClick = { selectedBaseline = null },
                                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                                modifier = Modifier.height(26.dp)
                                            ) {
                                                Text("Current Only", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                            }

                            item {
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { showModulePicker = true }
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(
                                                Icons.Default.Extension,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(20.dp)
                                            )
                                            Column {
                                                Text(
                                                    text = selectedAuditScript?.name ?: "Select Old Script from Modules Tab",
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 12.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = selectedAuditScript?.let {
                                                        "${it.repository} • ${it.content.lines().size} lines"
                                                    } ?: "${availableModules.size} module(s) available — tap to choose",
                                                    fontSize = 10.sp,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                        Icon(Icons.Default.ArrowDropDown, contentDescription = "Pick Module")
                                    }
                                }
                            }

                            item {
                                Button(
                                    onClick = {
                                        viewModel.auditSelectedModuleScript(context, selectedBaseline, selectedTarget)
                                    },
                                    enabled = selectedAuditScript != null && selectedApp != null && !isAuditingScript,
                                    modifier = Modifier.fillMaxWidth().height(42.dp),
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Icon(Icons.Default.FactCheck, null, modifier = Modifier.size(17.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = if (isAuditingScript) "Auditing Script..." else "Test Old Script vs Current Dump",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }

                            if (isAuditingScript) {
                                item {
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                }
                            }

                            val audit = scriptAuditReport
                            if (audit != null) {
                                val verdictColor = when (audit.verdict) {
                                    ScriptAuditVerdict.COMPATIBLE -> Color(0xFF3FB950)
                                    ScriptAuditVerdict.NEEDS_REBASE -> Color(0xFFD29922)
                                    ScriptAuditVerdict.BROKEN -> Color(0xFFF85149)
                                }

                                item {
                                    Surface(
                                        color = verdictColor.copy(alpha = 0.14f),
                                        border = BorderStroke(1.dp, verdictColor.copy(alpha = 0.45f)),
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(10.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = "Verdict: ${audit.verdict.label}",
                                                    fontWeight = FontWeight.ExtraBold,
                                                    fontSize = 13.sp,
                                                    color = verdictColor
                                                )
                                                IconButton(
                                                    onClick = {
                                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                                        cm.setPrimaryClip(ClipData.newPlainText("Script Audit", audit.formatMarkdownReport()))
                                                        Toast.makeText(context, "Audit report copied!", Toast.LENGTH_SHORT).show()
                                                    },
                                                    modifier = Modifier.size(26.dp)
                                                ) {
                                                    Icon(Icons.Default.ContentCopy, "Copy Audit Report", modifier = Modifier.size(15.dp))
                                                }
                                            }

                                            Text(
                                                text = "Broken: ${audit.brokenCount}  |  Shifted: ${audit.shiftedCount}  |  Auto-Rebaseable: ${audit.autoRebaseableCount}  |  Verified: ${audit.verifiedCount}",
                                                fontSize = 10.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )

                                            audit.elfScanSummary?.let { summary ->
                                                Text(
                                                    text = summary,
                                                    fontSize = 10.sp,
                                                    fontFamily = FontFamily.Monospace,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            if (audit.aobStampedCount > 0) {
                                                Text(
                                                    text = "Auto-stamped ${audit.aobStampedCount} ARM64 // @aob: prologue signature(s) for future update resilience.",
                                                    fontSize = 10.sp,
                                                    color = Color(0xFF3FB950),
                                                    fontWeight = FontWeight.Medium
                                                )
                                            }

                                            if (audit.rebasedScriptContent != null && audit.autoRebaseableCount > 0) {
                                                if (audit.brokenCount > 0) {
                                                    val brokenNames = audit.findings
                                                        .filter { it.severity == ScriptAuditSeverity.BROKEN }
                                                        .take(4)
                                                        .joinToString(", ") { "${it.symbolName} (L${it.lineNumber})" }
                                                    Text(
                                                        text = "Partial rebase only — still outdated: $brokenNames. The saved copy will NOT work until these stripped native offsets are updated.",
                                                        fontSize = 10.sp,
                                                        color = Color(0xFFF85149),
                                                        fontWeight = FontWeight.Medium
                                                    )
                                                }
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                ) {
                                                    Button(
                                                        onClick = {
                                                            viewModel.saveRebasedModuleScript(audit, overwriteOriginal = false) { msg ->
                                                                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                                            }
                                                        },
                                                        modifier = Modifier.weight(1f).height(36.dp),
                                                        shape = RoundedCornerShape(8.dp),
                                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                                    ) {
                                                        Icon(Icons.Default.AutoFixHigh, null, modifier = Modifier.size(14.dp))
                                                        Spacer(Modifier.width(4.dp))
                                                        Text(
                                                            text = if (audit.brokenCount > 0) {
                                                                "Save Partial (${audit.autoRebaseableCount}/${audit.autoRebaseableCount + audit.brokenCount})"
                                                            } else {
                                                                "Save Rebased Copy"
                                                            },
                                                            fontSize = 11.sp,
                                                            fontWeight = FontWeight.Bold
                                                        )
                                                    }
                                                    if (selectedAuditScript?.metadata?.noEdit != true) {
                                                        OutlinedButton(
                                                            onClick = {
                                                                viewModel.saveRebasedModuleScript(audit, overwriteOriginal = true) { msg ->
                                                                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                                                }
                                                            },
                                                            modifier = Modifier.weight(1f).height(36.dp),
                                                            shape = RoundedCornerShape(8.dp),
                                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                                        ) {
                                                            Text("Update Original", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                                        }
                                                    }
                                                }
                                            }

                                            if (audit.brokenCount > 0 && onResolveBrokenWithAi != null) {
                                                FilledTonalButton(
                                                    onClick = {
                                                        onDismiss()
                                                        onResolveBrokenWithAi(audit, null)
                                                    },
                                                    modifier = Modifier.fillMaxWidth().height(38.dp),
                                                    shape = RoundedCornerShape(8.dp),
                                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                                                ) {
                                                    Icon(Icons.Default.AutoAwesome, null, modifier = Modifier.size(15.dp))
                                                    Spacer(Modifier.width(6.dp))
                                                    Text(
                                                        text = "Auto-Resolve All ${audit.brokenCount} Broken via AI Agent",
                                                        fontSize = 11.sp,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                if (audit.findings.isEmpty()) {
                                    item {
                                        Surface(
                                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                            shape = RoundedCornerShape(10.dp),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text(
                                                text = "No hardcoded RVAs, field offsets, or snapshot symbols from '${audit.baselineLabel}' were matched in '${audit.scriptName}'.",
                                                fontSize = 11.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(12.dp)
                                            )
                                        }
                                    }
                                } else {
                                    items(audit.findings) { finding ->
                                        val sevColor = when (finding.severity) {
                                            ScriptAuditSeverity.BROKEN -> Color(0xFFF85149)
                                            ScriptAuditSeverity.SHIFTED -> Color(0xFFD29922)
                                            ScriptAuditSeverity.VERIFIED -> Color(0xFF3FB950)
                                            ScriptAuditSeverity.INFO -> Color(0xFF58A6FF)
                                        }
                                        Surface(
                                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                            shape = RoundedCornerShape(10.dp),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Column(
                                                modifier = Modifier.padding(10.dp),
                                                verticalArrangement = Arrangement.spacedBy(3.dp)
                                            ) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    Surface(
                                                        color = sevColor.copy(alpha = 0.2f),
                                                        shape = RoundedCornerShape(4.dp)
                                                    ) {
                                                        Text(
                                                            text = finding.severity.name,
                                                            fontSize = 9.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            color = sevColor,
                                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                                        )
                                                    }
                                                    Text(
                                                        text = "L${finding.lineNumber} · ${finding.kind}",
                                                        fontSize = 10.sp,
                                                        fontFamily = FontFamily.Monospace,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                    if (finding.canAutoRebase) {
                                                        Surface(
                                                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                                                            shape = RoundedCornerShape(4.dp)
                                                        ) {
                                                            Text(
                                                                text = "AUTO-REBASE",
                                                                fontSize = 8.sp,
                                                                fontWeight = FontWeight.Bold,
                                                                color = MaterialTheme.colorScheme.primary,
                                                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                                            )
                                                        }
                                                    }
                                                }
                                                Text(
                                                    text = finding.symbolName,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    fontFamily = FontFamily.Monospace
                                                )
                                                if (finding.oldHex != null && finding.newHex != null && finding.oldHex != finding.newHex) {
                                                    Text(
                                                        text = "${finding.oldHex} → ${finding.newHex} (${finding.deltaFormatted ?: ""})",
                                                        fontSize = 11.sp,
                                                        fontFamily = FontFamily.Monospace,
                                                        fontWeight = FontWeight.Bold,
                                                        color = sevColor
                                                    )
                                                }
                                                Text(
                                                    text = finding.codeSnippet,
                                                    fontSize = 10.sp,
                                                    fontFamily = FontFamily.Monospace,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = finding.detail,
                                                    fontSize = 10.sp,
                                                    color = MaterialTheme.colorScheme.onSurface
                                                )
                                                if (finding.severity == ScriptAuditSeverity.BROKEN && onResolveBrokenWithAi != null) {
                                                    FilledTonalButton(
                                                        onClick = {
                                                            onDismiss()
                                                            onResolveBrokenWithAi(audit, finding)
                                                        },
                                                        shape = RoundedCornerShape(8.dp),
                                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                                        modifier = Modifier.height(30.dp)
                                                    ) {
                                                        Icon(Icons.Default.AutoAwesome, null, modifier = Modifier.size(13.dp))
                                                        Spacer(Modifier.width(5.dp))
                                                        Text("Resolve via AI Agent (XREFs / AOB)", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            } else {
                                item {
                                    Box(
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = when {
                                                selectedApp == null -> "Select a target app and run a dump first."
                                                selectedAuditScript == null -> "Pick your old script from the Modules tab above to test it directly against the current dump."
                                                else -> "Tap 'Test Old Script vs Current Dump' to verify offsets and symbols."
                                            },
                                            fontSize = 12.sp,
                                            textAlign = TextAlign.Center,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showModulePicker) {
        val filteredModules = remember(availableModules, moduleSearchQuery) {
            if (moduleSearchQuery.isBlank()) availableModules
            else availableModules.filter {
                it.name.contains(moduleSearchQuery, ignoreCase = true) ||
                    it.repository.contains(moduleSearchQuery, ignoreCase = true)
            }
        }
        AlertDialog(
            onDismissRequest = { showModulePicker = false },
            title = { Text("Select Module Script to Audit", fontWeight = FontWeight.Bold, fontSize = 15.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = moduleSearchQuery,
                        onValueChange = { moduleSearchQuery = it },
                        placeholder = { Text("Search modules...", fontSize = 12.sp) },
                        leadingIcon = { Icon(Icons.Default.Search, null, modifier = Modifier.size(16.dp)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (filteredModules.isEmpty()) {
                        Text(
                            "No modules installed yet. Add scripts in the Modules tab first.",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier.heightIn(max = 320.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            items(filteredModules, key = { it.id }) { mod ->
                                Surface(
                                    color = if (selectedAuditScript?.id == mod.id) {
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                                    },
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            viewModel.selectAuditScript(mod)
                                            showModulePicker = false
                                        }
                                ) {
                                    Column(modifier = Modifier.padding(10.dp)) {
                                        Text(mod.name, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                        Text(
                                            "${mod.repository} • ${mod.content.lines().size} lines",
                                            fontSize = 10.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showModulePicker = false }) { Text("Close") }
            }
        )
    }
}
