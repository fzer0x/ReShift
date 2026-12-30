package ox.fzer0x.snakeloader.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import ox.fzer0x.snakeloader.HookInfo
import ox.fzer0x.snakeloader.data.*
import ox.fzer0x.snakeloader.decompiler.AsmArch
import ox.fzer0x.snakeloader.ui.components.GuidedEmptyStateCard
import ox.fzer0x.snakeloader.ui.components.HelpInfoButton
import ox.fzer0x.snakeloader.ui.components.ReShiftCard
import ox.fzer0x.snakeloader.ui.components.ReShiftHelpTopics
import ox.fzer0x.snakeloader.ui.components.ReShiftTopAppBar
import ox.fzer0x.snakeloader.ui.components.ReShiftButtonShape
import ox.fzer0x.snakeloader.ui.components.ReShiftChipShape
import ox.fzer0x.snakeloader.ui.components.ReShiftDialogShape
import ox.fzer0x.snakeloader.ui.theme.SuccessGreen
import ox.fzer0x.snakeloader.ui.viewmodels.MemoryInspectorViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryInspectorScreen(
    viewModel: MemoryInspectorViewModel,
    onBack: () -> Unit
) {
    val hooks = viewModel.hooks.value
    val isLoading = viewModel.isLoading.value
    val errorMessage = viewModel.errorMessage.value
    val isRpcAvailable = viewModel.isRpcAvailable.value
    val patches by viewModel.patches.collectAsState()
    val isBeginnerMode by (viewModel.fridaManager?.settings?.beginnerModeFlow
        ?: remember { MutableStateFlow(false) }).collectAsState()

    var selectedTab by remember { mutableStateOf(0) }
    var selectedAobResultForPatch by remember { mutableStateOf<AobScanResult?>(null) }
    var showDirectAsmPatchDialog by remember { mutableStateOf(false) }
    var pointerTargetPrefill by remember { mutableStateOf("") }

    LaunchedEffect(isBeginnerMode) {
        if (isBeginnerMode && selectedTab !in listOf(0, 3)) {
            selectedTab = 0
        }
    }

    LaunchedEffect(Unit) {
        viewModel.refreshHooks()
        viewModel.checkRpcStatus()
        viewModel.refreshRunningProcesses()
    }

    Scaffold(
        topBar = {
            ReShiftTopAppBar(
                title = if (isBeginnerMode) "Game Value Scanner" else "Memory Inspector & Patch Engine",
                onBack = onBack,
                actions = {
                    val isNativeZeroFridaTab = selectedTab == 0 || selectedTab == 1
                    val badgeColor = when {
                        isRpcAvailable -> SuccessGreen
                        isNativeZeroFridaTab -> MaterialTheme.colorScheme.primary
                        else -> Color.Gray
                    }
                    val badgeLabel = when {
                        isRpcAvailable -> "RPC"
                        isNativeZeroFridaTab -> "ZERO-FRIDA"
                        else -> "NO RPC"
                    }
                    Surface(
                        color = badgeColor.copy(alpha = 0.12f),
                        shape = ReShiftChipShape,
                        modifier = Modifier.padding(end = 4.dp)
                    ) {
                        Row(modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(modifier = Modifier.size(6.dp).background(badgeColor, CircleShape))
                            Spacer(Modifier.width(6.dp))
                            Text(badgeLabel, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = badgeColor)
                        }
                    }
                    HelpInfoButton(topic = ReShiftHelpTopics.MemoryValueScan)
                    IconButton(onClick = { viewModel.refreshHooks() }) {
                        Icon(Icons.Default.Refresh, "Refresh")
                    }
                }
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            if (isBeginnerMode) {
                PrimaryTabRow(
                    selectedTabIndex = if (selectedTab == 3) 1 else 0,
                    containerColor = MaterialTheme.colorScheme.surface,
                    divider = {}
                ) {
                    Tab(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        text = { Text("Find & Edit Values", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                    )
                    Tab(
                        selected = selectedTab == 3,
                        onClick = { selectedTab = 3 },
                        text = { Text("Saved Patches (${patches.size})", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                    )
                }
            } else {
                PrimaryScrollableTabRow(
                    selectedTabIndex = selectedTab,
                    containerColor = MaterialTheme.colorScheme.surface,
                    edgePadding = 8.dp,
                    divider = {}
                ) {
                    Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("Value Scan", fontSize = 12.sp, fontWeight = FontWeight.Bold) })
                    Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("Pointers", fontSize = 12.sp, fontWeight = FontWeight.Bold) })
                    Tab(selected = selectedTab == 2, onClick = { selectedTab = 2 }, text = { Text("AOB", fontSize = 12.sp, fontWeight = FontWeight.Bold) })
                    Tab(selected = selectedTab == 3, onClick = { selectedTab = 3 }, text = { Text("Patches (${patches.size})", fontSize = 12.sp, fontWeight = FontWeight.Bold) })
                    Tab(selected = selectedTab == 4, onClick = { selectedTab = 4 }, text = { Text("Hooks", fontSize = 12.sp, fontWeight = FontWeight.Bold) })
                }
            }

            when (selectedTab) {
                0 -> NativeValueScannerTab(
                    viewModel = viewModel,
                    isBeginnerMode = isBeginnerMode,
                    onTracePointer = { addrHex ->
                        pointerTargetPrefill = addrHex
                        selectedTab = 1
                    }
                )
                1 -> PointerChainFinderTab(
                    viewModel = viewModel,
                    prefillTarget = pointerTargetPrefill
                )
                2 -> AobScannerTab(
                    viewModel = viewModel,
                    onCreatePatch = { selectedAobResultForPatch = it }
                )
                3 -> SavedPatchesTab(
                    patches = patches,
                    asmEngineVersion = viewModel.asmEngineVersion,
                    onOpenInlineAsmPatcher = { showDirectAsmPatchDialog = true },
                    onTogglePatch = { viewModel.togglePatch(it) },
                    onRemovePatch = { viewModel.removePatch(it) }
                )
                4 -> HooksTab(
                    hooks = hooks,
                    isLoading = isLoading,
                    onToggleHook = { viewModel.addDetectedHook(it) }
                )
            }

            if (errorMessage != null) {
                ErrorBanner(errorMessage)
            }
        }
    }

    selectedAobResultForPatch?.let { result ->
        CreatePatchFromAobDialog(
            result = result,
            viewModel = viewModel,
            onConfirm = { name, preset, customHex, asmSource, arch ->
                viewModel.convertAobResultToPatch(
                    result = result,
                    packageName = "target_app",
                    patchName = name,
                    preset = preset,
                    customHex = customHex,
                    assemblySource = asmSource,
                    arch = arch
                )
                selectedAobResultForPatch = null
            },
            onDismiss = { selectedAobResultForPatch = null }
        )
    }

    if (showDirectAsmPatchDialog) {
        CreateInlineAsmPatchDialog(
            viewModel = viewModel,
            onConfirm = { moduleName, rvaHex, name, asmSource, arch ->
                if (viewModel.createInlineAsmPatch(moduleName, rvaHex, name, asmSource, arch)) {
                    showDirectAsmPatchDialog = false
                }
            },
            onDismiss = { showDirectAsmPatchDialog = false }
        )
    }
}

@Composable
private fun ProcessTargetBar(viewModel: MemoryInspectorViewModel) {
    val processes = viewModel.runningProcesses.value
    val selectedPid = viewModel.selectedTargetPid.value
    val selectedName = viewModel.selectedTargetProcessName.value
    var showPicker by remember { mutableStateOf(false) }

    ReShiftCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    viewModel.refreshRunningProcesses()
                    showPicker = true
                }
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = selectedName ?: "Tap to select target process",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (selectedPid != null) "PID $selectedPid • Native process_vm_readv (Zero-Frida)" else "Root process scanner ready",
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { viewModel.refreshRunningProcesses() }, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Default.Refresh, "Refresh PIDs", modifier = Modifier.size(16.dp))
                }
                Icon(Icons.Default.ArrowDropDown, null)
            }
        }
    }

    if (showPicker) {
        var filter by remember { mutableStateOf("") }
        val filtered = remember(processes, filter) {
            processes.filter { filter.isBlank() || it.first.contains(filter, ignoreCase = true) || it.second.toString().contains(filter) }
        }
        AlertDialog(
            onDismissRequest = { showPicker = false },
            shape = ReShiftDialogShape,
            title = { Text("Select Target Process", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = filter,
                        onValueChange = { filter = it },
                        label = { Text("Filter package or PID") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = ReShiftButtonShape
                    )
                    LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                        items(filtered) { (name, pid) ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        viewModel.selectScanProcess(name, pid)
                                        showPicker = false
                                    }
                                    .padding(vertical = 8.dp, horizontal = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(name, fontSize = 12.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("PID $pid", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary)
                            }
                            HorizontalDivider(thickness = 0.5.dp)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPicker = false }) { Text("Close") }
            }
        )
    }
}

