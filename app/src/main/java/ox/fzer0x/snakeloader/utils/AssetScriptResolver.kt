package ox.fzer0x.snakeloader.utils

import android.content.Context
import java.io.FileNotFoundException
import java.net.URLDecoder

/**
 * Resolves bundled Frida JS scripts from APK assets without requiring duplicate copies
 * between the assets root and ReShiftModules subdirectories.
 *
 * Supports legacy and current asset directory structures (e.g. Repo <-> FRIDA-TOOLKIT by Ishanoshada).
 */
object AssetScriptResolver {

    /**
     * Resolves and reads script content from ReShiftModules assets given a relative or full path,
     * handling directory renames (e.g. Repo <-> FRIDA-TOOLKIT by Ishanoshada) and URL decoding.
     * Returns Pair(content, cleanRelativePath) or null if not found.
     */
    fun resolveAssetContent(context: Context, path: String): Pair<String, String>? {
        if (path.isBlank()) return null

        val decodedPath = try {
            URLDecoder.decode(path, "UTF-8")
        } catch (_: Exception) {
            path
        }

        val cleanPath = decodedPath.trim()
            .removePrefix("asset://")
            .removePrefix("ReShiftModules/")
            .removePrefix("app/src/main/assets/ReShiftModules/")
            .replace("MOD - GAME/", "GAMES/")
            .trim('/')

        val fileName = cleanPath.substringAfterLast("/")
        val candidates = mutableListOf<String>()

        candidates.add(cleanPath)

        // Legacy / New directory mapping
        if (cleanPath.startsWith("FRIDA-TOOLBOX/")) {
            candidates.add(cleanPath)
        } else if (cleanPath.startsWith("Repo/")) {
            candidates.add(cleanPath.replaceFirst("Repo/", "FRIDA-TOOLBOX/"))
            candidates.add(cleanPath.removePrefix("Repo/"))
        } else if (cleanPath.startsWith("FRIDA-TOOLKIT by Ishanoshada/")) {
            candidates.add(cleanPath.replaceFirst("FRIDA-TOOLKIT by Ishanoshada/", "FRIDA-TOOLBOX/"))
            candidates.add(cleanPath.removePrefix("FRIDA-TOOLKIT by Ishanoshada/"))
        } else {
            candidates.add("FRIDA-TOOLBOX/$cleanPath")
            candidates.add("FRIDA-TOOLKIT by Ishanoshada/$cleanPath")
            candidates.add("Repo/$cleanPath")
        }

        // Category & root fallbacks
        candidates.add("GAMES/$fileName")
        candidates.add("DEVELOPMENT/$fileName")
        candidates.add(fileName)

        for (cand in candidates.distinct()) {
            try {
                val content = context.assets.open("ReShiftModules/$cand").bufferedReader().use { it.readText() }
                if (content.isNotBlank()) {
                    return Pair(content, cand)
                }
            } catch (_: Exception) {}
        }

        // Assets root fallback for bundled core scripts (e.g. il2cpp_inspector_dumper.js, ue4_lua_bridge.js)
        for (rootCand in listOf(cleanPath, fileName).distinct()) {
            try {
                val content = context.assets.open(rootCand).bufferedReader().use { it.readText() }
                if (content.isNotBlank()) {
                    return Pair(content, rootCand)
                }
            } catch (_: Exception) {}
        }

        // Recursive search fallback in ReShiftModules directory
        fun findRecursively(dir: String): Pair<String, String>? {
            val list = try { context.assets.list(dir) } catch (_: Exception) { null } ?: return null
            for (item in list) {
                val fullPath = if (dir.isEmpty()) item else "$dir/$item"
                if (item.equals(fileName, ignoreCase = true)) {
                    try {
                        val content = context.assets.open(fullPath).bufferedReader().use { it.readText() }
                        if (content.isNotBlank()) {
                            val rel = fullPath.removePrefix("ReShiftModules/").removePrefix("/")
                            return Pair(content, rel)
                        }
                    } catch (_: Exception) {}
                }
                val subList = try { context.assets.list(fullPath) } catch (_: Exception) { null }
                if (!subList.isNullOrEmpty()) {
                    val found = findRecursively(fullPath)
                    if (found != null) return found
                }
            }
            return null
        }

        return findRecursively("ReShiftModules")
    }

    fun readScript(context: Context, assetName: String): String {
        return resolveAssetContent(context, assetName)?.first
            ?: throw FileNotFoundException("Bundled script asset not found: $assetName")
    }

    fun listBundledScriptNames(context: Context): List<String> {
        val discovered = linkedSetOf<String>()
        fun scanDir(path: String, relativePath: String = "") {
            val items = context.assets.list(path) ?: emptyArray()
            for (item in items) {
                val itemRelativePath = if (relativePath.isEmpty()) item else "$relativePath/$item"
                val fullPath = if (path == "ReShiftModules") "ReShiftModules/$item" else "$path/$item"
                try {
                    val subItems = context.assets.list(fullPath)
                    if (!subItems.isNullOrEmpty()) {
                        scanDir(fullPath, itemRelativePath)
                    } else if (item.endsWith(".js", ignoreCase = true)) {
                        discovered.add(itemRelativePath)
                    }
                } catch (_: Exception) {
                    if (item.endsWith(".js", ignoreCase = true)) {
                        discovered.add(itemRelativePath)
                    }
                }
            }
        }
        scanDir("ReShiftModules")
        return discovered.sorted()
    }
}
