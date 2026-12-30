package ox.fzer0x.snakeloader.service

import android.R
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.google.gson.Gson
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import ox.fzer0x.snakeloader.ai.OnDeviceLlmEngine
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.HttpsURLConnection

data class GgufDownloadState(
    val activeFileName: String? = null,
    val isDownloading: Boolean = false,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val lastCompletedFile: String? = null,
    val error: String? = null
)

data class OllamaPullProgress(
    val status: String? = null,
    val digest: String? = null,
    val total: Long? = null,
    val completed: Long? = null,
    val error: String? = null
)

class ModelDownloadService : Service() {

    companion object {
        private const val TAG = "ModelDownloadService"
        const val CHANNEL_ID = "ollama_model_download_channel"
        const val NOTIFICATION_ID = 9982

        const val ACTION_PULL_MODEL = "ox.fzer0x.snakeloader.PULL_MODEL"
        const val ACTION_DOWNLOAD_GGUF = "ox.fzer0x.snakeloader.DOWNLOAD_GGUF"

        const val EXTRA_BASE_URL = "extra_base_url"
        const val EXTRA_MODEL_NAME = "extra_model_name"
        const val EXTRA_DOWNLOAD_URL = "extra_download_url"
        const val EXTRA_FILENAME = "extra_filename"

        private val _downloadState = MutableStateFlow(GgufDownloadState())
        val downloadState: StateFlow<GgufDownloadState> = _downloadState.asStateFlow()
    }

    private val gson = Gson()
    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action

        createNotificationChannel()

