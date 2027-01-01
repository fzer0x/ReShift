package ox.fzer0x.snakeloader.ui.screens

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ox.fzer0x.snakeloader.OverlayService
import ox.fzer0x.snakeloader.SettingsManager
import ox.fzer0x.snakeloader.FridaManager
import ox.fzer0x.snakeloader.service.ModelDownloadService
import ox.fzer0x.snakeloader.ui.components.HelpInfoButton
import ox.fzer0x.snakeloader.ui.components.HelpTopic
import ox.fzer0x.snakeloader.ui.components.ReShiftCard
import ox.fzer0x.snakeloader.ui.components.ReShiftHelpTopics
import ox.fzer0x.snakeloader.ui.components.ReShiftTopAppBar
import ox.fzer0x.snakeloader.ui.components.ReShiftButtonShape
import ox.fzer0x.snakeloader.ui.components.ReShiftChipShape
import ox.fzer0x.snakeloader.ui.components.ReShiftDialogShape
import ox.fzer0x.snakeloader.ui.components.FridaBinaryManagerCard
import ox.fzer0x.snakeloader.ui.components.StatusRow
import ox.fzer0x.snakeloader.ui.components.StatusBadge
import ox.fzer0x.snakeloader.ui.components.SectionHeader
import ox.fzer0x.snakeloader.ui.theme.SuccessGreen
import ox.fzer0x.snakeloader.ui.theme.WarningOrange
import ox.fzer0x.snakeloader.ui.viewmodels.SettingsViewModel
import ox.fzer0x.snakeloader.utils.StealthUtils

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(viewModel: SettingsViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settingsManager = viewModel.fridaManager.settings
    val fridaManager = viewModel.fridaManager

    var isOverlayEnabled by remember { mutableStateOf(viewModel.fridaManager.settings.isOverlayEnabled) }
    var isLogcatOverlayEnabled by remember { mutableStateOf(settingsManager.isLogcatOverlayEnabled) }
    var isFridaOverlayEnabled by remember { mutableStateOf(settingsManager.isFridaOverlayEnabled) }
    var isTrainerOverlayEnabled by remember { mutableStateOf(settingsManager.isTrainerOverlayEnabled) }
    var overlayTextSize by remember { mutableStateOf(settingsManager.overlayTextSize) }
    var overlayOpacity by remember { mutableStateOf(settingsManager.overlayOpacity) }
    var selectedOverlayColor by remember { mutableStateOf(settingsManager.overlayColor) }

    var isStealthModeEnabled by remember { mutableStateOf(settingsManager.isStealthModeEnabled) }
    var isAppMasked by remember {
        mutableStateOf(context.packageManager.getComponentEnabledSetting(
            ComponentName(context, "ox.fzer0x.snakeloader.LauncherMasked")
        ) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
    }

    var isSelinuxPermissive by remember { mutableStateOf(false) }
    var isPtraceScopeDisabled by remember { mutableStateOf(false) }
    var isYamaSupported by remember { mutableStateOf(true) }

    var showStealthWarning by remember { mutableStateOf(false) }
    var showHideIconWarning by remember { mutableStateOf(false) }
    var showInstallationDialog by remember { mutableStateOf(false) }
    var selectedSettingsTab by remember { mutableIntStateOf(0) }
    val isBeginnerMode by settingsManager.beginnerModeFlow.collectAsState()

    fun refreshSystemStatus() {
        scope.launch(Dispatchers.IO) {
            val status = fridaManager.getFridaStatus()
            val yamaSupported = fridaManager.isYamaSupported()

            withContext(Dispatchers.Main) {
                isSelinuxPermissive = status["selinux_permissive"] as? Boolean ?: false
                isPtraceScopeDisabled = status["ptrace_scope_disabled"] as? Boolean ?: false
                isYamaSupported = yamaSupported
                isStealthModeEnabled = status["stealth_enabled"] as? Boolean ?: false
            }

            viewModel.refreshModuleStatus(context)
        }
    }

    LaunchedEffect(viewModel.isInstalling) {
        if (viewModel.isInstalling) {
            showInstallationDialog = true
        }
    }

    LaunchedEffect(Unit) {
        refreshSystemStatus()
    }

    fun updateOverlayService() {
        if (isOverlayEnabled || isLogcatOverlayEnabled || isFridaOverlayEnabled || isTrainerOverlayEnabled) {
            if (Settings.canDrawOverlays(context)) {
                context.startForegroundService(Intent(context, OverlayService::class.java))
            }
        } else {
            context.stopService(Intent(context, OverlayService::class.java))
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            ReShiftTopAppBar(
                title = "Settings",
                onBack = onBack,
                actions = {
                    IconButton(onClick = { refreshSystemStatus() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                    }
                }
            )
        }
    ) { padding ->
        LaunchedEffect(isBeginnerMode) {
            if (isBeginnerMode && selectedSettingsTab > 1) {
                selectedSettingsTab = 0
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (isBeginnerMode) {
                PrimaryTabRow(
                    selectedTabIndex = selectedSettingsTab.coerceAtMost(1),
                    divider = {}
                ) {
                    listOf("General", "AI Assistant").forEachIndexed { idx, label ->
                        Tab(
                            selected = selectedSettingsTab == idx,
                            onClick = { selectedSettingsTab = idx },
                            text = { Text(label, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                        )
                    }
                }
            } else {
                PrimaryScrollableTabRow(
                    selectedTabIndex = selectedSettingsTab,
                    edgePadding = 12.dp,
                    divider = {}
                ) {
                    listOf("General", "AI & Models", "Frida & System", "Overlay & Stealth").forEachIndexed { idx, label ->
                        Tab(
                            selected = selectedSettingsTab == idx,
                            onClick = { selectedSettingsTab = idx },
                            text = { Text(label, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                        )
                    }
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (selectedSettingsTab == 0) {
                    item {
                        SectionHeader("Experience Mode")
                        ReShiftCard {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                SettingSwitchRow(
                                    title = "Beginner Mode",
                                    description = if (isBeginnerMode) {
                                        "Guided workflows, task cards, quick search presets & helpful tips"
                                    } else {
                                        "Expert Mode active: compact power-user layout & direct controls"
                                    },
                                    checked = isBeginnerMode,
                                    onCheckedChange = { settingsManager.isBeginnerMode = it }
                                )

                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f)
                                )

                                OutlinedButton(
                                    onClick = {
                                        settingsManager.isOnboardingCompleted = false
                                        onBack()
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = ReShiftButtonShape
                                ) {
                                    Icon(Icons.Default.AutoAwesome, null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Re-open Guided Setup Assistant", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }

                if (selectedSettingsTab == 3) {
                    item {
                        SectionHeader("UI & Experience")
                ReShiftCard {
                    Column(modifier = Modifier.padding(16.dp)) {
                        SettingSwitchRow(
                            title = "Script Log Overlay",
                            checked = isOverlayEnabled,
                            onCheckedChange = { enabled ->
                                if (enabled && !Settings.canDrawOverlays(context)) {
                                    val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                                    context.startActivity(intent)
                                } else {
                                    isOverlayEnabled = enabled
                                    settingsManager.isOverlayEnabled = enabled
                                    updateOverlayService()
                                }
                            }
                        )
                        SettingSwitchRow(
                            title = "Logcat Overlay",
                            checked = isLogcatOverlayEnabled,
                            onCheckedChange = { enabled ->
                                if (enabled && !Settings.canDrawOverlays(context)) {
                                    val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                                    context.startActivity(intent)
                                } else {
                                    isLogcatOverlayEnabled = enabled
                                    settingsManager.isLogcatOverlayEnabled = enabled
                                    updateOverlayService()
                                }
                            }
                        )
                        SettingSwitchRow(
                            title = "Frida CLI Overlay",
                            checked = isFridaOverlayEnabled,
                            onCheckedChange = { enabled ->
                                if (enabled && !Settings.canDrawOverlays(context)) {
                                    val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                                    context.startActivity(intent)
                                } else {
                                    isFridaOverlayEnabled = enabled
                                    settingsManager.isFridaOverlayEnabled = enabled
                                    updateOverlayService()
                                }
                            }
                        )
                        SettingSwitchRow(
                            title = "Trainer Overlay",
                            checked = isTrainerOverlayEnabled,
                            onCheckedChange = { enabled ->
                                if (enabled && !Settings.canDrawOverlays(context)) {
                                    val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                                    context.startActivity(intent)
                                } else {
                                    isTrainerOverlayEnabled = enabled
                                    settingsManager.isTrainerOverlayEnabled = enabled
                                    updateOverlayService()
                                }
                            }
                        )

                        if ((isOverlayEnabled || isLogcatOverlayEnabled || isFridaOverlayEnabled || isTrainerOverlayEnabled) && !Settings.canDrawOverlays(context)) {
                            Text(
                                "Permission required for overlays.",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                        }

                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 12.dp),
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f)
                        )

                        Text("Text Size: ${overlayTextSize.toInt()} sp", style = MaterialTheme.typography.labelMedium)
                        Slider(
                            value = overlayTextSize,
                            onValueChange = {
                                overlayTextSize = it
                                settingsManager.overlayTextSize = it
                                if (Settings.canDrawOverlays(context)) updateOverlayService()
                            },
                            valueRange = 8f..24f,
                            steps = 16
                        )

                        Text("Opacity: ${(overlayOpacity * 100).toInt()}%", style = MaterialTheme.typography.labelMedium)
                        Slider(
                            value = overlayOpacity,
                            onValueChange = {
                                overlayOpacity = it
                                settingsManager.overlayOpacity = it
                                if (Settings.canDrawOverlays(context)) updateOverlayService()
                            },
                            valueRange = 0.1f..1f
                        )

                        Spacer(Modifier.height(10.dp))
                        Text("On-Device Rendering Color", style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.height(8.dp))
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            contentPadding = PaddingValues(vertical = 4.dp)
                        ) {
                            items(SettingsManager.OVERLAY_COLOR_PRESETS) { (colorLong, colorName) ->
                                val color = Color(colorLong)
                                val isSelected = selectedOverlayColor == colorLong
                                Surface(
                                    onClick = {
                                        selectedOverlayColor = colorLong
                                        settingsManager.overlayColor = colorLong
                                        if (Settings.canDrawOverlays(context)) updateOverlayService()
                                    },
                                    shape = CircleShape,
                                    color = color,
                                    border = if (isSelected) BorderStroke(2.5.dp, MaterialTheme.colorScheme.onSurface) else BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    if (isSelected) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = colorName,
                                                tint = if (colorLong == 0xFFFFFFFFL) Color.Black else Color.White,
                                                modifier = Modifier.size(18.dp)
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

            if (selectedSettingsTab == 2) {
            item {
                SectionHeader("System Tweaks")
                ReShiftCard {
                    Column(modifier = Modifier.padding(16.dp)) {
                        SettingSwitchRow(
                            title = "SELinux Permissive",
                            description = "Bypass SELinux security policies",
                            checked = isSelinuxPermissive,
                            helpTopic = ReShiftHelpTopics.SelinuxPermissive,
                            onCheckedChange = {
                                fridaManager.setSelinuxPermissive(it)
                                refreshSystemStatus()
                            }
                        )
                        SettingSwitchRow(
                            title = "Disable Ptrace Scope",
                            description = "Allow inter-process debugging",
                            checked = isPtraceScopeDisabled,
                            enabled = isYamaSupported,
                            helpTopic = ReShiftHelpTopics.PtraceScope,
                            onCheckedChange = {
                                scope.launch {
                                    if (it) fridaManager.disablePtraceScope() else fridaManager.enablePtraceScope()
                                    refreshSystemStatus()
                                }
                            }
                        )
                        if (!isYamaSupported) {
                            Text("Ptrace not supported by kernel", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                        }
                    }
                }
            }
            }

            if (selectedSettingsTab == 3) {
            item {
                SectionHeader("Anti-Detection")
                ReShiftCard {
                    Column(modifier = Modifier.padding(16.dp)) {
                        SettingSwitchRow(
                            title = "Global Stealth Mode",
                            description = "Randomize Frida paths & ports",
                            checked = isStealthModeEnabled,
                            helpTopic = ReShiftHelpTopics.StealthMode,
                            onCheckedChange = { if (it) showStealthWarning = true else {
                                isStealthModeEnabled = false
                                settingsManager.isStealthModeEnabled = false
                                fridaManager.updateStealthConfig()
                            }}
                        )
                        SettingSwitchRow(
                            title = "Mask App Icon",
                            description = "Show as 'System Storage'",
                            checked = isAppMasked,
                            onCheckedChange = {
                                isAppMasked = it
                                StealthUtils.setAppMasked(context, it)
                            }
                        )

                        Spacer(Modifier.height(12.dp))

                        Button(
                            onClick = { showHideIconWarning = true },
                            modifier = Modifier.fillMaxWidth(),
                            shape = ReShiftButtonShape,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer)
                        ) {
                            Icon(Icons.Default.VisibilityOff, null)
                            Spacer(Modifier.width(8.dp))
                            Text("Hide from Launcher", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
            }

            if (selectedSettingsTab == 1) {
            item {
                val totalRamGb = remember(context) {
                    runCatching {
                        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                        val mi = ActivityManager.MemoryInfo()
                        am.getMemoryInfo(mi)
                        (mi.totalMem / (1024.0 * 1024.0 * 1024.0))
                    }.getOrDefault(0.0)
                }
                val ramRecommendation = remember(totalRamGb) {
                    when {
                        totalRamGb >= 10.5 -> "Your device has ~${"%.1f".format(totalRamGb)} GB RAM — 3B or 7B local models run well."
                        totalRamGb >= 6.5 -> "Your device has ~${"%.1f".format(totalRamGb)} GB RAM — 1.5B or 3B local models are recommended."
                        totalRamGb > 0.0 -> "Your device has ~${"%.1f".format(totalRamGb)} GB RAM — use 1.5B local model or Gemini Cloud."
                        else -> "Gemini Cloud is fastest; On-Device 1.5B works offline on most phones."
                    }
                }

                SectionHeader("AI Engine & LLM Configuration")
                ReShiftCard {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            "Select your preferred AI engine for Frida script generation and auto-correction.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        Surface(
                            color = SuccessGreen.copy(alpha = 0.12f),
                            shape = ReShiftChipShape,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Default.Memory, null, tint = SuccessGreen, modifier = Modifier.size(16.dp))
                                Text(
                                    text = ramRecommendation,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))

                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChip(
                                selected = viewModel.aiProvider == "GEMINI",
                                onClick = { viewModel.updateAiProvider("GEMINI") },
                                label = { Text("Gemini Cloud", maxLines = 1) },
                                shape = ReShiftChipShape,
                                leadingIcon = { Icon(Icons.Default.Cloud, null, modifier = Modifier.size(16.dp)) }
                            )
                            FilterChip(
                                selected = viewModel.aiProvider == "OLLAMA",
                                onClick = { viewModel.updateAiProvider("OLLAMA") },
                                label = { Text("Ollama (127.0.0.1 / PC)", maxLines = 1) },
                                shape = ReShiftChipShape,
                                leadingIcon = { Icon(Icons.Default.Dns, null, modifier = Modifier.size(16.dp)) }
                            )
                            FilterChip(
                                selected = viewModel.aiProvider == "ON_DEVICE_GGUF",
                                onClick = { viewModel.updateAiProvider("ON_DEVICE_GGUF") },
                                label = { Text("On-Device GGUF (Mobile)", maxLines = 1) },
                                shape = ReShiftChipShape,
                                leadingIcon = { Icon(Icons.Default.Smartphone, null, modifier = Modifier.size(16.dp)) }
                            )
                        }

                        Spacer(Modifier.height(16.dp))

                        if (viewModel.aiProvider == "GEMINI") {
                            var apiKeyInput by remember { mutableStateOf(viewModel.geminiApiKey) }
                            var apiKeyVisible by remember { mutableStateOf(false) }

                            OutlinedTextField(
                                value = apiKeyInput,
                                onValueChange = {
                                    apiKeyInput = it
                                    viewModel.updateGeminiApiKey(it)
                                },
                                label = { Text("Gemini API Key") },
                                modifier = Modifier.fillMaxWidth(),
                                shape = ReShiftButtonShape,
                                singleLine = true,
                                visualTransformation = if (apiKeyVisible) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    IconButton(onClick = { apiKeyVisible = !apiKeyVisible }) {
                                        Icon(if (apiKeyVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility, contentDescription = null)
                                    }
                                }
                            )

                            Spacer(Modifier.height(12.dp))

                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                SettingsManager.SUPPORTED_GEMINI_MODELS.forEach { (modelId, modelLabel) ->
                                    FilterChip(
                                        selected = viewModel.geminiModel == modelId,
                                        onClick = { viewModel.updateGeminiModel(modelId) },
                                        label = { Text(modelLabel, maxLines = 1) },
                                        shape = ReShiftChipShape,
                                        leadingIcon = {
                                            val icon = if (modelId.contains("lite")) Icons.Default.Bolt else Icons.Default.AutoAwesome
                                            Icon(icon, null, modifier = Modifier.size(16.dp))
                                        }
                                    )
                                }
                            }
                        } else if (viewModel.aiProvider == "ON_DEVICE_GGUF") {
                            val downloadState by ModelDownloadService.downloadState.collectAsState()
                            var ggufRefreshTick by remember { mutableIntStateOf(0) }
                            val localGgufFiles = remember(ggufRefreshTick, downloadState.lastCompletedFile, downloadState.isDownloading) {
                                viewModel.getDownloadedGgufModels(context)
                            }

                            Text(
                                text = "On-Device GGUF LLM Models (Local Inference):",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(Modifier.height(6.dp))

                            data class PresetGgufModel(
                                val name: String,
                                val sizeText: String,
                                val ramText: String,
                                val url: String,
                                val filename: String,
                                val minValidBytes: Long,
                                val isUncensored: Boolean = false
                            )

                            val availablePresets = listOf(
                                PresetGgufModel(
                                    name = "Qwen 2.5 Coder 1.5B Instruct",
                                    sizeText = "~1.1 GB",
                                    ramText = "RAM: 4-6 GB Phone (Min. 1.2 GB Free)",
                                    url = "https://huggingface.co/Qwen/Qwen2.5-Coder-1.5B-Instruct-GGUF/resolve/main/qwen2.5-coder-1.5b-instruct-q4_k_m.gguf",
                                    filename = "qwen2.5-coder-1.5b-instruct-q4_k_m.gguf",
                                    minValidBytes = 850L * 1024 * 1024
                                ),
                                PresetGgufModel(
                                    name = "Qwen 2.5 Coder 1.5B Instruct (Abliterated)",
                                    sizeText = "~1.1 GB",
                                    ramText = "RAM: 4-6 GB Phone (Min. 1.2 GB Free)",
                                    url = "https://huggingface.co/bartowski/Qwen2.5-Coder-1.5B-Instruct-abliterated-GGUF/resolve/main/Qwen2.5-Coder-1.5B-Instruct-abliterated-Q4_K_M.gguf",
                                    filename = "qwen2.5-coder-1.5b-instruct-abliterated-q4_k_m.gguf",
                                    minValidBytes = 900L * 1024 * 1024,
                                    isUncensored = true
                                ),
                                PresetGgufModel(
                                    name = "Qwen 2.5 Coder 3B Instruct (Abliterated)",
                                    sizeText = "~1.9 GB",
                                    ramText = "RAM: 8 GB Phone (Min. 2.5 GB Free)",
                                    url = "https://huggingface.co/bartowski/Qwen2.5-Coder-3B-Instruct-abliterated-GGUF/resolve/main/Qwen2.5-Coder-3B-Instruct-abliterated-Q4_K_M.gguf",
                                    filename = "qwen2.5-coder-3b-instruct-abliterated-q4_k_m.gguf",
                                    minValidBytes = 1500L * 1024 * 1024,
                                    isUncensored = true
                                ),
                                PresetGgufModel(
                                    name = "Dolphin 3.0 Qwen 2.5 3B (Uncensored)",
                                    sizeText = "~1.9 GB",
                                    ramText = "RAM: 8 GB Phone (Min. 2.5 GB Free)",
                                    url = "https://huggingface.co/bartowski/Dolphin3.0-Qwen2.5-3b-GGUF/resolve/main/Dolphin3.0-Qwen2.5-3b-Q4_K_M.gguf",
                                    filename = "dolphin3.0-qwen2.5-3b-q4_k_m.gguf",
                                    minValidBytes = 1500L * 1024 * 1024,
                                    isUncensored = true
                                ),
                                PresetGgufModel(
                                    name = "Qwen 3 4B (Abliterated)",
                                    sizeText = "~2.5 GB",
                                    ramText = "RAM: 8-12 GB Phone (Min. 3.2 GB Free)",
                                    url = "https://huggingface.co/bartowski/mlabonne_Qwen3-4B-abliterated-GGUF/resolve/main/mlabonne_Qwen3-4B-abliterated-Q4_K_M.gguf",
                                    filename = "qwen3-4b-abliterated-q4_k_m.gguf",
                                    minValidBytes = 2000L * 1024 * 1024,
                                    isUncensored = true
                                ),
                                PresetGgufModel(
                                    name = "Qwen 2.5 Coder 7B Instruct (Abliterated)",
                                    sizeText = "~4.6 GB",
                                    ramText = "RAM: 12-16 GB Flagship (Min. 5.5 GB Free)",
                                    url = "https://huggingface.co/bartowski/Qwen2.5-Coder-7B-Instruct-abliterated-GGUF/resolve/main/Qwen2.5-Coder-7B-Instruct-abliterated-Q4_K_M.gguf",
                                    filename = "qwen2.5-coder-7b-instruct-abliterated-q4_k_m.gguf",
                                    minValidBytes = 3800L * 1024 * 1024,
                                    isUncensored = true
                                ),
                                PresetGgufModel(
                                    name = "Dolphin 3.0 Llama 3.1 8B (Uncensored)",
                                    sizeText = "~4.9 GB",
                                    ramText = "RAM: 12-16 GB Flagship (Min. 6.0 GB Free)",
                                    url = "https://huggingface.co/bartowski/Dolphin3.0-Llama3.1-8B-GGUF/resolve/main/Dolphin3.0-Llama3.1-8B-Q4_K_M.gguf",
                                    filename = "dolphin3.0-llama3.1-8b-q4_k_m.gguf",
                                    minValidBytes = 4000L * 1024 * 1024,
                                    isUncensored = true
                                )
                            )

                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                availablePresets.forEach { preset ->
                                    val downloadedFile = localGgufFiles.find { it.name.equals(preset.filename, ignoreCase = true) }
                                    val partFile = java.io.File(java.io.File(context.filesDir, "models"), "${preset.filename}.part")
                                    val isCurrentlyDownloading = downloadState.isDownloading &&
                                        downloadState.activeFileName.equals(preset.filename, ignoreCase = true)
                                    val isCompleteGguf = downloadedFile != null &&
                                        downloadedFile.length() >= preset.minValidBytes &&
                                        ox.fzer0x.snakeloader.ai.OnDeviceLlmEngine.isValidGgufHeader(downloadedFile)
                                    val isIncompleteFile = !isCurrentlyDownloading &&
                                        ((downloadedFile != null && !isCompleteGguf) || (partFile.exists() && partFile.length() > 0L))
                                    val isDownloaded = isCompleteGguf
                                    val isActive = isDownloaded && viewModel.onDeviceModelPath == downloadedFile?.absolutePath

                                    Surface(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = ReShiftButtonShape,
                                        color = if (isActive) {
                                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                                        } else if (isDownloaded) {
                                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                                        } else {
                                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f)
                                        },
                                        border = if (isActive) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null
                                    ) {
                                        Column(modifier = Modifier.padding(12.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(preset.name, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                                    Text("${preset.sizeText} | ${preset.ramText}", fontSize = 9.sp, color = MaterialTheme.colorScheme.outline)
                                                }

                                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                                    if (preset.isUncensored) {
                                                        Surface(
                                                            color = MaterialTheme.colorScheme.errorContainer,
                                                            shape = RoundedCornerShape(4.dp)
                                                        ) {
                                                            Text(
                                                                "UNCENSORED",
                                                                fontSize = 8.sp,
                                                                fontWeight = FontWeight.Bold,
                                                                color = MaterialTheme.colorScheme.error,
                                                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                                                            )
                                                        }
                                                    }

                                                    if (isActive) {
                                                        Surface(
                                                            color = MaterialTheme.colorScheme.primary,
                                                            shape = RoundedCornerShape(4.dp)
                                                        ) {
                                                            Text(
                                                                "ACTIVE",
                                                                fontSize = 8.sp,
                                                                fontWeight = FontWeight.Bold,
                                                                color = MaterialTheme.colorScheme.onPrimary,
                                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                                            )
                                                        }
                                                    } else if (isDownloaded) {
                                                        Surface(
                                                            color = SuccessGreen,
                                                            shape = RoundedCornerShape(4.dp)
                                                        ) {
                                                            Text(
                                                                "READY",
                                                                fontSize = 8.sp,
                                                                fontWeight = FontWeight.Bold,
                                                                color = Color.White,
                                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                                            )
                                                        }
                                                    }
                                                }
                                            }

                                            Spacer(Modifier.height(8.dp))

                                            if (isCurrentlyDownloading) {
                                                val dlMb = downloadState.downloadedBytes / (1024 * 1024)
                                                val totMb = downloadState.totalBytes / (1024 * 1024)
                                                val progress = if (downloadState.totalBytes > 0L) {
                                                    (downloadState.downloadedBytes.toFloat() / downloadState.totalBytes.toFloat()).coerceIn(0f, 1f)
                                                } else null
                                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                    Text(
                                                        text = if (totMb > 0L) "Downloading... $dlMb / $totMb MB" else "Downloading... $dlMb MB",
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = MaterialTheme.colorScheme.primary
                                                    )
                                                    if (progress != null) {
                                                        LinearProgressIndicator(
                                                            progress = { progress },
                                                            modifier = Modifier.fillMaxWidth().height(5.dp)
                                                        )
                                                    } else {
                                                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(5.dp))
                                                    }
                                                }
                                            } else if (isDownloaded) {
                                                val sizeMb = (downloadedFile?.length() ?: 0L) / (1024 * 1024)
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(
                                                        text = "On Device: $sizeMb MB (${downloadedFile?.name})",
                                                        fontSize = 9.sp,
                                                        color = MaterialTheme.colorScheme.secondary,
                                                        modifier = Modifier.weight(1f)
                                                    )

                                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                                        IconButton(
                                                            onClick = {
                                                                downloadedFile?.delete()
                                                                if (isActive) viewModel.updateOnDeviceModelPath("")
                                                                ggufRefreshTick++
                                                            },
                                                            modifier = Modifier.size(32.dp)
                                                        ) {
                                                            Icon(Icons.Default.Delete, contentDescription = "Delete Model", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                                                        }
                                                        Button(
                                                            onClick = {
                                                                downloadedFile?.absolutePath?.let { viewModel.updateOnDeviceModelPath(it) }
                                                            },
                                                            enabled = !isActive,
                                                            shape = ReShiftChipShape,
                                                            modifier = Modifier.height(32.dp)
                                                        ) {
                                                            Icon(if (isActive) Icons.Default.Check else Icons.Default.PlayArrow, null, modifier = Modifier.size(12.dp))
                                                            Spacer(Modifier.width(4.dp))
                                                            Text(if (isActive) "Active" else "Set Active", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                                        }
                                                    }
                                                }
                                            } else {
                                                if (isIncompleteFile) {
                                                    val partialMb = ((if (partFile.exists()) partFile.length() else downloadedFile?.length() ?: 0L)) / (1024 * 1024)
                                                    Text(
                                                        text = "Unvollständiger Download erkannt ($partialMb MB) — nicht installiert.",
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = MaterialTheme.colorScheme.error
                                                    )
                                                    Spacer(Modifier.height(4.dp))
                                                }
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    if (isIncompleteFile) {
                                                        OutlinedButton(
                                                            onClick = {
                                                                downloadedFile?.delete()
                                                                if (partFile.exists()) partFile.delete()
                                                                if (viewModel.onDeviceModelPath == downloadedFile?.absolutePath) {
                                                                    viewModel.updateOnDeviceModelPath("")
                                                                }
                                                                ggufRefreshTick++
                                                            },
                                                            shape = ReShiftChipShape,
                                                            modifier = Modifier.height(34.dp)
                                                        ) {
                                                            Icon(Icons.Default.Delete, null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.error)
                                                        }
                                                    }
                                                    Button(
                                                        onClick = {
                                                            if (downloadedFile != null && !isCompleteGguf) {
                                                                downloadedFile.delete()
                                                                ggufRefreshTick++
                                                            }
                                                            val intent = Intent(context, ModelDownloadService::class.java).apply {
                                                                action = ModelDownloadService.ACTION_DOWNLOAD_GGUF
                                                                putExtra(ModelDownloadService.EXTRA_DOWNLOAD_URL, preset.url)
                                                                putExtra(ModelDownloadService.EXTRA_FILENAME, preset.filename)
                                                            }
                                                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                                                context.startForegroundService(intent)
                                                            } else {
                                                                context.startService(intent)
                                                            }
                                                        },
                                                        modifier = Modifier.weight(1f).height(34.dp),
                                                        shape = ReShiftChipShape
                                                    ) {
                                                        Icon(Icons.Default.Download, null, modifier = Modifier.size(14.dp))
                                                        Spacer(Modifier.width(4.dp))
                                                        Text(
                                                            text = if (partFile.exists() && partFile.length() > 0L) {
                                                                "Fortsetzen (${preset.sizeText})"
                                                            } else if (isIncompleteFile) {
                                                                "Neu laden (${preset.sizeText})"
                                                            } else {
                                                                "Download (${preset.sizeText})"
                                                            },
                                                            fontSize = 11.sp,
                                                            fontWeight = FontWeight.Bold
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            // Custom / manually added GGUF files check
                            val customFiles = localGgufFiles.filter { local ->
                                availablePresets.none { preset -> preset.filename.equals(local.name, ignoreCase = true) }
                            }

                            if (customFiles.isNotEmpty()) {
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    text = "Manually Added GGUF Files:",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(Modifier.height(4.dp))
                                customFiles.forEach { customFile ->
                                    val isCustomActive = viewModel.onDeviceModelPath == customFile.absolutePath
                                    Surface(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = ReShiftChipShape,
                                        color = if (isCustomActive) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                        onClick = { viewModel.updateOnDeviceModelPath(customFile.absolutePath) }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column {
                                                Text(customFile.name, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                                                Text("${customFile.length() / (1024 * 1024)} MB | Manual GGUF File", fontSize = 9.sp, color = MaterialTheme.colorScheme.outline)
                                            }
                                            if (isCustomActive) {
                                                Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                                            }
                                        }
                                    }
                                }
                            }

                            // BACKUP & RESTORE GGUF MODELS CARD
                            Spacer(Modifier.height(12.dp))
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = ReShiftButtonShape,
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            ) {
                                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.Backup, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Qwen GGUF Backup & Restore (/Downloads)", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                    }
                                    Text(
                                        text = "Backup your downloaded Qwen GGUF models to /Download/ReShift_LLM_Models or restore them back into the app.",
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        OutlinedButton(
                                            onClick = {
                                                viewModel.backupGgufModelsToDownloads(context) { msg ->
                                                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                                }
                                            },
                                            modifier = Modifier.weight(1f).height(36.dp),
                                            shape = ReShiftChipShape
                                        ) {
                                            Icon(Icons.Default.Upload, null, modifier = Modifier.size(14.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("Backup", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                        }

                                        Button(
                                            onClick = {
                                                viewModel.restoreGgufModelsFromDownloads(context) { msg ->
                                                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                                }
                                            },
                                            modifier = Modifier.weight(1f).height(36.dp),
                                            shape = ReShiftChipShape
                                        ) {
                                            Icon(Icons.Default.Download, null, modifier = Modifier.size(14.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("Restore", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        } else {
                            var urlInput by remember { mutableStateOf(viewModel.ollamaBaseUrl) }
                            var modelInput by remember { mutableStateOf(viewModel.ollamaModel) }

                            OutlinedTextField(
                                value = urlInput,
                                onValueChange = {
                                    urlInput = it
                                    viewModel.updateOllamaBaseUrl(it)
                                },
                                label = { Text("Ollama Server URL") },
                                placeholder = { Text("e.g. http://127.0.0.1:11434 or http://192.168.1.X:11434") },
                                modifier = Modifier.fillMaxWidth(),
                                shape = ReShiftButtonShape,
                                singleLine = true
                            )

                            Spacer(Modifier.height(10.dp))

                            OutlinedTextField(
                                value = modelInput,
                                onValueChange = {
                                    modelInput = it
                                    viewModel.updateOllamaModel(it)
                                },
                                label = { Text("Uncensored Model Name") },
                                modifier = Modifier.fillMaxWidth(),
                                shape = ReShiftButtonShape,
                                singleLine = true
                            )

                            Spacer(Modifier.height(12.dp))

                            Button(
                                onClick = {
                                    val intent = Intent(context, ModelDownloadService::class.java).apply {
                                        action = ModelDownloadService.ACTION_PULL_MODEL
                                        putExtra(ModelDownloadService.EXTRA_BASE_URL, urlInput)
                                        putExtra(ModelDownloadService.EXTRA_MODEL_NAME, modelInput)
                                    }
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                        context.startForegroundService(intent)
                                    } else {
                                        context.startService(intent)
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                                shape = ReShiftButtonShape
                            ) {
                                Icon(Icons.Default.Dns, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Pull via Ollama Server", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }

                        Spacer(Modifier.height(8.dp))

                        SettingSwitchRow(
                            title = "Closed-Loop Auto-Correction",
                            description = "Automatically catch runtime errors & retry script generation",
                            checked = viewModel.aiAutoCorrectionEnabled,
                            onCheckedChange = { viewModel.updateAiAutoCorrectionEnabled(it) }
                        )
                    }
                }
            }
            }

            if (selectedSettingsTab == 2) {
            item {
                SectionHeader("Frida Binary Engine & Downloader")
                FridaBinaryManagerCard(fridaManager = fridaManager)
            }
            }

            if (selectedSettingsTab == 0) {
            item {
                SectionHeader("Core Module")
                ReShiftCard {
                    Column(modifier = Modifier.padding(16.dp)) {
                        StatusRow(
                            label = "Status",
                            value = if (viewModel.isModuleInstalled) "Installed" else "Missing",
                            color = if (viewModel.isModuleInstalled) SuccessGreen else MaterialTheme.colorScheme.error,
                            icon = Icons.Default.Extension
                        )
                        StatusRow(
                            label = "Version",
                            value = viewModel.moduleVersion,
                            color = MaterialTheme.colorScheme.secondary,
                            icon = Icons.Default.Info
                        )
                        StatusRow(
                            label = "Service",
                            value = if (viewModel.isModuleServiceRunning) "Running" else "Stopped",
                            color = if (viewModel.isModuleServiceRunning) SuccessGreen else WarningOrange,
                            icon = Icons.Default.PlayCircle
                        )

                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 12.dp),
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f)
                        )

                        Button(
                            onClick = { viewModel.installModule(context) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = ReShiftButtonShape
                        ) {
                            Icon(Icons.Default.SystemUpdate, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(if (viewModel.isModuleInstalled) "Update Module" else "Install Module", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            item {
                SectionHeader("App Update")
                ReShiftCard {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            "Check for ReShift app updates on GitHub.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(12.dp))
                        Button(
                            onClick = {
                                scope.launch {
                                    viewModel.updateManager.checkForUpdates(isManual = true)
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = ReShiftButtonShape,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer)
                        ) {
                            Icon(Icons.Default.Update, null)
                            Spacer(Modifier.width(8.dp))
                            Text("Check for Updates", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            if (isBeginnerMode) {
                item {
                    ReShiftCard {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                "Need SELinux, Ptrace, Overlays, Icon Masking, or Frida Binaries?",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            OutlinedButton(
                                onClick = { settingsManager.isBeginnerMode = false },
                                modifier = Modifier.fillMaxWidth(),
                                shape = ReShiftButtonShape
                            ) {
                                Icon(Icons.Default.Tune, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Switch to Expert Mode", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
            }
        }
        }
    }

    if (showInstallationDialog) {
        AlertDialog(
            onDismissRequest = { if (!viewModel.isInstalling) showInstallationDialog = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Terminal, null, modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(12.dp))
                    Text("Module Installation")
                }
            },
            text = {
                Column {
                    Surface(
                        modifier = Modifier.fillMaxWidth().height(400.dp),
                        color = Color(0xFF000000),
                        shape = ReShiftChipShape,
                        border = BorderStroke(1.dp, Color(0xFF333333))
                    ) {
                        val scrollState = rememberLazyListState()
                        val lines = viewModel.installationLog.split("\n")

                        LaunchedEffect(lines.size) {
                            if (lines.isNotEmpty()) {
                                scrollState.animateScrollToItem(lines.size - 1)
                            }
                        }

                        LazyColumn(
                            state = scrollState,
                            modifier = Modifier.padding(12.dp)
                        ) {
                            items(lines) { line ->
                                Text(
                                    text = line,
                                    color = Color(0xFF00FF00),
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    lineHeight = 13.sp
                                )
                            }
                        }
                    }

                    if (viewModel.isInstalling) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                            color = Color(0xFF00FF00),
                            trackColor = Color(0xFF003300)
                        )
                    }

                    if (viewModel.installSuccess && !viewModel.isInstalling) {
                        Surface(
                            color = SuccessGreen.copy(alpha = 0.12f),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 12.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.CheckCircle, null, tint = SuccessGreen, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        "Module installed successfully!",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        color = SuccessGreen
                                    )
                                }
                                Text(
                                    "A reboot is recommended to activate Zygisk hooks. Select a method:",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            android.widget.Toast.makeText(context, "Soft-rebooting Zygote...", android.widget.Toast.LENGTH_SHORT).show()
                                            viewModel.rebootSoft()
                                            showInstallationDialog = false
                                        },
                                        shape = ReShiftChipShape,
                                        modifier = Modifier.weight(1f).height(36.dp)
                                    ) {
                                        Icon(Icons.Default.FlashOn, null, modifier = Modifier.size(14.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Soft Reboot", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }

                                    Button(
                                        onClick = {
                                            android.widget.Toast.makeText(context, "Rebooting system...", android.widget.Toast.LENGTH_SHORT).show()
                                            viewModel.rebootDevice(soft = false)
                                            showInstallationDialog = false
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                                        shape = ReShiftChipShape,
                                        modifier = Modifier.weight(1f).height(36.dp)
                                    ) {
                                        Icon(Icons.Default.RestartAlt, null, modifier = Modifier.size(14.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Full Reboot", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = { showInstallationDialog = false },
                        enabled = !viewModel.isInstalling,
                        shape = ReShiftButtonShape
                    ) {
                        Text(if (viewModel.installSuccess) "Reboot Later" else "Done", fontWeight = FontWeight.Bold)
                    }
                }
            },
            shape = ReShiftDialogShape
        )
    }

    if (showStealthWarning) {
        AlertDialog(
            onDismissRequest = { showStealthWarning = false },
            icon = { Icon(Icons.Default.Warning, null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("Enable Stealth Mode?") },
            text = {
                Text("Randomizes Frida paths, ports and names to avoid detection.\n\n" +
                     "Note: Internal CLI and standard PC tools (frida -U) will not work without manual setup.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        isStealthModeEnabled = true
                        settingsManager.isStealthModeEnabled = true
                        fridaManager.updateStealthConfig()
                        showStealthWarning = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    shape = ReShiftButtonShape
                ) { Text("Enable", fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(
                    onClick = { showStealthWarning = false },
                    shape = ReShiftButtonShape
                ) { Text("Cancel") }
            },
            shape = ReShiftDialogShape
        )
    }

    if (showHideIconWarning) {
        AlertDialog(
            onDismissRequest = { showHideIconWarning = false },
            icon = { Icon(Icons.Default.VisibilityOff, null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("Hide ReShift from Launcher?") },
            text = {
                Text(
                    "This removes the ReShift icon from your home screen and app drawer.\n\n" +
                    "How to open ReShift again later:\n" +
                    "• Android Settings → Apps → ReShift → Open\n" +
                    "• Or via ADB / Root Shell:\n" +
                    "  am start -n ox.fzer0x.snakeloader/.MainActivity"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showHideIconWarning = false
                        StealthUtils.toggleAppIcon(context, true)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    shape = ReShiftButtonShape
                ) { Text("Hide Icon", fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(
                    onClick = { showHideIconWarning = false },
                    shape = ReShiftButtonShape
                ) { Text("Cancel") }
            },
            shape = ReShiftDialogShape
        )
    }
}

@Composable
fun SettingSwitchRow(
    title: String,
    description: String? = null,
    checked: Boolean,
    enabled: Boolean = true,
    helpTopic: HelpTopic? = null,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                if (helpTopic != null) {
                    Spacer(Modifier.width(4.dp))
                    HelpInfoButton(topic = helpTopic)
                }
            }
            if (description != null) {
                Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            modifier = Modifier.scale(0.85f)
        )
    }
}
