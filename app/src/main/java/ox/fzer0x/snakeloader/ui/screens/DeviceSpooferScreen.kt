package ox.fzer0x.snakeloader.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AdsClick
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import io.github.libxposed.service.HookedTarget
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import ox.fzer0x.snakeloader.AppInfo
import ox.fzer0x.snakeloader.SettingsManager
import ox.fzer0x.snakeloader.spoofer.DeviceProfile
import ox.fzer0x.snakeloader.spoofer.DeviceSpooferPresets
import ox.fzer0x.snakeloader.ui.components.*
import ox.fzer0x.snakeloader.ui.theme.CyanAccent
import ox.fzer0x.snakeloader.ui.theme.PurpleAccent
import ox.fzer0x.snakeloader.ui.theme.SuccessGreen
import ox.fzer0x.snakeloader.ui.viewmodels.DeviceSpooferViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceSpooferScreen(
    viewModel: DeviceSpooferViewModel,
    onBack: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsState()
    val xposedState by viewModel.xposedState.collectAsState()
    val settingsManager: SettingsManager = koinInject()
    val isBeginnerMode by settingsManager.beginnerModeFlow.collectAsState()
    var showTechnicalDetails by remember(isBeginnerMode) { mutableStateOf(!isBeginnerMode) }
    var showAppPicker by remember { mutableStateOf(false) }
    var showWidevineEditDialog by remember { mutableStateOf(false) }
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        viewModel.refreshXposedState()
    }

    LaunchedEffect(xposedState.lastStatusMessage) {
        val msg = xposedState.lastStatusMessage
        if (!msg.isNullOrBlank()) {
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            viewModel.clearXposedStatus()
        }
    }

    val selectedProfileForDialog = uiState.selectedProfile
    if (showWidevineEditDialog && selectedProfileForDialog != null) {
        var widevineInput by remember(selectedProfileForDialog.drmDeviceId) {
            mutableStateOf(selectedProfileForDialog.drmDeviceId)
        }
        AlertDialog(
            onDismissRequest = { showWidevineEditDialog = false },
            title = {
                Text(
                    text = "Widevine Device Unique ID",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Enter a 64-character hex Widevine ID (32 bytes) or any custom string (SHA-256 hashed automatically).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = widevineInput,
                        onValueChange = { widevineInput = it },
                        label = { Text("Widevine ID (Hex)") },
                        singleLine = false,
                        maxLines = 3,
                        textStyle = LocalTextStyle.current.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(
                        onClick = { widevineInput = DeviceSpooferPresets.generateRandomWidevineId() },
                        shape = ReShiftButtonShape,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Shuffle, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Generate Random 32-Byte ID", fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.updateWidevineId(widevineInput)
                        showWidevineEditDialog = false
                        Toast.makeText(context, "Widevine ID updated", Toast.LENGTH_SHORT).show()
                    },
                    enabled = widevineInput.isNotBlank()
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showWidevineEditDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showAppPicker) {
        SpooferAppPickerDialog(
            mappedPackages = uiState.packageMappings.keys,
            scopePackages = xposedState.scopePackages,
            xposedConnected = xposedState.isConnected,
            onDismiss = { showAppPicker = false },
            onAppSelected = { app, alsoRequestScope ->
                showAppPicker = false
                viewModel.addTargetApp(
                    packageName = app.packageName,
                    appLabel = app.label,
                    alsoRequestScope = alsoRequestScope
                )
            }
        )
    }

    Scaffold(
        topBar = {
            ReShiftTopAppBar(
                title = "HARDWARE SPOOFER",
                subtitle = "Dynamic Fingerprint Anonymizer",
                onBack = onBack,
                actions = {
                    HelpInfoButton(topic = ReShiftHelpTopics.HardwareSpoofer)
                    IconButton(onClick = { viewModel.randomizeCurrentProfile() }) {
                        Icon(
                            imageVector = Icons.Default.Shuffle,
                            contentDescription = "Randomize Profile",
                            tint = CyanAccent
                        )
                    }
                }
            )
        }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item { Spacer(Modifier.height(4.dp)) }

            if (isBeginnerMode) {
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                        shape = ReShiftChipShape,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                Icons.Default.Lightbulb,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Quick Guide: 1) Turn on the Spoofer below · 2) Pick a phone preset · 3) Enable ReShift in LSPosed for your target app, then restart that app.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }

            // 1. Engine Master Toggle & Status Card
            item {
                ReShiftCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.Security,
                                    contentDescription = null,
                                    tint = if (uiState.isEngineEnabled) SuccessGreen else MaterialTheme.colorScheme.outline,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = if (uiState.isEngineEnabled) "Spoofer Engine Active" else "Spoofer Engine Disabled",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "LSPosed / Xposed ART Hooks",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(
                            checked = uiState.isEngineEnabled,
                            onCheckedChange = { viewModel.toggleEngine(it) }
                        )
                    }
                }
            }

            // 1b. Target Apps Picker & libxposed API 102 Scope Card
            item {
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            SectionHeader(title = "TARGET APPS & SCOPE (API 102)")
                        }
                        TextButton(
                            onClick = { showAppPicker = true },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.heightIn(min = 32.dp)
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp), tint = CyanAccent)
                            Spacer(Modifier.width(4.dp))
                            Text("Add App", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = CyanAccent, maxLines = 1)
                        }
                    }
                    val missingScope = uiState.packageMappings.keys.filter { it !in xposedState.scopePackages }
                    if (xposedState.isConnected && missingScope.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            OutlinedButton(
                                onClick = { viewModel.requestAppScope(missingScope) },
                                shape = ReShiftChipShape,
                                border = BorderStroke(1.dp, PurpleAccent.copy(alpha = 0.6f)),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                modifier = Modifier.height(28.dp)
                            ) {
                                Text(
                                    text = "Request All (${missingScope.size})",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = PurpleAccent,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    ReShiftCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (uiState.packageMappings.isEmpty()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "No target apps mapped yet",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = "Pick apps to assign the active profile and request LSPosed API 102 scope.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Button(
                                        onClick = { showAppPicker = true },
                                        shape = ReShiftButtonShape,
                                        colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = Color.Black),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                    ) {
                                        Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Pick App", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            } else {
                                uiState.packageMappings.entries.toList().forEachIndexed { index, (pkg, profileId) ->
                                    if (index > 0) {
                                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))
                                    }
                                    val profileName = uiState.profiles.firstOrNull { it.profileId == profileId }?.name ?: profileId
                                    val inScope = pkg in xposedState.scopePackages
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                            Text(
                                                text = pkg,
                                                style = MaterialTheme.typography.bodySmall,
                                                fontFamily = FontFamily.Monospace,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Spacer(Modifier.height(2.dp))
                                            Text(
                                                text = "Profile: $profileName",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Surface(
                                                onClick = {
                                                    if (!inScope) {
                                                        viewModel.requestAppScope(listOf(pkg))
                                                    } else {
                                                        viewModel.removeAppScope(listOf(pkg))
                                                    }
                                                },
                                                shape = ReShiftChipShape,
                                                color = if (inScope) SuccessGreen.copy(alpha = 0.16f) else PurpleAccent.copy(alpha = 0.16f),
                                                border = BorderStroke(
                                                    1.dp,
                                                    if (inScope) SuccessGreen.copy(alpha = 0.6f) else PurpleAccent.copy(alpha = 0.6f)
                                                )
                                            ) {
                                                Text(
                                                    text = if (inScope) "In Scope" else "Req Scope",
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = if (inScope) SuccessGreen else PurpleAccent,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                                )
                                            }
                                            IconButton(
                                                onClick = { viewModel.mapPackageToProfile(pkg, null) },
                                                modifier = Modifier.size(28.dp)
                                            ) {
                                                Icon(
                                                    Icons.Default.Delete,
                                                    contentDescription = "Remove $pkg",
                                                    tint = MaterialTheme.colorScheme.error.copy(alpha = 0.8f),
                                                    modifier = Modifier.size(16.dp)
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

            // 1c. libxposed API 102 Service & Hot Reload Card
            item {
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SectionHeader(title = "LIBXPOSED API 102 & HOT RELOAD")
                        IconButton(
                            onClick = { viewModel.refreshXposedState() },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                Icons.Default.Refresh,
                                contentDescription = "Refresh XposedService",
                                tint = CyanAccent,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    ReShiftCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (xposedState.isConnected) {
                                            "${xposedState.frameworkName} ${xposedState.frameworkVersion}".trim()
                                        } else {
                                            "XposedService Disconnected"
                                        },
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = if (xposedState.isConnected) SuccessGreen else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = if (xposedState.isConnected) {
                                            "API ${xposedState.apiVersion} · Scope: ${xposedState.scopePackages.size} · RemotePrefs: ${if (xposedState.supportsRemotePrefs) "ON" else "OFF"}"
                                        } else {
                                            "Enable ReShift in LSPosed/libxposed Manager for requestScope & hot reload."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Button(
                                    onClick = { viewModel.hotReloadAll() },
                                    enabled = xposedState.isConnected && xposedState.supportsApi102 && !xposedState.isHotReloading,
                                    shape = ReShiftButtonShape,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = PurpleAccent,
                                        contentColor = Color.White
                                    ),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    modifier = Modifier.height(34.dp)
                                ) {
                                    if (xposedState.isHotReloading) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(14.dp),
                                            strokeWidth = 2.dp,
                                            color = Color.White
                                        )
                                    } else {
                                        Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(14.dp))
                                    }
                                    Spacer(Modifier.width(4.dp))
                                    Text("Hot Reload", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }

                            if (xposedState.runningTargets.isNotEmpty()) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))
                                Text(
                                    text = "Running Hooked Targets (${xposedState.runningTargets.size})",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = CyanAccent
                                )
                                xposedState.runningTargets.forEach { target ->
                                    val stateColor = when (target.state) {
                                        HookedTarget.State.UP_TO_DATE -> SuccessGreen
                                        HookedTarget.State.STALE -> Color(0xFFFFB300)
                                        HookedTarget.State.RELOADING -> CyanAccent
                                        HookedTarget.State.FAILED -> MaterialTheme.colorScheme.error
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                            Text(
                                                text = target.processName,
                                                style = MaterialTheme.typography.bodySmall,
                                                fontFamily = FontFamily.Monospace,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "PID ${target.pid} · UID ${target.uid} · v${target.loadedVersionCode}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                fontSize = 10.sp
                                            )
                                        }
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Surface(
                                                shape = ReShiftChipShape,
                                                color = stateColor.copy(alpha = 0.15f),
                                                border = BorderStroke(1.dp, stateColor.copy(alpha = 0.5f))
                                            ) {
                                                Text(
                                                    text = target.state.name,
                                                    fontSize = 9.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = stateColor,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
                                            }
                                            IconButton(
                                                onClick = { viewModel.hotReloadTarget(target) },
                                                enabled = !xposedState.isHotReloading,
                                                modifier = Modifier.size(26.dp)
                                            ) {
                                                Icon(
                                                    Icons.Default.Sync,
                                                    contentDescription = "Hot reload ${target.processName}",
                                                    tint = PurpleAccent,
                                                    modifier = Modifier.size(16.dp)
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

            // 2. Preset Quick Selection Chips
            item {
                Column {
                    SectionHeader(title = "PRESET PROFILES")
                    Spacer(Modifier.height(8.dp))
                    LazyRow(
                        contentPadding = PaddingValues(vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(DeviceSpooferPresets.ALL_PRESETS) { preset ->
                            val activeProfile = uiState.selectedProfile
                            val isSelected = activeProfile != null &&
                                    (activeProfile.model == preset.model || activeProfile.name.contains(preset.name))

                            Surface(
                                onClick = { viewModel.applyPreset(preset) },
                                shape = ReShiftChipShape,
                                color = if (isSelected) CyanAccent.copy(alpha = 0.15f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                border = BorderStroke(
                                    width = 1.dp,
                                    color = if (isSelected) CyanAccent else MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                                )
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = if (isSelected) Icons.Default.Check else Icons.Default.PhoneAndroid,
                                        contentDescription = null,
                                        tint = if (isSelected) CyanAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = preset.name,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (isSelected) CyanAccent else MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 3. Active Profile Detail Cards ("Kästen")
            val profile = uiState.selectedProfile
            if (profile != null) {
                // Header Card
                item {
                    ReShiftCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.AutoAwesome,
                                        contentDescription = null,
                                        tint = PurpleAccent,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = "ACTIVE FINGERPRINT",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = PurpleAccent,
                                        letterSpacing = 1.sp
                                    )
                                }

                                Button(
                                    onClick = { viewModel.randomizeCurrentProfile() },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = CyanAccent,
                                        contentColor = Color.Black
                                    ),
                                    shape = ReShiftButtonShape,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    modifier = Modifier.height(32.dp)
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Randomize", fontWeight = FontWeight.Bold, fontSize = 11.sp)
                                }
                            }

                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))

                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = profile.name,
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 18.sp,
                                    lineHeight = 22.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = "${profile.manufacturer} ${profile.model} • Android ${profile.releaseVersion}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                if (isBeginnerMode) {
                    item {
                        OutlinedButton(
                            onClick = { showTechnicalDetails = !showTechnicalDetails },
                            modifier = Modifier.fillMaxWidth(),
                            shape = ReShiftButtonShape
                        ) {
                            Text(
                                if (showTechnicalDetails) "Hide Technical Device Properties" else "Show Technical Device Properties",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp
                            )
                            Spacer(Modifier.width(6.dp))
                            Icon(
                                if (showTechnicalDetails) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                if (showTechnicalDetails) {
                // Box 1: Anonymized Unique Identifiers & Google Ads ID
                item {
                    SectionHeader(title = "SPOOFED IDENTIFIERS & AD TRACKING")
                }

                item {
                    ReShiftCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.AdsClick, contentDescription = null, tint = CyanAccent, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "Google Advertising & System IDs",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                            SpooferIdentifierBox(
                                label = "Google Advertising ID (GAID)",
                                value = profile.advertisingId,
                                context = context
                            )

                            SpooferIdentifierBox(
                                label = "Android ID",
                                value = profile.androidId,
                                context = context
                            )

                            SpooferIdentifierBox(
                                label = "GSF ID (Google Services Framework)",
                                value = profile.gsfId,
                                context = context
                            )

                            SpooferIdentifierBox(
                                label = "IMEI",
                                value = profile.imei,
                                context = context
                            )

                            // Dedicated Widevine DRM ID Controls
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Widevine DRM ID (MediaDrm)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                                    )
                                    Switch(
                                        checked = profile.isWidevineSpoofEnabled,
                                        onCheckedChange = { viewModel.setWidevineSpoofEnabled(it) }
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Security Level",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        listOf("L1", "L3").forEach { level ->
                                            val isLevelSelected = profile.resolvedWidevineSecurityLevel == level
                                            Surface(
                                                onClick = { viewModel.setWidevineSecurityLevel(level) },
                                                shape = ReShiftChipShape,
                                                color = if (isLevelSelected) CyanAccent.copy(alpha = 0.2f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                                border = BorderStroke(
                                                    1.dp,
                                                    if (isLevelSelected) CyanAccent else MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                                                )
                                            ) {
                                                Text(
                                                    text = level,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = if (isLevelSelected) CyanAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                                                )
                                            }
                                        }
                                    }
                                }

                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = profile.drmDeviceId,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Medium,
                                            color = if (profile.isWidevineSpoofEnabled) CyanAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.weight(1f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        IconButton(
                                            onClick = { viewModel.randomizeWidevineId() },
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.Shuffle,
                                                contentDescription = "Randomize Widevine ID",
                                                tint = CyanAccent,
                                                modifier = Modifier.size(15.dp)
                                            )
                                        }
                                        IconButton(
                                            onClick = { showWidevineEditDialog = true },
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.Edit,
                                                contentDescription = "Edit Widevine ID",
                                                tint = PurpleAccent,
                                                modifier = Modifier.size(15.dp)
                                            )
                                        }
                                        IconButton(
                                            onClick = { copyToClipboard(context, "Widevine DRM ID", profile.drmDeviceId) },
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.ContentCopy,
                                                contentDescription = "Copy Widevine DRM ID",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(14.dp)
                                            )
                                        }
                                    }
                                }
                            }

                            SpooferIdentifierBox(
                                label = "Serial Number",
                                value = profile.serial,
                                context = context
                            )

                            SpooferIdentifierBox(
                                label = "MAC Address",
                                value = profile.macAddress,
                                context = context
                            )
                        }
                    }
                }

                // Box 2: Hardware Specifications
                item {
                    SectionHeader(title = "HARDWARE SPECIFICATIONS")
                }

                item {
                    ReShiftCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.PhoneAndroid, contentDescription = null, tint = PurpleAccent, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "Device Hardware & Board",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                            SpooferFieldRow(label = "Brand / Manufacturer", value = "${profile.brand} / ${profile.manufacturer}")
                            SpooferFieldRow(label = "Model", value = profile.model)
                            SpooferFieldRow(label = "Device / Product", value = "${profile.device} (${profile.product})")
                            SpooferFieldRow(label = "Hardware / Board", value = "${profile.hardware} / ${profile.board}")
                        }
                    }
                }

                // Box 3: OS Build & Fingerprint
                item {
                    SectionHeader(title = "SYSTEM & BUILD FINGERPRINT")
                }

                item {
                    ReShiftCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Fingerprint, contentDescription = null, tint = SuccessGreen, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "Android OS & Build Fingerprint",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                            SpooferFieldRow(label = "Android Version", value = "Android ${profile.releaseVersion} (API ${profile.sdkInt})")
                            SpooferFieldRow(label = "Security Patch", value = profile.securityPatch)

                            Column(modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                                Text(
                                    text = "Build Fingerprint",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.height(4.dp))
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                    shape = ReShiftChipShape,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(10.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = profile.fingerprint,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            color = CyanAccent,
                                            modifier = Modifier.weight(1f)
                                        )
                                        IconButton(
                                            onClick = {
                                                copyToClipboard(context, "Build Fingerprint", profile.fingerprint)
                                            },
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.ContentCopy,
                                                contentDescription = "Copy Fingerprint",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(14.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Box 4: GPU & Render Engine
                item {
                    SectionHeader(title = "GRAPHICS ENGINE")
                }

                item {
                    ReShiftCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Memory, contentDescription = null, tint = CyanAccent, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "OpenGL & GPU Renderer",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                            SpooferFieldRow(label = "GL Vendor", value = profile.glVendor)
                            SpooferFieldRow(label = "GL Renderer", value = profile.glRenderer)
                        }
                    }
                }

                // Box 5: Native Spoofer 2.0 (ByteHook PLT/GOT Controls)
                item {
                    SectionHeader(title = "NATIVE SPOOFER 2.0 (C/C++ PLT/GOT)")
                }

                item {
                    ReShiftCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Default.Security,
                                    contentDescription = null,
                                    tint = SuccessGreen,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "Native libc, GPU & /proc Protection",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                            val nativeMasterEnabled = profile.enableNativeHooks != false
                            NativeSpooferToggleRow(
                                title = "Enable Native C/C++ Hooks",
                                subtitle = "Disable for Java-Only Mode (avoids libc/linker hooks on sensitive apps)",
                                checked = nativeMasterEnabled,
                                onCheckedChange = { enabled ->
                                    viewModel.saveProfile(profile.copy(enableNativeHooks = enabled))
                                }
                            )

                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))

                            NativeSpooferToggleRow(
                                title = "Native GPU Spoofing",
                                subtitle = "Hooks glGetString, eglQueryString & Vulkan device properties",
                                checked = profile.isNativeGpuSpoofEnabled,
                                enabled = nativeMasterEnabled,
                                onCheckedChange = { enabled ->
                                    viewModel.saveProfile(profile.copy(spoofNativeGpu = enabled))
                                }
                            )

                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))

                            NativeSpooferToggleRow(
                                title = "/proc & Root Stealth",
                                subtitle = "Filters /proc/self/maps, TracerPid=0, /proc/cpuinfo, su/frida paths & uname()",
                                checked = profile.isProcAndRootHidingEnabled,
                                enabled = nativeMasterEnabled,
                                onCheckedChange = { enabled ->
                                    viewModel.saveProfile(profile.copy(hideProcAndRoot = enabled))
                                }
                            )

                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))

                            NativeSpooferToggleRow(
                                title = "Verified Boot & Security Props",
                                subtitle = "Spoofs verifiedbootstate=green, flash.locked=1, debuggable=0 & release-keys",
                                checked = profile.isVerifiedBootSpoofEnabled,
                                enabled = nativeMasterEnabled,
                                onCheckedChange = { enabled ->
                                    viewModel.saveProfile(profile.copy(spoofVerifiedBoot = enabled))
                                }
                            )
                        }
                    }
                }
                }
            }

            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun NativeSpooferToggleRow(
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
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
            )
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange
        )
    }
}