        if (action == ACTION_DOWNLOAD_GGUF) {
            val downloadUrl = intent.getStringExtra(EXTRA_DOWNLOAD_URL) 
                ?: "https://huggingface.co/Qwen/Qwen2.5-Coder-1.5B-Instruct-GGUF/resolve/main/qwen2.5-coder-1.5b-instruct-q4_k_m.gguf"
            val fileName = intent.getStringExtra(EXTRA_FILENAME) ?: "qwen2.5-coder-1.5b-instruct-q4_k_m.gguf"

            val initialNotification = NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("Downloading Local LLM GGUF")
                .setContentText("Downloading $fileName...")
                .setSmallIcon(R.drawable.stat_sys_download)
                .setOngoing(true)
                .setProgress(100, 0, true)
                .build()

            startForeground(NOTIFICATION_ID, initialNotification)

            serviceScope.launch {
                downloadDirectGguf(downloadUrl, fileName)
            }

        } else if (action == ACTION_PULL_MODEL) {
            val baseUrl = intent.getStringExtra(EXTRA_BASE_URL) ?: "http://127.0.0.1:11434"
            val modelName = intent.getStringExtra(EXTRA_MODEL_NAME) ?: "richardyoung/qwen2.5-7b-instruct-abliterated:latest"

            val initialNotification = NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("Downloading Ollama Model")
                .setContentText("Initializing pull for $modelName...")
                .setSmallIcon(R.drawable.stat_sys_download)
                .setOngoing(true)
                .setProgress(100, 0, true)
                .build()

            startForeground(NOTIFICATION_ID, initialNotification)

            serviceScope.launch {
                pullModelStream(baseUrl, modelName)
            }
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Model Download Service",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private suspend fun downloadDirectGguf(downloadUrl: String, fileName: String): Unit = withContext(Dispatchers.IO) {
        val notificationManager = getSystemService(NotificationManager::class.java)
        val notifBuilder = NotificationCompat.Builder(this@ModelDownloadService, CHANNEL_ID)
            .setContentTitle("Downloading GGUF Model")
            .setSmallIcon(R.drawable.stat_sys_download)
            .setOngoing(true)

        val modelsDir = File(filesDir, "models")
        if (!modelsDir.exists()) modelsDir.mkdirs()
        val finalFile = File(modelsDir, fileName)
        val partFile = File(modelsDir, "$fileName.part")

        // Remove any previously truncated/corrupted final .gguf before starting a clean download
        if (finalFile.exists() && (!OnDeviceLlmEngine.isValidGgufHeader(finalFile) || finalFile.length() < OnDeviceLlmEngine.MIN_VALID_GGUF_BYTES)) {
            finalFile.delete()
        }

        val existingPartBytes = if (partFile.exists() && partFile.length() > 0L) partFile.length() else 0L
        _downloadState.value = GgufDownloadState(
            activeFileName = fileName,
            isDownloading = true,
            downloadedBytes = existingPartBytes,
            totalBytes = 0L
        )

        var currentUrl = downloadUrl
        var connection: HttpURLConnection? = null
        var redirects = 0
        val maxRedirects = 10

        try {
            while (redirects < maxRedirects) {
                val url = URL(currentUrl)
                connection = url.openConnection() as HttpURLConnection
                connection.connectTimeout = 30000
                connection.readTimeout = 60000
                connection.instanceFollowRedirects = false
                connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Android; Mobile; ReShift)")
                if (existingPartBytes > 0L) {
                    connection.setRequestProperty("Range", "bytes=$existingPartBytes-")
                }

                if (connection is HttpsURLConnection) {
                    connection.hostnameVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
                }

                val responseCode = connection.responseCode
                if (responseCode in listOf(301, 302, 303, 307, 308)) {
                    val location = connection.getHeaderField("Location")
                    if (!location.isNullOrBlank()) {
                        Log.i(TAG, "Following redirect ($responseCode) -> $location")
                        currentUrl = location
                        connection.disconnect()
                        redirects++
                        continue
                    }
                }

                if (responseCode == 416 && existingPartBytes > 0L) {
                    // Range not satisfiable (stale .part file larger than remote): delete and restart from 0
                    Log.w(TAG, "HTTP 416 for $fileName.part; resetting partial file.")
                    partFile.delete()
                    connection.disconnect()
                    downloadDirectGguf(downloadUrl, fileName)
                    return@withContext
                }

                if (responseCode !in 200..299) {
                    _downloadState.value = GgufDownloadState(
                        activeFileName = null,
                        isDownloading = false,
                        error = "HTTP Error $responseCode"
                    )
                    updateFinishedNotification(notificationManager, notifBuilder, "HTTP Error $responseCode", success = false)
                    return@withContext
                }

                break
            }

            val nonNullConn = connection ?: run {
                _downloadState.value = GgufDownloadState(isDownloading = false, error = "Connection failed")
                updateFinishedNotification(notificationManager, notifBuilder, "Connection failed", success = false)
                return@withContext
            }

            val isResuming = nonNullConn.responseCode == 206 && existingPartBytes > 0L
            val contentLength = nonNullConn.contentLengthLong
            val expectedTotalBytes = when {
                isResuming && contentLength > 0L -> existingPartBytes + contentLength
                !isResuming && contentLength > 0L -> contentLength
                else -> -1L
            }

            val startOffset = if (isResuming) existingPartBytes else 0L
            if (!isResuming && partFile.exists()) {
                partFile.delete()
            }

            var totalRead = startOffset
            val buffer = ByteArray(32768)
            var count = 0
            var lastUpdate = 0L

            nonNullConn.inputStream.use { input ->
                FileOutputStream(partFile, isResuming).use { output ->
                    while (isActive && input.read(buffer).also { count = it } != -1) {
                        output.write(buffer, 0, count)
                        totalRead += count

                        val now = System.currentTimeMillis()
                        if (now - lastUpdate > 800) {
                            lastUpdate = now
                            _downloadState.value = GgufDownloadState(
                                activeFileName = fileName,
                                isDownloading = true,
                                downloadedBytes = totalRead,
                                totalBytes = expectedTotalBytes.coerceAtLeast(0L)
                            )
                            val downloadedMb = totalRead / (1024 * 1024)
                            if (expectedTotalBytes > 0L) {
                                val totalMb = expectedTotalBytes / (1024 * 1024)
                                val percent = ((totalRead.toDouble() / expectedTotalBytes.toDouble()) * 100).toInt().coerceIn(0, 100)
                                notifBuilder.setContentText("$fileName ($downloadedMb / $totalMb MB - $percent%)")
                                notifBuilder.setProgress(100, percent, false)
                            } else {
                                notifBuilder.setContentText("$fileName ($downloadedMb MB downloaded)")
                                notifBuilder.setProgress(100, 0, true)
                            }
                            notificationManager?.notify(NOTIFICATION_ID, notifBuilder.build())
                        }
                    }
                    output.flush()
                }
            }

            // Strict integrity verification BEFORE promoting .part -> .gguf
            val lengthMatches = if (expectedTotalBytes > 0L) {
                partFile.length() == expectedTotalBytes
            } else {
                partFile.length() >= OnDeviceLlmEngine.MIN_VALID_GGUF_BYTES
            }
            val headerValid = OnDeviceLlmEngine.isValidGgufHeader(partFile)

            if (!isActive || !lengthMatches || !headerValid) {
                val downloadedMb = partFile.length() / (1024 * 1024)
                val expectedMb = if (expectedTotalBytes > 0L) expectedTotalBytes / (1024 * 1024) else -1L
                val reason = when {
                    !isActive -> "Download cancelled ($downloadedMb MB saved as .part for resume)"
                    !lengthMatches -> "Download incomplete ($downloadedMb / $expectedMb MB)"
                    else -> "Downloaded file failed GGUF header verification"
                }
                Log.w(TAG, "Refusing to promote $fileName.part: $reason")
                if (!headerValid && partFile.exists()) {
                    partFile.delete()
                }
                _downloadState.value = GgufDownloadState(
                    activeFileName = null,
                    isDownloading = false,
                    downloadedBytes = if (partFile.exists()) partFile.length() else 0L,
                    totalBytes = expectedTotalBytes.coerceAtLeast(0L),
                    error = reason
                )
                updateFinishedNotification(notificationManager, notifBuilder, reason, success = false)
                return@withContext
            }

            if (finalFile.exists()) finalFile.delete()
            val promoted = partFile.renameTo(finalFile)
            if (!promoted) {
                throw IllegalStateException("Failed to finalize ${partFile.name} -> ${finalFile.name}")
            }

            _downloadState.value = GgufDownloadState(
                activeFileName = null,
                isDownloading = false,
                downloadedBytes = finalFile.length(),
                totalBytes = finalFile.length(),
                lastCompletedFile = finalFile.name
            )
            updateFinishedNotification(
                notificationManager,
                notifBuilder,
                "Verified & saved ${finalFile.name} (${finalFile.length() / (1024 * 1024)} MB)",
                success = true
            )

        } catch (e: Exception) {
            Log.e(TAG, "GGUF download failed/aborted", e)
            val errMsg = if (e is CancellationException) "Download cancelled" else "Download Error: ${e.message}"
            _downloadState.value = GgufDownloadState(
                activeFileName = null,
                isDownloading = false,
                downloadedBytes = if (partFile.exists()) partFile.length() else 0L,
                error = errMsg
            )
            updateFinishedNotification(notificationManager, notifBuilder, errMsg, success = false)
        } finally {
            connection?.disconnect()
            stopForegroundCompat()
        }
    }

    private suspend fun pullModelStream(baseUrl: String, modelName: String) = withContext(Dispatchers.IO) {
        val cleanBaseUrl = baseUrl.trim().removeSuffix("/").removeSuffix("/v1")
        val targetUrl = "$cleanBaseUrl/api/pull"

        val notificationManager = getSystemService(NotificationManager::class.java)
        val notifBuilder = NotificationCompat.Builder(this@ModelDownloadService, CHANNEL_ID)
            .setContentTitle("Downloading $modelName")
            .setSmallIcon(R.drawable.stat_sys_download)
            .setOngoing(true)

        var connection: HttpURLConnection? = null
        try {
            val jsonPayload = gson.toJson(mapOf("name" to modelName, "stream" to true))
            val url = URL(targetUrl)
            connection = url.openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.connectTimeout = 30000
            connection.readTimeout = 0 // Stream until complete
            connection.doOutput = true

            OutputStreamWriter(connection.outputStream, "UTF-8").use { writer ->
                writer.write(jsonPayload)
                writer.flush()
            }

            val responseCode = connection.responseCode
            if (responseCode !in 200..299) {
                val errText = connection.errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP $responseCode"
                updateFinishedNotification(notificationManager, notifBuilder, "Download Failed: $errText", success = false)
                return@withContext
            }

            val reader = BufferedReader(InputStreamReader(connection.inputStream, "UTF-8"))
            var line: String?

            while (reader.readLine().also { line = it } != null) {
                val currentLine = line?.trim() ?: continue
                if (currentLine.isBlank()) continue

                try {
                    val progressObj = gson.fromJson(currentLine, OllamaPullProgress::class.java)
                    if (progressObj.error != null) {
                        updateFinishedNotification(notificationManager, notifBuilder, "Error: ${progressObj.error}", success = false)
                        return@withContext
                    }

                    val statusMsg = progressObj.status ?: "Pulling layers..."
                    val totalBytes = progressObj.total ?: 0L
                    val completedBytes = progressObj.completed ?: 0L

                    if (totalBytes > 0) {
                        val progressPercent = ((completedBytes.toDouble() / totalBytes.toDouble()) * 100).toInt()
                        val completedMb = completedBytes / (1024 * 1024)
                        val totalMb = totalBytes / (1024 * 1024)

                        notifBuilder.setContentText("$statusMsg ($completedMb / $totalMb MB - $progressPercent%)")
                        notifBuilder.setProgress(100, progressPercent, false)
                    } else {
                        notifBuilder.setContentText(statusMsg)
                        notifBuilder.setProgress(100, 0, true)
                    }

                    notificationManager?.notify(NOTIFICATION_ID, notifBuilder.build())
                } catch (e: Exception) {
                    Log.w(TAG, "Failed parsing progress line: $currentLine", e)
                }
            }

            updateFinishedNotification(notificationManager, notifBuilder, "Model $modelName downloaded successfully!", success = true)

        } catch (e: Exception) {
            Log.e(TAG, "Model download error", e)
            updateFinishedNotification(notificationManager, notifBuilder, "Download error: ${e.message}", success = false)
        } finally {
            connection?.disconnect()
            stopForegroundCompat()
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_DETACH)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun updateFinishedNotification(
        manager: NotificationManager?,
        builder: NotificationCompat.Builder,
        message: String,
        success: Boolean
    ) {
        val finishedNotif = builder
            .setContentTitle(if (success) "Download Complete" else "Download Failed")
            .setContentText(message)
            .setSmallIcon(if (success) R.drawable.stat_sys_download_done else R.drawable.stat_notify_error)
            .setOngoing(false)
            .setProgress(0, 0, false)
            .build()

        manager?.notify(NOTIFICATION_ID, finishedNotif)
    }
}
