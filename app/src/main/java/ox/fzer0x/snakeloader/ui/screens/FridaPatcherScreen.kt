package ox.fzer0x.snakeloader.ui.screens

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.core.content.FileProvider
import ox.fzer0x.snakeloader.patcher.FridaApkPatcherEngine
import ox.fzer0x.snakeloader.patcher.GadgetInjectionMethod
import ox.fzer0x.snakeloader.patcher.GadgetInteractionMode
import ox.fzer0x.snakeloader.patcher.GadgetOnLoad
import ox.fzer0x.snakeloader.patcher.GadgetPortConflict
import ox.fzer0x.snakeloader.patcher.GadgetRuntime
import ox.fzer0x.snakeloader.patcher.GadgetSourcePreset
import ox.fzer0x.snakeloader.ui.components.ReShiftButtonShape
import ox.fzer0x.snakeloader.ui.components.ReShiftCardShape
import ox.fzer0x.snakeloader.ui.theme.SuccessGreen
import ox.fzer0x.snakeloader.ui.theme.WarningOrange
import ox.fzer0x.snakeloader.ui.viewmodels.FridaPatcherViewModel
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FridaPatcherScreen(
    viewModel: FridaPatcherViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current

    val inspection by viewModel.inspection.collectAsState()
    val selectedAbis by viewModel.selectedAbis.collectAsState()
    val selectedTargetSo by viewModel.selectedTargetSo.collectAsState()
    val gadgetLibName by viewModel.gadgetLibName.collectAsState()
    val embeddedScriptName by viewModel.embeddedScriptName.collectAsState()
    val gadgetSourcePreset by viewModel.gadgetSourcePreset.collectAsState()
    val customGadgetRepoOrUrl by viewModel.customGadgetRepoOrUrl.collectAsState()
    val requestedGadgetVersion by viewModel.requestedGadgetVersion.collectAsState()
    val mode by viewModel.mode.collectAsState()
    val listenAddress by viewModel.listenAddress.collectAsState()
    val listenPort by viewModel.listenPort.collectAsState()
    val onLoad by viewModel.onLoad.collectAsState()
    val runtime by viewModel.runtime.collectAsState()
    val onPortConflict by viewModel.onPortConflict.collectAsState()
    val scriptDirectoryPath by viewModel.scriptDirectoryPath.collectAsState()
    val manifestOptions by viewModel.manifestOptions.collectAsState()
    val patchGadgetSoname by viewModel.patchGadgetSoname.collectAsState()
    val injectionMethod by viewModel.injectionMethod.collectAsState()
    val prependDtNeeded by viewModel.prependDtNeeded.collectAsState()
    val customKeystoreFile by viewModel.customKeystoreFile.collectAsState()
    val customKeystoreStorePass by viewModel.customKeystoreStorePass.collectAsState()
    val customKeystoreAlias by viewModel.customKeystoreAlias.collectAsState()
    val customKeystoreKeyPass by viewModel.customKeystoreKeyPass.collectAsState()
    val customKeystoreStatus by viewModel.customKeystoreStatus.collectAsState()
    val signingOptions by viewModel.signingOptions.collectAsState()
    val availableScripts by viewModel.availableScripts.collectAsState()
    val selectedScriptIds by viewModel.selectedScriptIds.collectAsState()
    val customGadgetFile by viewModel.customGadgetFile.collectAsState()
    val installedApps by viewModel.installedApps.collectAsState()
    val isInspecting by viewModel.isInspecting.collectAsState()
    val isPatching by viewModel.isPatching.collectAsState()
    val isInstalling by viewModel.isInstalling.collectAsState()
    val progress by viewModel.progress.collectAsState()
    val statusText by viewModel.statusText.collectAsState()
    val logs by viewModel.logs.collectAsState()
    val lastOutcome by viewModel.lastOutcome.collectAsState()
    val errorMessage by viewModel.errorMessage.collectAsState()
    val detectedObbFiles by viewModel.detectedObbFiles.collectAsState()
    val hasObbBackup by viewModel.hasObbBackup.collectAsState()
    val extractedXapkObbFiles by viewModel.extractedXapkObbFiles.collectAsState()
    val isXapkSource by viewModel.isXapkSource.collectAsState()
    val xapkManifest by viewModel.xapkManifest.collectAsState()
    val obbStatusMessage by viewModel.obbStatusMessage.collectAsState()

    var showInstalledAppPicker by remember { mutableStateOf(false) }
    var appSearchQuery by remember { mutableStateOf("") }
    var showScriptMenu by remember { mutableStateOf(false) }

    val apkPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importApkFromUri(context, uri)
    }

    val gadgetPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importCustomGadgetFromUri(context, uri)
    }

    val keystorePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importCustomKeystoreFromUri(context, uri)
    }

    LaunchedEffect(Unit) {
        viewModel.refreshScripts()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Frida APK Patcher", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Text(
                            "Embed Frida Gadget (DT_NEEDED + 4KB Align + v1/v2/v3 Sign)",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 12.dp)
        ) {
            // 1. SELECT SOURCE APK
            item {
                Card(shape = ReShiftCardShape, modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text("1. Target APK / XAPK / Split Bundle", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    apkPickerLauncher.launch(arrayOf("*/*"))
                                },
                                enabled = !isPatching && !isInspecting,
                                shape = ReShiftButtonShape,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.FolderOpen, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Pick .APK/.XAPK", fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            OutlinedButton(
                                onClick = {
                                    viewModel.loadInstalledApps(context)
                                    showInstalledAppPicker = true
                                },
                                enabled = !isPatching && !isInspecting,
                                shape = ReShiftButtonShape,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.Apps, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Installed App", fontSize = 12.sp)
                            }
                        }

                        if (isInspecting) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }

                        inspection?.let { insp ->
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Text(
                                        text = insp.appLabel ?: insp.apkFile.name,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp
                                    )
                                    if (!insp.packageName.isNullOrBlank()) {
                                        Text(
                                            text = insp.packageName,
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    Text(
                                        text = "Size: ${insp.fileSizeBytes / (1024 * 1024)} MB • ABIs: ${insp.abis.joinToString().ifBlank { "None (pure DEX)" }}",
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (isXapkSource) {
                                        val verInfo = xapkManifest?.let { m ->
                                            listOfNotNull(m.versionName?.let { "v$it" }, m.versionCode?.let { "($it)" }).joinToString(" ")
                                        }.orEmpty()
                                        Text(
                                            text = "XAPK Archive${if (verInfo.isNotBlank()) " $verInfo" else ""}: ${insp.allApkFiles.size} APK(s) + ${extractedXapkObbFiles.size} OBB(s) — outputs patched .XAPK",
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.primary,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    } else if (insp.isSplitBundle) {
                                        Text(
                                            text = "Split-APK Bundle: ${insp.allApkFiles.size} APKs (base + ${insp.splitApkFiles.size} split(s)) — all splits will be co-signed",
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.primary,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                    if (insp.detectedFrameworks.isNotEmpty()) {
                                        Text(
                                            text = "Detected: ${insp.detectedFrameworks.joinToString(" • ")}",
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.tertiary,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                    insp.manifestInfo?.let { mInfo ->
                                        Text(
                                            text = "Manifest: INTERNET=${if (mInfo.hasInternetPermission) "Yes" else "NO"} • debuggable=${mInfo.isDebuggable ?: false} • extractNativeLibs=${mInfo.extractNativeLibs ?: "auto"}${mInfo.minSdkVersion?.let { " • minSdk=$it" } ?: ""}",
                                            fontSize = 10.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = if (!mInfo.hasInternetPermission) WarningOrange else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    insp.originalCertSha256?.let { fp ->
                                        Text(
                                            text = "Original Cert SHA-256: ${fp.take(29)}...",
                                            fontSize = 10.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    insp.originalSigningBlock?.let { blk ->
                                        Text(
                                            text = "Original Signing Block: ${blk.describeBlockIds().joinToString(", ")} (${blk.blockSize} B)",
                                            fontSize = 10.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (insp.alreadyHasFridaGadget) {
                                        Text(
                                            text = "Note: APK already contains a frida-gadget library (will be updated).",
                                            fontSize = 11.sp,
                                            color = WarningOrange,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                    if (detectedObbFiles.isNotEmpty() || hasObbBackup || extractedXapkObbFiles.isNotEmpty()) {
                                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                                        Text(
                                            text = when {
                                                hasObbBackup -> "OBB Backup Active: will auto-restore after installing patched APK."
                                                extractedXapkObbFiles.isNotEmpty() -> "XAPK OBB(s) Extracted (${extractedXapkObbFiles.size}): will auto-deploy after install."
                                                else -> "OBB Game Data Detected (${detectedObbFiles.joinToString()}): back up BEFORE uninstalling original to avoid black screen!"
                                            },
                                            fontSize = 11.sp,
                                            color = if (hasObbBackup || extractedXapkObbFiles.isNotEmpty()) SuccessGreen else WarningOrange,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            if (detectedObbFiles.isNotEmpty() && !hasObbBackup) {
                                                Button(
                                                    onClick = { viewModel.backupObbForCurrentApp() },
                                                    shape = ReShiftButtonShape,
                                                    modifier = Modifier.weight(1f)
                                                ) {
                                                    Icon(Icons.Default.Backup, null, modifier = Modifier.size(15.dp))
                                                    Spacer(Modifier.width(6.dp))
                                                    Text("Backup OBB", fontSize = 11.sp)
                                                }
                                            }
                                            if (hasObbBackup || extractedXapkObbFiles.isNotEmpty()) {
                                                OutlinedButton(
                                                    onClick = { viewModel.restoreObbForCurrentApp() },
                                                    shape = ReShiftButtonShape,
                                                    modifier = Modifier.weight(1f)
                                                ) {
                                                    Icon(Icons.Default.Restore, null, modifier = Modifier.size(15.dp))
                                                    Spacer(Modifier.width(6.dp))
                                                    Text("Restore / Deploy OBB", fontSize = 11.sp)
                                                }
                                            }
                                        }
                                        obbStatusMessage?.let { msg ->
                                            Text(
                                                text = msg,
                                                fontSize = 10.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 2. INJECTION METHOD, TARGET ABI & NATIVE LIBRARY (.so)
            if (inspection != null) {
                item {
                    val insp = inspection!!
                    val availableAbis = remember(insp, injectionMethod) {
                        if (insp.abis.isNotEmpty()) insp.abis
                        else listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
                    }
                    val availableLibsForSelected = remember(insp, selectedAbis) {
                        selectedAbis.flatMap { insp.nativeLibsByAbi[it].orEmpty() }
                            .distinct()
                            .filterNot { it.contains("frida-gadget", ignoreCase = true) }
                    }
                    Card(shape = ReShiftCardShape, modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text("2. Injection Method & Target ABI", fontWeight = FontWeight.Bold, fontSize = 14.sp)

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                GadgetInjectionMethod.entries.forEach { method ->
                                    val enabled = method != GadgetInjectionMethod.ELF_DT_NEEDED || insp.abis.isNotEmpty()
                                    FilterChip(
                                        selected = injectionMethod == method,
                                        enabled = enabled,
                                        onClick = { viewModel.setInjectionMethod(method) },
                                        label = { Text(method.label, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }

                            if (injectionMethod == GadgetInjectionMethod.DEX_CONTENT_PROVIDER) {
                                Text(
                                    "Pure Java/Kotlin DEX Loader: injects GadgetInitProvider (classesN.dex + AndroidManifest <provider>) to call System.loadLibrary() before Application.onCreate().",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            } else {
                                Text(
                                    "Select ABI(s) and the native .so library that loads on startup (e.g. libil2cpp.so, libUE4.so, libmain.so):",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(availableAbis) { abi ->
                                    FilterChip(
                                        selected = abi in selectedAbis,
                                        onClick = { viewModel.toggleAbi(abi) },
                                        label = { Text(abi, fontSize = 12.sp, fontFamily = FontFamily.Monospace) }
                                    )
                                }
                            }

                            if (injectionMethod == GadgetInjectionMethod.ELF_DT_NEEDED && availableLibsForSelected.isNotEmpty()) {
                                Text("Target .so Library (${availableLibsForSelected.size} found):", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(availableLibsForSelected.take(25)) { soName ->
                                        val isRecommended = soName == insp.recommendedTargetLib
                                        FilterChip(
                                            selected = selectedTargetSo == soName,
                                            onClick = { viewModel.setTargetSo(soName) },
                                            label = {
                                                Text(
                                                    text = if (isRecommended) "$soName ★" else soName,
                                                    fontSize = 11.sp,
                                                    fontFamily = FontFamily.Monospace
                                                )
                                            }
                                        )
                                    }
                                }
                                FilterChip(
                                    selected = prependDtNeeded,
                                    onClick = { viewModel.togglePrependDtNeeded() },
                                    label = { Text("Prepend DT_NEEDED (load Gadget first before other .so deps)", fontSize = 11.sp) }
                                )
                            }
                        }
                    }
                }
            }

            // 3. FRIDA GADGET CONFIGURATION
            item {
                Card(shape = ReShiftCardShape, modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text("3. Frida Gadget Configuration", fontWeight = FontWeight.Bold, fontSize = 14.sp)

                        LazyRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(GadgetInteractionMode.entries) { m ->
                                FilterChip(
                                    selected = mode == m,
                                    onClick = { viewModel.setMode(m) },
                                    label = { Text(m.label, fontSize = 11.sp) }
                                )
                            }
                        }

                        when (mode) {
                            GadgetInteractionMode.LISTEN -> {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedTextField(
                                        value = listenAddress,
                                        onValueChange = { viewModel.setListenAddress(it) },
                                        label = { Text("Listen Address", fontSize = 11.sp) },
                                        singleLine = true,
                                        modifier = Modifier.weight(1.4f)
                                    )
                                    OutlinedTextField(
                                        value = listenPort,
                                        onValueChange = { viewModel.setListenPort(it) },
                                        label = { Text("Port", fontSize = 11.sp) },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    GadgetOnLoad.entries.forEach { opt ->
                                        FilterChip(
                                            selected = onLoad == opt,
                                            onClick = { viewModel.setOnLoad(opt) },
                                            label = { Text(opt.label, fontSize = 11.sp) },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    GadgetPortConflict.entries.forEach { opt ->
                                        FilterChip(
                                            selected = onPortConflict == opt,
                                            onClick = { viewModel.setPortConflict(opt) },
                                            label = { Text(opt.label, fontSize = 11.sp) },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                            }

                            GadgetInteractionMode.CONNECT -> {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedTextField(
                                        value = listenAddress,
                                        onValueChange = { viewModel.setListenAddress(it) },
                                        label = { Text("Host Address (PC IP)", fontSize = 11.sp) },
                                        singleLine = true,
                                        modifier = Modifier.weight(1.4f)
                                    )
                                    OutlinedTextField(
                                        value = listenPort,
                                        onValueChange = { viewModel.setListenPort(it) },
                                        label = { Text("Port", fontSize = 11.sp) },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }

                            GadgetInteractionMode.SCRIPT -> {
                                val selectedNames = availableScripts
                                    .filter { it.id in selectedScriptIds }
                                    .map { it.name }
                                Box(modifier = Modifier.fillMaxWidth()) {
                                    OutlinedButton(
                                        onClick = { showScriptMenu = true },
                                        shape = ReShiftButtonShape,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Icon(Icons.Default.Code, null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = when {
                                                selectedNames.isEmpty() -> "Select ReShift Script(s) to Bundle"
                                                selectedNames.size == 1 -> selectedNames.first()
                                                else -> "${selectedNames.size} Scripts Bundled: ${selectedNames.joinToString(" + ")}"
                                            },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    DropdownMenu(
                                        expanded = showScriptMenu,
                                        onDismissRequest = { showScriptMenu = false }
                                    ) {
                                        if (availableScripts.isEmpty()) {
                                            DropdownMenuItem(
                                                text = { Text("No modules installed — will embed default bootstrap JS") },
                                                onClick = { showScriptMenu = false }
                                            )
                                        } else {
                                            availableScripts.forEach { script ->
                                                val checked = script.id in selectedScriptIds
                                                DropdownMenuItem(
                                                    text = {
                                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                                            Checkbox(checked = checked, onCheckedChange = null)
                                                            Spacer(Modifier.width(6.dp))
                                                            Text(script.name, fontSize = 12.sp)
                                                        }
                                                    },
                                                    onClick = { viewModel.toggleScriptSelection(script.id) }
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            GadgetInteractionMode.SCRIPT_DIRECTORY -> {
                                OutlinedTextField(
                                    value = scriptDirectoryPath,
                                    onValueChange = { viewModel.setScriptDirectoryPath(it) },
                                    label = { Text("On-Device Script Directory (Hot-Reload)", fontSize = 11.sp) },
                                    supportingText = {
                                        Text(
                                            "Gadget scans & reloads .js files from this folder without repatching.",
                                            fontSize = 10.sp
                                        )
                                    },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }

                        Text("JS Engine Runtime", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            GadgetRuntime.entries.forEach { rt ->
                                FilterChip(
                                    selected = runtime == rt,
                                    onClick = { viewModel.setRuntime(rt) },
                                    label = { Text(rt.label, fontSize = 11.sp) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }

                        OutlinedTextField(
                            value = gadgetLibName,
                            onValueChange = { viewModel.setGadgetLibName(it) },
                            label = { Text("Gadget Library Name (Stealth Rename)", fontSize = 11.sp) },
                            trailingIcon = {
                                IconButton(onClick = { viewModel.generateStealthGadgetName() }) {
                                    Icon(Icons.Default.Shuffle, contentDescription = "Generate stealth gadget + script names")
                                }
                            },
                            supportingText = {
                                Text(
                                    "Config: ${FridaApkPatcherEngine.configFileNameForGadget(gadgetLibName)}",
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        if (mode == GadgetInteractionMode.SCRIPT) {
                            OutlinedTextField(
                                value = embeddedScriptName,
                                onValueChange = { viewModel.setEmbeddedScriptName(it) },
                                label = { Text("Embedded Script Name (.so disguise)", fontSize = 11.sp) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        FilterChip(
                            selected = patchGadgetSoname,
                            onClick = { viewModel.togglePatchGadgetSoname() },
                            label = { Text("Sync internal ELF DT_SONAME to renamed gadget", fontSize = 11.sp) }
                        )

                        Text("Gadget Binary Source (Official / Anti-Frida Stealth Builds)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        LazyRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(GadgetSourcePreset.entries) { preset ->
                                FilterChip(
                                    selected = gadgetSourcePreset == preset,
                                    onClick = { viewModel.setGadgetSourcePreset(preset) },
                                    label = { Text(preset.label, fontSize = 11.sp) }
                                )
                            }
                        }
                        Text(
                            text = gadgetSourcePreset.description,
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (gadgetSourcePreset == GadgetSourcePreset.CUSTOM) {
                            OutlinedTextField(
                                value = customGadgetRepoOrUrl,
                                onValueChange = { viewModel.setCustomGadgetRepoOrUrl(it) },
                                label = { Text("GitHub owner/repo or direct .so/.xz/.gz URL", fontSize = 11.sp) },
                                placeholder = { Text("e.g. Ylarod/Florida or https://.../gadget.so.xz", fontSize = 11.sp) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        OutlinedTextField(
                            value = requestedGadgetVersion,
                            onValueChange = { viewModel.setRequestedGadgetVersion(it) },
                            label = { Text("Release Tag / Version (blank = latest)", fontSize = 11.sp) },
                            placeholder = { Text("e.g. 16.5.9 (optional)", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Text("Binary AndroidManifest.xml Patches (AXML)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        LazyRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            item {
                                FilterChip(
                                    selected = manifestOptions.ensureInternetPermission,
                                    onClick = { viewModel.toggleEnsureInternet() },
                                    label = { Text("+INTERNET", fontSize = 11.sp) }
                                )
                            }
                            item {
                                FilterChip(
                                    selected = manifestOptions.forceDebuggable,
                                    onClick = { viewModel.toggleForceDebuggable() },
                                    label = { Text("debuggable=true", fontSize = 11.sp) }
                                )
                            }
                            item {
                                FilterChip(
                                    selected = manifestOptions.forceExtractNativeLibs,
                                    onClick = { viewModel.toggleForceExtractNativeLibs() },
                                    label = { Text("extractNativeLibs=true", fontSize = 11.sp) }
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { gadgetPickerLauncher.launch(arrayOf("*/*")) },
                                shape = ReShiftButtonShape,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.UploadFile, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = customGadgetFile?.name ?: "Auto-Fetch Gadget (or Pick .so)",
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (customGadgetFile != null) {
                                IconButton(onClick = { viewModel.clearCustomGadget() }) {
                                    Icon(Icons.Default.Close, contentDescription = "Clear custom gadget")
                                }
                            }
                        }

                        Text("APK Signature Scheme (v2 Spec: 0x7109871A)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChip(
                                selected = signingOptions.v1Enabled,
                                onClick = { viewModel.toggleV1Signing() },
                                label = { Text("v1 JAR", fontSize = 11.sp) },
                                modifier = Modifier.weight(1f)
                            )
                            FilterChip(
                                selected = signingOptions.v2Enabled,
                                onClick = { viewModel.toggleV2Signing() },
                                label = { Text("v2 Block", fontSize = 11.sp) },
                                modifier = Modifier.weight(1f)
                            )
                            FilterChip(
                                selected = signingOptions.v3Enabled,
                                onClick = { viewModel.toggleV3Signing() },
                                label = { Text("v3 Rotation", fontSize = 11.sp) },
                                modifier = Modifier.weight(1f)
                            )
                        }

                        // Optional Custom .JKS / .P12 Keystore
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { keystorePickerLauncher.launch(arrayOf("*/*")) },
                                shape = ReShiftButtonShape,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.Key, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = customKeystoreFile?.name ?: "Built-in Keystore (or Import .JKS/.P12)",
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (customKeystoreFile != null) {
                                IconButton(onClick = { viewModel.clearCustomKeystore() }) {
                                    Icon(Icons.Default.Close, contentDescription = "Clear custom keystore")
                                }
                            }
                        }
                        if (customKeystoreFile != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = customKeystoreStorePass,
                                    onValueChange = { viewModel.setCustomKeystoreStorePass(it) },
                                    label = { Text("Store Password", fontSize = 11.sp) },
                                    visualTransformation = PasswordVisualTransformation(),
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = customKeystoreAlias,
                                    onValueChange = { viewModel.setCustomKeystoreAlias(it) },
                                    label = { Text("Alias (auto)", fontSize = 11.sp) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = customKeystoreKeyPass,
                                    onValueChange = { viewModel.setCustomKeystoreKeyPass(it) },
                                    label = { Text("Key Password (blank=same)", fontSize = 11.sp) },
                                    visualTransformation = PasswordVisualTransformation(),
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedButton(
                                    onClick = { viewModel.validateCustomKeystore() },
                                    shape = ReShiftButtonShape
                                ) {
                                    Text("Verify", fontSize = 11.sp)
                                }
                            }
                            customKeystoreStatus?.let { ksStatus ->
                                Text(
                                    text = ksStatus,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = if (ksStatus.startsWith("OK:")) SuccessGreen else MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            }

            // 4. PATCH & SIGN ACTION + RESULT
            item {
                val canPatch = inspection != null &&
                    selectedAbis.isNotEmpty() &&
                    (injectionMethod == GadgetInjectionMethod.DEX_CONTENT_PROVIDER || selectedTargetSo.isNotBlank()) &&
                    !isPatching
                Button(
                    onClick = { viewModel.startPatch(context) },
                    enabled = canPatch,
                    shape = ReShiftButtonShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    if (isPatching) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(Modifier.width(10.dp))
                        Text("Patching & Signing APK...", fontWeight = FontWeight.Bold)
                    } else {
                        Icon(Icons.Default.Build, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Patch & Sign APK with Frida Gadget", fontWeight = FontWeight.Bold)
                    }
                }

                if (isPatching || progress > 0f) {
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = statusText,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }

                errorMessage?.let { err ->
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = err,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                lastOutcome?.let { outcome ->
                    Spacer(Modifier.height(10.dp))
                    Card(
                        shape = ReShiftCardShape,
                        colors = CardDefaults.cardColors(containerColor = SuccessGreen.copy(alpha = 0.14f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.CheckCircle, null, tint = SuccessGreen, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Patched & Signed APK Ready", fontWeight = FontWeight.Bold, color = SuccessGreen)
                            }
                            Text(
                                text = buildString {
                                    appendLine("Output: ${outcome.outputApk.name} (${outcome.outputSizeBytes / (1024 * 1024)} MB)")
                                    if (outcome.isXapkBundle) {
                                        appendLine("XAPK Bundle: ${outcome.installApkFiles.size} signed APK(s) + ${outcome.packagedObbCount} OBB(s)")
                                    } else if (outcome.isSplitBundle) {
                                        appendLine("Split Bundle: ${outcome.installApkFiles.size} signed APKs (${outcome.resignedSplitCount} companion split(s) re-signed)")
                                    }
                                    if (outcome.injectedDexEntryName != null) {
                                        appendLine("DEX Loader: ${outcome.injectedDexEntryName} (GadgetInitProvider)")
                                    }
                                    appendLine("ABIs: ${outcome.patchedAbis.joinToString()} • Target: ${outcome.targetSoName}")
                                    appendLine("Gadget: ${outcome.gadgetLibName} + ${outcome.configEntryName}")
                                    if (outcome.sonamePatchedAbis.isNotEmpty()) {
                                        appendLine("ELF DT_SONAME Synced: ${outcome.sonamePatchedAbis.joinToString()}")
                                    }
                                    if (outcome.manifestPatched) {
                                        appendLine("Binary AndroidManifest.xml: Patched (AXML)")
                                    }
                                    outcome.signatureReport?.let { sig ->
                                        appendLine("Verified Schemes: ${sig.formatSchemeSummary()}")
                                        sig.signingBlockInfo?.let { blk ->
                                            appendLine("APK Sig Block 42: ${blk.blockSize} B @ 0x${java.lang.Long.toHexString(blk.blockOffset)} [${blk.describeBlockIds().joinToString()}]")
                                        }
                                        sig.certSha256Fingerprint?.let { fp ->
                                            append("SHA-256: ${fp.take(29)}...")
                                        }
                                    }
                                }.trim(),
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )

                            val portNum = listenPort.toIntOrNull() ?: 27042
                            val pkgTarget = inspection?.packageName ?: "Gadget"
                            val cliSnippet = when (mode) {
                                GadgetInteractionMode.LISTEN ->
                                    "adb forward tcp:$portNum tcp:$portNum && frida -H ${listenAddress.ifBlank { "127.0.0.1" }}:$portNum -N $pkgTarget"
                                GadgetInteractionMode.CONNECT ->
                                    "frida -H ${listenAddress.ifBlank { "127.0.0.1" }}:$portNum -N $pkgTarget"
                                GadgetInteractionMode.SCRIPT_DIRECTORY ->
                                    "adb push my_hook.js ${scriptDirectoryPath.trimEnd('/')}/"
                                GadgetInteractionMode.SCRIPT -> null
                            }
                            if (cliSnippet != null) {
                                Surface(
                                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = cliSnippet,
                                            fontSize = 10.sp,
                                            fontFamily = FontFamily.Monospace,
                                            modifier = Modifier.weight(1f)
                                        )
                                        IconButton(
                                            onClick = { copyTextToClipboard(context, "Frida CLI Command", cliSnippet) },
                                            modifier = Modifier.size(30.dp)
                                        ) {
                                            Icon(Icons.Default.ContentCopy, contentDescription = "Copy CLI command", modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = { viewModel.installOutcome(context, outcome) },
                                    enabled = !isInstalling,
                                    shape = ReShiftButtonShape,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    if (isInstalling) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(14.dp),
                                            strokeWidth = 2.dp,
                                            color = MaterialTheme.colorScheme.onPrimary
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text("Staging...", fontSize = 12.sp)
                                    } else {
                                        Icon(Icons.Default.InstallMobile, null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            when {
                                                outcome.isXapkBundle -> "Install XAPK"
                                                outcome.isSplitBundle -> "Install Bundle"
                                                else -> "Install APK"
                                            },
                                            fontSize = 12.sp
                                        )
                                    }
                                }
                                OutlinedButton(
                                    onClick = { launchApkShare(context, outcome.outputApk) },
                                    shape = ReShiftButtonShape,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(Icons.Default.Share, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        when {
                                            outcome.isXapkBundle -> "Share .XAPK"
                                            outcome.isSplitBundle -> "Share .APKS"
                                            else -> "Share APK"
                                        },
                                        fontSize = 12.sp
                                    )
                                }
                            }

                            inspection?.packageName?.takeIf { it.isNotBlank() }?.let { pkg ->
                                if (detectedObbFiles.isNotEmpty() && !hasObbBackup) {
                                    Surface(
                                        color = WarningOrange.copy(alpha = 0.16f),
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(10.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                "OBB Warning: Uninstalling $pkg deletes /sdcard/Android/obb/$pkg (${detectedObbFiles.size} file(s)). Back up OBB first!",
                                                fontSize = 11.sp,
                                                color = WarningOrange,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                            Button(
                                                onClick = { viewModel.backupObbForCurrentApp() },
                                                shape = ReShiftButtonShape,
                                                modifier = Modifier.fillMaxWidth()
                                            ) {
                                                Icon(Icons.Default.Backup, null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text("1. Backup OBB Before Uninstall", fontSize = 12.sp)
                                            }
                                        }
                                    }
                                } else if (hasObbBackup || extractedXapkObbFiles.isNotEmpty()) {
                                    OutlinedButton(
                                        onClick = { viewModel.restoreObbForCurrentApp() },
                                        shape = ReShiftButtonShape,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Icon(Icons.Default.Restore, null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Restore / Deploy OBB + Grant Storage", fontSize = 11.sp)
                                    }
                                }
                                OutlinedButton(
                                    onClick = { launchAppUninstall(context, pkg) },
                                    shape = ReShiftButtonShape,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Default.DeleteOutline, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Uninstall Original ($pkg)", fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }

            // 5. LIVE PIPELINE LOGS
            if (logs.isNotEmpty()) {
                item {
                    Card(shape = ReShiftCardShape, modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text("Patcher Log", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            logs.takeLast(15).forEach { line ->
                                Text(
                                    text = line,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showInstalledAppPicker) {
        val filtered = remember(installedApps, appSearchQuery) {
            if (appSearchQuery.isBlank()) installedApps
            else installedApps.filter {
                it.label.contains(appSearchQuery, ignoreCase = true) ||
                    it.packageName.contains(appSearchQuery, ignoreCase = true)
            }
        }
        AlertDialog(
            onDismissRequest = { showInstalledAppPicker = false },
            title = { Text("Select Installed App", fontWeight = FontWeight.Bold, fontSize = 16.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = appSearchQuery,
                        onValueChange = { appSearchQuery = it },
                        placeholder = { Text("Search apps...", fontSize = 12.sp) },
                        leadingIcon = { Icon(Icons.Default.Search, null, modifier = Modifier.size(16.dp)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    LazyColumn(
                        modifier = Modifier.heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(filtered, key = { it.packageName }) { app ->
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        viewModel.selectInstalledApp(context, app)
                                        showInstalledAppPicker = false
                                    }
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            app.label,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        if (app.isSplitApp) {
                                            Text(
                                                "SPLIT (${app.splitApkPaths.size + 1})",
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                    Text(
                                        app.packageName,
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showInstalledAppPicker = false }) { Text("Close") }
            }
        )
    }
}

private fun launchApkShare(context: android.content.Context, apkFile: File) {
    runCatching {
        if (!apkFile.exists()) {
            android.widget.Toast.makeText(context, "File not found: ${apkFile.name}", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        val uri = FileProvider.getUriForFile(context, "ox.fzer0x.snakeloader.provider", apkFile)
        val mime = if (apkFile.name.endsWith(".apk", ignoreCase = true)) {
            "application/vnd.android.package-archive"
        } else {
            "application/zip"
        }
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = android.content.ClipData.newUri(context.contentResolver, apkFile.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(sendIntent, "Share Patched Output").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }.onFailure { e ->
        android.widget.Toast.makeText(
            context,
            "Share failed: ${e.message ?: e::class.java.simpleName}",
            android.widget.Toast.LENGTH_LONG
        ).show()
    }
}

private fun copyTextToClipboard(context: android.content.Context, label: String, text: String) {
    runCatching {
        val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText(label, text))
        android.widget.Toast.makeText(context, "Copied to clipboard", android.widget.Toast.LENGTH_SHORT).show()
    }
}

private fun launchAppUninstall(context: android.content.Context, packageName: String) {
    runCatching {
        val intent = Intent(Intent.ACTION_DELETE, android.net.Uri.parse("package:$packageName")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }.onFailure { e ->
        android.widget.Toast.makeText(
            context,
            "Uninstall prompt failed: ${e.message ?: e::class.java.simpleName}",
            android.widget.Toast.LENGTH_LONG
        ).show()
    }
}