@Composable
private fun SpooferIdentifierBox(
    label: String,
    value: String,
    context: Context
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(2.dp))
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Medium,
                    color = CyanAccent,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                IconButton(
                    onClick = { copyToClipboard(context, label, value) },
                    modifier = Modifier.size(24.dp)
                ) {
                    Icon(
                        Icons.Default.ContentCopy,
                        contentDescription = "Copy $label",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SpooferFieldRow(
    label: String,
    value: String,
    isMonospace: Boolean = false
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.45f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            fontFamily = if (isMonospace) FontFamily.Monospace else FontFamily.Default,
            color = if (isMonospace) CyanAccent else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(0.55f)
        )
    }
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newPlainText(label, text)
    clipboard.setPrimaryClip(clip)
    Toast.makeText(context, "$label copied to clipboard!", Toast.LENGTH_SHORT).show()
}

@Composable
private fun SpooferAppPickerDialog(
    mappedPackages: Set<String>,
    scopePackages: Set<String>,
    xposedConnected: Boolean,
    onDismiss: () -> Unit,
    onAppSelected: (app: AppInfo, alsoRequestScope: Boolean) -> Unit
) {
    val context = LocalContext.current
    var searchQuery by remember { mutableStateOf("") }
    var installedApps by remember { mutableStateOf<List<AppInfo>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var showSystemApps by remember { mutableStateOf(false) }
    var requestScopeOnSelect by remember(xposedConnected) { mutableStateOf(xposedConnected) }
    val coroutineScope = rememberCoroutineScope()

    LaunchedEffect(showSystemApps) {
        coroutineScope.launch {
            isLoading = true
            installedApps = loadInstalledApps(context, includeSystemApps = showSystemApps)
            isLoading = false
        }
    }

    val filteredApps = remember(searchQuery, installedApps) {
        val trimmed = searchQuery.trim()
        if (trimmed.isEmpty()) {
            installedApps
        } else {
            val compactQuery = trimmed.replace(" ", "")
            installedApps.filter { app ->
                app.label.contains(trimmed, ignoreCase = true) ||
                    app.packageName.contains(trimmed, ignoreCase = true) ||
                    app.label.replace(" ", "").contains(compactQuery, ignoreCase = true) ||
                    app.packageName.contains(compactQuery, ignoreCase = true)
            }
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
                    placeholder = { Text("Search app name or package...") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Default.Close, contentDescription = "Clear search")
                            }
                        }
                    },
                    singleLine = true,
                    shape = ReShiftButtonShape
                )

                Spacer(Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (xposedConnected) {
                            "Request LSPosed scope (API 102)"
                        } else {
                            "XposedService offline (mapping only)"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (xposedConnected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = requestScopeOnSelect && xposedConnected,
                        enabled = xposedConnected,
                        onCheckedChange = { requestScopeOnSelect = it }
                    )
                }

                Spacer(Modifier.height(8.dp))

                if (isLoading) {
                    Box(
                        modifier = Modifier.fillMaxWidth().height(200.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(strokeWidth = 3.dp)
                    }
                } else if (filteredApps.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxWidth().height(160.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "No apps matching \"$searchQuery\"",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp).weight(1f, fill = false),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(filteredApps, key = { it.packageName }) { app ->
                            val isMapped = app.packageName in mappedPackages
                            val inScope = app.packageName in scopePackages
                            SpooferAppPickerRow(
                                app = app,
                                isMapped = isMapped,
                                inScope = inScope,
                                onClick = { onAppSelected(app, requestScopeOnSelect && xposedConnected) }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, shape = ReShiftButtonShape) {
                Text("Cancel")
            }
        },
        shape = ReShiftDialogShape
    )
}

@Composable
private fun SpooferAppPickerRow(
    app: AppInfo,
    isMapped: Boolean,
    inScope: Boolean,
    onClick: () -> Unit
) {
    val iconBitmap = remember(app.packageName) {
        try {
            app.icon?.toBitmap()?.asImageBitmap()
        } catch (_: Exception) {
            null
        }
    }

    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = ReShiftChipShape,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        border = if (isMapped) BorderStroke(1.dp, CyanAccent.copy(alpha = 0.5f)) else null
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (iconBitmap != null) {
                Image(
                    bitmap = iconBitmap,
                    contentDescription = null,
                    modifier = Modifier.size(36.dp).clip(CircleShape),
                    contentScale = ContentScale.Crop
                )
            } else {
                Box(
                    modifier = Modifier.size(36.dp).background(MaterialTheme.colorScheme.surfaceVariant, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Android, contentDescription = null, tint = Color(0xFF3DDC84))
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = app.label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = app.packageName,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (isMapped || inScope) {
                Spacer(Modifier.width(6.dp))
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (isMapped) {
                        Text("MAPPED", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = CyanAccent)
                    }
                    if (inScope) {
                        Text("SCOPE", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = SuccessGreen)
                    }
                }
            }
        }
    }
}
