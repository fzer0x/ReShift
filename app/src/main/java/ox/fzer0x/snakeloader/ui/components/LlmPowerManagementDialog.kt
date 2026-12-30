package ox.fzer0x.snakeloader.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import ox.fzer0x.snakeloader.ai.AutoConfigRecommendation
import ox.fzer0x.snakeloader.ai.CpuAffinityMode
import ox.fzer0x.snakeloader.ai.DeviceHardwareProfile
import ox.fzer0x.snakeloader.ai.DeviceRamTier
import ox.fzer0x.snakeloader.ai.KvCacheQuantType
import ox.fzer0x.snakeloader.ai.LlmPowerConfig
import ox.fzer0x.snakeloader.ai.LlmPowerProfile
import ox.fzer0x.snakeloader.ai.ThermalGuardPolicy
import ox.fzer0x.snakeloader.ui.theme.SuccessGreen
import kotlin.math.roundToInt

private enum class PowerMenuTab(val label: String, val icon: ImageVector) {
    CPU("CPU", Icons.Default.Memory),
    RAM("RAM & KV", Icons.Default.Storage),
    GPU("GPU", Icons.Default.ElectricBolt),
    THERMAL("Thermal", Icons.Default.Thermostat)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LlmPowerManagementDialog(
    currentConfig: LlmPowerConfig,
    useGbnfGrammar: Boolean,
    engineInfo: String,
    isModelLoadedInRam: Boolean,
    probeHardware: () -> DeviceHardwareProfile,
    getRecommendation: (LlmPowerProfile) -> AutoConfigRecommendation,
    onConfigChange: (LlmPowerConfig) -> Unit,
    onApplyProfile: (LlmPowerProfile) -> AutoConfigRecommendation,
    onToggleGbnf: (Boolean) -> Unit,
    onUnloadModel: () -> Boolean,
    onDismiss: () -> Unit
) {
    var hw by remember { mutableStateOf(probeHardware()) }
    var recommendation by remember { mutableStateOf(getRecommendation(LlmPowerProfile.AUTO_RECOMMENDED)) }
    var showRationale by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableStateOf(PowerMenuTab.CPU) }
    var statusBanner by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        while (true) {
            hw = probeHardware()
            delay(3000)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Scaffold(
            modifier = Modifier.systemBarsPadding(),
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Default.Tune,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "AI Engine Power Management",
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = "${hw.deviceModel} • ${hw.ramTier.label}",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = "Close Power Management")
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = {
                                val rec = onApplyProfile(LlmPowerProfile.AUTO_RECOMMENDED)
                                recommendation = rec
                                hw = rec.hardwareProfile
                                showRationale = true
                                statusBanner = "Auto-Config applied for ${hw.deviceModel}"
                            }
                        ) {
                            Icon(
                                Icons.Default.AutoFixHigh,
                                contentDescription = "Auto-Configure for Device",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                )
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Feedback banner
                AnimatedVisibility(visible = statusBanner != null) {
                    statusBanner?.let { msg ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = ReShiftButtonShape,
                            color = SuccessGreen.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, SuccessGreen.copy(alpha = 0.45f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.CheckCircle, null, tint = SuccessGreen, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(msg, fontSize = 11.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                                IconButton(onClick = { statusBanner = null }, modifier = Modifier.size(20.dp)) {
                                    Icon(Icons.Default.Close, null, modifier = Modifier.size(14.dp))
                                }
                            }
                        }
                    }
                }

                // 1. LIVE HARDWARE TELEMETRY DASHBOARD
                HardwareTelemetryCard(
                    hw = hw,
                    config = currentConfig,
                    engineInfo = engineInfo,
                    isModelLoadedInRam = isModelLoadedInRam
                )

                // 2. DEVICE-SPECIFIC AUTO-CONFIG ENGINE
                DeviceAutoConfigCard(
                    recommendation = recommendation,
                    showRationale = showRationale,
                    onToggleRationale = { showRationale = !showRationale },
                    onApplyAutoConfig = {
                        val rec = onApplyProfile(LlmPowerProfile.AUTO_RECOMMENDED)
                        recommendation = rec
                        hw = rec.hardwareProfile
                        showRationale = true
                        statusBanner = "Optimal hardware profile applied (${rec.config.decodeThreads}/${rec.config.prefillThreads}T, n_ctx=${rec.config.contextSize}, ${rec.config.kvCacheType.label})"
                    }
                )

                // 3. POWER PROFILES (DEVICE-SCALED)
                ElevatedCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = ReShiftCardShape
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Speed, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Power Profile", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            }
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                shape = ReShiftBadgeShape
                            ) {
                                Text(
                                    text = currentConfig.profile.displayName,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }

                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(
                                LlmPowerProfile.AUTO_RECOMMENDED,
                                LlmPowerProfile.ECO_BATTERY,
                                LlmPowerProfile.BALANCED,
                                LlmPowerProfile.PERFORMANCE,
                                LlmPowerProfile.ULTRA_MAX
                            ).forEach { profile ->
                                FilterChip(
                                    selected = currentConfig.profile == profile,
                                    onClick = {
                                        val rec = onApplyProfile(profile)
                                        recommendation = rec
                                        statusBanner = "${profile.displayName} calibrated for ${hw.deviceModel}"
                                    },
                                    label = { Text(profile.shortLabel, fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
                                    shape = ReShiftChipShape
                                )
                            }
                        }

                        Text(
                            text = currentConfig.profile.description,
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            lineHeight = 14.sp
                        )
                    }
                }

