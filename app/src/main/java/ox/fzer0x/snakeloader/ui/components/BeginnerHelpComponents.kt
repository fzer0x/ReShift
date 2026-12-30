package ox.fzer0x.snakeloader.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ox.fzer0x.snakeloader.ui.theme.SuccessGreen

data class HelpTopic(
    val title: String,
    val summary: String,
    val whenToUse: String? = null,
    val recommendation: String? = null
)

/**
 * Unified (?) help button that opens a clean Material 3 Bottom Sheet explaining
 * a technical concept or toggle in beginner-friendly language.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HelpInfoButton(
    topic: HelpTopic,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant
) {
    var showSheet by remember { mutableStateOf(false) }

    IconButton(
        onClick = { showSheet = true },
        modifier = modifier.size(28.dp)
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Filled.HelpOutline,
            contentDescription = "Help: ${topic.title}",
            tint = tint,
            modifier = Modifier.size(18.dp)
        )
    }

    if (showSheet) {
        HelpInfoSheet(
            topic = topic,
            onDismiss = { showSheet = false }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HelpInfoSheet(
    topic: HelpTopic,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(36.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.Lightbulb,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    text = topic.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            Text(
                text = topic.summary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (!topic.whenToUse.isNullOrBlank()) {
                Surface(
                    shape = ReShiftChipShape,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "When to use",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = topic.whenToUse,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            if (!topic.recommendation.isNullOrBlank()) {
                Surface(
                    shape = ReShiftChipShape,
                    color = SuccessGreen.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, SuccessGreen.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            tint = SuccessGreen,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = topic.recommendation,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            Button(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
                shape = ReShiftButtonShape
            ) {
                Text("Got it", fontWeight = FontWeight.Bold)
            }
        }
    }
}

/**
 * Compact Beginner / Expert mode switch pill for TopAppBar or Dashboard.
 */
@Composable
fun ModeSwitchPill(
    isBeginnerMode: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = if (isBeginnerMode) SuccessGreen else MaterialTheme.colorScheme.primary
    Surface(
        onClick = onToggle,
        shape = CircleShape,
        color = accent.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = if (isBeginnerMode) Icons.Default.School else Icons.Default.Tune,
                contentDescription = if (isBeginnerMode) "Switch to Expert Mode" else "Switch to Beginner Mode",
                tint = accent,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = if (isBeginnerMode) "Beginner" else "Expert",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = accent,
                fontSize = 11.sp
            )
        }
    }
}

/**
 * Reusable guided empty state with numbered beginner steps and primary/secondary actions.
 */
