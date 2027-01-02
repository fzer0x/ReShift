package ox.fzer0x.snakeloader.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import ox.fzer0x.snakeloader.GitHubApiService
import ox.fzer0x.snakeloader.ModuleMetadata
import ox.fzer0x.snakeloader.ReShiftModuleFile
import ox.fzer0x.snakeloader.ScriptManager
import ox.fzer0x.snakeloader.ui.components.BadgePill
import ox.fzer0x.snakeloader.ui.components.ReShiftButtonShape
import ox.fzer0x.snakeloader.ui.components.ReShiftCard
import ox.fzer0x.snakeloader.ui.components.ReShiftChipShape
import ox.fzer0x.snakeloader.ui.components.ReShiftDialogShape
import ox.fzer0x.snakeloader.ui.components.ReShiftTopAppBar
import ox.fzer0x.snakeloader.ui.theme.SuccessGreen

private data class ModuleMetadataDisplay(
    val file: ReShiftModuleFile,
    val name: String,
    val version: String?,
    val description: String?,
    val content: String? = null
)

private class ModuleTreeNode(
    val name: String,
    val fullPath: String,
    val subFolders: MutableMap<String, ModuleTreeNode> = sortedMapOf(String.CASE_INSENSITIVE_ORDER),
    val files: MutableList<ReShiftModuleFile> = mutableListOf()
) {
    val totalModuleCount: Int
        get() = files.size + subFolders.values.sumOf { it.totalModuleCount }
}

private sealed interface AssetTreeRow {
    val key: String
    val depth: Int

    data class FolderRow(
        val node: ModuleTreeNode,
        override val depth: Int,
        val isExpanded: Boolean,
        val installedCount: Int
    ) : AssetTreeRow {
        override val key: String = "dir:${node.fullPath}"
    }

    data class FileRow(
        val module: ReShiftModuleFile,
        override val depth: Int
    ) : AssetTreeRow {
        override val key: String = "file:${module.path}"
    }
}

private fun buildModuleTree(modules: List<ReShiftModuleFile>): ModuleTreeNode {
    val root = ModuleTreeNode(name = "", fullPath = "")
    for (module in modules) {
        val folderPath = module.folder.trim('/')
        if (folderPath.isEmpty()) {
            root.files.add(module)
        } else {
            val segments = folderPath.split("/").filter { it.isNotEmpty() }
            var current = root
            var builtPath = ""
            for (segment in segments) {
                builtPath = if (builtPath.isEmpty()) segment else "$builtPath/$segment"
                current = current.subFolders.getOrPut(segment) {
                    ModuleTreeNode(name = segment, fullPath = builtPath)
                }
            }
            current.files.add(module)
        }
    }
    return root
}

private fun countInstalledInNode(node: ModuleTreeNode, installedPaths: Set<String>): Int {
    val direct = node.files.count { it.path in installedPaths }
    val nested = node.subFolders.values.sumOf { countInstalledInNode(it, installedPaths) }
    return direct + nested
}

private fun flattenVisibleTree(
    node: ModuleTreeNode,
    depth: Int,
    expandedFolders: Set<String>,
    forceExpandAll: Boolean,
    installedPaths: Set<String>,
    out: MutableList<AssetTreeRow>
) {
    for (subFolder in node.subFolders.values) {
        val isExpanded = forceExpandAll || subFolder.fullPath in expandedFolders
        val installedCount = countInstalledInNode(subFolder, installedPaths)
        out.add(AssetTreeRow.FolderRow(subFolder, depth, isExpanded, installedCount))
        if (isExpanded) {
            flattenVisibleTree(subFolder, depth + 1, expandedFolders, forceExpandAll, installedPaths, out)
        }
    }
    for (file in node.files.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.fileName })) {
        out.add(AssetTreeRow.FileRow(file, depth))
    }
}

private fun formatFileSize(bytes: Long): String? {
    if (bytes <= 0L) return null
    return when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
        else -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }
}