                // 4. CATEGORY TABS FOR GRANULAR TUNING
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    PowerMenuTab.entries.forEachIndexed { idx, tab ->
                        SegmentedButton(
                            selected = selectedTab == tab,
                            onClick = { selectedTab = tab },
                            shape = SegmentedButtonDefaults.itemShape(idx, PowerMenuTab.entries.size),
                            icon = {
                                Icon(tab.icon, contentDescription = null, modifier = Modifier.size(14.dp))
                            },
                            label = {
                                Text(tab.label, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        )
                    }
                }

                // 5. ACTIVE TAB PANEL
                when (selectedTab) {
                    PowerMenuTab.CPU -> CpuTuningCard(
                        hw = hw,
                        config = currentConfig,
                        onUpdate = { updated -> onConfigChange(updated.copy(profile = LlmPowerProfile.CUSTOM)) }
                    )

                    PowerMenuTab.RAM -> RamAndContextCard(
                        hw = hw,
                        config = currentConfig,
                        onUpdate = { updated -> onConfigChange(updated.copy(profile = LlmPowerProfile.CUSTOM)) }
                    )

                    PowerMenuTab.GPU -> GpuAndAccelerationCard(
                        hw = hw,
                        config = currentConfig,
                        useGbnfGrammar = useGbnfGrammar,
                        onUpdate = { updated -> onConfigChange(updated.copy(profile = LlmPowerProfile.CUSTOM)) },
                        onToggleGbnf = onToggleGbnf
                    )

                    PowerMenuTab.THERMAL -> ThermalAndBatteryCard(
                        hw = hw,
                        config = currentConfig,
                        isModelLoadedInRam = isModelLoadedInRam,
                        onUpdate = { updated -> onConfigChange(updated.copy(profile = LlmPowerProfile.CUSTOM)) },
                        onUnloadModel = {
                            val unloaded = onUnloadModel()
                            statusBanner = if (unloaded) {
                                "GGUF model unloaded from RAM."
                            } else {
                                "No idle GGUF session loaded in RAM."
                            }
                        }
                    )
                }

                // 6. BOTTOM ACTION BAR
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val unloaded = onUnloadModel()
                            statusBanner = if (unloaded) {
                                "Model unloaded from RAM — next run uses updated settings."
                            } else {
                                "Settings saved (no active model in RAM)."
                            }
                        },
                        modifier = Modifier.weight(1f),
                        shape = ReShiftButtonShape
                    ) {
                        Icon(Icons.Default.CleaningServices, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Free RAM", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }

                    Button(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                        shape = ReShiftButtonShape
                    ) {
                        Icon(Icons.Default.Check, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Done & Apply", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun HardwareTelemetryCard(
    hw: DeviceHardwareProfile,
    config: LlmPowerConfig,
    engineInfo: String,
    isModelLoadedInRam: Boolean
) {
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = ReShiftCardShape,
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        )
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.DeveloperBoard, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Live Hardware Telemetry", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
                Surface(
                    color = if (isModelLoadedInRam) SuccessGreen.copy(alpha = 0.2f) else MaterialTheme.colorScheme.surface,
                    shape = ReShiftBadgeShape
                ) {
                    Text(
                        text = if (isModelLoadedInRam) "MODEL WARM" else "IDLE",
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isModelLoadedInRam) SuccessGreen else MaterialTheme.colorScheme.outline,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            // SoC & CPU Topology
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TelemetryTile(
                    label = "SoC / CPU",
                    value = hw.socName.ifBlank { hw.primaryAbi },
                    sub = "${hw.topologySummary}${if (hw.maxCpuFreqMhz > 0) " • ${hw.maxCpuFreqMhz} MHz" else ""}",
                    modifier = Modifier.weight(1f)
                )
                TelemetryTile(
                    label = "Thermal & Battery",
                    value = "${hw.batteryLevelPct}%${if (hw.isCharging) " ⚡" else ""} • ${"%.1f".format(hw.batteryTempCelsius)}°C",
                    sub = hw.thermalStatusLabel,
                    valueColor = when {
                        hw.batteryTempCelsius >= 43f || hw.thermalStatusCode >= 3 -> MaterialTheme.colorScheme.error
                        hw.batteryTempCelsius >= 39f || hw.thermalStatusCode >= 2 -> Color(0xFFFFB300)
                        else -> SuccessGreen
                    },
                    modifier = Modifier.weight(1f)
                )
            }

            // RAM Meter
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "RAM: ${hw.availableRamMb} MB Free / ${hw.totalRamMb} MB Total",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "KV+Scratch ~${config.estimatedKvAndScratchMb()} MB",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.primary,
                        fontFamily = FontFamily.Monospace
                    )
                }
                LinearProgressIndicator(
                    progress = { hw.ramUsageFraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp),
                    color = when {
                        hw.availableRamMb < 1400L -> MaterialTheme.colorScheme.error
                        hw.availableRamMb < 2500L -> Color(0xFFFFB300)
                        else -> MaterialTheme.colorScheme.primary
                    },
                    trackColor = MaterialTheme.colorScheme.surface
                )
            }

            Text(
                text = "Engine: $engineInfo • SIMD: ${hw.simdSummary} • GPU: ${if (hw.nativeGpuOffloadSupported) hw.vulkanVersionLabel else "CPU-Only Build (${hw.vulkanVersionLabel} HW)"}",
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 14.sp
            )
        }
    }
}