@Composable
fun GuidedEmptyStateCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    steps: List<String>,
    primaryActionLabel: String? = null,
    onPrimaryAction: (() -> Unit)? = null,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    ReShiftCard(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                modifier = Modifier.size(56.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }

            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )

            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            if (steps.isNotEmpty()) {
                Surface(
                    shape = ReShiftChipShape,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        steps.forEachIndexed { index, stepText ->
                            Row(
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            text = "${index + 1}",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onPrimary
                                        )
                                    }
                                }
                                Text(
                                    text = stepText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }

            if (primaryActionLabel != null && onPrimaryAction != null) {
                Button(
                    onClick = onPrimaryAction,
                    modifier = Modifier.fillMaxWidth(),
                    shape = ReShiftButtonShape
                ) {
                    Text(primaryActionLabel, fontWeight = FontWeight.Bold)
                }
            }

            if (secondaryActionLabel != null && onSecondaryAction != null) {
                OutlinedButton(
                    onClick = onSecondaryAction,
                    modifier = Modifier.fillMaxWidth(),
                    shape = ReShiftButtonShape
                ) {
                    Text(secondaryActionLabel, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

/**
 * Horizontal 1-2-3 step progress strip for guided workflows in Beginner Mode.
 */
@Composable
fun GuidedWorkflowStepper(
    steps: List<Pair<String, Boolean>>,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = ReShiftChipShape,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            steps.forEachIndexed { idx, (label, isDone) ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(18.dp)
                            .background(
                                color = if (isDone) SuccessGreen else MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                                shape = CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isDone) {
                            Icon(
                                Icons.Default.Check,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(12.dp)
                            )
                        } else {
                            Text(
                                "${idx + 1}",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    Text(
                        text = label,
                        fontSize = 11.sp,
                        fontWeight = if (isDone) FontWeight.Bold else FontWeight.Medium,
                        color = if (isDone) SuccessGreen else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

object ReShiftHelpTopics {
    val ExecutionMode = HelpTopic(
        title = "Frida Execution Mode",
        summary = "Controls how ReShift attaches Frida to a target app or game.",
        whenToUse = "• Auto: Automatically picks the best working method.\n• Server: Runs frida-server in the background (best for live tools & RPC).\n• Inject: One-shot injection without keeping a server running.\n• Zygisk (Gadget): Loads inside the app early for stronger anti-cheat stealth.",
        recommendation = "Keep 'Auto' unless a specific game detects frida-server."
    )
    val SelinuxPermissive = HelpTopic(
        title = "SELinux Permissive",
        summary = "Temporarily relaxes Android's strict SELinux security policy so Frida and memory tools can attach to protected processes.",
        whenToUse = "Turn on only if Frida fails to attach or dumps fail with 'Permission denied'.",
        recommendation = "Leave Enforcing by default for better device security."
    )
    val PtraceScope = HelpTopic(
        title = "Disable Ptrace Scope",
        summary = "Allows one process (ReShift / Frida) to inspect and debug another app's memory on kernels with Yama LSM enabled.",
        whenToUse = "Enable if attaching to a process fails with ptrace / EPERM errors.",
        recommendation = "Only needed on kernels that restrict ptrace."
    )
    val StealthMode = HelpTopic(
        title = "Global Stealth Mode",
        summary = "Randomizes Frida binary names, paths, and listening ports so anti-cheat systems cannot spot default 'frida-server' signatures.",
        whenToUse = "Enable when analyzing games or apps with anti-Frida or root detection.",
        recommendation = "Recommended when targeting online or protected games."
    )
    val LaunchExceptorOff = HelpTopic(
        title = "Exceptor Off (--exceptor off)",
        summary = "Disables Frida's internal crash/exception handler inside the target app.",
        whenToUse = "Enable if a game crashes immediately on launch due to anti-cheat signal handlers conflicting with Frida.",
        recommendation = "Leave off unless the app crashes at startup."
    )
    val LaunchRuntimeV8 = HelpTopic(
        title = "Runtime V8 (--runtime=v8)",
        summary = "Uses Google's V8 JavaScript engine instead of QuickJS to run Frida scripts.",
        whenToUse = "Enable for heavy scripts (like UE4/IL2CPP dumpers) or scripts using modern JS features.",
        recommendation = "QuickJS (default) uses less RAM; switch to V8 for complex scripts."
    )
    val LaunchNoPause = HelpTopic(
        title = "No Pause (--no-pause)",
        summary = "Starts the app immediately without pausing at the entry point.",
        whenToUse = "Enable if the app hangs on a black screen during spawn.",
        recommendation = "Useful when early-stage hooks are not required."
    )
    val LaunchDebugLog = HelpTopic(
        title = "Debug Log (--debug)",
        summary = "Enables verbose Frida diagnostic logs in the Logs tab.",
        whenToUse = "Enable when troubleshooting why a script is not firing or crashing.",
        recommendation = "Keep off during normal use for better performance."
    )
    val InjectionDelay = HelpTopic(
        title = "Injection Delay",
        summary = "Waits a few seconds after launching a game before running the dumper, giving Unity/Unreal time to load libil2cpp.so or libUE4.so into memory.",
        whenToUse = "Increase to 5–15 seconds if the dumper says the library was not found yet.",
        recommendation = "3–5 seconds works well for most Unity games; 7–15 seconds for large Unreal games."
    )
    val MemoryValueScan = HelpTopic(
        title = "Zero-Frida Value Scanner",
        summary = "Reads and writes live game memory directly via root (process_vm_readv) without injecting Frida—fast and hard for anti-cheat to detect.",
        whenToUse = "Use to find and edit numbers like Gold, HP, Ammo, or Score in a running game.",
        recommendation = "Start with Int32 (whole numbers) or Float (decimals like HP/Speed) in Anonymous memory."
    )
    val ZygiskInject = HelpTopic(
        title = "Zygisk Early-Stage Injection",
        summary = "Injects your assigned scripts automatically when you open the target app normally from your Android launcher—no need to launch through ReShift.",
        whenToUse = "Best for stealthy, persistent mods or games that detect normal Frida spawn.",
        recommendation = "Use normal Apps → Launch for quick testing, and Zygisk for permanent stealth hooks."
    )
    val HardwareSpoofer = HelpTopic(
        title = "Hardware & Fingerprint Spoofer",
        summary = "Masks your device model, manufacturer, Android ID, and build fingerprint using Xposed/LSPosed and native hooks.",
        whenToUse = "Use when testing device compatibility or preventing device fingerprinting.",
        recommendation = "Requires LSPosed active with the target app checked in LSPosed scope, then restart the target app."
    )
    val RootAccess = HelpTopic(
        title = "Root Access",
        summary = "ReShift uses root (Magisk, KernelSU, or APatch) to run Frida, Zygisk injection, and the native memory scanner.",
        whenToUse = "Grant root permission in your root manager when prompted. Without root, you can still use static analysis tools like the DEX & ELF Decompiler.",
        recommendation = "Magisk, KernelSU, or APatch with Zygisk enabled provides the best experience."
    )
}
