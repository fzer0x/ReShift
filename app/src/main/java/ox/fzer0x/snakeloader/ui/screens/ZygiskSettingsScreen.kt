package ox.fzer0x.snakeloader.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import ox.fzer0x.snakeloader.ZygiskManager
import ox.fzer0x.snakeloader.ModuleManager
import ox.fzer0x.snakeloader.ZygiskAppEntry
import ox.fzer0x.snakeloader.ScriptManager
import ox.fzer0x.snakeloader.SettingsManager
import ox.fzer0x.snakeloader.AppInfo
import ox.fzer0x.snakeloader.DownloadedScript
import ox.fzer0x.snakeloader.ui.components.GuidedEmptyStateCard
import ox.fzer0x.snakeloader.ui.components.HelpInfoButton
import ox.fzer0x.snakeloader.ui.components.ReShiftCard
import ox.fzer0x.snakeloader.ui.components.ReShiftHelpTopics
import ox.fzer0x.snakeloader.ui.components.ReShiftTopAppBar
import ox.fzer0x.snakeloader.ui.components.ReShiftButtonShape
import ox.fzer0x.snakeloader.ui.components.ReShiftChipShape
import ox.fzer0x.snakeloader.ui.components.ReShiftDialogShape
import ox.fzer0x.snakeloader.ui.components.SectionHeader
import ox.fzer0x.snakeloader.ui.theme.SuccessGreen
import org.koin.compose.koinInject
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ZygiskSettingsScreen(
    zygiskManager: ZygiskManager
) {
    val moduleManager: ModuleManager = koinInject()
    val scriptManager: ScriptManager = koinInject()
    val settingsManager: SettingsManager = koinInject()
    val isBeginnerMode by settingsManager.beginnerModeFlow.collectAsState()
    val context = LocalContext.current
    val config = zygiskManager.getConfig()

    var zygiskEnabled by remember { mutableStateOf(moduleManager.isZygiskEnabled()) }
    var showAppPicker by remember { mutableStateOf(false) }
    var selectedPackageForScript by remember { mutableStateOf<String?>(null) }
    var lastAutoSaveLabel by remember { mutableStateOf("Auto-Save Active") }
    val uiScope = rememberCoroutineScope()

    val apps = remember { mutableStateListOf<ZygiskAppEntry>().apply { addAll(config.apps) } }
    val scripts = remember { scriptManager.getScripts() }

    fun markAutoSaved() {
        lastAutoSaveLabel = "Saved"
        uiScope.launch {
            kotlinx.coroutines.delay(1500)
            lastAutoSaveLabel = "Auto-Save Active"
        }
    }

    val appInfoMap = remember { mutableStateMapOf<String, AppInfo>() }

    LaunchedEffect(apps.size) {
        apps.forEach { entry ->
            if (!appInfoMap.containsKey(entry.packageName)) {
                val pm = context.packageManager
                try {
                    val appInfo = pm.getApplicationInfo(entry.packageName, 0)
                    val label = pm.getApplicationLabel(appInfo).toString()
                    val icon = pm.getApplicationIcon(appInfo)
                    appInfoMap[entry.packageName] = AppInfo(entry.packageName, label, icon)
                } catch (_: Exception) {
                }
            }
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            ReShiftTopAppBar(
                title = if (isBeginnerMode) "Auto-Inject (Zygisk)" else "Zygisk Inject",
                actions = {
                    HelpInfoButton(topic = ReShiftHelpTopics.ZygiskInject)
                    Spacer(Modifier.width(4.dp))
                    Surface(
                        color = SuccessGreen.copy(alpha = 0.15f),
                        shape = ReShiftChipShape,
                        modifier = Modifier.padding(end = 12.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = SuccessGreen,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = lastAutoSaveLabel,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = SuccessGreen
                            )
                        }
                    }
                }
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showAppPicker = true },
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
            ) {
                Icon(Icons.Default.Add, contentDescription = "Add Target App")
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                ReShiftCard {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (zygiskEnabled) Icons.Default.CheckCircle else Icons.Default.Cancel,
                                contentDescription = null,
                                tint = if (zygiskEnabled) SuccessGreen else MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(32.dp)
                            )
                            Spacer(Modifier.width(16.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Zygisk Service",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    if (zygiskEnabled) "Service is active" else "Service is disabled",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = zygiskEnabled,
                                onCheckedChange = {
                                    zygiskEnabled = it
                                    moduleManager.setZygiskEnabled(it)
                                    zygiskManager.setZygiskEnabled(it)
                                    markAutoSaved()
                                }
                            )
                        }

                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 12.dp),
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f)
                        )

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Outlined.Info,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (isBeginnerMode) {
                                    "Scripts load automatically when you open an app normally from your home screen — ideal for stealth & anti-cheat. For quick tests, use the Apps tab."
                                } else {
                                    "Zygisk early stage injection for stealth. Start target app normally, no need to launch ReShift."
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            item {
                SectionHeader(if (isBeginnerMode) "AUTO-INJECT TARGET APPS" else "GLOBAL HOOK LIST")
            }

            if (apps.isEmpty()) {
                item {
                    GuidedEmptyStateCard(
                        icon = Icons.Default.AppRegistration,
                        title = "No Zygisk Target Apps Added",
                        subtitle = "Zygisk injects scripts automatically when you open an app normally—great for stealth and anti-cheat.",
                        steps = listOf(
                            "Enable 'Zygisk Service' above and ensure Zygisk is enabled in Magisk/KSU/APatch.",
                            "Add your target app below and assign one or more downloaded scripts.",
                            "Launch the app directly from your Android home screen — hooks load automatically."
                        ),
                        primaryActionLabel = "Add Target App",
                        onPrimaryAction = { showAppPicker = true }
                    )
                }
            } else {
                items(apps) { entry ->
                    val appInfo = appInfoMap[entry.packageName]
                    val assignedScripts = scripts.filter { it.id in entry.scriptIds }
                    ZygiskAppItem(
                        entry = entry,
                        appInfo = appInfo,
                        assignedScripts = assignedScripts,
                        onDelete = {
                            zygiskManager.toggleApp(entry.packageName, false)
                            apps.remove(entry)
                            markAutoSaved()
                        },
                        onSelectScript = {
                            selectedPackageForScript = entry.packageName
                        }
                    )
                }
            }
        }
    }

    if (showAppPicker) {
        AppPickerDialog(
            onDismiss = { showAppPicker = false },
            onAppSelected = { pkg ->
                zygiskManager.toggleApp(pkg, true)
                if (apps.none { it.packageName == pkg }) {
                    apps.add(ZygiskAppEntry(pkg))
                }
                markAutoSaved()
                showAppPicker = false
            }
        )
    }

    if (selectedPackageForScript != null) {
        val currentEntry = apps.find { it.packageName == selectedPackageForScript }
        val currentScriptIds = currentEntry?.scriptIds ?: emptyList()

        AlertDialog(
            onDismissRequest = { selectedPackageForScript = null },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Code, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(12.dp))
                    Text("Select Boot Scripts", fontWeight = FontWeight.Bold)
                }
            },
            text = {
                Column {
                    Text(
                        "Choose scripts to run when the app starts. Multiple scripts will be concatenated.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(bottom = 12.dp)
                    )
                    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                        items(scripts) { script ->
                            val isSelected = script.id in currentScriptIds
                            Surface(
                                onClick = {
                                    zygiskManager.toggleAppScript(selectedPackageForScript!!, script.id)
                                    val index = apps.indexOfFirst { it.packageName == selectedPackageForScript }
                                    if (index != -1) {
                                        val newIds = if (isSelected) {
                                            currentScriptIds.filter { it != script.id }
                                        } else {
                                            currentScriptIds + script.id
                                        }
                                        apps[index] = apps[index].copy(scriptIds = newIds)
                                    }
                                    markAutoSaved()
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                shape = ReShiftChipShape,
                                border = BorderStroke(
                                    1.dp,
                                    if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                                    else MaterialTheme.colorScheme.outline.copy(alpha = 0.1f)
                                ),
                                color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.1f)
                                        else MaterialTheme.colorScheme.surface
                            ) {
                                Row(
                                    modifier = Modifier.padding(16.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(script.name, fontWeight = FontWeight.Bold)
                                        Text(
                                            script.repository,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    Checkbox(
                                        checked = isSelected,
                                        onCheckedChange = null
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = { selectedPackageForScript = null }, shape = ReShiftButtonShape) {
                    Text("Done", fontWeight = FontWeight.Bold)
                }
            },
            shape = ReShiftDialogShape
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppPickerDialog(
    onDismiss: () -> Unit,
    onAppSelected: (String) -> Unit
) {
    val context = LocalContext.current
    var searchQuery by remember { mutableStateOf("") }
    var installedApps by remember { mutableStateOf<List<AppInfo>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var showSystemApps by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()

    fun loadApps() {
        scope.launch {
            isLoading = true
            installedApps = loadInstalledApps(context, includeSystemApps = showSystemApps)
            isLoading = false
        }
    }

    LaunchedEffect(showSystemApps) {
        loadApps()
    }

    val filteredApps = remember(searchQuery, installedApps) {
        if (searchQuery.isEmpty()) installedApps
        else installedApps.filter {
            it.label.contains(searchQuery, ignoreCase = true) ||
            it.packageName.contains(searchQuery, ignoreCase = true)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Select Target App", fontWeight = FontWeight.Bold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("System", style = MaterialTheme.typography.labelSmall)
                    Checkbox(
                        checked = showSystemApps,
                        onCheckedChange = { showSystemApps = it }
                    )
                }
            }
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth().heightIn(max = 500.dp)) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Search apps...") },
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
                Spacer(Modifier.height(16.dp))
                if (isLoading) {
                    Box(Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(strokeWidth = 3.dp)
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(filteredApps) { app ->
                            AppPickerItem(app) {
                                onAppSelected(app.packageName)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, shape = ReShiftButtonShape) { Text("Cancel") }
        },
        shape = ReShiftDialogShape
    )
}

@Composable
fun AppPickerItem(app: AppInfo, onClick: () -> Unit) {
    val iconBitmap = remember(app.packageName) {
        try {
            app.icon?.toBitmap()?.asImageBitmap()
        } catch (e: Exception) {
            null
        }
    }

    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = ReShiftChipShape,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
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
                        .size(40.dp)
                        .clip(CircleShape),
                    contentScale = ContentScale.Crop
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(MaterialTheme.colorScheme.surfaceVariant, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Android, null, tint = Color(0xFF3DDC84))
                }
            }
            Spacer(Modifier.width(16.dp))
            Column {
                Text(
                    app.label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    app.packageName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ZygiskAppItem(
    entry: ZygiskAppEntry,
    appInfo: AppInfo?,
    assignedScripts: List<DownloadedScript>,
    onDelete: () -> Unit,
    onSelectScript: () -> Unit
) {
    val iconBitmap = remember(appInfo) {
        try {
            appInfo?.icon?.toBitmap()?.asImageBitmap()
        } catch (_: Exception) {
            null
        }
    }

    ReShiftCard {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (iconBitmap != null) {
                Image(
                    bitmap = iconBitmap,
                    contentDescription = null,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(8.dp)),
                    contentScale = ContentScale.Crop
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Android, null, tint = Color(0xFF3DDC84))
                }
            }

            Spacer(Modifier.width(16.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = appInfo?.label ?: entry.packageName,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (appInfo != null) {
                    Text(
                        text = entry.packageName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(Modifier.height(6.dp))

                if (assignedScripts.isEmpty()) {
                    Surface(
                        onClick = onSelectScript,
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.2f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                Icons.Default.Add,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "Load Script",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                } else {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        items(assignedScripts) { script ->
                            Surface(
                                onClick = onSelectScript,
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f))
                            ) {
                                Text(
                                    text = script.name,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                        item {
                            Surface(
                                onClick = onSelectScript,
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
                            ) {
                                Icon(
                                    Icons.Default.Add,
                                    contentDescription = "Edit Scripts",
                                    modifier = Modifier.padding(4.dp).size(14.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.width(8.dp))

            IconButton(onClick = onDelete) {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = "Delete",
                    tint = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}
