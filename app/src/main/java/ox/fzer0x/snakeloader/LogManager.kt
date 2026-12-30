package ox.fzer0x.snakeloader

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicLong

object LogManager {
    enum class LogLevel {
        INFO, SUCCESS, WARN, ERROR, DEBUG, VERBOSE
    }

    private val idCounter = AtomicLong(0)

    @Immutable
    data class LogEntry(
        val id: Long,
        val timestamp: Long = System.currentTimeMillis(),
        val packageName: String,
        val message: String,
        val level: LogLevel = LogLevel.INFO,
        val tag: String? = null,
        val isScriptRelated: Boolean = false
    )

    private const val MAX_LOGS = 1000
    private const val MAX_LOGCAT_ENTRIES = 2000
    private const val FLUSH_INTERVAL_MS = 120L

    private val lock = Any()

    private val logsDeque = ArrayDeque<LogEntry>(MAX_LOGS)
    private val fridaLogsDeque = ArrayDeque<LogEntry>(MAX_LOGS)
    private val logcatEntriesDeque = ArrayDeque<LogEntry>(MAX_LOGCAT_ENTRIES)

    private var logsDirty = false
    private var fridaDirty = false
    private var logcatDirty = false

    private val _logsFlow = MutableStateFlow<List<LogEntry>>(emptyList())
    val logsFlow: StateFlow<List<LogEntry>> = _logsFlow.asStateFlow()

    private val _fridaLogsFlow = MutableStateFlow<List<LogEntry>>(emptyList())
    val fridaLogsFlow: StateFlow<List<LogEntry>> = _fridaLogsFlow.asStateFlow()

    private val _logcatEntriesFlow = MutableStateFlow<List<LogEntry>>(emptyList())
    val logcatEntriesFlow: StateFlow<List<LogEntry>> = _logcatEntriesFlow.asStateFlow()

    // Synchronous snapshot accessors for background engines and unit tests
    val logs: List<LogEntry>
        get() = synchronized(lock) { logsDeque.toList() }

    val fridaLogs: List<LogEntry>
        get() = synchronized(lock) { fridaLogsDeque.toList() }

