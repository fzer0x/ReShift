package ox.fzer0x.snakeloader.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ox.fzer0x.snakeloader.FridaManager
import ox.fzer0x.snakeloader.LogManager
import ox.fzer0x.snakeloader.LogcatReader
import ox.fzer0x.snakeloader.ui.components.ReShiftBadgeShape
import ox.fzer0x.snakeloader.ui.components.ReShiftCard
import ox.fzer0x.snakeloader.ui.components.ReShiftChipShape
import ox.fzer0x.snakeloader.ui.components.ReShiftTopAppBar
import ox.fzer0x.snakeloader.ui.components.findActivity
import ox.fzer0x.snakeloader.ui.theme.ErrorRed
import ox.fzer0x.snakeloader.ui.theme.InfoBlue
import ox.fzer0x.snakeloader.ui.theme.SuccessGreen
import ox.fzer0x.snakeloader.ui.theme.WarningOrange
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class LogLevelFilter(val label: String) {
    ALL("All"),
    ERROR("Errors"),
    WARN("Warns"),
    SUCCESS("Success"),
    DEBUG("Debug"),
    INFO("Info")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogsScreen(
    fridaManager: FridaManager,
    onNavigateToSettings: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val isBeginnerMode by fridaManager.settings.beginnerModeFlow.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }
    val tabs = remember(isBeginnerMode) {
        if (isBeginnerMode) {
            listOf(
                "Scripts" to Icons.Default.Description,
                "App Logcat" to Icons.AutoMirrored.Filled.List
            )
        } else {
            listOf(
                "Scripts" to Icons.Default.Description,
                "Logcat" to Icons.AutoMirrored.Filled.List,
                "Frida CLI" to Icons.Default.Terminal
            )
        }
    }

    var searchQuery by remember { mutableStateOf("") }
    var isSearchExpanded by remember { mutableStateOf(false) }
    var isRegexMode by remember { mutableStateOf(false) }
    var selectedLevel by remember { mutableStateOf(LogLevelFilter.ALL) }
    var scriptOnlyLogcat by remember(isBeginnerMode) { mutableStateOf(isBeginnerMode) }

    LaunchedEffect(isBeginnerMode) {
        if (isBeginnerMode) {
            if (selectedTab >= 2) selectedTab = 0
            isRegexMode = false
            scriptOnlyLogcat = true
        }
    }
    var autoScrollEnabled by remember { mutableStateOf(true) }
    var isPaused by remember { mutableStateOf(false) }
    var pausedSnapshot by remember { mutableStateOf<List<LogManager.LogEntry>>(emptyList()) }
    var expandedLogId by remember { mutableStateOf<Long?>(null) }
    var showMenu by remember { mutableStateOf(false) }

    val scriptLogs by LogManager.logsFlow.collectAsState()
    val logcatLogs by LogManager.logcatEntriesFlow.collectAsState()
    val fridaLogs by LogManager.fridaLogsFlow.collectAsState()
    val isLogcatRunning by LogcatReader.isRunning.collectAsState()

    val timeFormat = remember { SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()) }

    LaunchedEffect(Unit) {
        LogcatReader.start()
    }

    val liveBaseLogs = when (selectedTab) {
        0 -> scriptLogs
        1 -> logcatLogs
        2 -> fridaLogs
        else -> scriptLogs
    }

    val activeBaseLogs = if (isPaused) pausedSnapshot else liveBaseLogs

    val pendingWhilePaused = remember(isPaused, pausedSnapshot, liveBaseLogs) {
        if (!isPaused) 0
        else {
            val lastSeenId = pausedSnapshot.firstOrNull()?.id ?: 0L
            liveBaseLogs.count { it.id > lastSeenId }
        }
    }

    val compiledRegex = remember(searchQuery, isRegexMode) {
        if (!isRegexMode || searchQuery.isBlank()) null
        else runCatching { Regex(searchQuery, RegexOption.IGNORE_CASE) }.getOrNull()
    }
    val hasRegexError = isRegexMode && searchQuery.isNotBlank() && compiledRegex == null

    val tabCounts = remember(scriptLogs.size, logcatLogs.size, fridaLogs.size) {
        listOf(scriptLogs.size, logcatLogs.size, fridaLogs.size)
    }

    val levelCounts = remember(activeBaseLogs, selectedTab, scriptOnlyLogcat) {
        val scoped = if (selectedTab == 1 && scriptOnlyLogcat) {
            activeBaseLogs.filter { it.isScriptRelated }
        } else {
            activeBaseLogs
        }
        val counts = mutableMapOf<LogLevelFilter, Int>()
        counts[LogLevelFilter.ALL] = scoped.size
        var errors = 0
        var warns = 0
        var success = 0
        var debug = 0
        var info = 0
        for (entry in scoped) {
            when (entry.level) {
                LogManager.LogLevel.ERROR -> errors++
                LogManager.LogLevel.WARN -> warns++
                LogManager.LogLevel.SUCCESS -> success++
                LogManager.LogLevel.DEBUG -> debug++
                LogManager.LogLevel.INFO, LogManager.LogLevel.VERBOSE -> info++
            }
        }
        counts[LogLevelFilter.ERROR] = errors
        counts[LogLevelFilter.WARN] = warns
        counts[LogLevelFilter.SUCCESS] = success
        counts[LogLevelFilter.DEBUG] = debug
        counts[LogLevelFilter.INFO] = info
        counts
    }

    val currentLogs = remember(
        activeBaseLogs,
        selectedTab,
        scriptOnlyLogcat,
        searchQuery,
        isRegexMode,
        compiledRegex,
        selectedLevel
    ) {
        activeBaseLogs.filter { entry ->
            val matchesScope = selectedTab != 1 || !scriptOnlyLogcat || entry.isScriptRelated
            if (!matchesScope) return@filter false

            val matchesLevel = when (selectedLevel) {
                LogLevelFilter.ALL -> true
                LogLevelFilter.ERROR -> entry.level == LogManager.LogLevel.ERROR
                LogLevelFilter.WARN -> entry.level == LogManager.LogLevel.WARN
                LogLevelFilter.SUCCESS -> entry.level == LogManager.LogLevel.SUCCESS
                LogLevelFilter.DEBUG -> entry.level == LogManager.LogLevel.DEBUG
                LogLevelFilter.INFO -> entry.level == LogManager.LogLevel.INFO || entry.level == LogManager.LogLevel.VERBOSE
            }
            if (!matchesLevel) return@filter false

            if (searchQuery.isBlank()) true
            else if (isRegexMode) {
                val regex = compiledRegex ?: return@filter false
                regex.containsMatchIn(entry.message) ||
                    (entry.tag != null && regex.containsMatchIn(entry.tag)) ||
                    regex.containsMatchIn(entry.packageName)
            } else {
                entry.message.contains(searchQuery, ignoreCase = true) ||
                    (entry.tag?.contains(searchQuery, ignoreCase = true) == true) ||
                    entry.packageName.contains(searchQuery, ignoreCase = true)
            }
        }
    }

    val isTerminalOrder = selectedTab == 2
    val displayLogs = remember(currentLogs, isTerminalOrder) {
        if (isTerminalOrder) currentLogs.reversed() else currentLogs
    }

    val listState = rememberLazyListState()
    val latestEntryId = if (isTerminalOrder) displayLogs.lastOrNull()?.id else displayLogs.firstOrNull()?.id

    LaunchedEffect(latestEntryId, selectedTab, autoScrollEnabled, isPaused) {
        if (autoScrollEnabled && !isPaused && displayLogs.isNotEmpty() && !listState.isScrollInProgress) {
            val targetIndex = if (isTerminalOrder) displayLogs.lastIndex else 0
            listState.scrollToItem(targetIndex)
        }
    }

    val showJumpToLatest by remember(displayLogs.size, isTerminalOrder) {
        derivedStateOf {
            if (displayLogs.isEmpty()) false
            else if (isTerminalOrder) {
                val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                lastVisible < displayLogs.lastIndex - 2
            } else {
                listState.firstVisibleItemIndex > 2
            }
        }
    }

    val isFiltering = searchQuery.isNotBlank() ||
        selectedLevel != LogLevelFilter.ALL ||
        (selectedTab == 1 && scriptOnlyLogcat)

    val subtitleText = buildString {
        if (isPaused) {
            append("Paused")
            if (pendingWhilePaused > 0) append(" • +$pendingWhilePaused new")
        } else {
            if (selectedTab == 1) {
                append(if (isLogcatRunning) "Live" else "Idle")
            } else {
                append("Live")
            }
            append(" • ")
            if (isFiltering) {
                append("${displayLogs.size} / ${activeBaseLogs.size}")
            } else {
                append("${displayLogs.size} entries")
            }
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        floatingActionButton = {
            AnimatedVisibility(
                visible = showJumpToLatest,
                enter = fadeIn() + scaleIn(),
                exit = fadeOut() + scaleOut()
            ) {
                SmallFloatingActionButton(
                    onClick = {
                        scope.launch {
                            if (displayLogs.isNotEmpty()) {
                                val target = if (isTerminalOrder) displayLogs.lastIndex else 0
                                listState.animateScrollToItem(target)
                            }
                        }
                    },
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                ) {
                    Icon(
                        imageVector = if (isTerminalOrder) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowUp,
                        contentDescription = "Jump to latest"
                    )
                }
            }
        },
        topBar = {
            Column {
                if (isSearchExpanded) {
                    TopAppBar(
                        title = {
                            TextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                modifier = Modifier.fillMaxWidth(),
                                placeholder = {
                                    Text(if (isRegexMode) "Regex filter..." else "Filter logs, tags, packages...")
                                },
                                isError = hasRegexError,
                                colors = TextFieldDefaults.colors(
                                    focusedContainerColor = Color.Transparent,
                                    unfocusedContainerColor = Color.Transparent,
                                    disabledContainerColor = Color.Transparent,
                                    errorContainerColor = Color.Transparent
                                ),
                                maxLines = 1,
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                                trailingIcon = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (searchQuery.isNotEmpty()) {
                                            Text(
                                                text = if (hasRegexError) "Invalid" else displayLogs.size.toString(),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (hasRegexError) ErrorRed else MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(end = 4.dp)
                                            )
                                        }
                                        IconButton(onClick = { isRegexMode = !isRegexMode }) {
                                            Text(
                                                text = ".*",
                                                fontFamily = FontFamily.Monospace,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 13.sp,
                                                color = if (isRegexMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                                            )
                                        }
                                        IconButton(onClick = {
                                            searchQuery = ""
                                            isSearchExpanded = false
                                            focusManager.clearFocus()
                                        }) {
                                            Icon(Icons.Default.Close, contentDescription = "Close search")
                                        }
                                    }
                                }
                            )
                        }
                    )
                } else {
                    ReShiftTopAppBar(
                        title = if (isBeginnerMode) "Activity Logs" else "System Logs",
                        subtitle = subtitleText,
                        actions = {
                            IconButton(onClick = { isSearchExpanded = true }) {
                                Icon(Icons.Default.Search, contentDescription = "Search")
                            }
                            IconButton(
                                onClick = {
                                    if (!isPaused) {
                                        pausedSnapshot = liveBaseLogs
                                        isPaused = true
                                    } else {
                                        isPaused = false
                                        pausedSnapshot = emptyList()
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = if (isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                                    contentDescription = if (isPaused) "Resume stream" else "Pause stream",
                                    tint = if (isPaused) WarningOrange else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = { autoScrollEnabled = !autoScrollEnabled }) {
                                Icon(
                                    imageVector = if (isTerminalOrder) Icons.Default.VerticalAlignBottom else Icons.Default.VerticalAlignTop,
                                    contentDescription = "Toggle auto-scroll",
                                    tint = if (autoScrollEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                                )
                            }
                            IconButton(onClick = onNavigateToSettings) {
                                Icon(Icons.Default.Settings, contentDescription = "Settings")
                            }
                            IconButton(onClick = { showMenu = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = "Options")
                            }
                            DropdownMenu(
                                expanded = showMenu,
                                onDismissRequest = { showMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Copy current view") },
                                    enabled = displayLogs.isNotEmpty(),
                                    onClick = {
                                        showMenu = false
                                        val snapshot = displayLogs.toList()
                                        scope.launch {
                                            copyLogsToClipboard(context, snapshot)
                                        }
                                    },
                                    leadingIcon = { Icon(Icons.Default.ContentCopy, null) }
                                )
                                DropdownMenuItem(
                                    text = { Text("Share current view") },
                                    enabled = displayLogs.isNotEmpty(),
                                    onClick = {
                                        showMenu = false
                                        val snapshot = displayLogs.toList()
                                        val tabTitle = tabs[selectedTab].first
                                        scope.launch {
                                            shareLogsAsync(context, tabTitle, snapshot)
                                        }
                                    },
                                    leadingIcon = { Icon(Icons.Default.Share, null) }
                                )
                                DropdownMenuItem(
                                    text = { Text("Clear ${tabs[selectedTab].first}") },
                                    onClick = {
                                        showMenu = false
                                        isPaused = false
                                        pausedSnapshot = emptyList()
                                        expandedLogId = null
                                        when (selectedTab) {
                                            0 -> LogManager.clearLogs()
                                            1 -> LogManager.clearLogcat()
                                            2 -> LogManager.clearFridaLogs()
                                        }
                                    },
                                    leadingIcon = { Icon(Icons.Default.DeleteSweep, null) }
                                )
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text("Settings") },
                                    onClick = {
                                        showMenu = false
                                        onNavigateToSettings()
                                    },
                                    leadingIcon = { Icon(Icons.Default.Settings, null) }
                                )
                                DropdownMenuItem(
                                    text = { Text("Join Community") },
                                    onClick = {
                                        showMenu = false
                                        runCatching {
                                            val intent = Intent(Intent.ACTION_VIEW, "https://t.me/+1FZrr4SqgMg1MDky".toUri())
                                            context.startActivity(intent)
                                        }
                                    },
                                    leadingIcon = { Icon(Icons.Default.Group, null) }
                                )
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text("Close") },
                                    onClick = {
                                        showMenu = false
                                        context.findActivity()?.finishAndRemoveTask()
                                    },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.Close,
                                            contentDescription = "Close ReShift",
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    }
                                )
                            }
                        }
                    )
                }

                PrimaryTabRow(
                    selectedTabIndex = selectedTab,
                    containerColor = MaterialTheme.colorScheme.surface,
                    divider = {}
                ) {
                    tabs.forEachIndexed { index, (title, icon) ->
                        val count = tabCounts[index]
                        Tab(
                            selected = selectedTab == index,
                            onClick = {
                                if (selectedTab != index) {
                                    selectedTab = index
                                    isPaused = false
                                    pausedSnapshot = emptyList()
                                    expandedLogId = null
                                }
                            },
                            text = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(icon, null, modifier = Modifier.size(15.dp))
                                    Text(
                                        text = title,
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (index != 1 && count > 0) {
                                        Surface(
                                            shape = ReShiftBadgeShape,
                                            color = if (selectedTab == index) {
                                                MaterialTheme.colorScheme.primaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.surfaceVariant
                                            }
                                        ) {
                                            Text(
                                                text = if (count > 99) "99+" else count.toString(),
                                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                                maxLines = 1,
                                                softWrap = false,
                                                color = if (selectedTab == index) {
                                                    MaterialTheme.colorScheme.onPrimaryContainer
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                },
                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        )
                    }
                }

                AnimatedVisibility(visible = isPaused) {
                    Surface(
                        color = WarningOrange.copy(alpha = 0.14f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    Icons.Default.PauseCircle,
                                    contentDescription = null,
                                    tint = WarningOrange,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = if (pendingWhilePaused > 0) {
                                        "Stream paused • +$pendingWhilePaused new"
                                    } else {
                                        "Stream paused"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            TextButton(
                                onClick = {
                                    isPaused = false
                                    pausedSnapshot = emptyList()
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                            ) {
                                Text(
                                    text = "Resume",
                                    color = WarningOrange,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }

                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (selectedTab == 1) {
                        item(key = "reshift_only") {
                            FilterChip(
                                selected = scriptOnlyLogcat,
                                onClick = { scriptOnlyLogcat = !scriptOnlyLogcat },
                                label = { Text("ReShift Only") },
                                leadingIcon = {
                                    Icon(
                                        Icons.Default.FilterAlt,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                shape = ReShiftChipShape
                            )
                        }
                    }

                    items(LogLevelFilter.entries, key = { it.name }) { level ->
                        val count = levelCounts[level] ?: 0
                        val labelText = if (level != LogLevelFilter.ALL && count > 0) {
                            "${level.label} ($count)"
                        } else {
                            level.label
                        }
                        val accentColor = when (level) {
                            LogLevelFilter.ERROR -> if (count > 0) ErrorRed else null
                            LogLevelFilter.WARN -> if (count > 0) WarningOrange else null
                            LogLevelFilter.SUCCESS -> if (count > 0) SuccessGreen else null
                            else -> null
                        }

                        FilterChip(
                            selected = selectedLevel == level,
                            onClick = { selectedLevel = level },
                            label = {
                                Text(
                                    text = labelText,
                                    color = if (selectedLevel != level && accentColor != null) {
                                        accentColor
                                    } else {
                                        Color.Unspecified
                                    }
                                )
                            },
                            shape = ReShiftChipShape
                        )
                    }
                }
            }
        }
    ) { padding ->
        if (displayLogs.isEmpty()) {
            EmptyLogsView(
                padding = padding,
                selectedTab = selectedTab,
                isFiltering = isFiltering,
                onClearFilters = {
                    searchQuery = ""
                    selectedLevel = LogLevelFilter.ALL
                    scriptOnlyLogcat = false
                }
            )
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.2f)),
                contentPadding = PaddingValues(
                    start = 12.dp,
                    end = 12.dp,
                    top = 10.dp,
                    bottom = 72.dp
                ),
                verticalArrangement = Arrangement.spacedBy(if (isTerminalOrder) 4.dp else 8.dp)
            ) {
                items(displayLogs, key = { it.id }) { entry ->
                    val isExpanded = expandedLogId == entry.id
                    if (isTerminalOrder) {
                        FridaTerminalRow(
                            entry = entry,
                            timeFormat = timeFormat,
                            searchQuery = searchQuery,
                            compiledRegex = compiledRegex,
                            isExpanded = isExpanded,
                            onToggleExpand = {
                                expandedLogId = if (isExpanded) null else entry.id
                            },
                            onCopy = {
                                copySingleLog(context, entry, timeFormat)
                            },
                            onShare = {
                                shareSingleLog(context, entry, timeFormat)
                            }
                        )
                    } else {
                        LogCard(
                            entry = entry,
                            timeFormat = timeFormat,
                            searchQuery = searchQuery,
                            compiledRegex = compiledRegex,
                            isExpanded = isExpanded,
                            onToggleExpand = {
                                expandedLogId = if (isExpanded) null else entry.id
                            },
                            onCopy = {
                                copySingleLog(context, entry, timeFormat)
                            },
                            onShare = {
                                shareSingleLog(context, entry, timeFormat)
                            }
                        )
                    }
                }
            }
        }
    }
}

private fun formatSingleLogLine(entry: LogManager.LogEntry, timeFormat: SimpleDateFormat): String {
    val timestamp = timeFormat.format(Date(entry.timestamp))
    val label = entry.tag ?: entry.packageName
    return "[$timestamp] [${entry.level}] $label: ${entry.message}"
}

private fun copySingleLog(context: Context, entry: LogManager.LogEntry, timeFormat: SimpleDateFormat) {
    val text = formatSingleLogLine(entry, timeFormat)
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    clipboard?.setPrimaryClip(ClipData.newPlainText("ReShift Log", text))
    Toast.makeText(context, "Log copied to clipboard", Toast.LENGTH_SHORT).show()
}

private suspend fun copyLogsToClipboard(context: Context, logs: List<LogManager.LogEntry>) {
    if (logs.isEmpty()) return
    val text = withContext(Dispatchers.Default) {
        val localFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault())
        buildString(logs.size * 96) {
            logs.forEach { entry ->
                append(formatSingleLogLine(entry, localFormat))
                append('\n')
            }
        }
    }
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    clipboard?.setPrimaryClip(ClipData.newPlainText("ReShift Logs", text))
    Toast.makeText(context, "Copied ${logs.size} log entries", Toast.LENGTH_SHORT).show()
}

private fun shareSingleLog(context: Context, entry: LogManager.LogEntry, timeFormat: SimpleDateFormat) {
    val text = formatSingleLogLine(entry, timeFormat)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
        putExtra(Intent.EXTRA_SUBJECT, "Log from ReShift")
    }
    context.startActivity(Intent.createChooser(intent, "Share Log"))
}

private suspend fun shareLogsAsync(context: Context, title: String, logs: List<LogManager.LogEntry>) {
    if (logs.isEmpty()) return

    val result = withContext(Dispatchers.IO) {
        runCatching {
            val localTimeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault())
            val headerTime = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
            val sb = StringBuilder(logs.size * 100 + 128)
            sb.append("ReShift Snakeloader - $title Logs\n")
            sb.append("Exported: $headerTime (${logs.size} entries)\n")
            sb.append("------------------------------------------\n\n")

            logs.forEach { entry ->
                sb.append(formatSingleLogLine(entry, localTimeFormat)).append('\n')
            }

            val fileName = "snakeloader_${title.lowercase(Locale.ROOT).replace(" ", "_")}_logs.txt"
            val file = File(context.cacheDir, fileName)
            file.writeText(sb.toString())
            FileProvider.getUriForFile(context, "${context.packageName}.provider", file)
        }
    }

    result.onSuccess { uri ->
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "ReShift Snakeloader Logs - $title")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Share All Logs"))
    }.onFailure { error ->
        Toast.makeText(context, "Export failed: ${error.message}", Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun levelColorFor(level: LogManager.LogLevel): Color = when (level) {
    LogManager.LogLevel.ERROR -> ErrorRed
    LogManager.LogLevel.WARN -> WarningOrange
    LogManager.LogLevel.SUCCESS -> SuccessGreen
    LogManager.LogLevel.DEBUG -> InfoBlue
    LogManager.LogLevel.VERBOSE -> Color(0xFFB0BEC5)
    LogManager.LogLevel.INFO -> MaterialTheme.colorScheme.primary
}

private fun highlightText(
    text: String,
    query: String,
    compiledRegex: Regex?,
    highlightBg: Color,
    highlightFg: Color
): AnnotatedString {
    if (query.isBlank()) return AnnotatedString(text)

    val highlightStyle = SpanStyle(
        background = highlightBg,
        color = highlightFg,
        fontWeight = FontWeight.Bold
    )

    return buildAnnotatedString {
        if (compiledRegex != null) {
            var lastEnd = 0
            compiledRegex.findAll(text).forEach { match ->
                if (match.range.first > lastEnd) {
                    append(text.substring(lastEnd, match.range.first))
                }
                if (!match.range.isEmpty()) {
                    withStyle(highlightStyle) {
                        append(text.substring(match.range.first, match.range.last + 1))
                    }
                    lastEnd = match.range.last + 1
                }
            }
            if (lastEnd < text.length) {
                append(text.substring(lastEnd))
            }
        } else {
            var startIndex = 0
            while (startIndex < text.length) {
                val matchIndex = text.indexOf(query, startIndex, ignoreCase = true)
                if (matchIndex < 0) {
                    append(text.substring(startIndex))
                    break
                }
                if (matchIndex > startIndex) {
                    append(text.substring(startIndex, matchIndex))
                }
                withStyle(highlightStyle) {
                    append(text.substring(matchIndex, matchIndex + query.length))
                }
                startIndex = matchIndex + query.length
            }
        }
    }
}

@Composable
fun EmptyLogsView(
    padding: PaddingValues,
    selectedTab: Int,
    isFiltering: Boolean,
    onClearFilters: () -> Unit = {}
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 32.dp)
        ) {
            Icon(
                if (isFiltering) Icons.Outlined.SearchOff else Icons.Outlined.History,
                contentDescription = null,
                modifier = Modifier.size(72.dp),
                tint = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
            )
            Spacer(Modifier.height(16.dp))
            Text(
                text = if (isFiltering) "No logs match your filter." else when (selectedTab) {
                    0 -> "No script logs recorded."
                    1 -> "No Logcat entries captured."
                    2 -> "Frida CLI is idle. No output captured."
                    else -> ""
                },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.outline
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (isFiltering) "Try adjusting your search or level filters."
                else "Logs will appear here once injection starts.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline
            )
            if (isFiltering) {
                Spacer(Modifier.height(16.dp))
                OutlinedButton(onClick = onClearFilters) {
                    Icon(Icons.Default.FilterAltOff, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Reset Filters")
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LogCard(
    entry: LogManager.LogEntry,
    timeFormat: SimpleDateFormat,
    searchQuery: String = "",
    compiledRegex: Regex? = null,
    isExpanded: Boolean = false,
    onToggleExpand: () -> Unit = {},
    onCopy: () -> Unit = {},
    onShare: () -> Unit
) {
    val levelColor = levelColorFor(entry.level)
    val levelIcon = when (entry.level) {
        LogManager.LogLevel.ERROR -> Icons.Default.Error
        LogManager.LogLevel.WARN -> Icons.Default.Warning
        LogManager.LogLevel.SUCCESS -> Icons.Default.CheckCircle
        LogManager.LogLevel.DEBUG -> Icons.Default.BugReport
        else -> Icons.Default.Info
    }

    val highlightBg = MaterialTheme.colorScheme.primaryContainer
    val highlightFg = MaterialTheme.colorScheme.onPrimaryContainer

    val displayTag = entry.tag ?: entry.packageName.substringAfterLast('.').ifBlank { "System" }
    val highlightedTag = remember(displayTag, searchQuery, compiledRegex, highlightBg, highlightFg) {
        highlightText(displayTag, searchQuery, compiledRegex, highlightBg, highlightFg)
    }
    val highlightedMessage = remember(entry.message, searchQuery, compiledRegex, highlightBg, highlightFg) {
        highlightText(entry.message, searchQuery, compiledRegex, highlightBg, highlightFg)
    }

    ReShiftCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = onToggleExpand,
                    onLongClick = onCopy
                )
                .animateContentSize()
                .padding(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(if (isExpanded) 56.dp else 40.dp)
                    .clip(CircleShape)
                    .background(levelColor)
                    .align(Alignment.Top)
            )

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f, fill = false)
                    ) {
                        Icon(
                            levelIcon,
                            contentDescription = null,
                            tint = levelColor,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = highlightedTag,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = levelColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (entry.isScriptRelated && entry.tag != null && entry.packageName != entry.tag) {
                            Spacer(Modifier.width(6.dp))
                            Surface(
                                shape = ReShiftBadgeShape,
                                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f)
                            ) {
                                Text(
                                    text = entry.packageName.substringAfterLast('.'),
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                )
                            }
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = timeFormat.format(Date(entry.timestamp)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        fontFamily = FontFamily.Monospace
                    )
                }

                Spacer(Modifier.height(6.dp))

                Text(
                    text = highlightedMessage,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 16.sp
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = if (isExpanded) Int.MAX_VALUE else 4,
                    overflow = TextOverflow.Ellipsis
                )

                if (isExpanded) {
                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${entry.level.name} • ${entry.packageName}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(
                                onClick = onCopy,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Copy", style = MaterialTheme.typography.labelSmall)
                            }
                            TextButton(
                                onClick = onShare,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Share", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FridaTerminalRow(
    entry: LogManager.LogEntry,
    timeFormat: SimpleDateFormat,
    searchQuery: String,
    compiledRegex: Regex?,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit,
    onCopy: () -> Unit,
    onShare: () -> Unit
) {
    val levelColor = levelColorFor(entry.level)
    val highlightBg = MaterialTheme.colorScheme.primaryContainer
    val highlightFg = MaterialTheme.colorScheme.onPrimaryContainer

    val highlightedMessage = remember(entry.message, searchQuery, compiledRegex, highlightBg, highlightFg) {
        highlightText(entry.message, searchQuery, compiledRegex, highlightBg, highlightFg)
    }

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
        tonalElevation = 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onToggleExpand,
                onLongClick = onCopy
            )
            .animateContentSize()
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Box(
                    modifier = Modifier
                        .padding(top = 3.dp)
                        .width(3.dp)
                        .height(14.dp)
                        .clip(CircleShape)
                        .background(levelColor)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = timeFormat.format(Date(entry.timestamp)),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                    modifier = Modifier.padding(top = 1.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = highlightedMessage,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        lineHeight = 16.sp
                    ),
                    color = if (entry.level == LogManager.LogLevel.ERROR || entry.level == LogManager.LogLevel.SUCCESS || entry.level == LogManager.LogLevel.WARN) {
                        levelColor
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    modifier = Modifier.weight(1f)
                )
            }

            if (isExpanded) {
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = onCopy,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Copy", style = MaterialTheme.typography.labelSmall)
                    }
                    TextButton(
                        onClick = onShare,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Share", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}
