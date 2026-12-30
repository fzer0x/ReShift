package ox.fzer0x.snakeloader

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import ox.fzer0x.snakeloader.utils.JsonMessageProcessor
import java.io.BufferedReader
import java.io.InputStreamReader

object LogcatReader {
    private const val TAG = "LogcatReader"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var job: Job? = null

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    @Synchronized
    fun start(dynamicUiManager: DynamicUiManager? = null, stalkerManager: StalkerManager? = null) {
        if (job?.isActive == true) return

        _isRunning.value = true
        job = scope.launch {
            try {
                while (isActive) {
                    LogManager.addLogcatEntry(
                        message = "Logcat monitoring starting...",
                        packageName = "System",
                        isScriptRelated = true,
                        tag = "Logcat"
                    )
                    var process: Process? = null
                    var reader: BufferedReader? = null
                    try {
                        process = try {
                            Log.d(TAG, "Starting logcat via su")
                            ProcessBuilder("su", "-c", "logcat -v threadtime")
                                .redirectErrorStream(true)
                                .start()
                        } catch (e: Exception) {
                            Log.d(TAG, "Starting logcat via normal exec")
                            ProcessBuilder("logcat", "-v", "threadtime")
                                .redirectErrorStream(true)
                                .start()
                        }

                        reader = BufferedReader(InputStreamReader(process.inputStream))
                        LogManager.addLogcatEntry(
                            message = "Logcat stream connected.",
                            packageName = "System",
                            isScriptRelated = true,
                            tag = "Logcat"
                        )

                        while (isActive) {
                            val line = reader.readLine() ?: break
                            if (line.isBlank()) continue

                            if (dynamicUiManager != null && stalkerManager != null) {
                                JsonMessageProcessor.processLine(line, dynamicUiManager, stalkerManager)
                            }

                            val parsed = LogcatParser.parse(line)
                            LogManager.addLogcatEntry(
                                message = parsed.message,
                                packageName = parsed.scriptName ?: parsed.tag,
                                isScriptRelated = parsed.isScriptRelated,
                                priority = parsed.priority,
                                tag = parsed.tag
                            )

                            if (parsed.shouldForwardToScriptLogs) {
                                val scriptLevel = when (parsed.priority) {
                                    "E", "F" -> LogManager.LogLevel.ERROR
                                    "W" -> LogManager.LogLevel.WARN
                                    "D" -> LogManager.LogLevel.DEBUG
                                    "V" -> LogManager.LogLevel.VERBOSE
                                    else -> null
                                }
                                LogManager.addLog(
                                    packageName = parsed.scriptName ?: parsed.tag,
                                    message = parsed.message,
                                    isError = scriptLevel == LogManager.LogLevel.ERROR,
                                    tag = if (parsed.isZygiskRelated) "Zygisk" else parsed.tag,
                                    level = scriptLevel
                                )
                            }
                        }
                    } catch (e: Exception) {
                        if (isActive) {
                            Log.e(TAG, "Error reading logcat", e)
                            LogManager.addLogcatEntry(
                                message = "Logcat error: ${e.message}",
                                packageName = "Error",
                                isScriptRelated = true,
                                priority = "E",
                                tag = "Logcat"
                            )
                        }
                    } finally {
                        runCatching { reader?.close() }
                        runCatching {
                            process?.destroy()
                            process?.destroyForcibly()
                        }
                    }

                    if (isActive) {
                        Log.w(TAG, "Logcat process died, restarting in 2 seconds...")
                        delay(2000)
                    }
                }
            } finally {
                _isRunning.value = false
            }
        }
    }

    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
        _isRunning.value = false
    }
}
