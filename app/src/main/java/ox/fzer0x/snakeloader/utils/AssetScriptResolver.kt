package ox.fzer0x.snakeloader.utils

import android.content.Context
import java.io.FileNotFoundException

/**
 * Resolves bundled Frida JS scripts from APK assets without requiring duplicate copies
 * between the assets root and ReShiftModules subdirectories.
 */
object AssetScriptResolver {
    private val SEARCH_PREFIXES = listOf(
        "",
        "ReShiftModules/DEVELOPMENT/",
        "ReShiftModules/GAMES/",
        "ReShiftModules/"
    )

    fun readScript(context: Context, assetName: String): String {
        val cleanName = assetName.trimStart('/')
        var lastError: Exception? = null
        for (prefix in SEARCH_PREFIXES) {
            val candidate = if (prefix.isEmpty() || cleanName.startsWith(prefix)) cleanName else "$prefix$cleanName"
            try {
                return context.assets.open(candidate).bufferedReader().use { it.readText() }
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw FileNotFoundException("Bundled script asset not found: $assetName").apply {
            if (lastError != null) initCause(lastError)
        }
    }

    fun listBundledScriptNames(context: Context): List<String> {
        val discovered = linkedSetOf<String>()
        val directories = listOf("", "ReShiftModules/DEVELOPMENT")
        for (dir in directories) {
            try {
                context.assets.list(dir)
                    ?.filter { it.endsWith(".js", ignoreCase = true) }
                    ?.forEach { discovered.add(it) }
            } catch (_: Exception) {
                // Ignore missing directory
            }
        }
        return discovered.sorted()
    }
}
