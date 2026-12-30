package ox.fzer0x.snakeloader.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import ox.fzer0x.snakeloader.*
import ox.fzer0x.snakeloader.ui.components.ReShiftBadgeShape
import ox.fzer0x.snakeloader.ui.components.ReShiftButtonShape
import ox.fzer0x.snakeloader.ui.components.ReShiftCard
import ox.fzer0x.snakeloader.ui.components.ReShiftChipShape
import ox.fzer0x.snakeloader.ui.components.ReShiftDialogShape
import ox.fzer0x.snakeloader.ui.components.ReShiftTopAppBar
import ox.fzer0x.snakeloader.ui.theme.SuccessGreen

private enum class CodeShareTopic(val label: String, val keywords: List<String>) {
    ALL("All", emptyList()),
    ANDROID("Android", listOf("android", "apk", "java", "dalvik", "dex", "okhttp", "conscrypt", "webview")),
    SSL("SSL Pinning", listOf("ssl", "tls", "pinning", "unpin", "cert", "trustmanager", "burp", "https")),
    ROOT("Root / JB", listOf("root", "antiroot", "rootbeer", "jailbreak", "jailmonkey", "frida", "anti-frida", "detect", "rasp", "talsec")),
    CRYPTO("Crypto", listOf("aes", "rsa", "crypto", "cipher", "hmac", "sha", "encrypt", "decrypt", "key")),
    FLUTTER("Flutter", listOf("flutter", "dart", "libflutter")),
    IOS("iOS", listOf("ios", "objc", "swift", "alamofire", "keychain", "macos", "nsurl"))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CodeShareBrowserScreen(
    codeShareApiService: CodeShareApiService,
    scriptManager: ScriptManager,
    onBack: () -> Unit
) {
    var catalog by remember { mutableStateOf<List<CodeShareProject>>(emptyList()) }
    var serverSearchResults by remember { mutableStateOf<List<CodeShareProject>?>(null) }
    var activeServerQuery by remember { mutableStateOf<String?>(null) }
    var isLoading by remember { mutableStateOf(false) }
    var isSearchingServer by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    var searchQuery by remember { mutableStateOf("") }
    var sortOrder by remember { mutableStateOf(CodeShareSortOrder.LATEST) }
    var selectedTopic by remember { mutableStateOf(CodeShareTopic.ALL) }

    var projectToPreview by remember { mutableStateOf<CodeShareProject?>(null) }
    var previewDetail by remember { mutableStateOf<CodeShareProjectDetail?>(null) }
    var isLoadingPreview by remember { mutableStateOf(false) }
    var previewError by remember { mutableStateOf<String?>(null) }
    var isImporting by remember { mutableStateOf(false) }

    var importedIds by remember {
        mutableStateOf(scriptManager.getScripts().map { it.id }.toSet())
    }

    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val focusManager = LocalFocusManager.current
    val listState = rememberLazyListState()
    val showScrollToTop by remember {
        derivedStateOf { listState.firstVisibleItemIndex > 4 }
    }

    fun isProjectImported(project: CodeShareProject): Boolean {
        return importedIds.contains("codeshare/${project.fullSlug}") ||
            importedIds.contains("codeshare/${project.author}/${project.fullSlug}")
    }

    val displayedProjects = remember(
        catalog,
        serverSearchResults,
        searchQuery,
        sortOrder,
        selectedTopic
    ) {
        val baseList = serverSearchResults ?: catalog
        val query = searchQuery.trim()

        val filtered = baseList.filter { project ->
            val matchesTopic = if (selectedTopic == CodeShareTopic.ALL) {
                true
            } else {
                val haystack = "${project.name} ${project.description} ${project.slug}".lowercase()
                selectedTopic.keywords.any { haystack.contains(it) }
            }

            val matchesQuery = if (query.isEmpty() || serverSearchResults != null) {
                true
            } else {
                project.name.contains(query, ignoreCase = true) ||
                    project.description.contains(query, ignoreCase = true) ||
                    project.author.contains(query, ignoreCase = true) ||
                    project.slug.contains(query, ignoreCase = true) ||
                    project.fridaVersion.contains(query, ignoreCase = true)
            }

            matchesTopic && matchesQuery
        }

        codeShareApiService.sortProjects(filtered, sortOrder)
    }

    fun loadCatalog(forceRefresh: Boolean = false) {
        scope.launch {
            isLoading = true
            errorMessage = null
            codeShareApiService.fetchCatalog(forceRefresh)
                .onSuccess { projects ->
                    catalog = projects
                }
                .onFailure {
                    errorMessage = it.message ?: "Failed to load CodeShare"
                }
            isLoading = false
        }
    }

    fun runServerSearch(query: String) {
        val trimmed = query.trim()
        focusManager.clearFocus()
        if (trimmed.isEmpty()) {
            serverSearchResults = null
            activeServerQuery = null
            return
        }
        scope.launch {
            isSearchingServer = true
            codeShareApiService.searchProjects(trimmed)
                .onSuccess { results ->
                    serverSearchResults = results
                    activeServerQuery = trimmed
                    listState.scrollToItem(0)
                }
                .onFailure {
                    errorMessage = it.message ?: "Search failed"
                }
            isSearchingServer = false
        }
    }

    LaunchedEffect(Unit) {
        loadCatalog()
    }

    LaunchedEffect(sortOrder, selectedTopic) {
        if (listState.firstVisibleItemIndex > 0) {
            listState.scrollToItem(0)
        }
    }

    LaunchedEffect(errorMessage) {
        errorMessage?.let {
            snackbarHostState.showSnackbar(it)
            errorMessage = null
        }
    }

    LaunchedEffect(projectToPreview) {
        val target = projectToPreview
        if (target != null) {
            previewDetail = null
            previewError = null
            isLoadingPreview = true
            codeShareApiService.fetchProjectDetail(target.author, target.slug)
                .onSuccess { detail ->
                    previewDetail = detail
                }
                .onFailure {
                    previewError = it.message ?: "Failed to load script source"
                }
            isLoadingPreview = false
        }
    }

    fun importProject(project: CodeShareProject, preloadedSource: String? = null) {
        scope.launch {
            isImporting = true
            val sourceResult = if (!preloadedSource.isNullOrEmpty()) {
                Result.success(preloadedSource)
            } else {
                codeShareApiService.fetchProjectDetail(project.author, project.slug)
                    .map { it.source }
            }

            sourceResult
                .onSuccess { source ->
                    if (source.isNotBlank()) {
                        val scriptId = "codeshare/${project.fullSlug}"
                        val downloadedScript = DownloadedScript(
                            id = scriptId,
                            name = project.name,
                            content = source,
                            repository = project.webUrl,
                            path = project.fullSlug,
                            description = project.description.ifBlank { "Imported from Frida CodeShare (@${project.author})" }
                        )
                        scriptManager.addScript(downloadedScript)
                        importedIds = importedIds + scriptId
                        projectToPreview = null
                        val action = snackbarHostState.showSnackbar(
                            message = "Imported '${project.name}'",
                            actionLabel = "Done",
                            duration = SnackbarDuration.Short
                        )
                        if (action == SnackbarResult.ActionPerformed) {
                            onBack()
                        }
                    } else {
                        errorMessage = "Script source is empty"
                    }
                }
                .onFailure {
                    errorMessage = it.message ?: "Import failed"
                }
            isImporting = false
        }
    }

    val subtitleText = when {
        isLoading -> "Loading catalog..."
        activeServerQuery != null -> "${displayedProjects.size} code matches • ${sortOrder.label}"
        catalog.isNotEmpty() -> "${displayedProjects.size} of ${catalog.size} scripts • ${sortOrder.label}"
        else -> "Browse community Frida scripts"
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            ReShiftTopAppBar(
                title = "Frida CodeShare",
                subtitle = subtitleText,
                onBack = onBack,
                actions = {
                    IconButton(
                        onClick = {
                            serverSearchResults = null
                            activeServerQuery = null
                            loadCatalog(forceRefresh = true)
                        },
                        enabled = !isLoading
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh catalog")
                    }
                }
            )
        },
        floatingActionButton = {
            AnimatedVisibility(
                visible = showScrollToTop,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                SmallFloatingActionButton(
                    onClick = {
                        scope.launch { listState.animateScrollToItem(0) }
                    },
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                ) {
                    Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Scroll to top")
                }
            }
        }
    ) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxSize()) {
            // Search Bar
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { newValue ->
                    searchQuery = newValue
                    if (newValue.isBlank() && serverSearchResults != null) {
                        serverSearchResults = null
                        activeServerQuery = null
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                placeholder = { Text("Search name, description, author, or code...") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (isSearchingServer) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp).padding(end = 4.dp),
                                strokeWidth = 2.dp
                            )
                        }
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = {
                                searchQuery = ""
                                serverSearchResults = null
                                activeServerQuery = null
                            }) {
                                Icon(Icons.Default.Close, contentDescription = "Clear search")
                            }
                            TextButton(
                                onClick = { runServerSearch(searchQuery) },
                                shape = ReShiftButtonShape,
                                enabled = !isSearchingServer
                            ) {
                                Text("Deep", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { runServerSearch(searchQuery) }),
                singleLine = true,
                shape = ReShiftButtonShape
            )

            // Sort Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SortChip(
                    selected = sortOrder == CodeShareSortOrder.LATEST,
                    label = "Latest",
                    icon = Icons.Default.Schedule,
                    onClick = { sortOrder = CodeShareSortOrder.LATEST }
                )
                SortChip(
                    selected = sortOrder == CodeShareSortOrder.POPULAR,
                    label = "Popular",
                    icon = Icons.AutoMirrored.Filled.TrendingUp,
                    onClick = { sortOrder = CodeShareSortOrder.POPULAR }
                )
                SortChip(
                    selected = sortOrder == CodeShareSortOrder.NAME,
                    label = "A–Z",
                    icon = Icons.Default.SortByAlpha,
                    onClick = { sortOrder = CodeShareSortOrder.NAME }
                )
            }

            // Topic Filter Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CodeShareTopic.entries.forEach { topic ->
                    FilterChip(
                        selected = selectedTopic == topic,
                        onClick = { selectedTopic = topic },
                        label = { Text(topic.label, style = MaterialTheme.typography.labelSmall) },
                        shape = ReShiftChipShape,
                        modifier = Modifier.height(30.dp)
                    )
                }
            }

            // Server-side code search banner
            if (activeServerQuery != null) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                    shape = ReShiftChipShape
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                Icons.Default.Code,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "Server code search: \"$activeServerQuery\"",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        TextButton(
                            onClick = {
                                serverSearchResults = null
                                activeServerQuery = null
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            modifier = Modifier.height(28.dp)
                        ) {
                            Text("Reset", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }

            if (isLoading && catalog.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(strokeWidth = 3.dp)
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "Loading Frida CodeShare catalog...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else if (displayedProjects.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(32.dp)
                    ) {
                        Icon(
                            Icons.Default.CloudOff,
                            null,
                            modifier = Modifier.size(56.dp),
                            tint = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            "No scripts found",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.outline
                        )
                        if (searchQuery.isNotBlank() && activeServerQuery == null) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                "Try searching inside script source code on CodeShare",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                            Button(
                                onClick = { runServerSearch(searchQuery) },
                                shape = ReShiftButtonShape
                            ) {
                                Icon(Icons.Default.Code, null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Search Inside Code", fontWeight = FontWeight.Bold)
                            }
                        } else if (selectedTopic != CodeShareTopic.ALL) {
                            Spacer(modifier = Modifier.height(14.dp))
                            OutlinedButton(
                                onClick = { selectedTopic = CodeShareTopic.ALL },
                                shape = ReShiftButtonShape
                            ) {
                                Text("Clear Filter")
                            }
                        }
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(displayedProjects, key = { it.fullSlug }) { project ->
                        CodeShareProjectCard(
                            project = project,
                            isImported = isProjectImported(project),
                            onClick = { projectToPreview = project }
                        )
                    }
                }
            }
        }
    }

    val previewTarget = projectToPreview
    if (previewTarget != null) {
        CodeSharePreviewDialog(
            project = previewTarget,
            detail = previewDetail,
            isLoading = isLoadingPreview,
            error = previewError,
            isImported = isProjectImported(previewTarget),
            isImporting = isImporting,
            onDismiss = { projectToPreview = null },
            onImport = { importProject(previewTarget, previewDetail?.source) }
        )
    }
}

