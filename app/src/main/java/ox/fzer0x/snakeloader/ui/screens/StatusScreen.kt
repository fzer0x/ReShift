package ox.fzer0x.snakeloader.ui.screens

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.animation.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.core.net.toUri
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ox.fzer0x.snakeloader.AppInfo
import ox.fzer0x.snakeloader.FridaManager
import ox.fzer0x.snakeloader.ScriptManager
import ox.fzer0x.snakeloader.ui.components.*
import ox.fzer0x.snakeloader.ui.theme.SuccessGreen
import ox.fzer0x.snakeloader.ui.theme.WarningOrange
import ox.fzer0x.snakeloader.ui.viewmodels.DumperEngine
import ox.fzer0x.snakeloader.ui.viewmodels.StatusViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatusScreen(
    viewModel: StatusViewModel,
    scriptManager: ScriptManager,
    fridaManager: FridaManager,
    onNavigateToToolbox: () -> Unit,
    onNavigateToSettings: () -> Unit,
    onNavigateToStalker: () -> Unit,
    onNavigateToMemoryInspector: (() -> Unit)? = null,
    onNavigateToIl2CppInspector: ((DumperEngine) -> Unit)? = null,
    onNavigateToDeviceSpoofer: (() -> Unit)? = null
) {
    var showMenu by remember { mutableStateOf(false) }
    var activeHelpTopic by remember { mutableStateOf<HelpTopic?>(null) }
    val isBeginnerMode by fridaManager.settings.beginnerModeFlow.collectAsState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        viewModel.refreshStatus(context)
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            ReShiftTopAppBar(
                title = "ReShift",
                isBrandTitle = true,
                isActiveStatus = viewModel.fridaRunning,
                actions = {
                    IconButton(onClick = onNavigateToSettings) {
                        Icon(Icons.Default.Settings, contentDescription = "Settings")
                    }
                    IconButton(onClick = { scope.launch { viewModel.refreshStatus(context, force = true) } }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                    }
                    IconButton(onClick = { showMenu = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "Options")
                    }
                    DropdownMenu(
                        expanded = showMenu,
                        onDismissRequest = { showMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Close") },
                            onClick = {
                                showMenu = false
                                context.findActivity()?.finishAndRemoveTask()
                            },
                            leadingIcon = { Icon(Icons.Default.Close, contentDescription = "Close ReShift", tint = MaterialTheme.colorScheme.error) }
                        )
                        DropdownMenuItem(
                            text = { Text("Frida Toolbox") },
                            onClick = {
                                showMenu = false
                                onNavigateToToolbox()
                            },
                            leadingIcon = { Icon(Icons.Default.Terminal, null) }
                        )
                        DropdownMenuItem(
                            text = { Text("Settings") },
                            onClick = {
                                showMenu = false
                                onNavigateToSettings()
                            },
                            leadingIcon = { Icon(Icons.Default.Settings, null) }
                        )
                        DropdownMenuItem(
                            text = { Text("Join Community") },
                            onClick = {
                                showMenu = false
                                try {
                                    val intent = Intent(Intent.ACTION_VIEW, "https://t.me/+1FZrr4SqgMg1MDky".toUri())
                                    context.startActivity(intent)
                                } catch (_: Exception) {}
                            },
                            leadingIcon = { Icon(Icons.Default.Group, null) }
                        )
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            if (isBeginnerMode) {
                item {
                    BeginnerQuickActionsSection(
                        hasRoot = viewModel.hasRoot,
                        isModuleInstalled = viewModel.isModuleInstalled,
                        hasModuleUpdate = viewModel.hasModuleUpdate,
                        isFridaRunning = viewModel.fridaRunning,
                        isLoading = viewModel.isLoading,
                        onToggleMode = { fridaManager.settings.isBeginnerMode = false },
                        onStartFrida = { viewModel.startFridaServer(force = viewModel.fridaRunning) },
                        onOpenSettings = onNavigateToSettings,
                        onOpenRootHelp = { activeHelpTopic = ReShiftHelpTopics.RootAccess },
                        onOpenMemoryInspector = { onNavigateToMemoryInspector?.invoke() },
                        onOpenGameDumper = { onNavigateToIl2CppInspector?.invoke(DumperEngine.IL2CPP) },
                        onOpenHardwareSpoofer = { onNavigateToDeviceSpoofer?.invoke() },
                        onOpenToolbox = onNavigateToToolbox
                    )
                }
            } else {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SectionHeader("Quick Actions")
                        ModeSwitchPill(
                            isBeginnerMode = false,
                            onToggle = { fridaManager.settings.isBeginnerMode = true }
                        )
                    }
                    QuickActionsGrid(
                        isFridaRunning = viewModel.fridaRunning,
                        onStartFrida = { viewModel.startFridaServer(force = viewModel.fridaRunning) },
                        onOpenToolbox = onNavigateToToolbox,
                        onOpenSettings = onNavigateToSettings,
                        onOpenIl2CppDumper = { onNavigateToIl2CppInspector?.invoke(DumperEngine.IL2CPP) },
                        onOpenUe4Dumper = { onNavigateToIl2CppInspector?.invoke(DumperEngine.UE4) },
                        onOpenHardwareSpoofer = { onNavigateToDeviceSpoofer?.invoke() },
                        onOpenMemoryInspector = { onNavigateToMemoryInspector?.invoke() },
                        isLoading = viewModel.isLoading,
                        hasRoot = viewModel.hasRoot
                    )
                }
            }

            item {
                Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                    SectionHeader(if (isBeginnerMode) "System Status (Tap to Fix / Configure)" else "System Environment")
                    ReShiftCard {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(ReShiftChipShape)
                                    .clickable(enabled = !viewModel.isLoading) {
                                        if (viewModel.hasRoot) {
                                            viewModel.startFridaServer(force = viewModel.fridaRunning)
                                        } else {
                                            activeHelpTopic = ReShiftHelpTopics.RootAccess
                                        }
                                    }
                            ) {
                                StatusRow(
                                    label = "Frida Service",
                                    value = if (viewModel.isLoading) "..." else if (viewModel.fridaRunning) "Active" else "Inactive · Tap to start",
                                    color = if (viewModel.fridaRunning) SuccessGreen else MaterialTheme.colorScheme.error,
                                    icon = Icons.Outlined.Dns
                                )
                                if (viewModel.fridaRunning) {
                                    Text(
                                        "Version ${viewModel.fridaVersion} · Tap to restart",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(start = 28.dp)
                                    )
                                }
                            }

                            HorizontalDivider(
                                modifier = Modifier.padding(vertical = 8.dp),
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant
                            )

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(ReShiftChipShape)
                                    .clickable { onNavigateToToolbox() }
                            ) {
                                StatusRow(
                                    label = "Injection Mode",
                                    value = when (if (viewModel.selectedFridaBinary != "auto") viewModel.selectedFridaBinary else viewModel.runningFridaBinary) {
                                        "cli" -> "RPC (CLI)"
                                        "inject" -> "Inject"
                                        "server" -> "Server"
                                        "gadget" -> "Zygisk (Gadget)"
                                        "auto" -> "Auto-Detect"
                                        else -> if (viewModel.fridaRunning) "Active" else "None"
                                    },
                                    color = MaterialTheme.colorScheme.secondary,
                                    icon = Icons.Outlined.Layers
                                )
                            }

                            HorizontalDivider(
                                modifier = Modifier.padding(vertical = 8.dp),
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant
                            )

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(ReShiftChipShape)
                                    .clickable { onNavigateToSettings() }
                            ) {
                                StatusRow(
                                    label = "Detection Stealth",
                                    value = if (viewModel.isStealthModeEnabled) "Active" else "Default",
                                    color = if (viewModel.isStealthModeEnabled) SuccessGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                                    icon = Icons.Outlined.AdminPanelSettings
                                )
                            }

                            HorizontalDivider(
                                modifier = Modifier.padding(vertical = 8.dp),
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant
                            )

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(ReShiftChipShape)
                                    .clickable { onNavigateToSettings() }
                                    .padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Outlined.Extension,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(
                                        text = viewModel.moduleLabel,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }

                                Column(horizontalAlignment = Alignment.End) {
                                    StatusBadge(
                                        text = if (!viewModel.isModuleInstalled) "Not Installed" else "v${viewModel.moduleVersion}",
                                        color = if (!viewModel.isModuleInstalled) MaterialTheme.colorScheme.error
                                                else if (viewModel.hasModuleUpdate) WarningOrange
                                                else SuccessGreen
                                    )
                                    if (viewModel.isModuleInstalled) {
                                        Spacer(modifier = Modifier.height(2.dp))
                                        if (viewModel.isModuleLatest) {
                                            Surface(
                                                color = SuccessGreen.copy(alpha = 0.15f),
                                                shape = RoundedCornerShape(4.dp)
                                            ) {
                                                Text(
                                                    text = "(latest)",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = SuccessGreen,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 10.sp,
                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                                )
                                            }
                                        } else if (viewModel.hasModuleUpdate) {
                                            Surface(
                                                color = WarningOrange.copy(alpha = 0.2f),
                                                shape = RoundedCornerShape(4.dp)
                                            ) {
                                                Text(
                                                    text = "(need update)",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = WarningOrange,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 10.sp,
                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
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

            item {
                Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                    SectionHeader("Security Configuration")
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        SecurityInfoBox(
                            modifier = Modifier.weight(1f),
                            title = "Root Access",
                            value = if (viewModel.hasRoot) "Granted" else "Restricted",
                            color = if (viewModel.hasRoot) SuccessGreen else MaterialTheme.colorScheme.error,
                            onClick = { activeHelpTopic = ReShiftHelpTopics.RootAccess }
                        )
                        SecurityInfoBox(
                            modifier = Modifier.weight(1f),
                            title = "SELinux",
                            value = if (viewModel.isSelinuxPermissive) "Permissive" else "Enforcing",
                            color = if (viewModel.isSelinuxPermissive) WarningOrange else SuccessGreen,
                            onClick = { activeHelpTopic = ReShiftHelpTopics.SelinuxPermissive }
                        )
                    }
                }
            }

            if (viewModel.recentApps.isNotEmpty()) {
                item {
                    Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                        SectionHeader("Recent Spawn Activity")
                    }
                }
                items(viewModel.recentApps) { app ->
                    Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                        RecentAppListItem(app, scriptManager, fridaManager, scope)
                    }
                }
            }

            item {
                val appVersion = remember(context) {
                    try {
                        val packageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            context.packageManager.getPackageInfo(
                                context.packageName,
                                PackageManager.PackageInfoFlags.of(0)
                            )
                        } else {
                            @Suppress("DEPRECATION")
                            context.packageManager.getPackageInfo(context.packageName, 0)
                        }
                        packageInfo.versionName ?: "1.1.1"
                    } catch (_: Exception) {
                        "1.1.1"
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 24.dp, start = 16.dp),
                    horizontalAlignment = Alignment.Start
                ) {
                    Text(
                        "ReShift $appVersion",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.outline,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }

    activeHelpTopic?.let { topic ->
        HelpInfoSheet(
            topic = topic,
            onDismiss = { activeHelpTopic = null }
        )
    }
}

@Composable
private fun BeginnerQuickActionsSection(
    hasRoot: Boolean,
    isModuleInstalled: Boolean,
    hasModuleUpdate: Boolean,
    isFridaRunning: Boolean,
    isLoading: Boolean,
    onToggleMode: () -> Unit,
    onStartFrida: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenRootHelp: () -> Unit,
    onOpenMemoryInspector: () -> Unit,
    onOpenGameDumper: () -> Unit,
    onOpenHardwareSpoofer: () -> Unit,
    onOpenToolbox: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Actionable Readiness Banner when something needs attention
        if (!hasRoot) {
            ReShiftCard(
                onClick = onOpenRootHelp,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f))
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Root Access Required", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Grant root in Magisk/KSU/APatch for Frida & Memory Scan. Tap for help.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else if (!isModuleInstalled || hasModuleUpdate) {
            ReShiftCard(
                onClick = onOpenSettings,
                border = BorderStroke(1.dp, WarningOrange.copy(alpha = 0.5f))
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.SystemUpdate, contentDescription = null, tint = WarningOrange)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            if (!isModuleInstalled) "Install ReShift Root Module" else "Module Update Available",
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            "Tap to open Settings and install/update the module.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(Icons.Default.ChevronRight, contentDescription = null, tint = WarningOrange)
                }
            }
        } else if (!isFridaRunning) {
            ReShiftCard(
                onClick = { if (!isLoading) onStartFrida() },
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.PowerSettingsNew, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Frida Service is Stopped", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Tap here to start Frida before dumping or running scripts.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    FilledTonalButton(
                        onClick = onStartFrida,
                        enabled = !isLoading,
                        shape = ReShiftChipShape,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier.height(30.dp)
                    ) {
                        Text("Start", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SectionHeader("What would you like to do?")
            ModeSwitchPill(
                isBeginnerMode = true,
                onToggle = onToggleMode
            )
        }

        BeginnerTaskCard(
            title = "Find & Edit Game Values",
            subtitle = "Search live numbers like Gold, HP, or Ammo (Zero-Frida)",
            icon = Icons.Default.Memory,
            tint = MaterialTheme.colorScheme.secondary,
            onClick = onOpenMemoryInspector
        )
        BeginnerTaskCard(
            title = "AI Game Analysis & Dumper",
            subtitle = "Auto-detect Unity / Unreal games & let AI build hooks",
            icon = Icons.Default.AutoAwesome,
            tint = SuccessGreen,
            onClick = onOpenGameDumper
        )
        BeginnerTaskCard(
            title = "Hide Device Identity",
            subtitle = "Spoof phone model, Android ID & hardware fingerprint",
            icon = Icons.Default.PhoneAndroid,
            tint = MaterialTheme.colorScheme.primary,
            onClick = onOpenHardwareSpoofer
        )
        BeginnerTaskCard(
            title = "Frida & Decompiler Toolbox",
            subtitle = "Inspect APKs, DEX/ELF code, running processes & shell",
            icon = Icons.Default.Build,
            tint = WarningOrange,
            onClick = onOpenToolbox
        )
    }
}