@Composable
private fun NativeValueScannerTab(
    viewModel: MemoryInspectorViewModel,
    isBeginnerMode: Boolean,
    onTracePointer: (String) -> Unit
) {
    val hits = viewModel.valueScanHits.value
    val isScanning = viewModel.isValueScanning.value
    val status = viewModel.valueScanStatus.value
    val hasSession = viewModel.hasActiveScanSession.value
    val selectedPid = viewModel.selectedTargetPid.value

    var selectedType by remember { mutableStateOf(ScanValueType.I32) }
    var selectedRegion by remember { mutableStateOf(ScanRegion.ANON) }
    var valueInput by remember { mutableStateOf("") }
    var valueMaxInput by remember { mutableStateOf("") }
    var isRangeMode by remember { mutableStateOf(false) }
    var editingHit by remember { mutableStateOf<MemoryScanHit?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        ProcessTargetBar(viewModel)

        // Live Step-by-Step Coach in Beginner Mode
        if (isBeginnerMode) {
            val coachStep = when {
                selectedPid == null -> "Step 1 of 4: Open your game, then tap the bar above to pick it."
                !hasSession -> "Step 2 of 4: Type the current number you see in-game (e.g. Gold or HP) and tap 'First Scan'."
                hits.size > 10 -> "Step 3 of 4: Change the value in-game, then enter the new value and tap 'Next Scan' (or use Increased/Decreased)."
                hits.isNotEmpty() -> "Step 4 of 4: Great! Tap 'Edit' or 'Freeze' on a result below to change it in-game."
                else -> "No matches left — tap Reset and try another number type (e.g. Decimal / Float)."
            }
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                shape = ReShiftChipShape,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        Icons.Default.Lightbulb,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = coachStep,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            // Plain-English Value Type Presets
            val beginnerTypes = listOf(
                Triple(ScanValueType.I32, "Whole Number", "Gold, Coins, Ammo, Score"),
                Triple(ScanValueType.F32, "Decimal", "Health, Speed, Position"),
                Triple(ScanValueType.I64, "Big Number", "Large Currencies"),
                Triple(ScanValueType.XOR32, "Encrypted", "Protected / Anti-Cheat Values")
            )
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                beginnerTypes.forEach { (type, friendlyLabel, _) ->
                    FilterChip(
                        selected = selectedType == type,
                        onClick = {
                            selectedType = type
                            selectedRegion = ScanRegion.ANON
                            isRangeMode = false
                        },
                        label = { Text(friendlyLabel, fontSize = 11.sp, fontWeight = FontWeight.SemiBold) }
                    )
                }
            }
            val typeHint = beginnerTypes.firstOrNull { it.first == selectedType }?.third
            if (typeHint != null) {
                Text(
                    text = "Best for: $typeHint",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            // Expert Mode: Full Value Type & Region Controls
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ScanValueType.entries.forEach { t ->
                    FilterChip(
                        selected = selectedType == t,
                        onClick = { selectedType = t },
                        label = { Text(t.label, fontSize = 10.sp, fontFamily = FontFamily.Monospace) }
                    )
                }
            }

            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ScanRegion.entries.forEach { reg ->
                    FilterChip(
                        selected = selectedRegion == reg,
                        onClick = { selectedRegion = reg },
                        label = { Text(reg.label, fontSize = 10.sp) }
                    )
                }
                FilterChip(
                    selected = isRangeMode,
                    onClick = { isRangeMode = !isRangeMode },
                    label = { Text("Range", fontSize = 10.sp) }
                )
            }
        }

        // Value Input Row
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = valueInput,
                onValueChange = { valueInput = it },
                label = {
                    Text(
                        when {
                            isRangeMode -> "Min Value"
                            isBeginnerMode -> "Current Game Value"
                            else -> "Value (${selectedType.cliKey})"
                        }
                    )
                },
                placeholder = { Text("e.g. 100 or 99.5") },
                modifier = Modifier.weight(1f),
                shape = ReShiftButtonShape,
                singleLine = true
            )
            if (isRangeMode && !isBeginnerMode) {
                OutlinedTextField(
                    value = valueMaxInput,
                    onValueChange = { valueMaxInput = it },
                    label = { Text("Max Value") },
                    modifier = Modifier.weight(1f),
                    shape = ReShiftButtonShape,
                    singleLine = true
                )
            }
        }

        // Primary Scan Actions
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(
                onClick = {
                    val mode = when {
                        isRangeMode -> ScanMode.RANGE
                        valueInput.isBlank() -> ScanMode.UNKNOWN
                        else -> ScanMode.EXACT
                    }
                    viewModel.runFirstValueScan(selectedType, mode, valueInput, valueMaxInput, selectedRegion)
                },
                enabled = !isScanning,
                modifier = Modifier.weight(1f).height(36.dp),
                shape = ReShiftButtonShape,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
            ) {
                Icon(Icons.Default.Search, null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (valueInput.isBlank() && !isRangeMode) "Unknown Scan" else "First Scan", fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }

            if (hasSession) {
                FilledTonalButton(
                    onClick = {
                        val mode = if (isRangeMode) ScanMode.RANGE else ScanMode.EXACT
                        viewModel.runRefineValueScan(selectedType, mode, valueInput, valueMaxInput)
                    },
                    enabled = !isScanning && valueInput.isNotBlank(),
                    modifier = Modifier.weight(1f).height(36.dp),
                    shape = ReShiftButtonShape,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) {
                    Text("Next Scan", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }

                IconButton(onClick = { viewModel.resetValueScanSession() }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.RestartAlt, "Reset Session")
                }
            }
        }

        // Fuzzy Refine Chips (Changed / Unchanged / Increased / Decreased)
        if (hasSession) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(ScanMode.CHANGED, ScanMode.UNCHANGED, ScanMode.INCREASED, ScanMode.DECREASED).forEach { m ->
                    AssistChip(
                        onClick = { if (!isScanning) viewModel.runRefineValueScan(selectedType, m) },
                        label = { Text(m.label, fontSize = 10.sp, fontWeight = FontWeight.Bold) }
                    )
                }
            }
        }

        if (isScanning) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().clip(CircleShape))
        }

        status?.let {
            Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
        }

        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (hits.isEmpty() && !isScanning && !hasSession) {
                item {
                    GuidedEmptyStateCard(
                        icon = Icons.Default.Memory,
                        title = "How to Find & Edit Game Values",
                        subtitle = "Works directly via root (Zero-Frida) — no script injection required.",
                        steps = listOf(
                            "Open your target game, then tap the process bar above to select it.",
                            "Enter the current number you see in-game (e.g. Gold or HP) and tap 'First Scan'.",
                            "Switch back to the game and change that value (spend, earn, or take damage).",
                            "Enter the new value and tap 'Next Scan' until only a few addresses remain, then tap to edit or freeze."
                        )
                    )
                }
            }
            items(hits, key = { it.addressHex }) { hit ->
                ReShiftCard {
                    Row(
                        modifier = Modifier.padding(10.dp).fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(hit.addressHex, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                            Text(
                                text = "Val: ${hit.value}" + if (hit.previousValue != hit.value) " (was ${hit.previousValue})" else "",
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = if (hit.isFrozen) SuccessGreen else MaterialTheme.colorScheme.primary
                            )
                            Text(hit.region, fontSize = 9.sp, color = Color.Gray, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }

                        if (isBeginnerMode) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                FilledTonalButton(
                                    onClick = { editingHit = hit },
                                    shape = ReShiftChipShape,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                    modifier = Modifier.height(30.dp)
                                ) {
                                    Text("Edit", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                                OutlinedButton(
                                    onClick = { viewModel.toggleFreezeValue(hit) },
                                    shape = ReShiftChipShape,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                    modifier = Modifier.height(30.dp)
                                ) {
                                    Text(
                                        if (hit.isFrozen) "Frozen" else "Freeze",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (hit.isFrozen) SuccessGreen else MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { editingHit = hit }, modifier = Modifier.size(32.dp)) {
                                    Icon(Icons.Default.Edit, "Write value", modifier = Modifier.size(16.dp))
                                }
                                IconButton(onClick = { viewModel.toggleFreezeValue(hit) }, modifier = Modifier.size(32.dp)) {
                                    Icon(
                                        imageVector = if (hit.isFrozen) Icons.Default.Lock else Icons.Default.LockOpen,
                                        contentDescription = "Freeze",
                                        tint = if (hit.isFrozen) SuccessGreen else Color.Gray,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                IconButton(onClick = { onTracePointer(hit.addressHex) }, modifier = Modifier.size(32.dp)) {
                                    Icon(Icons.Default.AccountTree, "Find Pointer Chains", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    editingHit?.let { hit ->
        var newVal by remember(hit) { mutableStateOf(hit.value) }
        AlertDialog(
            onDismissRequest = { editingHit = null },
            shape = ReShiftDialogShape,
            title = { Text("Write Memory Value", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${hit.addressHex} (${hit.valueType.label})", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary)
                    OutlinedTextField(
                        value = newVal,
                        onValueChange = { newVal = it },
                        label = { Text("New Value") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = ReShiftButtonShape
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.writeScanValue(hit.addressHex, hit.valueType, newVal)
                        editingHit = null
                    },
                    shape = ReShiftButtonShape
                ) { Text("Write") }
            },
            dismissButton = {
                TextButton(onClick = { editingHit = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun PointerChainFinderTab(
    viewModel: MemoryInspectorViewModel,
    prefillTarget: String
) {
    val context = LocalContext.current
    val chains = viewModel.pointerChains.value
    val isScanning = viewModel.isPointerScanning.value
    val status = viewModel.pointerScanStatus.value

    var targetAddr by remember(prefillTarget) { mutableStateOf(prefillTarget) }
    var maxOffsetHex by remember { mutableStateOf("0x1000") }
    var moduleFilter by remember { mutableStateOf("") }
    var depth by remember { mutableIntStateOf(2) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        ProcessTargetBar(viewModel)

        OutlinedTextField(
            value = targetAddr,
            onValueChange = { targetAddr = it },
            label = { Text("Target Address (Hex)") },
            placeholder = { Text("e.g. 0x7b4a123040") },
            textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier.fillMaxWidth(),
            shape = ReShiftButtonShape,
            singleLine = true
        )

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = maxOffsetHex,
                onValueChange = { maxOffsetHex = it },
                label = { Text("Max Offset") },
                textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.weight(1f),
                shape = ReShiftButtonShape,
                singleLine = true
            )
            OutlinedTextField(
                value = moduleFilter,
                onValueChange = { moduleFilter = it },
                label = { Text("Module Filter") },
                placeholder = { Text("libil2cpp.so") },
                modifier = Modifier.weight(1f),
                shape = ReShiftButtonShape,
                singleLine = true
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Depth:", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                listOf(1, 2, 3).forEach { d ->
                    FilterChip(
                        selected = depth == d,
                        onClick = { depth = d },
                        label = { Text("L$d", fontSize = 10.sp) }
                    )
                }
            }

            Button(
                onClick = { viewModel.runPointerScan(targetAddr, depth, maxOffsetHex, moduleFilter) },
                enabled = !isScanning && targetAddr.isNotBlank(),
                shape = ReShiftButtonShape,
                modifier = Modifier.height(36.dp)
            ) {
                Icon(Icons.Default.AccountTree, null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(6.dp))
                Text("Find Chains", fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }

        if (isScanning) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().clip(CircleShape))
        }

        status?.let {
            Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
        }

        if (chains.isEmpty() && !isScanning) {
            EmptyStateBox("Enter a dynamic heap address (or tap the tree icon on a Value Scan hit) to resolve static .so pointer chains.")
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(chains) { chain ->
                    ReShiftCard {
                        Row(
                            modifier = Modifier.padding(10.dp).fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            SelectionContainer(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = chain.formatChain(),
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            IconButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("Frida Pointer Chain", chain.toFridaSnippet()))
                                    Toast.makeText(context, "Copied Frida pointer chain snippet", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(Icons.Default.ContentCopy, "Copy Frida Snippet", modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AobScannerTab(
    viewModel: MemoryInspectorViewModel,
    onCreatePatch: (AobScanResult) -> Unit
) {
    val scanResults = viewModel.scanResults.value
    val isScanning = viewModel.isAobScanning.value
    val statusMessage = viewModel.aobStatusMessage.value

    var patternInput by remember { mutableStateOf("4F ?? 05 D2 80 00 00 39") }
    var moduleInput by remember { mutableStateOf("libil2cpp.so") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        OutlinedTextField(
            value = patternInput,
            onValueChange = { patternInput = it },
            label = { Text("AOB Pattern (Wildcard ?? supported)") },
            placeholder = { Text("e.g. 4F ?? 05 D2 80 00 00 39") },
            modifier = Modifier.fillMaxWidth(),
            shape = ReShiftButtonShape,
            singleLine = true
        )

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = moduleInput,
                onValueChange = { moduleInput = it },
                label = { Text("Target Module") },
                placeholder = { Text("libil2cpp.so / empty for all") },
                modifier = Modifier.weight(1f),
                shape = ReShiftButtonShape,
                singleLine = true
            )

            if (isScanning) {
                Button(
                    onClick = { viewModel.cancelAobScan() },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    shape = ReShiftButtonShape
                ) {
                    Icon(Icons.Default.Cancel, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Cancel", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            } else {
                Button(
                    onClick = { viewModel.startAobScan(moduleInput.ifBlank { null }, patternInput) },
                    shape = ReShiftButtonShape
                ) {
                    Icon(Icons.Default.Search, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Scan AOB", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        if (isScanning) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().clip(CircleShape))
        }

        statusMessage?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
        }

        if (scanResults.isNotEmpty()) {
            Text("Matched Memory Addresses (${scanResults.size}):", fontSize = 12.sp, fontWeight = FontWeight.Bold)

            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(scanResults) { result ->
                    ReShiftCard {
                        Row(
                            modifier = Modifier.padding(12.dp).fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(result.rvaOffsetHex, fontSize = 14.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                                Text("${result.moduleName} @ ${result.addressHex}", fontSize = 11.sp, color = Color.Gray)
                                if (result.matchedBytesHex.isNotBlank()) {
                                    Text("Bytes: ${result.matchedBytesHex}", fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.outline)
                                }
                            }

                            Button(
                                onClick = { onCreatePatch(result) },
                                shape = ReShiftButtonShape,
                                modifier = Modifier.height(32.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                            ) {
                                Icon(Icons.Default.Edit, null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Patch", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SavedPatchesTab(
    patches: List<MemoryPatch>,
    asmEngineVersion: String,
    onOpenInlineAsmPatcher: () -> Unit,
    onTogglePatch: (String) -> Unit,
    onRemovePatch: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                shape = ReShiftChipShape
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Memory, null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = asmEngineVersion,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            Button(
                onClick = onOpenInlineAsmPatcher,
                shape = ReShiftButtonShape,
                modifier = Modifier.height(34.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
            ) {
                Icon(Icons.Default.Code, null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(6.dp))
                Text("Inline ASM Patch", fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }

        if (patches.isEmpty()) {
            EmptyStateBox("No saved memory patches. Tap 'Inline ASM Patch' or create one via AOB Scanner.")
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(patches) { patch ->
                    ReShiftCard {
                        Row(
                            modifier = Modifier.padding(12.dp).fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(patch.name, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                    Spacer(Modifier.width(8.dp))
                                    PatchStatusBadge(patch.status)
                                    Spacer(Modifier.width(6.dp))
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                        shape = ReShiftChipShape
                                    ) {
                                        Text(
                                            text = patch.targetArch.name,
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = FontFamily.Monospace,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                Text("${patch.moduleName} + ${patch.rvaOffsetHex}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = Color.Gray)
                                patch.assemblySource?.takeIf { it.isNotBlank() }?.let { asm ->
                                    Text(
                                        text = "ASM: ${asm.replace("\n", "; ")}",
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = SuccessGreen
                                    )
                                }
                                Text("Patch: ${patch.patchBytesHex}", fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary)
                                patch.originalBytesHex?.let {
                                    Text("Original: $it", fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = Color.Gray)
                                }
                            }

                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Switch(
                                    checked = patch.status == PatchStatus.ACTIVE,
                                    onCheckedChange = { onTogglePatch(patch.id) },
                                    modifier = Modifier.scale(0.75f)
                                )
                                IconButton(onClick = { onRemovePatch(patch.id) }) {
                                    Icon(Icons.Default.Delete, "Delete", tint = Color.Gray)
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
private fun PatchStatusBadge(status: PatchStatus) {
    val (color, label) = when (status) {
        PatchStatus.ACTIVE -> SuccessGreen to "ACTIVE"
        PatchStatus.INACTIVE -> Color.Gray to "OFF"
        PatchStatus.UNVERIFIED -> Color(0xFFFFB300) to "UNVERIFIED"
        PatchStatus.CONFLICT -> MaterialTheme.colorScheme.error to "CONFLICT"
        PatchStatus.ERROR -> MaterialTheme.colorScheme.error to "ERROR"
    }

    Surface(
        color = color.copy(alpha = 0.15f),
        shape = ReShiftChipShape
    ) {
        Text(
            text = label,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            color = color,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun HooksTab(
    hooks: List<HookInfo>,
    isLoading: Boolean,
    onToggleHook: (String) -> Unit
) {
    if (isLoading) {
        Box(modifier = Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(strokeWidth = 3.dp)
        }
    } else if (hooks.isEmpty()) {
        EmptyStateBox("No active hooks detected")
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(hooks) { hook ->
                ReShiftCard {
                    Row(
                        modifier = Modifier.padding(12.dp).fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = hook.name, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                            Text(
                                text = if (hook.active) "LINKED" else "SUSPENDED",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Black,
                                color = if (hook.active) SuccessGreen else Color.Gray,
                                letterSpacing = 0.5.sp
                            )
                        }

                        Switch(
                            checked = hook.active,
                            onCheckedChange = { onToggleHook(hook.name) },
                            modifier = Modifier.scale(0.7f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CreatePatchFromAobDialog(
    result: AobScanResult,
    viewModel: MemoryInspectorViewModel,
    onConfirm: (name: String, preset: PatchPreset, customHex: String, asmSource: String?, arch: AsmArch) -> Unit,
    onDismiss: () -> Unit
) {
    var patchName by remember { mutableStateOf("Patch @ ${result.rvaOffsetHex}") }
    var selectedPreset by remember { mutableStateOf(PatchPreset.INLINE_ASM) }
    var selectedArch by remember { mutableStateOf(AsmArch.ARM64) }
    var asmInput by remember { mutableStateOf("mov w0, #1\nret") }
    var customHex by remember { mutableStateOf("") }

    val liveAssemble = remember(asmInput, selectedArch, result.rvaOffsetHex, selectedPreset) {
        if (selectedPreset == PatchPreset.INLINE_ASM && asmInput.isNotBlank()) {
            viewModel.assembleInline(asmInput, result.rvaOffsetHex, selectedArch)
        } else null
    }
    val roundTripDisasm = remember(liveAssemble, selectedArch, result.rvaOffsetHex) {
        if (liveAssemble != null && liveAssemble.success) {
            viewModel.disassemblePreview(liveAssemble.bytes, result.rvaOffsetHex, selectedArch)
        } else emptyList()
    }

    val canConfirm = when (selectedPreset) {
        PatchPreset.INLINE_ASM -> liveAssemble?.success == true
        PatchPreset.CUSTOM -> customHex.replace(Regex("[\\s,]+"), "").let { it.isNotEmpty() && it.length % 2 == 0 }
        else -> true
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = ReShiftDialogShape,
        title = { Text("Create Memory Patch", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("${result.moduleName} + ${result.rvaOffsetHex}", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary)

                OutlinedTextField(
                    value = patchName,
                    onValueChange = { patchName = it },
                    label = { Text("Patch Name") },
                    shape = ReShiftButtonShape,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )

                Text("Patch Mode / Preset:", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                PatchPreset.entries.forEach { preset ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        RadioButton(
                            selected = selectedPreset == preset,
                            onClick = { selectedPreset = preset }
                        )
                        Text(preset.label, fontSize = 13.sp)
                    }
                }

                if (selectedPreset == PatchPreset.INLINE_ASM || selectedPreset == PatchPreset.CUSTOM) {
                    Text("Architecture:", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AsmArch.entries.forEach { arch ->
                            FilterChip(
                                selected = selectedArch == arch,
                                onClick = { selectedArch = arch },
                                label = { Text(arch.label, fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
                            )
                        }
                    }
                }

                if (selectedPreset == PatchPreset.INLINE_ASM) {
                    OutlinedTextField(
                        value = asmInput,
                        onValueChange = { asmInput = it },
                        label = { Text("Inline Assembly (${selectedArch.label})") },
                        placeholder = { Text("mov w0, #1\nret") },
                        textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                        shape = ReShiftButtonShape,
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2,
                        maxLines = 5
                    )

                    liveAssemble?.let { asmRes ->
                        Surface(
                            color = if (asmRes.success) SuccessGreen.copy(alpha = 0.10f) else MaterialTheme.colorScheme.errorContainer,
                            shape = ReShiftButtonShape,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (asmRes.success) {
                                    Text(
                                        text = "${asmRes.engineUsed} OK (${asmRes.statementCount} insn, ${asmRes.bytes.size} bytes)",
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = SuccessGreen
                                    )
                                    SelectionContainer {
                                        Text(
                                            text = asmRes.spacedHex,
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    if (roundTripDisasm.isNotEmpty()) {
                                        roundTripDisasm.take(6).forEach { line ->
                                            Text(
                                                text = "${line.addressHex}: ${line.mnemonic} ${line.operands}",
                                                fontSize = 10.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = Color.Gray
                                            )
                                        }
                                    }
                                } else {
                                    Text(
                                        text = asmRes.error ?: "Assembly error",
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                }
                            }
                        }
                    }
                } else if (selectedPreset == PatchPreset.CUSTOM) {
                    OutlinedTextField(
                        value = customHex,
                        onValueChange = { customHex = it },
                        label = { Text("Custom Hex Bytes (e.g. 1F 20 03 D5)") },
                        textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                        shape = ReShiftButtonShape,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onConfirm(
                        patchName,
                        selectedPreset,
                        customHex,
                        if (selectedPreset == PatchPreset.INLINE_ASM) asmInput else null,
                        selectedArch
                    )
                },
                enabled = canConfirm,
                shape = ReShiftButtonShape
            ) {
                Text("Apply & Save Patch", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun CreateInlineAsmPatchDialog(
    viewModel: MemoryInspectorViewModel,
    onConfirm: (moduleName: String, rvaHex: String, name: String, asmSource: String, arch: AsmArch) -> Unit,
    onDismiss: () -> Unit
) {
    var moduleName by remember { mutableStateOf("libil2cpp.so") }
    var rvaHex by remember { mutableStateOf("0x") }
    var patchName by remember { mutableStateOf("") }
    var selectedArch by remember { mutableStateOf(AsmArch.ARM64) }
    var asmInput by remember { mutableStateOf("mov w0, #1\nret") }

    val liveAssemble = remember(asmInput, selectedArch, rvaHex) {
        if (asmInput.isNotBlank()) viewModel.assembleInline(asmInput, rvaHex, selectedArch) else null
    }
    val roundTripDisasm = remember(liveAssemble, selectedArch, rvaHex) {
        if (liveAssemble != null && liveAssemble.success) {
            viewModel.disassemblePreview(liveAssemble.bytes, rvaHex, selectedArch)
        } else emptyList()
    }

    val canApply = moduleName.isNotBlank() &&
        rvaHex.trim().removePrefix("0x").removePrefix("0X").isNotBlank() &&
        liveAssemble?.success == true

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = ReShiftDialogShape,
        title = { Text("Inline ASM Patcher", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = moduleName,
                    onValueChange = { moduleName = it },
                    label = { Text("Target Module (.so)") },
                    shape = ReShiftButtonShape,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = rvaHex,
                    onValueChange = { rvaHex = it },
                    label = { Text("RVA Offset (Hex)") },
                    placeholder = { Text("0x1A2B3C") },
                    textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace),
                    shape = ReShiftButtonShape,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = patchName,
                    onValueChange = { patchName = it },
                    label = { Text("Patch Label (optional)") },
                    shape = ReShiftButtonShape,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )

                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AsmArch.entries.forEach { arch ->
                        FilterChip(
                            selected = selectedArch == arch,
                            onClick = { selectedArch = arch },
                            label = { Text(arch.label, fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
                        )
                    }
                }

                OutlinedTextField(
                    value = asmInput,
                    onValueChange = { asmInput = it },
                    label = { Text("Assembly (${selectedArch.label})") },
                    placeholder = { Text("mov w0, #1\nret") },
                    textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                    shape = ReShiftButtonShape,
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                    maxLines = 6
                )

                liveAssemble?.let { asmRes ->
                    Surface(
                        color = if (asmRes.success) SuccessGreen.copy(alpha = 0.10f) else MaterialTheme.colorScheme.errorContainer,
                        shape = ReShiftButtonShape,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (asmRes.success) {
                                Text(
                                    text = "${asmRes.engineUsed} OK (${asmRes.statementCount} insn, ${asmRes.bytes.size} bytes)",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = SuccessGreen
                                )
                                SelectionContainer {
                                    Text(
                                        text = asmRes.spacedHex,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                                roundTripDisasm.take(6).forEach { line ->
                                    Text(
                                        text = "${line.addressHex}: ${line.mnemonic} ${line.operands}",
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = Color.Gray
                                    )
                                }
                            } else {
                                Text(
                                    text = asmRes.error ?: "Assembly error",
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(moduleName, rvaHex, patchName, asmInput, selectedArch) },
                enabled = canApply,
                shape = ReShiftButtonShape
            ) {
                Text("Assemble & Patch", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun EmptyStateBox(text: String) {
    Box(
        modifier = Modifier.fillMaxWidth().padding(48.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, fontSize = 12.sp, color = Color.Gray, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun ErrorBanner(message: String) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.fillMaxWidth().padding(8.dp),
        shape = ReShiftButtonShape
    ) {
        Text(
            text = message,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.padding(12.dp),
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold
        )
    }
}
