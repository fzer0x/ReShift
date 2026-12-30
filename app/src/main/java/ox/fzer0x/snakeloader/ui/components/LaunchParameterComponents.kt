package ox.fzer0x.snakeloader.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun LaunchParametersSection(
    useExceptorOff: Boolean,
    onExceptorOffChange: (Boolean) -> Unit,
    useRuntimeV8: Boolean,
    onRuntimeV8Change: (Boolean) -> Unit,
    useNoPause: Boolean,
    onNoPauseChange: (Boolean) -> Unit,
    useDebugLog: Boolean,
    onDebugLogChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    isBeginnerMode: Boolean = false
) {
    var expanded by remember(isBeginnerMode) { mutableStateOf(!isBeginnerMode) }

    ReShiftCard(modifier = modifier) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        if (isBeginnerMode) "ADVANCED LAUNCH OPTIONS (OPTIONAL)" else "LAUNCH PARAMETERS",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp
                    )
                    if (isBeginnerMode && !expanded) {
                        Text(
                            "Default settings work for most apps. Tap to customize.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Collapse" else "Expand",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ParameterToggle(
                        label = "Exceptor Off",
                        description = "--exceptor off",
                        checked = useExceptorOff,
                        helpTopic = ReShiftHelpTopics.LaunchExceptorOff,
                        onCheckedChange = onExceptorOffChange
                    )
                    ParameterToggle(
                        label = "Runtime V8",
                        description = "--runtime=v8",
                        checked = useRuntimeV8,
                        helpTopic = ReShiftHelpTopics.LaunchRuntimeV8,
                        onCheckedChange = onRuntimeV8Change
                    )
                    ParameterToggle(
                        label = "No Pause",
                        description = "--no-pause",
                        checked = useNoPause,
                        helpTopic = ReShiftHelpTopics.LaunchNoPause,
                        onCheckedChange = onNoPauseChange
                    )
                    ParameterToggle(
                        label = "Debug Log",
                        description = "--debug",
                        checked = useDebugLog,
                        helpTopic = ReShiftHelpTopics.LaunchDebugLog,
                        onCheckedChange = onDebugLogChange
                    )
                }
            }
        }
    }
}

@Composable
fun ParameterToggle(
    label: String,
    description: String,
    checked: Boolean,
    helpTopic: HelpTopic? = null,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                if (helpTopic != null) {
                    Spacer(Modifier.width(4.dp))
                    HelpInfoButton(topic = helpTopic)
                }
            }
            Text(description, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.scale(0.8f)
        )
    }
}

@Composable
fun ConfigGroup(label: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            label.uppercase(), 
            style = MaterialTheme.typography.labelMedium, 
            color = MaterialTheme.colorScheme.primary, 
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.2.sp
        )
        content()
    }
}