@Composable
private fun TelemetryTile(
    label: String,
    value: String,
    sub: String,
    modifier: Modifier = Modifier,
    valueColor: Color = MaterialTheme.colorScheme.onSurface
) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.75f),
        shape = ReShiftIconBoxShape
    ) {
        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, fontSize = 9.sp, color = MaterialTheme.colorScheme.outline)
            Text(
                text = value,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = valueColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = sub,
                fontSize = 9.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun DeviceAutoConfigCard(
    recommendation: AutoConfigRecommendation,
    showRationale: Boolean,
    onToggleRationale: () -> Unit,
    onApplyAutoConfig: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = ReShiftCardShape,
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.AutoFixHigh, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Column {
                        Text("Device-Specific Auto-Config", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Text(
                            text = "Best Model Tier: ${recommendation.recommendedModelTier}",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                TextButton(onClick = onToggleRationale, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                    Text(if (showRationale) "Hide Details" else "Why?", fontSize = 11.sp)
                }
            }

            AnimatedVisibility(visible = showRationale) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    recommendation.rationale.forEach { line ->
                        Text(
                            text = "• $line",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            lineHeight = 14.sp
                        )
                    }
                    Text(
                        text = "Est. Total Footprint (w/ recommended model): ~${recommendation.estimatedTotalFootprintMb} MB",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            Button(
                onClick = onApplyAutoConfig,
                modifier = Modifier.fillMaxWidth(),
                shape = ReShiftButtonShape
            ) {
                Icon(Icons.Default.Bolt, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "Apply Recommended Auto-Config (${recommendation.config.decodeThreads}/${recommendation.config.prefillThreads}T • ${recommendation.config.contextSize} ctx • ${recommendation.config.kvCacheType.label})",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CpuTuningCard(
    hw: DeviceHardwareProfile,
    config: LlmPowerConfig,
    onUpdate: (LlmPowerConfig) -> Unit
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth(), shape = ReShiftCardShape) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("CPU Threading & Compute Batching", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)

            // Decode Threads
            LabeledSliderRow(
                title = "Decode Threads (Token Generation)",
                valueLabel = "${config.decodeThreads} / ${hw.totalCores}",
                subtitle = "Memory-bandwidth bound; 3–4 threads usually beats 8 threads on mobile LPDDR.",
                value = config.decodeThreads.toFloat(),
                range = 1f..hw.totalCores.coerceAtLeast(1).toFloat(),
                steps = (hw.totalCores - 2).coerceAtLeast(0),
                onValueChange = {
                    val v = it.roundToInt().coerceIn(1, hw.totalCores)
                    onUpdate(config.copy(decodeThreads = v, prefillThreads = config.prefillThreads.coerceAtLeast(v)))
                }
            )

            // Prefill Threads
            LabeledSliderRow(
                title = "Prefill Threads (Prompt Evaluation)",
                valueLabel = "${config.prefillThreads} / ${hw.totalCores}",
                subtitle = "Compute bound; using more cores speeds up large IL2CPP AST prompt ingestion.",
                value = config.prefillThreads.toFloat(),
                range = config.decodeThreads.toFloat()..hw.totalCores.coerceAtLeast(config.decodeThreads).toFloat(),
                steps = (hw.totalCores - config.decodeThreads - 1).coerceAtLeast(0),
                onValueChange = {
                    val v = it.roundToInt().coerceIn(config.decodeThreads, hw.totalCores)
                    onUpdate(config.copy(prefillThreads = v))
                }
            )

            HorizontalDivider(thickness = 0.5.dp)

            // CPU Strategy
            Text("CPU Cluster Strategy", fontSize = 11.sp, fontWeight = FontWeight.Bold)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                CpuAffinityMode.entries.forEach { mode ->
                    FilterChip(
                        selected = config.cpuAffinityMode == mode,
                        onClick = { onUpdate(config.copy(cpuAffinityMode = mode)) },
                        label = { Text(mode.label, fontSize = 10.sp) },
                        shape = ReShiftChipShape
                    )
                }
            }
            Text(config.cpuAffinityMode.description, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

            HorizontalDivider(thickness = 0.5.dp)

            // Batch Size
            Text("Prompt Batch Size (n_batch)", fontSize = 11.sp, fontWeight = FontWeight.Bold)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                LlmPowerConfig.BATCH_PRESETS.forEach { batch ->
                    FilterChip(
                        selected = config.batchSize == batch,
                        onClick = {
                            onUpdate(config.copy(batchSize = batch, ubatchSize = config.ubatchSize.coerceAtMost(batch)))
                        },
                        label = { Text("$batch", fontSize = 10.sp) },
                        shape = ReShiftChipShape
                    )
                }
            }

            // Max Output Tokens
            LabeledSliderRow(
                title = "Max Generated Output Tokens",
                valueLabel = "${config.maxOutputTokens} tok",
                subtitle = "Upper token limit per agent step (higher allows longer Frida scripts).",
                value = config.maxOutputTokens.toFloat(),
                range = 512f..4096f,
                steps = 13,
                onValueChange = {
                    val snapped = ((it / 256f).roundToInt() * 256).coerceIn(512, 4096)
                    onUpdate(config.copy(maxOutputTokens = snapped))
                }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RamAndContextCard(
    hw: DeviceHardwareProfile,
    config: LlmPowerConfig,
    onUpdate: (LlmPowerConfig) -> Unit
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth(), shape = ReShiftCardShape) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("RAM, Context Window & KV-Cache", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)

            // Context Window
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Context Window (n_ctx)", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Text(
                    text = "${config.contextSize} tokens (~${config.estimatedKvAndScratchMb()} MB KV)",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.primary,
                    fontFamily = FontFamily.Monospace
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                LlmPowerConfig.CONTEXT_PRESETS.forEach { ctx ->
                    val isRisky = hw.ramTier <= DeviceRamTier.MID_RANGE_6GB && ctx >= 8192
                    FilterChip(
                        selected = config.contextSize == ctx,
                        onClick = { onUpdate(config.copy(contextSize = ctx)) },
                        label = {
                            Text(
                                text = if (isRisky) "${ctx / 1024}K ⚠" else "${ctx / 1024}K",
                                fontSize = 10.sp
                            )
                        },
                        shape = ReShiftChipShape
                    )
                }
            }

            HorizontalDivider(thickness = 0.5.dp)

            // KV Cache Quantization
            Text("KV-Cache Precision", fontSize = 11.sp, fontWeight = FontWeight.Bold)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                KvCacheQuantType.entries.forEach { kv ->
                    FilterChip(
                        selected = config.kvCacheType == kv,
                        onClick = {
                            val flash = if (kv == KvCacheQuantType.Q4_0) true else config.flashAttention
                            onUpdate(config.copy(kvCacheType = kv, flashAttention = flash))
                        },
                        label = { Text(kv.label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
                        shape = ReShiftChipShape
                    )
                }
            }
            Text(config.kvCacheType.description, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

            HorizontalDivider(thickness = 0.5.dp)

            PowerSwitchRow(
                title = "Memory-Mapped Weights (mmap)",
                subtitle = "Fast load times & lower RSS via OS page cache (recommended ON).",
                checked = config.useMmap,
                onCheckedChange = { onUpdate(config.copy(useMmap = it)) }
            )

            PowerSwitchRow(
                title = "Lock Model in RAM (mlock)",
                subtitle = if (hw.ramTier < DeviceRamTier.HIGH_END_12GB) {
                    "Prevents paging, but may trigger Android LMKD kills on <= 8 GB devices."
                } else {
                    "Pins model weights in physical RAM for consistent decode latency."
                },
                checked = config.useMlock,
                onCheckedChange = { onUpdate(config.copy(useMlock = it)) }
            )

            PowerSwitchRow(
                title = "Keep Warm Session in RAM",
                subtitle = "Keeps GGUF loaded between autonomous loop iterations for instant prefill.",
                checked = config.keepWarmSession,
                onCheckedChange = { onUpdate(config.copy(keepWarmSession = it)) }
            )

            PowerSwitchRow(
                title = "Auto-Unload When Backgrounded",
                subtitle = "Frees 1.5–4.5 GB native RAM when switching to heavy target games.",
                checked = config.autoUnloadOnBackground,
                onCheckedChange = { onUpdate(config.copy(autoUnloadOnBackground = it)) }
            )

            PowerSwitchRow(
                title = "Low-RAM Safety Guard",
                subtitle = "Automatically clamps to 2K ctx + Q4_0 KV if free RAM drops below 1.4 GB.",
                checked = config.lowRamSafetyGuard,
                onCheckedChange = { onUpdate(config.copy(lowRamSafetyGuard = it)) }
            )
        }
    }
}

@Composable
private fun GpuAndAccelerationCard(
    hw: DeviceHardwareProfile,
    config: LlmPowerConfig,
    useGbnfGrammar: Boolean,
    onUpdate: (LlmPowerConfig) -> Unit,
    onToggleGbnf: (Boolean) -> Unit
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth(), shape = ReShiftCardShape) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("GPU Offload & Kernel Acceleration", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = ReShiftIconBoxShape,
                color = if (hw.nativeGpuOffloadSupported) {
                    SuccessGreen.copy(alpha = 0.14f)
                } else {
                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                }
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (hw.nativeGpuOffloadSupported) Icons.Default.ElectricBolt else Icons.Default.Info,
                        contentDescription = null,
                        tint = if (hw.nativeGpuOffloadSupported) SuccessGreen else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (hw.nativeGpuOffloadSupported) {
                            "Native GPU offload is enabled (${hw.vulkanVersionLabel}). You can offload transformer layers to GPU."
                        } else {
                            "Device reports ${hw.vulkanVersionLabel}, but this build compiles llama.cpp with high-speed ARM NEON + DotProd + Llamafile CPU kernels (GGML_VULKAN=OFF). GPU layer offload is safely bypassed."
                        },
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            PowerSwitchRow(
                title = "GPU Layer Offload",
                subtitle = if (hw.nativeGpuOffloadSupported) "Offload transformer layers to GPU." else "Unavailable in CPU-only native build.",
                checked = config.useGpuOffload && hw.nativeGpuOffloadSupported,
                enabled = hw.nativeGpuOffloadSupported,
                onCheckedChange = { enabled ->
                    onUpdate(config.copy(useGpuOffload = enabled, gpuLayers = if (enabled) 99 else 0))
                }
            )

            if (hw.nativeGpuOffloadSupported && config.useGpuOffload) {
                LabeledSliderRow(
                    title = "Offloaded GPU Layers (n_gpu_layers)",
                    valueLabel = if (config.gpuLayers >= 99) "All (99)" else "${config.gpuLayers} layers",
                    subtitle = "Partial offload splits layers between GPU VRAM and CPU RAM.",
                    value = config.gpuLayers.toFloat(),
                    range = 0f..99f,
                    steps = 0,
                    onValueChange = { onUpdate(config.copy(gpuLayers = it.roundToInt())) }
                )
            }

            HorizontalDivider(thickness = 0.5.dp)

            PowerSwitchRow(
                title = "Flash Attention",
                subtitle = if (config.kvCacheType == KvCacheQuantType.Q4_0) {
                    "Required ON for Q4_0 KV-cache; reduces attention memory & boosts long-context speed."
                } else {
                    "Fused attention kernel for lower memory bandwidth & faster prefill/decode."
                },
                checked = config.flashAttention,
                enabled = config.kvCacheType != KvCacheQuantType.Q4_0,
                onCheckedChange = { onUpdate(config.copy(flashAttention = it)) }
            )

            PowerSwitchRow(
                title = "GBNF Grammar-Constrained Tooling",
                subtitle = "Guarantees 100% valid JSON tool calls & Frida JS syntax from small local LLMs.",
                checked = useGbnfGrammar,
                onCheckedChange = onToggleGbnf
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ThermalAndBatteryCard(
    hw: DeviceHardwareProfile,
    config: LlmPowerConfig,
    isModelLoadedInRam: Boolean,
    onUpdate: (LlmPowerConfig) -> Unit,
    onUnloadModel: () -> Unit
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth(), shape = ReShiftCardShape) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Thermal Protection & Battery Guard", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)

            Text("Thermal Guard Policy", fontSize = 11.sp, fontWeight = FontWeight.Bold)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ThermalGuardPolicy.entries.forEach { policy ->
                    FilterChip(
                        selected = config.thermalGuardPolicy == policy,
                        onClick = { onUpdate(config.copy(thermalGuardPolicy = policy)) },
                        label = { Text(policy.label, fontSize = 11.sp) },
                        shape = ReShiftChipShape
                    )
                }
            }
            Text(config.thermalGuardPolicy.description, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

            HorizontalDivider(thickness = 0.5.dp)

            PowerSwitchRow(
                title = "Throttle on Low Battery (Unplugged)",
                subtitle = "Caps threads & output tokens when battery drops below threshold while on battery.",
                checked = config.throttleOnLowBattery,
                onCheckedChange = { onUpdate(config.copy(throttleOnLowBattery = it)) }
            )

            if (config.throttleOnLowBattery) {
                LabeledSliderRow(
                    title = "Low-Battery Threshold",
                    valueLabel = "${config.lowBatteryThresholdPct}%",
                    subtitle = "Current battery: ${hw.batteryLevelPct}% (${if (hw.isCharging) "Charging" else "On Battery"}).",
                    value = config.lowBatteryThresholdPct.toFloat(),
                    range = 10f..50f,
                    steps = 7,
                    onValueChange = {
                        val snapped = ((it / 5f).roundToInt() * 5).coerceIn(10, 50)
                        onUpdate(config.copy(lowBatteryThresholdPct = snapped))
                    }
                )
            }

            HorizontalDivider(thickness = 0.5.dp)

            OutlinedButton(
                onClick = onUnloadModel,
                enabled = isModelLoadedInRam,
                modifier = Modifier.fillMaxWidth(),
                shape = ReShiftButtonShape
            ) {
                Icon(Icons.Default.Memory, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (isModelLoadedInRam) "Unload Cached GGUF Model from RAM" else "No GGUF Model Currently Loaded",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun LabeledSliderRow(
    title: String,
    valueLabel: String,
    subtitle: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    onValueChange: (Float) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Text(
                text = valueLabel,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                fontFamily = FontFamily.Monospace
            )
        }
        Text(subtitle, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 13.sp)
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            steps = steps,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun PowerSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline
            )
            Text(
                text = subtitle,
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 13.sp
            )
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange
        )
    }
}