private const val FILTER_ALL = "__ALL__"
private const val FILTER_INSTALLED = "__INSTALLED__"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssetBrowserScreen(
    githubApiService: GitHubApiService,
    scriptManager: ScriptManager,
    onBack: () -> Unit
) {
    var rawModules by remember { mutableStateOf<List<ReShiftModuleFile>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var isRefreshing by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf(FILTER_ALL) }
    var expandedFolders by remember { mutableStateOf(setOf<String>()) }
    var importingPaths by remember { mutableStateOf(setOf<String>()) }
    var installedPaths by remember {
        mutableStateOf(
            scriptManager.getScripts()
                .filter { it.id.startsWith("reshift/") || it.repository == "ReShift Modules" }
                .map { it.path.removePrefix("ReShiftModules/").trimStart('/') }
                .toSet()
        )
    }

    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val descriptionSemaphore = remember { Semaphore(permits = 4) }

    var moduleToPreview by remember { mutableStateOf<ReShiftModuleFile?>(null) }
    var previewMetadata by remember { mutableStateOf<ModuleMetadataDisplay?>(null) }
    var isFetchingPreview by remember { mutableStateOf(false) }
    var showCodePreview by remember { mutableStateOf(false) }

    val moduleDescriptions = remember { mutableStateMapOf<String, String>() }
    val isFromLocalAssets = remember(rawModules) {
        rawModules.isNotEmpty() && rawModules.all { it.downloadUrl.startsWith("asset://") }
    }

    fun refreshInstalledPaths() {
        installedPaths = scriptManager.getScripts()
            .filter { it.id.startsWith("reshift/") || it.repository == "ReShift Modules" }
            .map { it.path.removePrefix("ReShiftModules/").trimStart('/') }
            .toSet()
    }

    fun loadModules(forceRefresh: Boolean = false) {
        scope.launch {
            if (rawModules.isEmpty()) {
                isLoading = true
            } else {
                isRefreshing = true
            }
            errorMessage = null
            githubApiService.fetchReShiftModules(forceRefresh)
                .onSuccess { files ->
                    rawModules = files
                    if (!forceRefresh) {
                        expandedFolders = emptySet()
                    }
                    isLoading = false
                    isRefreshing = false
                    if (forceRefresh) {
                        snackbarHostState.showSnackbar("Synced ${files.size} modules")
                    }
                }
                .onFailure { error ->
                    errorMessage = error.message ?: "Failed to load ReShift modules"
                    isLoading = false
                    isRefreshing = false
                }
        }
    }

    LaunchedEffect(Unit) {
        loadModules()
    }

    LaunchedEffect(moduleToPreview) {
        showCodePreview = false
        val target = moduleToPreview
        if (target != null) {
            isFetchingPreview = true
            val content = withContext(Dispatchers.IO) {
                githubApiService.downloadScriptContent(target.downloadUrl)
            }
            if (content != null) {
                val metadataMap = withContext(Dispatchers.Default) {
                    scriptManager.extractMetadata(content)
                }
                val extractedName = metadataMap["name"] as? String
                val version = (metadataMap["metadata"] as? ModuleMetadata)?.version
                val description = metadataMap["description"] as? String
                if (!description.isNullOrBlank()) {
                    moduleDescriptions[target.path] = description
                }
                previewMetadata = ModuleMetadataDisplay(
                    file = target,
                    name = extractedName ?: target.fileName.removeSuffix(".js"),
                    version = version,
                    description = description,
                    content = content
                )
            } else {
                previewMetadata = ModuleMetadataDisplay(
                    file = target,
                    name = target.fileName.removeSuffix(".js"),
                    version = null,
                    description = "Failed to load script content.",
                    content = null
                )
            }
            isFetchingPreview = false
        } else {
            previewMetadata = null
        }
    }

    fun importModule(relativePath: String, content: String) {
        val wasInstalled = relativePath in installedPaths
        scriptManager.importScriptFromReShift(relativePath, content)
        refreshInstalledPaths()
        val displayName = relativePath.substringAfterLast("/").removeSuffix(".js")
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            val result = snackbarHostState.showSnackbar(
                message = if (wasInstalled) "Updated $displayName" else "Imported $displayName",
                actionLabel = "Done",
                duration = SnackbarDuration.Short
            )
            if (result == SnackbarResult.ActionPerformed) {
                onBack()
            }
        }
    }

    fun importModuleDirect(file: ReShiftModuleFile) {
        if (file.path in importingPaths) return
        scope.launch {
            importingPaths = importingPaths + file.path
            val content = withContext(Dispatchers.IO) {
                githubApiService.downloadScriptContent(file.downloadUrl)
            }
            importingPaths = importingPaths - file.path
            if (content != null) {
                importModule(file.path, content)
            } else {
                snackbarHostState.showSnackbar("Failed to load ${file.fileName}")
            }
        }
    }

    val topLevelCategories = remember(rawModules) {
        rawModules
            .mapNotNull { it.folder.trim('/').substringBefore('/').takeIf(String::isNotEmpty) }
            .distinct()
            .sortedWith(String.CASE_INSENSITIVE_ORDER)
    }

    val filteredModules = remember(searchQuery, selectedCategory, rawModules, installedPaths) {
        rawModules.filter { module ->
            val matchesCategory = when (selectedCategory) {
                FILTER_ALL -> true
                FILTER_INSTALLED -> module.path in installedPaths
                else -> module.folder.trim('/').equals(selectedCategory, ignoreCase = true) ||
                    module.folder.trim('/').startsWith("$selectedCategory/", ignoreCase = true)
            }
            if (!matchesCategory) return@filter false
            if (searchQuery.isBlank()) return@filter true
            val query = searchQuery.trim()
            module.fileName.contains(query, ignoreCase = true) ||
                module.path.contains(query, ignoreCase = true) ||
                module.folder.contains(query, ignoreCase = true) ||
                moduleDescriptions[module.path]?.contains(query, ignoreCase = true) == true
        }
    }

    val moduleTree = remember(filteredModules) {
        buildModuleTree(filteredModules)
    }

    val forceExpand = searchQuery.isNotBlank() || selectedCategory == FILTER_INSTALLED
    val visibleRows = remember(moduleTree, expandedFolders, forceExpand, installedPaths) {
        buildList {
            flattenVisibleTree(
                node = moduleTree,
                depth = 0,
                expandedFolders = expandedFolders,
                forceExpandAll = forceExpand,
                installedPaths = installedPaths,
                out = this
            )
        }
    }

    fun toggleFolder(folder: String) {
        expandedFolders = if (folder in expandedFolders) {
            expandedFolders - folder
        } else {
            expandedFolders + folder
        }
    }

    val subtitleText = remember(rawModules, isFromLocalAssets, installedPaths) {
        if (rawModules.isEmpty()) {
            "fzer0x/ReShift Repository"
        } else {
            val source = if (isFromLocalAssets) "Local Assets" else "GitHub"
            val installedSuffix = if (installedPaths.isNotEmpty()) " • ${installedPaths.size} installed" else ""
            "$source • ${rawModules.size} modules$installedSuffix"
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            ReShiftTopAppBar(
                title = "ReShift Modules",
                subtitle = subtitleText,
                onBack = onBack,
                actions = {
                    if (expandedFolders.isNotEmpty() && !forceExpand) {
                        IconButton(onClick = { expandedFolders = emptySet() }) {
                            Icon(
                                Icons.Default.UnfoldLess,
                                contentDescription = "Collapse all folders"
                            )
                        }
                    }
                    IconButton(
                        onClick = { loadModules(forceRefresh = true) },
                        enabled = !isLoading && !isRefreshing
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "Sync from GitHub")
                    }
                }
            )
        }
    ) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxSize()) {
            if (isRefreshing) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 6.dp),
                placeholder = { Text("Search modules or folders...") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Default.Close, "Clear")
                        }
                    }
                },
                singleLine = true,
                shape = ReShiftButtonShape
            )

            if (rawModules.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = selectedCategory == FILTER_ALL,
                        onClick = { selectedCategory = FILTER_ALL },
                        label = { Text("All (${rawModules.size})", fontSize = 12.sp) },
                        shape = ReShiftChipShape
                    )
                    if (installedPaths.isNotEmpty()) {
                        FilterChip(
                            selected = selectedCategory == FILTER_INSTALLED,
                            onClick = {
                                selectedCategory = if (selectedCategory == FILTER_INSTALLED) FILTER_ALL else FILTER_INSTALLED
                            },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = if (selectedCategory == FILTER_INSTALLED) SuccessGreen else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            },
                            label = { Text("Installed (${installedPaths.size})", fontSize = 12.sp) },
                            shape = ReShiftChipShape
                        )
                    }
                    topLevelCategories.forEach { category ->
                        FilterChip(
                            selected = selectedCategory == category,
                            onClick = {
                                selectedCategory = if (selectedCategory == category) FILTER_ALL else category
                                if (selectedCategory == category) {
                                    expandedFolders = expandedFolders + category
                                }
                            },
                            label = { Text(category, fontSize = 12.sp) },
                            shape = ReShiftChipShape
                        )
                    }
                }
            }

            if (isLoading) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(strokeWidth = 3.dp)
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            "Loading ReShift modules...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                }
            } else if (errorMessage != null && rawModules.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(24.dp)
                    ) {
                        Icon(
                            Icons.Default.CloudOff,
                            contentDescription = null,
                            modifier = Modifier.size(64.dp),
                            tint = MaterialTheme.colorScheme.error
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            "Error Loading Modules",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            errorMessage!!,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                        Spacer(modifier = Modifier.height(24.dp))
                        Button(
                            onClick = { loadModules(forceRefresh = true) },
                            shape = ReShiftButtonShape
                        ) {
                            Icon(Icons.Default.Refresh, null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Retry")
                        }
                    }
                }
            } else if (filteredModules.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.Default.SearchOff,
                            contentDescription = null,
                            modifier = Modifier.size(56.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            "No matching modules found",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.outline
                        )
                        if (searchQuery.isNotEmpty() || selectedCategory != FILTER_ALL) {
                            Spacer(modifier = Modifier.height(12.dp))
                            TextButton(
                                onClick = {
                                    searchQuery = ""
                                    selectedCategory = FILTER_ALL
                                },
                                shape = ReShiftButtonShape
                            ) {
                                Text("Clear filters")
                            }
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(
                        items = visibleRows,
                        key = { it.key }
                    ) { row ->
                        when (row) {
                            is AssetTreeRow.FolderRow -> {
                                val node = row.node
                                val isExpanded = row.isExpanded
                                val indentDp = (minOf(row.depth, 4) * 14).dp
                                val totalCount = node.totalModuleCount
                                val subFolderCount = node.subFolders.size
                                val subtitle = buildString {
                                    if (subFolderCount > 0) {
                                        append(if (subFolderCount == 1) "1 folder" else "$subFolderCount folders")
                                        append(" • ")
                                    }
                                    append(if (totalCount == 1) "1 module" else "$totalCount modules")
                                }

                                Surface(
                                    onClick = { toggleFolder(node.fullPath) },
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (isExpanded) {
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                    },
                                    border = if (isExpanded) {
                                        BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f))
                                    } else null,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = indentDp, top = 2.dp, bottom = 2.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(if (row.depth == 0) 44.dp else 36.dp)
                                                .background(
                                                    if (isExpanded) MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)
                                                    else MaterialTheme.colorScheme.surfaceVariant,
                                                    RoundedCornerShape(10.dp)
                                                ),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = if (isExpanded) Icons.Default.FolderOpen else Icons.Default.Folder,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(if (row.depth == 0) 24.dp else 20.dp)
                                            )
                                        }

                                        Spacer(modifier = Modifier.width(12.dp))

                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = node.name,
                                                style = if (row.depth == 0) {
                                                    MaterialTheme.typography.titleMedium
                                                } else {
                                                    MaterialTheme.typography.titleSmall
                                                },
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = subtitle,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }

                                        if (row.installedCount > 0) {
                                            BadgePill(
                                                text = "${row.installedCount} ✓",
                                                bgColor = SuccessGreen.copy(alpha = 0.16f),
                                                textColor = SuccessGreen
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                        }

                                        BadgePill(
                                            text = "$totalCount",
                                            bgColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
                                            textColor = MaterialTheme.colorScheme.primary
                                        )

                                        Spacer(modifier = Modifier.width(6.dp))

                                        Icon(
                                            imageVector = if (isExpanded) Icons.Default.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(22.dp)
                                        )
                                    }
                                }
                            }

                            is AssetTreeRow.FileRow -> {
                                val module = row.module
                                val isInstalled = module.path in installedPaths
                                val isImporting = module.path in importingPaths
                                val indentDp = (minOf(row.depth, 4) * 14 + 6).dp

                                // Load description lazily only when this row is actually composed/visible
                                LaunchedEffect(module.path, module.downloadUrl) {
                                    if (!moduleDescriptions.containsKey(module.path)) {
                                        descriptionSemaphore.withPermit {
                                            val content = withContext(Dispatchers.IO) {
                                                githubApiService.downloadScriptContent(module.downloadUrl)
                                            }
                                            val fallback = module.folder.substringAfterLast("/")
                                                .ifEmpty { module.fileName.removeSuffix(".js") }
                                            if (content != null) {
                                                val metadata = withContext(Dispatchers.Default) {
                                                    scriptManager.extractMetadata(content)
                                                }
                                                val desc = metadata["description"] as? String
                                                moduleDescriptions[module.path] = desc?.takeIf { it.isNotBlank() } ?: fallback
                                            } else {
                                                moduleDescriptions[module.path] = fallback
                                            }
                                        }
                                    }
                                }

                                PaddingBox(modifier = Modifier.padding(start = indentDp)) {
                                    ReShiftCard(
                                        onClick = { moduleToPreview = module }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(12.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(38.dp)
                                                    .background(
                                                        if (isInstalled) SuccessGreen.copy(alpha = 0.14f)
                                                        else MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                                                        RoundedCornerShape(8.dp)
                                                    ),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    if (isInstalled) Icons.Default.CheckCircle else Icons.Default.Extension,
                                                    null,
                                                    tint = if (isInstalled) SuccessGreen else MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(20.dp)
                                                )
                                            }
                                            Spacer(Modifier.width(12.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    Text(
                                                        module.fileName.removeSuffix(".js"),
                                                        fontWeight = FontWeight.Bold,
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f, fill = false)
                                                    )
                                                    if (isInstalled) {
                                                        BadgePill(
                                                            text = "Installed",
                                                            bgColor = SuccessGreen.copy(alpha = 0.15f),
                                                            textColor = SuccessGreen
                                                        )
                                                    }
                                                }
                                                Spacer(Modifier.height(2.dp))
                                                val description = moduleDescriptions[module.path]
                                                Text(
                                                    description ?: "Loading description...",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            Spacer(Modifier.width(4.dp))
                                            if (isImporting) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier
                                                        .size(24.dp)
                                                        .padding(2.dp),
                                                    strokeWidth = 2.dp
                                                )
                                            } else {
                                                IconButton(
                                                    onClick = { importModuleDirect(module) },
                                                    modifier = Modifier.size(36.dp)
                                                ) {
                                                    Icon(
                                                        imageVector = if (isInstalled) Icons.Default.Refresh else Icons.Default.Download,
                                                        contentDescription = if (isInstalled) "Re-import" else "Import",
                                                        tint = if (isInstalled) SuccessGreen else MaterialTheme.colorScheme.primary,
                                                        modifier = Modifier.size(20.dp)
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
            }
        }
    }

    if (moduleToPreview != null) {
        val target = moduleToPreview!!
        val isInstalled = target.path in installedPaths
        val sizeText = formatFileSize(target.size)

        AlertDialog(
            onDismissRequest = { moduleToPreview = null },
            title = {
                Text(
                    previewMetadata?.name ?: target.fileName.removeSuffix(".js"),
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    if (isFetchingPreview) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(vertical = 12.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(12.dp))
                            Text("Loading module metadata...", style = MaterialTheme.typography.bodyMedium)
                        }
                    } else {
                        val desc = previewMetadata?.description ?: "No description available."
                        Text(desc, style = MaterialTheme.typography.bodyMedium)
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (previewMetadata?.version != null) {
                                BadgePill(
                                    text = "v${previewMetadata!!.version}",
                                    bgColor = MaterialTheme.colorScheme.secondaryContainer,
                                    textColor = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                            }
                            if (sizeText != null) {
                                BadgePill(
                                    text = sizeText,
                                    bgColor = MaterialTheme.colorScheme.surfaceVariant,
                                    textColor = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (isInstalled) {
                                BadgePill(
                                    text = "Installed",
                                    bgColor = SuccessGreen.copy(alpha = 0.16f),
                                    textColor = SuccessGreen
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = ReShiftChipShape) {
                        Text(
                            "ReShiftModules/${target.path}",
                            modifier = Modifier.padding(8.dp),
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace
                        )
                    }

                    val content = previewMetadata?.content
                    if (!isFetchingPreview && !content.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        TextButton(
                            onClick = { showCodePreview = !showCodePreview },
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                        ) {
                            Icon(
                                if (showCodePreview) Icons.Default.KeyboardArrowDown else Icons.Default.Code,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (showCodePreview) "Hide Code Preview" else "Show Code Preview")
                        }
                        if (showCodePreview) {
                            val snippet = remember(content) {
                                content.lineSequence().take(40).joinToString("\n")
                            }
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                            ) {
                                Text(
                                    text = snippet,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState())
                                        .padding(10.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val content = previewMetadata?.content
                        if (content != null) {
                            importModule(target.path, content)
                            moduleToPreview = null
                        } else {
                            importModuleDirect(target)
                            moduleToPreview = null
                        }
                    },
                    enabled = !isFetchingPreview,
                    shape = ReShiftButtonShape
                ) {
                    Icon(if (isInstalled) Icons.Default.Refresh else Icons.Default.Download, null)
                    Spacer(Modifier.width(8.dp))
                    Text(if (isInstalled) "Re-import Module" else "Import Module", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { moduleToPreview = null }, shape = ReShiftButtonShape) {
                    Text("Close")
                }
            },
            shape = ReShiftDialogShape
        )
    }
}

@Composable
private fun PaddingBox(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Box(modifier = modifier) {
        content()
    }
}