    val logcatEntries: List<LogEntry>
        get() = synchronized(lock) { logcatEntriesDeque.toList() }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val flushSignals = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch {
            while (true) {
                flushSignals.receive()
                delay(FLUSH_INTERVAL_MS)
                flushDirty()
            }
        }
    }

    private fun scheduleFlush() {
        flushSignals.trySend(Unit)
    }

    private fun flushDirty() {
        var newLogs: List<LogEntry>? = null
        var newFrida: List<LogEntry>? = null
        var newLogcat: List<LogEntry>? = null

        synchronized(lock) {
            if (logsDirty) {
                newLogs = logsDeque.toList()
                logsDirty = false
            }
            if (fridaDirty) {
                newFrida = fridaLogsDeque.toList()
                fridaDirty = false
            }
            if (logcatDirty) {
                newLogcat = logcatEntriesDeque.toList()
                logcatDirty = false
            }
        }

        newLogs?.let { _logsFlow.value = it }
        newFrida?.let { _fridaLogsFlow.value = it }
        newLogcat?.let { _logcatEntriesFlow.value = it }
    }

    fun addLog(
        packageName: String,
        message: String,
        isError: Boolean = false,
        tag: String? = null,
        level: LogLevel? = null
    ) {
        val resolvedLevel = level ?: when {
            isError -> LogLevel.ERROR
            message.contains("[✓]") ||
                message.contains("successfully", ignoreCase = true) ||
                message.contains("injected", ignoreCase = true) -> LogLevel.SUCCESS
            message.contains("warning:", ignoreCase = true) || message.contains("[!]") -> LogLevel.WARN
            else -> LogLevel.INFO
        }
        val entry = LogEntry(
            id = idCounter.incrementAndGet(),
            packageName = packageName,
            message = message,
            level = resolvedLevel,
            tag = tag,
            isScriptRelated = true
        )

        synchronized(lock) {
            logsDeque.addFirst(entry)
            if (logsDeque.size > MAX_LOGS) {
                logsDeque.removeLast()
            }
            logsDirty = true
        }
        scheduleFlush()
    }

    fun addLogcatEntry(
        message: String,
        packageName: String = "Logcat",
        isScriptRelated: Boolean = false,
        priority: String = "I",
        tag: String? = null
    ) {
        val level = when (priority) {
            "E", "F" -> LogLevel.ERROR
            "W" -> LogLevel.WARN
            "D" -> LogLevel.DEBUG
            "V" -> LogLevel.VERBOSE
            else -> {
                if (message.contains("failed", ignoreCase = true) || message.contains("error", ignoreCase = true)) {
                    LogLevel.ERROR
                } else {
                    LogLevel.INFO
                }
            }
        }
        val entry = LogEntry(
            id = idCounter.incrementAndGet(),
            packageName = packageName,
            message = message,
            level = level,
            tag = tag,
            isScriptRelated = isScriptRelated
        )

        synchronized(lock) {
            logcatEntriesDeque.addFirst(entry)
            if (logcatEntriesDeque.size > MAX_LOGCAT_ENTRIES) {
                logcatEntriesDeque.removeLast()
            }
            logcatDirty = true
        }
        scheduleFlush()
    }

    fun addFridaLog(message: String) {
        val parsed = parseFridaLog(message)
        synchronized(lock) {
            fridaLogsDeque.addFirst(parsed)
            if (fridaLogsDeque.size > MAX_LOGS) {
                fridaLogsDeque.removeLast()
            }
            fridaDirty = true
        }
        scheduleFlush()
    }

    fun flush() {
        val newLogs: List<LogEntry>
        val newFrida: List<LogEntry>
        val newLogcat: List<LogEntry>
        synchronized(lock) {
            newLogs = logsDeque.toList()
            newFrida = fridaLogsDeque.toList()
            newLogcat = logcatEntriesDeque.toList()
            logsDirty = false
            fridaDirty = false
            logcatDirty = false
        }
        _logsFlow.value = newLogs
        _fridaLogsFlow.value = newFrida
        _logcatEntriesFlow.value = newLogcat
    }

    private fun parseFridaLog(message: String): LogEntry {
        var level = LogLevel.INFO
        var tag: String? = "FRIDA"

        val trimmed = message.trim()
        if (trimmed.startsWith("____") || trimmed.startsWith("/") || trimmed.startsWith("|") || trimmed.startsWith(">")) {
            return LogEntry(
                id = idCounter.incrementAndGet(),
                packageName = "Frida",
                message = message,
                level = LogLevel.VERBOSE,
                tag = "BANNER",
                isScriptRelated = true
            )
        }

        when {
            message.contains("[✓]") || message.contains("success", ignoreCase = true) -> {
                level = LogLevel.SUCCESS
                tag = "SUCCESS"
            }
            message.contains("[✗]") || message.contains("[ERROR]") || message.contains("Error:", ignoreCase = true) -> {
                level = LogLevel.ERROR
                tag = "ERROR"
            }
            message.contains("[!]") || message.contains("warn", ignoreCase = true) -> {
                level = LogLevel.WARN
                tag = "WARN"
            }
            message.contains("[DEBUG]", ignoreCase = true) -> {
                level = LogLevel.DEBUG
                tag = "DEBUG"
            }
            message.contains("[Snakeloader]") -> {
                tag = "SNAKE"
                if (message.contains("[VERBOSE]")) level = LogLevel.VERBOSE
            }
        }

        return LogEntry(
            id = idCounter.incrementAndGet(),
            packageName = "Frida",
            message = message,
            level = level,
            tag = tag,
            isScriptRelated = true
        )
    }

    fun clearLogs() {
        synchronized(lock) {
            logsDeque.clear()
            logsDirty = false
        }
        _logsFlow.value = emptyList()
    }

    fun clearFridaLogs() {
        synchronized(lock) {
            fridaLogsDeque.clear()
            fridaDirty = false
        }
        _fridaLogsFlow.value = emptyList()
    }

    fun clearLogcat() {
        synchronized(lock) {
            logcatEntriesDeque.clear()
            logcatDirty = false
        }
        _logcatEntriesFlow.value = emptyList()
    }
}
