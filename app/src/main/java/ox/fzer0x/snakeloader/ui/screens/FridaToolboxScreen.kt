package ox.fzer0x.snakeloader.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import ox.fzer0x.snakeloader.FridaManager
import ox.fzer0x.snakeloader.ScriptManager
import ox.fzer0x.snakeloader.ui.components.ReShiftButtonShape
import ox.fzer0x.snakeloader.ui.components.ReShiftCard
import ox.fzer0x.snakeloader.ui.components.ReShiftChipShape
import ox.fzer0x.snakeloader.ui.components.ReShiftDialogShape
import ox.fzer0x.snakeloader.ui.components.ReShiftTopAppBar
import ox.fzer0x.snakeloader.ui.components.SectionHeader
import ox.fzer0x.snakeloader.ui.components.StatusBadge
import ox.fzer0x.snakeloader.ui.theme.SuccessGreen
import ox.fzer0x.snakeloader.ui.theme.WarningOrange
import ox.fzer0x.snakeloader.ui.viewmodels.DumperEngine
import ox.fzer0x.snakeloader.ui.viewmodels.ProcessViewModel
import ox.fzer0x.snakeloader.ui.viewmodels.ShellViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FridaToolboxScreen(
    fridaManager: FridaManager,
    scriptManager: ScriptManager,
    processViewModel: ProcessViewModel,
    shellViewModel: ShellViewModel,
    onBack: () -> Unit,
    onNavigateToMemoryInspector: (() -> Unit)? = null,
    onNavigateToAdvancedFrida: ((String) -> Unit)? = null,
    onNavigateToIl2CppInspector: ((DumperEngine) -> Unit)? = null,
    onNavigateToStalker: (() -> Unit)? = null,
    onNavigateToDexDecompiler: (() -> Unit)? = null,
    onNavigateToDeviceSpoofer: (() -> Unit)? = null,
    onNavigateToFridaPatcher: (() -> Unit)? = null
) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val isBeginnerMode by fridaManager.settings.beginnerModeFlow.collectAsState()

    var showProcessDialog by remember { mutableStateOf(false) }
    var showShellDialog by remember { mutableStateOf(false) }

    var selectedPidForModules by remember { mutableStateOf<String?>(null) }
    var selectedProcessName by remember { mutableStateOf<String?>(null) }
    var showModulesDialog by remember { mutableStateOf(false) }

    var isSelinuxPermissive by remember { mutableStateOf(false) }
    var isPtraceScopeDisabled by remember { mutableStateOf(false) }
    var isStealthModeEnabled by remember { mutableStateOf(false) }
    var isFridaRunning by remember { mutableStateOf(false) }
    var runningBinary by remember { mutableStateOf("none") }
    var fridaVersion by remember { mutableStateOf("") }
    var selectedBinary by remember { mutableStateOf(fridaManager.getCurrentFridaBinarySelection()) }

    fun refreshSettings() {
        scope.launch {
            val status = fridaManager.getFridaStatus()
            isSelinuxPermissive = status["selinux_permissive"] as? Boolean ?: false
            isPtraceScopeDisabled = status["ptrace_scope_disabled"] as? Boolean ?: false
            isStealthModeEnabled = status["stealth_enabled"] as? Boolean ?: false
            isFridaRunning = fridaManager.isFridaServerRunning()
            runningBinary = fridaManager.getRunningFridaBinary()
            fridaVersion = status["frida_version"] as? String ?: ""
            selectedBinary = fridaManager.getCurrentFridaBinarySelection()
        }
    }

    LaunchedEffect(Unit) {
        refreshSettings()
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            ReShiftTopAppBar(
                title = if (isBeginnerMode) "Tools & Frida" else "Frida Toolbox",
                onBack = onBack,
                actions = {
                    IconButton(onClick = { refreshSettings() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // DASHBOARD: FRIDA ENGINE & SYSTEM STATUS
            item {
                ReShiftCard {
                    Column(modifier = Modifier.padding(14.dp)) {
                        // HEADER STATUS ROW
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .background(
                                            if (isFridaRunning) SuccessGreen else MaterialTheme.colorScheme.error,
                                            CircleShape
                                        )
                                )
                                Spacer(Modifier.width(10.dp))
                                Column {
                                    val modeTitle = when (selectedBinary) {
                                        "inject" -> if (isFridaRunning) "Frida Inject Active" else "Frida Inject Stopped"
                                        "cli" -> if (isFridaRunning) "Frida RPC Active" else "Frida RPC Stopped"
                                        "gadget" -> if (isFridaRunning) "Frida Gadget Active" else "Frida Gadget Stopped"
                                        "auto" -> if (isFridaRunning) "Frida Engine Active" else "Frida Engine Stopped"
                                        else -> if (isFridaRunning) "Frida Server Active" else "Frida Server Stopped"
                                    }
                                    Text(
                                        text = modeTitle,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = if (isFridaRunning) {
                                            val activeMode = if (selectedBinary != "auto") selectedBinary else runningBinary
                                            val modeName = when (activeMode) {
                                                "inject" -> "Inject Mode"
                                                "cli" -> "RPC Mode"
                                                "gadget" -> "Zygisk Gadget"
                                                "server" -> "Server Mode"
                                                else -> "Auto Mode"
                                            }
                                            if (fridaVersion.isNotEmpty()) "$modeName • v$fridaVersion" else modeName
                                        } else "Engine offline",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }

                            StatusBadge(
                                text = if (isFridaRunning) {
                                    val badgeText = if (selectedBinary != "auto") selectedBinary.uppercase() else runningBinary.uppercase()
                                    if (badgeText != "NONE") badgeText else "ACTIVE"
                                } else "OFFLINE",
                                color = if (isFridaRunning) SuccessGreen else MaterialTheme.colorScheme.error
                            )
                        }

                        Spacer(Modifier.height(10.dp))

                        // SCROLLABLE STRATEGY SELECTION CHIPS (FULL UNTRUNCATED TEXT)
                        if (!isBeginnerMode) {
                            LazyRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val binaries = listOf(
                                    "auto" to "Auto Strategy",
                                    "server" to "Server",
                                    "inject" to "Inject",
                                    "cli" to "RPC (CLI)",
                                    "gadget" to "Zygisk (Gadget)"
                                )
                                items(binaries) { (key, label) ->
                                    BinaryChoiceChip(
                                        label = label,
                                        selected = selectedBinary == key,
                                        onClick = {
                                            selectedBinary = key
                                            fridaManager.selectedFridaBinary = key
                                            refreshSettings()
                                        }
                                    )
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                        }

                        // ENGINE START / STOP BUTTONS
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    scope.launch {
                                        val success = fridaManager.startFridaServer(force = true)
                                        refreshSettings()
                                        snackbarHostState.showSnackbar(if (success) "Frida Server started" else "Failed to start server")
                                    }
                                },
                                modifier = Modifier.weight(1f).height(36.dp),
                                shape = ReShiftChipShape,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) {
                                Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Start Engine", fontSize = 12.sp, fontWeight = FontWeight.Bold, softWrap = false)
                            }

                            OutlinedButton(
                                onClick = {
                                    fridaManager.fullCleanup(keepServer = false)
                                    refreshSettings()
                                    scope.launch { snackbarHostState.showSnackbar("Frida Engine stopped & cleaned") }
                                },
                                modifier = Modifier.weight(1f).height(36.dp),
                                shape = ReShiftChipShape,
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) {
                                Icon(Icons.Default.Stop, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Stop Engine", fontSize = 12.sp, fontWeight = FontWeight.Bold, softWrap = false)
                            }
                        }

                        // COMPACT SYSTEM SECURITY BAR
                        if (!isBeginnerMode) {
                            HorizontalDivider(
                                modifier = Modifier.padding(vertical = 10.dp),
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CompactSecurityBadge(
                                    label = "SELinux: " + if (isSelinuxPermissive) "Permissive" else "Enforcing",
                                    color = if (isSelinuxPermissive) WarningOrange else SuccessGreen,
                                    onClick = {
                                        scope.launch {
                                            val target = !isSelinuxPermissive
                                            fridaManager.setSelinuxPermissive(target)
                                            refreshSettings()
                                            snackbarHostState.showSnackbar("SELinux set to ${if (target) "Permissive" else "Enforcing"}")
                                        }
                                    },
                                    modifier = Modifier.weight(1f)
                                )

                                CompactSecurityBadge(
                                    label = "Ptrace: " + if (isPtraceScopeDisabled) "Disabled" else "Restricted",
                                    color = if (isPtraceScopeDisabled) SuccessGreen else WarningOrange,
                                    onClick = {
                                        scope.launch {
                                            if (isPtraceScopeDisabled) fridaManager.enablePtraceScope() else fridaManager.disablePtraceScope()
                                            refreshSettings()
                                            snackbarHostState.showSnackbar("Ptrace scope updated")
                                        }
                                    },
                                    modifier = Modifier.weight(1f)
                                )

                                CompactSecurityBadge(
                                    label = "Stealth: " + if (isStealthModeEnabled) "Active" else "Off",
                                    color = if (isStealthModeEnabled) SuccessGreen else MaterialTheme.colorScheme.outline,
                                    onClick = null,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }

            // REVERSE ENGINEERING & DUMPERS
            item {
                SectionHeader("RE & Metadata Dumpers")
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GridActionCard(
                            title = "Il2Cpp Dumper",
                            subtitle = "Unity Metadata & Classes",
                            icon = Icons.Default.Inventory2,
                            color = SuccessGreen,
                            onClick = { onNavigateToIl2CppInspector?.invoke(DumperEngine.IL2CPP) },
                            modifier = Modifier.weight(1f)
                        )
                        GridActionCard(
                            title = "UE4 Dumper",
                            subtitle = "Unreal Engine 4/5 SDK",
                            icon = Icons.Default.ViewInAr,
                            color = WarningOrange,
                            onClick = { onNavigateToIl2CppInspector?.invoke(DumperEngine.UE4) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GridActionCard(
                            title = "Memory Inspector",
                            subtitle = "AOB Scan & Code Patcher",
                            icon = Icons.Default.Memory,
                            color = MaterialTheme.colorScheme.secondary,
                            onClick = { onNavigateToMemoryInspector?.invoke() },
                            modifier = Modifier.weight(1f)
                        )
                        GridActionCard(
                            title = "DEX & ELF Inspector",
                            subtitle = "Decompiler & Disassembler",
                            icon = Icons.Default.Code,
                            color = MaterialTheme.colorScheme.tertiary,
                            onClick = { onNavigateToDexDecompiler?.invoke() },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // DYNAMIC ANALYSIS & INSTRUMENTATION
            item {
                SectionHeader("Dynamic Analysis & Instrumentation")
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GridActionCard(
                            title = "Code Flow Stalker",
                            subtitle = "Execution Instruction Tracer",
                            icon = Icons.Default.Timeline,
                            color = SuccessGreen,
                            onClick = { onNavigateToStalker?.invoke() },
                            modifier = Modifier.weight(1f)
                        )
                        GridActionCard(
                            title = "Frida APK Patcher",
                            subtitle = "Embed Gadget into APK",
                            icon = Icons.Default.Build,
                            color = WarningOrange,
                            onClick = { onNavigateToFridaPatcher?.invoke() },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GridActionCard(
                            title = "Hardware Spoofer",
                            subtitle = "Fingerprint Anonymizer",
                            icon = Icons.Default.PhoneAndroid,
                            color = MaterialTheme.colorScheme.primary,
                            onClick = { onNavigateToDeviceSpoofer?.invoke() },
                            modifier = Modifier.weight(1f)
                        )
                        if (!isBeginnerMode) {
                            GridActionCard(
                                title = "Advanced Config",
                                subtitle = "Runtime Options & Hooks",
                                icon = Icons.Default.SettingsSuggest,
                                color = MaterialTheme.colorScheme.secondary,
                                onClick = { onNavigateToAdvancedFrida?.invoke("com.example.app") },
                                modifier = Modifier.weight(1f)
                            )
                        } else {
                            GridActionCard(
                                title = "Expert Mode",
                                subtitle = "Enable Root & Shell Tools",
                                icon = Icons.Default.Tune,
                                color = MaterialTheme.colorScheme.primary,
                                onClick = { fridaManager.settings.isBeginnerMode = false },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            // POWER UTILITIES & SYSTEM TOOLS
            if (!isBeginnerMode) {
                item {
                    SectionHeader("System Tools & Root Utilities")
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ToolboxTileCard(
                                title = "Process Manager",
                                subtitle = "Apps & .so Libraries",
                                icon = Icons.AutoMirrored.Filled.List,
                                onClick = {
                                    processViewModel.refreshProcesses()
                                    showProcessDialog = true
                                },
                                modifier = Modifier.weight(1f)
                            )
                            ToolboxTileCard(
                                title = "Root Terminal",
                                subtitle = "Interactive Shell",
                                icon = Icons.Outlined.Terminal,
                                onClick = { showShellDialog = true },
                                modifier = Modifier.weight(1f)
                            )
                            ToolboxTileCard(
                                title = "Flush Logcat",
                                subtitle = "Clear Buffers",
                                icon = Icons.Default.DeleteSweep,
                                onClick = {
                                    fridaManager.executeRootCommand("logcat -c")
                                    scope.launch { snackbarHostState.showSnackbar("Logcat cleared") }
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        PowerControlCard(fridaManager = fridaManager)
                    }
                }
            }
        }

        // DIALOG: PROCESS MANAGER & MODULE INSPECTOR
        if (showProcessDialog) {
            var processSearchQuery by remember { mutableStateOf("") }
            val filteredProcesses = remember(processSearchQuery, processViewModel.runningProcesses) {
                if (processSearchQuery.isEmpty()) {
                    processViewModel.runningProcesses
                } else {
                    processViewModel.runningProcesses.filter { (pkg, pid) ->
                        pkg.contains(processSearchQuery, ignoreCase = true) ||
                        pid.toString().contains(processSearchQuery)
                    }
                }
            }

            AlertDialog(
                onDismissRequest = { showProcessDialog = false },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.AutoMirrored.Filled.List, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(10.dp))
                        Text("Running Processes", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.weight(1f))
                        if (processViewModel.isLoading) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            IconButton(onClick = { processViewModel.refreshProcesses() }) {
                                Icon(Icons.Default.Refresh, null)
                            }
                        }
                    }
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = processSearchQuery,
                            onValueChange = { processSearchQuery = it },
                            placeholder = { Text("Search process or PID...") },
                            leadingIcon = { Icon(Icons.Default.Search, null, modifier = Modifier.size(18.dp)) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            shape = ReShiftButtonShape
                        )

                        Box(modifier = Modifier.heightIn(max = 380.dp)) {
                            if (filteredProcesses.isEmpty()) {
                                Box(modifier = Modifier.fillMaxWidth().height(100.dp), contentAlignment = Alignment.Center) {
                                    Text("No matching processes found", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                                }
                            } else {
                                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items(filteredProcesses) { (pkg, pid) ->
                                        ReShiftCard {
                                            Row(
                                                modifier = Modifier.padding(10.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(pkg, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium, maxLines = 2, lineHeight = 18.sp)
                                                    Text("PID: $pid", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                }
                                                IconButton(onClick = {
                                                    selectedPidForModules = pid.toString()
                                                    selectedProcessName = pkg
                                                    showModulesDialog = true
                                                    processViewModel.loadModules(pid)
                                                }) {
                                                    Icon(Icons.Default.Inventory, "View Loaded SO Modules", tint = MaterialTheme.colorScheme.primary)
                                                }
                                                IconButton(onClick = { processViewModel.killProcess(pkg) }) {
                                                    Icon(Icons.Default.Close, "Terminate App", tint = MaterialTheme.colorScheme.error)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showProcessDialog = false }, shape = ReShiftButtonShape) { Text("Close", fontWeight = FontWeight.Bold) }
                },
                shape = ReShiftDialogShape
            )
        }

        // DIALOG: MODULES INSPECTOR (.SO LIBRARIES)
        if (showModulesDialog) {
            var moduleSearchQuery by remember { mutableStateOf("") }
            val filteredModules = remember(moduleSearchQuery, processViewModel.selectedProcessModules) {
                if (moduleSearchQuery.isEmpty()) {
                    processViewModel.selectedProcessModules
                } else {
                    processViewModel.selectedProcessModules.filter { it.contains(moduleSearchQuery, ignoreCase = true) }
                }
            }

            AlertDialog(
                onDismissRequest = { showModulesDialog = false },
                title = {
                    Column {
                        Text("Loaded Modules", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(selectedProcessName ?: "PID $selectedPidForModules", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = moduleSearchQuery,
                            onValueChange = { moduleSearchQuery = it },
                            placeholder = { Text("Filter .so libraries...") },
                            leadingIcon = { Icon(Icons.Default.Search, null, modifier = Modifier.size(18.dp)) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            shape = ReShiftButtonShape
                        )

                        if (processViewModel.isLoading) {
                            Box(modifier = Modifier.fillMaxWidth().height(150.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator()
                            }
                        } else {
                            Box(modifier = Modifier.heightIn(max = 350.dp)) {
                                LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    items(filteredModules) { module ->
                                        Surface(
                                            modifier = Modifier.fillMaxWidth(),
                                            shape = ReShiftChipShape,
                                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                                        ) {
                                            Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                                Icon(Icons.Default.Code, null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                                                Spacer(Modifier.width(10.dp))
                                                Text(module, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, maxLines = 2, lineHeight = 16.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showModulesDialog = false }, shape = ReShiftButtonShape) { Text("Close", fontWeight = FontWeight.Bold) }
                },
                shape = ReShiftDialogShape
            )
        }

        // DIALOG: ROOT SHELL CONSOLE
        if (showShellDialog) {
            var command by remember { mutableStateOf("") }
            val quickCommands = listOf("pgrep frida", "getenforce", "ps -A | grep frida", "netstat -tuln", "getprop ro.build.version.release")

            AlertDialog(
                onDismissRequest = { showShellDialog = false },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Terminal, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(10.dp))
                        Text("Root Terminal Console", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(quickCommands) { cmd ->
                                SuggestionChip(
                                    onClick = {
                                        command = cmd
                                        shellViewModel.executeCommand(cmd)
                                    },
                                    label = { Text(cmd, fontSize = 10.sp, fontFamily = FontFamily.Monospace) },
                                    shape = ReShiftChipShape
                                )
                            }
                        }

                        OutlinedTextField(
                            value = command,
                            onValueChange = { command = it },
                            placeholder = { Text("Enter root command...") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            shape = ReShiftButtonShape,
                            trailingIcon = {
                                IconButton(
                                    onClick = {
                                        if (command.isNotBlank()) shellViewModel.executeCommand(command)
                                    }
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.Send, null, tint = MaterialTheme.colorScheme.primary)
                                }
                            }
                        )

                        Surface(
                            color = Color(0xFF181818),
                            shape = ReShiftButtonShape,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 160.dp, max = 320.dp)
                        ) {
                            Box(modifier = Modifier.padding(12.dp)) {
                                if (shellViewModel.isLoading) {
                                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center), color = SuccessGreen, strokeWidth = 2.dp)
                                } else {
                                    LazyColumn {
                                        item {
                                            Text(
                                                text = shellViewModel.commandOutput.ifEmpty { "# Terminal Ready. Execute a command above." },
                                                style = TextStyle(
                                                    color = SuccessGreen,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 11.sp,
                                                    lineHeight = 15.sp
                                                )
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        shellViewModel.clearOutput()
                        showShellDialog = false
                    }, shape = ReShiftButtonShape) { Text("Close", fontWeight = FontWeight.Bold) }
                },
                dismissButton = {
                    TextButton(onClick = { shellViewModel.clearOutput() }, shape = ReShiftButtonShape) { Text("Clear Output") }
                },
                shape = ReShiftDialogShape
            )
        }
    }
}

@Composable
fun CompactSecurityBadge(
    label: String,
    color: Color,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick ?: {},
        enabled = onClick != null,
        color = color.copy(alpha = 0.12f),
        shape = ReShiftChipShape,
        modifier = modifier.height(28.dp)
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 8.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Bold,
                color = color,
                softWrap = false
            )
        }
    }
}

@Composable
fun BinaryChoiceChip(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        selected = selected,
        onClick = onClick,
        shape = ReShiftChipShape,
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
        contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.height(30.dp)
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 10.dp)) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.5.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                softWrap = false
            )
        }
    }
}

@Composable
fun GridActionCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    color: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    badgeText: String? = null
) {
    ReShiftCard(
        onClick = onClick,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .background(color.copy(alpha = 0.14f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
                }

                if (badgeText != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.primary,
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Black,
                            color = MaterialTheme.colorScheme.onPrimary,
                            fontSize = 8.sp,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
                lineHeight = 15.sp,
                maxLines = 2,
                softWrap = true
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 10.sp,
                lineHeight = 13.sp,
                maxLines = 2,
                softWrap = true
            )
        }
    }
}

@Composable
fun ToolboxTileCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    ReShiftCard(
        onClick = onClick,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.height(4.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                fontSize = 10.sp,
                lineHeight = 13.sp,
                textAlign = TextAlign.Center,
                maxLines = 2,
                softWrap = true
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 8.5.sp,
                lineHeight = 11.sp,
                textAlign = TextAlign.Center,
                maxLines = 2,
                softWrap = true
            )
        }
    }
}

@Composable
fun PowerControlCard(fridaManager: FridaManager) {
    ReShiftCard {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.PowerSettingsNew,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Device Power Control",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                    Text(
                        "Reboot System, Bootloader or Recovery",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 10.sp
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = { fridaManager.executeRootCommand("reboot") },
                    modifier = Modifier.weight(1f).height(32.dp),
                    shape = ReShiftChipShape,
                    contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp)
                ) {
                    Icon(Icons.Default.RestartAlt, null, modifier = Modifier.size(12.dp))
                    Spacer(Modifier.width(2.dp))
                    Text("Reboot", fontSize = 10.sp, fontWeight = FontWeight.Bold, softWrap = false)
                }
                OutlinedButton(
                    onClick = { fridaManager.executeRootCommand("reboot bootloader") },
                    modifier = Modifier.weight(1f).height(32.dp),
                    shape = ReShiftChipShape,
                    contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp)
                ) {
                    Text("Bootloader", fontSize = 10.sp, fontWeight = FontWeight.Bold, softWrap = false)
                }
                OutlinedButton(
                    onClick = { fridaManager.executeRootCommand("reboot recovery") },
                    modifier = Modifier.weight(1f).height(32.dp),
                    shape = ReShiftChipShape,
                    contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp)
                ) {
                    Text("Recovery", fontSize = 10.sp, fontWeight = FontWeight.Bold, softWrap = false)
                }
            }
        }
    }
}
