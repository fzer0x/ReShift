package ox.fzer0x.snakeloader.patcher

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.atomic.AtomicInteger

data class SplitInstallEvent(
    val sessionId: Int,
    val status: Int,
    val isSuccess: Boolean,
    val message: String
)

/**
 * Installs single APKs and multi-APK Split Bundles (`base.apk` + `split_config.*.apk`) atomically
 * using Android's [PackageInstaller.Session] API with 64 KB streaming writes.
 */
object SplitApkInstaller {

    const val ACTION_INSTALL_RESULT = "ox.fzer0x.snakeloader.action.SPLIT_APK_INSTALL_RESULT"
    private const val STREAM_BUFFER_SIZE = 64 * 1024
    private val requestCodeCounter = AtomicInteger(4100)

    private val _events = MutableSharedFlow<SplitInstallEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<SplitInstallEvent> = _events.asSharedFlow()

    internal fun emitEvent(event: SplitInstallEvent) {
        _events.tryEmit(event)
    }

    /**
     * Stages all [apkFiles] into a single [PackageInstaller.Session] and commits it so Android's
     * Package Installer prompts the user once to install the entire APK / Split-APK set.
     *
     * @return Result containing the created `sessionId` on commit, or an error if permission is
     * missing or staging fails.
     */
    suspend fun installApkSet(
        context: Context,
        apkFiles: List<File>,
        onProgress: (String) -> Unit = {}
    ): Result<Int> = withContext(Dispatchers.IO) {
        val validFiles = apkFiles.filter { it.exists() && it.isFile && it.length() > 0L }
        if (validFiles.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("No valid APK files to install."))
        }

        if (!context.packageManager.canRequestPackageInstalls()) {
            withContext(Dispatchers.Main) {
                Toast.makeText(
                    context,
                    "Please allow 'Install unknown apps' for ReShift, then tap Install again.",
                    Toast.LENGTH_LONG
                ).show()
                val settingsIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(settingsIntent)
            }
            return@withContext Result.failure(
                SecurityException("Install unknown apps permission is not granted.")
            )
        }

        val packageInstaller = context.packageManager.packageInstaller
        val totalSize = validFiles.sumOf { it.length() }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setSize(totalSize)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
            }
        }

        var sessionId = -1
        var session: PackageInstaller.Session? = null
        try {
            sessionId = packageInstaller.createSession(params)
            session = packageInstaller.openSession(sessionId)

            val buffer = ByteArray(STREAM_BUFFER_SIZE)
            validFiles.forEachIndexed { idx, apk ->
                onProgress("Staging [${idx + 1}/${validFiles.size}] ${apk.name} (${apk.length() / (1024 * 1024)} MB)...")
                val entryName = "${idx}_${apk.name.replace(Regex("[^A-Za-z0-9._-]"), "_")}"
                session.openWrite(entryName, 0L, apk.length()).use { out ->
                    BufferedInputStream(FileInputStream(apk), STREAM_BUFFER_SIZE).use { input ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            out.write(buffer, 0, read)
                        }
                    }
                    session.fsync(out)
                }
            }

            onProgress("Committing PackageInstaller session (${validFiles.size} APK(s))...")
            val callbackIntent = Intent(context, SplitInstallResultReceiver::class.java).apply {
                action = ACTION_INSTALL_RESULT
            }
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                requestCodeCounter.incrementAndGet(),
                callbackIntent,
                flags
            )
            session.commit(pendingIntent.intentSender)
            session.close()
            session = null

            Result.success(sessionId)
        } catch (e: Exception) {
            runCatching { session?.abandon() }
            if (sessionId >= 0) {
                runCatching { packageInstaller.abandonSession(sessionId) }
            }
            Result.failure(e)
        }
    }
}

/**
 * Receives callbacks from Android's [PackageInstaller] for both single-APK and multi-APK sessions.
 * Launches the system confirmation UI on [PackageInstaller.STATUS_PENDING_USER_ACTION] and relays
 * final install status to [SplitApkInstaller.events].
 */
class SplitInstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != SplitApkInstaller.ACTION_INSTALL_RESULT) return

        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val rawMsg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()

        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmIntent: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirmIntent != null) {
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(confirmIntent) }
                        .onFailure { e ->
                            val err = "Could not launch system installer: ${e.message}"
                            Toast.makeText(context, err, Toast.LENGTH_LONG).show()
                            SplitApkInstaller.emitEvent(
                                SplitInstallEvent(sessionId, PackageInstaller.STATUS_FAILURE, false, err)
                            )
                        }
                }
            }

            PackageInstaller.STATUS_SUCCESS -> {
                val msg = "Patched APK installed successfully."
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                SplitApkInstaller.emitEvent(SplitInstallEvent(sessionId, status, true, msg))
            }

            PackageInstaller.STATUS_FAILURE_CONFLICT -> {
                val msg = "Signature conflict: Uninstall the original app first, then install the patched APK."
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                SplitApkInstaller.emitEvent(SplitInstallEvent(sessionId, status, false, msg))
            }

            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                val msg = "Installation cancelled by user."
                SplitApkInstaller.emitEvent(SplitInstallEvent(sessionId, status, false, msg))
            }

            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> {
                val msg = "Incompatible APK/ABI for this device${if (rawMsg.isNotBlank()) ": $rawMsg" else "."}"
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                SplitApkInstaller.emitEvent(SplitInstallEvent(sessionId, status, false, msg))
            }

            PackageInstaller.STATUS_FAILURE_STORAGE -> {
                val msg = "Insufficient storage space to install APK."
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                SplitApkInstaller.emitEvent(SplitInstallEvent(sessionId, status, false, msg))
            }

            else -> {
                val msg = if (rawMsg.isNotBlank()) "Install failed ($status): $rawMsg" else "Install failed (status $status)"
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                SplitApkInstaller.emitEvent(SplitInstallEvent(sessionId, status, false, msg))
            }
        }
    }
}
