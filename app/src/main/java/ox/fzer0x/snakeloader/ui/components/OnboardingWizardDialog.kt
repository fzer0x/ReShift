package ox.fzer0x.snakeloader.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import ox.fzer0x.snakeloader.ui.theme.SuccessGreen
import ox.fzer0x.snakeloader.ui.theme.WarningOrange

enum class OnboardingDestination {
    HOME,
    SETTINGS,
    MEMORY_INSPECTOR,
    IL2CPP_INSPECTOR
}

@Composable
fun OnboardingWizardDialog(
    isBeginnerMode: Boolean,
    onSelectMode: (Boolean) -> Unit,
    hasRoot: Boolean,
    isModuleInstalled: Boolean,
    hasModuleUpdate: Boolean,
    isFridaRunning: Boolean,
    onStartFrida: () -> Unit,
    onFinish: (OnboardingDestination) -> Unit
) {
    var step by remember { mutableIntStateOf(0) }
    val totalSteps = 4

    Dialog(
        onDismissRequest = { onFinish(OnboardingDestination.HOME) },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .fillMaxHeight(0.86f),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(20.dp)
            ) {
                // Header: Step counter + Skip button
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Setup Assistant · ${step + 1}/$totalSteps",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                    TextButton(onClick = { onFinish(OnboardingDestination.HOME) }) {
                        Text("Skip", fontWeight = FontWeight.SemiBold)
                    }
                }

                LinearProgressIndicator(
                    progress = { (step + 1).toFloat() / totalSteps.toFloat() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp),
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )

                Spacer(Modifier.height(16.dp))

                // Body
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    when (step) {
                        0 -> {
                            Text(
                                text = "Welcome to ReShift",
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Black
                            )
                            Text(
                                text = "Choose the interface style that fits your experience. You can switch anytime from the Home top bar or Settings.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            Spacer(Modifier.height(4.dp))

                            ModeChoiceCard(
                                title = "Beginner Mode (Recommended)",
                                subtitle = "Task-oriented Home cards, 1-2-3 guided workflows, search presets & (?) explanations for every technical term.",
                                icon = Icons.Default.School,
                                accent = SuccessGreen,
                                selected = isBeginnerMode,
                                onClick = { onSelectMode(true) }
                            )

                            ModeChoiceCard(
                                title = "Expert Mode",
                                subtitle = "Compact power-user grid, direct access to Frida binary modes, advanced launch flags & raw toolbars.",
                                icon = Icons.Default.Tune,
                                accent = MaterialTheme.colorScheme.primary,
                                selected = !isBeginnerMode,
                                onClick = { onSelectMode(false) }
                            )
                        }

                        1 -> {
                            Text(
                                text = "System Readiness Check",
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "ReShift checked your device environment automatically:",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            ReadinessCheckRow(
                                title = "Root Access",
                                status = if (hasRoot) "Granted" else "Not Detected",
                                detail = if (hasRoot) {
                                    "Ready for Frida, Zygisk & Zero-Frida Memory Scanner."
                                } else {
                                    "Grant root in Magisk/KernelSU/APatch for dynamic tools. Static DEX/ELF Decompiler still works without root."
                                },
                                isOk = hasRoot
                            )

                            ReadinessCheckRow(
                                title = "ReShift Root Module",
                                status = when {
                                    !isModuleInstalled -> "Not Installed"
                                    hasModuleUpdate -> "Update Ready"
                                    else -> "Installed"
                                },
                                detail = when {
                                    !isModuleInstalled -> "Install the bundled module in Settings → General to enable Frida & Zygisk."
                                    hasModuleUpdate -> "A newer module version is bundled. Update it in Settings → General."
                                    else -> "Root module is up to date."
                                },
                                isOk = isModuleInstalled && !hasModuleUpdate,
                                isWarning = hasModuleUpdate
                            )

                            ReadinessCheckRow(
                                title = "Frida Engine",
                                status = if (isFridaRunning) "Running" else "Stopped",
                                detail = if (isFridaRunning) {
                                    "Frida service is active and ready."
                                } else {
                                    "Start Frida when you want to dump Unity/Unreal games or run live scripts."
                                },
                                isOk = isFridaRunning,
                                isWarning = hasRoot && !isFridaRunning
                            )

                            if (hasRoot && (!isModuleInstalled || hasModuleUpdate)) {
                                Button(
                                    onClick = { onFinish(OnboardingDestination.SETTINGS) },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = ReShiftButtonShape
                                ) {
                                    Icon(Icons.Default.SystemUpdate, null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        if (!isModuleInstalled) "Install Root Module Now" else "Update Root Module",
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            } else if (hasRoot && !isFridaRunning) {
                                FilledTonalButton(
                                    onClick = onStartFrida,
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = ReShiftButtonShape
                                ) {
                                    Icon(Icons.Default.PowerSettingsNew, null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Start Frida Service", fontWeight = FontWeight.Bold)
                                }
                            }
                        }

                        2 -> {
                            Text(
                                text = "What You Can Do in ReShift",
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Look for the (?) help icons on any screen whenever you want a quick explanation.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            FeaturePreviewRow(
                                icon = Icons.Default.Memory,
                                tint = MaterialTheme.colorScheme.secondary,
                                title = "Zero-Frida Memory Scanner",
                                description = "Find and freeze live numbers (Gold, HP, Ammo) without injecting Frida."
                            )
                            FeaturePreviewRow(
                                icon = Icons.Default.AutoAwesome,
                                tint = SuccessGreen,
                                title = "Auto-Detect Game Dumper & AI Agent",
                                description = "Detects Unity (IL2CPP) & Unreal (UE4/5) automatically and lets AI write hooks."
                            )
                            FeaturePreviewRow(
                                icon = Icons.Default.PhoneAndroid,
                                tint = MaterialTheme.colorScheme.primary,
                                title = "Hardware & Fingerprint Spoofer",
                                description = "Mask device model, Android ID & hardware properties with presets."
                            )
                            FeaturePreviewRow(
                                icon = Icons.Default.Extension,
                                tint = WarningOrange,
                                title = "Modules & Zygisk Stealth",
                                description = "Import ready-made scripts from ReShift Library or CodeShare and inject automatically."
                            )
                        }

                        3 -> {
                            Text(
                                text = "You're All Set!",
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Black
                            )
                            Text(
                                text = "Where would you like to start?",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            Spacer(Modifier.height(4.dp))

                            Button(
                                onClick = { onFinish(OnboardingDestination.HOME) },
                                modifier = Modifier.fillMaxWidth().height(48.dp),
                                shape = ReShiftButtonShape
                            ) {
                                Icon(Icons.Default.Home, null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Go to Home Dashboard", fontWeight = FontWeight.Bold)
                            }

                            FilledTonalButton(
                                onClick = { onFinish(OnboardingDestination.MEMORY_INSPECTOR) },
                                modifier = Modifier.fillMaxWidth().height(46.dp),
                                shape = ReShiftButtonShape
                            ) {
                                Icon(Icons.Default.Memory, null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Find & Edit Game Values", fontWeight = FontWeight.SemiBold)
                            }

                            FilledTonalButton(
                                onClick = { onFinish(OnboardingDestination.IL2CPP_INSPECTOR) },
                                modifier = Modifier.fillMaxWidth().height(46.dp),
                                shape = ReShiftButtonShape
                            ) {
                                Icon(Icons.Default.AutoAwesome, null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Open AI Game Dumper", fontWeight = FontWeight.SemiBold)
                            }

                            OutlinedButton(
                                onClick = { onFinish(OnboardingDestination.SETTINGS) },
                                modifier = Modifier.fillMaxWidth().height(46.dp),
                                shape = ReShiftButtonShape
                            ) {
                                Icon(Icons.Default.Settings, null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Configure AI & Root Module", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))

                // Footer Back / Next navigation
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (step > 0) {
                        OutlinedButton(
                            onClick = { step-- },
                            shape = ReShiftButtonShape
                        ) {
                            Text("Back")
                        }
                    } else {
                        Spacer(Modifier.width(1.dp))
                    }

                    if (step < totalSteps - 1) {
                        Button(
                            onClick = { step++ },
                            shape = ReShiftButtonShape
                        ) {
                            Text("Next", fontWeight = FontWeight.Bold)
                            Spacer(Modifier.width(4.dp))
                            Icon(Icons.AutoMirrored.Filled.ArrowForward, null, modifier = Modifier.size(16.dp))
                        }
                    } else {
                        TextButton(onClick = { onFinish(OnboardingDestination.HOME) }) {
                            Text("Done", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModeChoiceCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    accent: Color,
    selected: Boolean,
    onClick: () -> Unit
) {
    ReShiftCard(
        onClick = onClick,
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) accent else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = accent.copy(alpha = 0.14f),
                modifier = Modifier.size(40.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(22.dp))
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    if (selected) {
                        Icon(Icons.Default.CheckCircle, contentDescription = "Selected", tint = accent, modifier = Modifier.size(20.dp))
                    }
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ReadinessCheckRow(
    title: String,
    status: String,
    detail: String,
    isOk: Boolean,
    isWarning: Boolean = false
) {
    val tint = when {
        isOk -> SuccessGreen
        isWarning -> WarningOrange
        else -> MaterialTheme.colorScheme.error
    }
    ReShiftCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = if (isOk) Icons.Default.CheckCircle else if (isWarning) Icons.Default.Info else Icons.Default.Warning,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                    StatusBadge(text = status, color = tint)
                }
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun FeaturePreviewRow(
    icon: ImageVector,
    tint: Color,
    title: String,
    description: String
) {
    ReShiftCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = ReShiftIconBoxShape,
                color = tint.copy(alpha = 0.14f),
                modifier = Modifier.size(38.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