@Composable
private fun SortChip(
    selected: Boolean,
    label: String,
    icon: ImageVector,
    onClick: () -> Unit
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
            )
        },
        leadingIcon = {
            Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
        },
        shape = ReShiftChipShape
    )
}

@Composable
private fun CodeShareProjectCard(
    project: CodeShareProject,
    isImported: Boolean,
    onClick: () -> Unit
) {
    ReShiftCard(onClick = onClick) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = project.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (isImported) {
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        color = SuccessGreen.copy(alpha = 0.15f),
                        shape = ReShiftBadgeShape
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(
                                Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = SuccessGreen,
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                "Imported",
                                style = MaterialTheme.typography.labelSmall,
                                color = SuccessGreen,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp
                            )
                        }
                    }
                }
            }

            if (project.description.isNotBlank()) {
                Text(
                    text = project.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 17.sp
                )
            }

            Spacer(Modifier.height(2.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = "@${project.author}",
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )

                    // Likes badge
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                        shape = ReShiftBadgeShape
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(
                                Icons.Default.ThumbUp,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(11.dp)
                            )
                            Text(
                                text = project.likes.toString(),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 11.sp
                            )
                        }
                    }

                    // Frida version badge
                    if (project.fridaVersion.isNotBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                            shape = ReShiftBadgeShape
                        ) {
                            Text(
                                text = "Frida ${project.fridaVersion}",
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                fontSize = 10.sp,
                                maxLines = 1
                            )
                        }
                    }
                }

                Icon(
                    Icons.Default.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun CodeSharePreviewDialog(
    project: CodeShareProject,
    detail: CodeShareProjectDetail?,
    isLoading: Boolean,
    error: String?,
    isImported: Boolean,
    isImporting: Boolean,
    onDismiss: () -> Unit,
    onImport: () -> Unit
) {
    val context = LocalContext.current
    var copiedCommand by remember { mutableStateOf(false) }

    val description = detail?.description?.ifBlank { project.description } ?: project.description
    val fridaVersion = detail?.fridaVersion?.ifBlank { project.fridaVersion } ?: project.fridaVersion
    val likes = detail?.likes ?: project.likes

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = ReShiftDialogShape,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = project.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "@${project.author}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "👍 $likes",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (fridaVersion.isNotBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                            shape = ReShiftBadgeShape
                        ) {
                            Text(
                                text = "Frida $fridaVersion",
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                fontSize = 10.sp
                            )
                        }
                    }
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (description.isNotBlank()) {
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                // CLI command & open web row
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    shape = ReShiftChipShape
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = project.cliCommand,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Row {
                            IconButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(ClipData.newPlainText("CodeShare CLI", project.cliCommand))
                                    copiedCommand = true
                                },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    if (copiedCommand) Icons.Default.Check else Icons.Default.ContentCopy,
                                    contentDescription = "Copy command",
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                            IconButton(
                                onClick = {
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, project.webUrl.toUri()))
                                    }
                                },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    Icons.Default.OpenInBrowser,
                                    contentDescription = "Open on CodeShare",
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        }
                    }
                }

                when {
                    isLoading -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 20.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
                        }
                    }
                    error != null -> {
                        Text(
                            text = "Error: $error",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    detail != null -> {
                        val lineCount = remember(detail.source) {
                            detail.source.lines().size
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Source Preview ($lineCount lines)",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = ReShiftChipShape,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            val previewText = remember(detail.source) {
                                if (detail.source.length > 4000) {
                                    detail.source.take(4000) + "\n\n// ... (${detail.source.length - 4000} more chars)"
                                } else {
                                    detail.source
                                }
                            }
                            Text(
                                text = previewText,
                                modifier = Modifier
                                    .padding(10.dp)
                                    .horizontalScroll(rememberScrollState()),
                                style = MaterialTheme.typography.labelSmall,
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
                onClick = onImport,
                enabled = !isImporting && !isLoading && error == null,
                shape = ReShiftButtonShape
            ) {
                if (isImporting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                } else {
                    Icon(Icons.Default.Download, null, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    if (isImported) "Re-Import" else "Import Script",
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shape = ReShiftButtonShape) {
                Text("Close")
            }
        }
    )
}