@Composable
private fun BeginnerTaskCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    tint: Color,
    onClick: () -> Unit
) {
    ReShiftCard(onClick = onClick) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = ReShiftIconBoxShape,
                color = tint.copy(alpha = 0.14f),
                modifier = Modifier.size(40.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                Icons.Default.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
fun QuickActionsGrid(
    isFridaRunning: Boolean,
    onStartFrida: () -> Unit,
    onOpenToolbox: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenIl2CppDumper: () -> Unit,
    onOpenUe4Dumper: () -> Unit,
    onOpenHardwareSpoofer: () -> Unit,
    onOpenMemoryInspector: (() -> Unit)? = null,
    isLoading: Boolean,
    hasRoot: Boolean
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            QuickActionChip(
                label = if (isFridaRunning) "Restart Frida" else "Start Frida",
                icon = Icons.Default.PowerSettingsNew,
                onClick = onStartFrida,
                enabled = !isLoading && hasRoot,
                modifier = Modifier.weight(1f)
            )
            QuickActionChip(
                label = "Toolbox",
                icon = Icons.Default.Build,
                onClick = onOpenToolbox,
                modifier = Modifier.weight(1f)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            QuickActionChip(
                label = "IL2Cpp Dumper",
                icon = Icons.Default.Inventory2,
                onClick = onOpenIl2CppDumper,
                tint = SuccessGreen,
                modifier = Modifier.weight(1f)
            )
            QuickActionChip(
                label = "UE4 Dumper",
                icon = Icons.Default.ViewInAr,
                onClick = onOpenUe4Dumper,
                tint = WarningOrange,
                modifier = Modifier.weight(1f)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            QuickActionChip(
                label = "Memory Inspector",
                icon = Icons.Default.Memory,
                onClick = { onOpenMemoryInspector?.invoke() },
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.weight(1f)
            )
            QuickActionChip(
                label = "Hardware Spoofer",
                icon = Icons.Default.PhoneAndroid,
                onClick = onOpenHardwareSpoofer,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
fun QuickActionChip(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color? = null
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = ReShiftChipShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        modifier = modifier.height(36.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) (tint ?: MaterialTheme.colorScheme.onSurface) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                fontSize = 11.5.sp,
                maxLines = 1,
                softWrap = false,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
            )
        }
    }
}

@Composable
fun SecurityInfoBox(
    modifier: Modifier = Modifier,
    title: String,
    value: String,
    color: Color,
    onClick: (() -> Unit)? = null
) {
    ReShiftCard(modifier = modifier, onClick = onClick) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(title, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (onClick != null) {
                    Icon(
                        Icons.Outlined.Info,
                        contentDescription = "Info about $title",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = color)
        }
    }
}

@Composable
fun RecentAppListItem(
    app: AppInfo,
    scriptManager: ScriptManager,
    fridaManager: FridaManager,
    scope: CoroutineScope
) {
    val assignedCount = remember(app.packageName) { scriptManager.getAssignmentsForApp(app.packageName).size }
    val iconBitmap = remember(app.packageName) {
        try {
            app.icon?.toBitmap()?.asImageBitmap()
        } catch (_: Exception) {
            null
        }
    }

    ReShiftCard(
        onClick = {
            scope.launch {
                val scripts = scriptManager.getAssignmentsForApp(app.packageName)
                if (scripts.isNotEmpty()) {
                    val combinedScript = scripts.joinToString("\n\n") { s ->
                        "// --- ${s.name} ---\n${s.content}"
                    }
                    val success = fridaManager.executeScriptContent(app.packageName, combinedScript)
                    if (success) {
                        scriptManager.addToRecentApps(app.packageName)
                    }
                }
            }
        }
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (iconBitmap != null) {
                Image(
                    bitmap = iconBitmap,
                    contentDescription = null,
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(8.dp)),
                    contentScale = ContentScale.Crop
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Android, null, modifier = Modifier.size(20.dp), tint = Color(0xFF3DDC84))
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(app.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(app.packageName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }

            if (assignedCount > 0) {
                Text(
                    text = "$assignedCount scripts",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp)
                )
            }

            IconButton(
                onClick = {
                    fridaManager.closeTargetApp(app.packageName)
                },
                modifier = Modifier.size(28.dp)
            ) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = "Close App",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(18.dp)
                )
            }

            Spacer(Modifier.width(6.dp))

            Icon(
                Icons.Default.PlayArrow,
                null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}
