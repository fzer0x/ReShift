package ox.fzer0x.snakeloader.ui.screens

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.launch
import ox.fzer0x.snakeloader.AppInfo
import ox.fzer0x.snakeloader.DownloadedScript
import ox.fzer0x.snakeloader.FridaManager
import ox.fzer0x.snakeloader.ModuleMetadata
import ox.fzer0x.snakeloader.ScriptManager
import ox.fzer0x.snakeloader.ui.components.ReShiftCard
import ox.fzer0x.snakeloader.ui.components.ReShiftTopAppBar
import ox.fzer0x.snakeloader.ui.components.ReShiftButtonShape
import ox.fzer0x.snakeloader.ui.components.ReShiftChipShape
import ox.fzer0x.snakeloader.ui.components.SectionHeader
import ox.fzer0x.snakeloader.ui.components.StatusBadge
import ox.fzer0x.snakeloader.ui.theme.SuccessGreen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModuleDetailsScreen(
    scriptId: String,
    scriptManager: ScriptManager,
    fridaManager: FridaManager,
    onBack: () -> Unit,
    onNavigateToEditor: () -> Unit
) {
    val scripts = scriptManager.getScripts()
    val script = remember(scriptId, scripts) { scripts.find { s: DownloadedScript -> s.id == scriptId } } ?: return
    var installedApps by remember { mutableStateOf<List<AppInfo>>(emptyList()) }
    var assignedApps by remember { mutableStateOf<List<String>>(emptyList()) }
    var searchQuery by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        installedApps = loadInstalledApps(context, includeSystemApps = true).sortedBy { it.label }
        assignedApps = scriptManager.getAppsForScript(scriptId)
    }

    val filteredApps = remember(searchQuery, installedApps) {
        if (searchQuery.isBlank()) installedApps
        else installedApps.filter { it.label.contains(searchQuery, ignoreCase = true) || it.packageName.contains(searchQuery, ignoreCase = true) }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            ReShiftTopAppBar(
                title = script.name,
                subtitle = script.repository,
                onBack = onBack,
                actions = {
                    if (!script.metadata.noEdit) {
                        IconButton(onClick = onNavigateToEditor) {
                            Icon(Icons.Default.Edit, contentDescription = "Edit Script")
                        }
                    } else {
                        Icon(Icons.Default.Lock, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.padding(12.dp).size(20.dp))
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                ReShiftCard {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Info, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(12.dp))
                            Text("MODULE INFO", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, letterSpacing = 1.2.sp)
                        }

                        if (script.description != null) {
                            Spacer(Modifier.height(12.dp))
                            Text(script.description, style = MaterialTheme.typography.bodyMedium)
                        }

                        val apkPath = remember(script) {
                            script.metadata.apkPath ?: (scriptManager.extractMetadata(script.content)["metadata"] as? ModuleMetadata)?.apkPath
                        }

                        if (apkPath != null) {
                            Spacer(Modifier.height(12.dp))
                            Button(
                                onClick = { installApkFromAssets(context, apkPath) },
                                shape = ReShiftButtonShape,
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3DDC84)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Default.Android, contentDescription = null, tint = Color.Black)
                                Spacer(Modifier.width(8.dp))
                                Text("Install Associated APK", fontWeight = FontWeight.Bold, color = Color.Black)
                            }
                        }

                        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Column {
                                Text("Version", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(script.metadata.version ?: "1.0", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text("Author", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(script.metadata.author ?: "Unknown", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            item {
                ModuleParametersSection(
                    script = script,
                    scriptManager = scriptManager,
                    fridaManager = fridaManager,
                    onRefresh = {
                        installedApps = installedApps.toList()
                    }
                )
            }

            if (script.metadata.targetPackages.isNotEmpty()) {
                item {
                    SectionHeader("RECOMMENDED FOR")
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        script.metadata.targetPackages.forEach { pkg ->
                            SuggestionChip(
                                onClick = { searchQuery = pkg },
                                label = { Text(pkg, fontSize = 10.sp, fontWeight = FontWeight.Bold) },
                                shape = ReShiftChipShape
                            )
                        }
                    }
                }
            }

            item {
                Spacer(Modifier.height(8.dp))
                SectionHeader("SCOPE APPLICATIONS")

                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Filter apps...") },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Default.Close, null)
                            }
                        }
                    },
                    singleLine = true,
                    shape = ReShiftButtonShape
                )
            }

            items(filteredApps, key = { it.packageName }) { app ->
                val isAssigned = app.packageName in assignedApps
                val isTargeted = app.packageName in script.metadata.targetPackages

                ReShiftCard(
                    border = if (isAssigned) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else CardDefaults.outlinedCardBorder()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val iconBitmap = remember(app.packageName) {
                            try { app.icon?.toBitmap()?.asImageBitmap() } catch (_: Exception) { null }
                        }

                        if (iconBitmap != null) {
                            Image(
                                bitmap = iconBitmap,
                                contentDescription = null,
                                modifier = Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)),
                                contentScale = ContentScale.Crop
                            )
                        } else {
                            Box(modifier = Modifier.size(36.dp).background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.Android, null, modifier = Modifier.size(20.dp), tint = SuccessGreen)
                            }
                        }

                        Spacer(Modifier.width(12.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(app.label, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (isTargeted) {
                                    Spacer(Modifier.width(8.dp))
                                    Surface(color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f), shape = RoundedCornerShape(4.dp)) {
                                        Text("SUGGESTED", modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp), fontSize = 7.sp, fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }
                            Text(app.packageName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (isAssigned) {
                                IconButton(
                                    onClick = {
                                        scope.launch {
                                            val scripts = scriptManager.getAssignmentsForApp(app.packageName)
                                            if (scripts.isNotEmpty()) {
                                                val combinedScript = scripts.joinToString("\n\n") { s ->
                                                    "// --- ${s.name} ---\n${s.content}"
                                                }
                                                fridaManager.executeScriptContent(app.packageName, combinedScript)
                                                scriptManager.addToRecentApps(app.packageName)
                                            }
                                        }
                                    },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = "Launch", tint = MaterialTheme.colorScheme.primary)
                                }
                            }

                            Switch(
                                checked = isAssigned,
                                onCheckedChange = { checked ->
                                    if (checked) {
                                        scriptManager.assignScriptToApp(app.packageName, scriptId)
                                    } else {
                                        scriptManager.unassignScriptFromApp(app.packageName, scriptId)
                                    }
                                    assignedApps = if (checked) assignedApps + app.packageName else assignedApps - app.packageName
                                },
                                modifier = Modifier.scale(0.7f)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ModuleParametersSection(
    script: DownloadedScript,
    scriptManager: ScriptManager,
    fridaManager: FridaManager,
    onRefresh: () -> Unit
) {
    var selectedRuntime by remember(script.id, script.metadata.runtime) {
        mutableStateOf(script.metadata.runtime ?: "default")
    }
    var useNoPause by remember(script.id, script.metadata.useNoPause) {
        mutableStateOf(script.metadata.useNoPause ?: false)
    }
    var useExceptorOff by remember(script.id, script.metadata.useExceptorOff) {
        mutableStateOf(script.metadata.useExceptorOff ?: false)
    }
    var currentParams by remember(script.id, script.metadata.scriptParams) {
        mutableStateOf(script.metadata.scriptParams)
    }

    var newKey by remember { mutableStateOf("") }
    var newValue by remember { mutableStateOf("") }

    ReShiftCard {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Tune,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    text = "MODULE LAUNCH PARAMETERS & RUNTIME",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    letterSpacing = 1.2.sp
                )
            }

            Text(
                text = "Configure engine execution mode and parameters specifically for this module.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)

            // JS ENGINE RUNTIME CHOICE
            Text(
                text = "JS Engine Runtime",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = selectedRuntime == "default" || selectedRuntime == "qjs",
                    onClick = {
                        selectedRuntime = "default"
                        scriptManager.updateScriptRuntime(script.id, null, useNoPause, useExceptorOff, fridaManager.settings)
                        onRefresh()
                    },
                    label = { Text("Default (QuickJS)", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
                    leadingIcon = {
                        if (selectedRuntime == "default" || selectedRuntime == "qjs") {
                            Icon(Icons.Default.Check, null, modifier = Modifier.size(14.dp))
                        }
                    },
                    shape = ReShiftChipShape,
                    modifier = Modifier.weight(1f)
                )

                FilterChip(
                    selected = selectedRuntime == "v8",
                    onClick = {
                        selectedRuntime = "v8"
                        scriptManager.updateScriptRuntime(script.id, "v8", useNoPause, useExceptorOff, fridaManager.settings)
                        onRefresh()
                    },
                    label = { Text("V8 Engine (--runtime=v8)", fontSize = 11.sp, fontWeight = FontWeight.Bold) },
                    leadingIcon = {
                        if (selectedRuntime == "v8") {
                            Icon(Icons.Default.Speed, null, modifier = Modifier.size(14.dp))
                        }
                    },
                    shape = ReShiftChipShape,
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                    ),
                    modifier = Modifier.weight(1f)
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)

            // FRIDA LAUNCH FLAGS
            Text(
                text = "Module Launch Flags",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("No Pause (--no-pause)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text("Prevent target app pause on injection start", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(
                    checked = useNoPause,
                    onCheckedChange = { checked ->
                        useNoPause = checked
                        scriptManager.updateScriptRuntime(script.id, if (selectedRuntime == "v8") "v8" else null, checked, useExceptorOff, fridaManager.settings)
                        onRefresh()
                    },
                    modifier = Modifier.scale(0.8f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Exceptor Off (--exceptor off)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text("Disable Frida crash exception handler", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(
                    checked = useExceptorOff,
                    onCheckedChange = { checked ->
                        useExceptorOff = checked
                        scriptManager.updateScriptRuntime(script.id, if (selectedRuntime == "v8") "v8" else null, useNoPause, checked, fridaManager.settings)
                        onRefresh()
                    },
                    modifier = Modifier.scale(0.8f)
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)

            // CUSTOM SCRIPT PARAMETERS (SCRIPT_PARAMS)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Custom Script Parameters",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Injected into script as SCRIPT_PARAMS",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (currentParams.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    currentParams.forEach { (key, value) ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(
                                        text = "$key:",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = value,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                IconButton(
                                    onClick = {
                                        val updated = currentParams - key
                                        currentParams = updated
                                        scriptManager.setScriptParams(script.id, updated)
                                        onRefresh()
                                    },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Remove parameter",
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            val focusManager = LocalFocusManager.current

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = newKey,
                    onValueChange = { newKey = it },
                    placeholder = { Text("Parameter Key", fontSize = 11.sp) },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    shape = ReShiftButtonShape
                )
                OutlinedTextField(
                    value = newValue,
                    onValueChange = { newValue = it },
                    placeholder = { Text("Value", fontSize = 11.sp) },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (newKey.isNotBlank()) {
                                val updated = currentParams + (newKey.trim() to newValue.trim())
                                currentParams = updated
                                scriptManager.setScriptParams(script.id, updated)
                                newKey = ""
                                newValue = ""
                                onRefresh()
                                focusManager.clearFocus()
                            }
                        }
                    ),
                    shape = ReShiftButtonShape
                )
                IconButton(
                    onClick = {
                        if (newKey.isNotBlank()) {
                            val updated = currentParams + (newKey.trim() to newValue.trim())
                            currentParams = updated
                            scriptManager.setScriptParams(script.id, updated)
                            newKey = ""
                            newValue = ""
                            onRefresh()
                            focusManager.clearFocus()
                        }
                    },
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "Add Parameter",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

@Composable
fun ModuleParametersDialog(
    script: DownloadedScript,
    scriptManager: ScriptManager,
    fridaManager: FridaManager,
    onDismiss: () -> Unit,
    onRefresh: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier
            .fillMaxWidth(0.94f)
            .padding(16.dp)
            .imePadding(),
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Tune, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("Module Parameters: ${script.name}", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                ModuleParametersSection(
                    script = script,
                    scriptManager = scriptManager,
                    fridaManager = fridaManager,
                    onRefresh = onRefresh
                )
            }
        },
        confirmButton = {
            Button(onClick = onDismiss, shape = ReShiftButtonShape) {
                Text("Done")
            }
        }
    )
}
