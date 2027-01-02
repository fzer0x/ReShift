package ox.fzer0x.snakeloader

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import ox.fzer0x.snakeloader.utils.AssetScriptResolver

class ScriptManager(private val context: Context) {
    companion object {
        private const val TAG = "ScriptManager"
        private const val SCRIPTS_FILE = "downloaded_scripts.json"
        private const val ASSIGNMENTS_FILE = "app_assignments.json"
        private const val RECENT_FILE = "recent_scripts.json"
        private const val RECENT_APPS_FILE = "recent_apps.json"
        private const val MAX_RECENT = 10
    }

    private val gson = Gson()
    private val scriptsFile = File(context.filesDir, SCRIPTS_FILE)
    private val assignmentsFile = File(context.filesDir, ASSIGNMENTS_FILE)
    private val recentFile = File(context.filesDir, RECENT_FILE)
    private val recentAppsFile = File(context.filesDir, RECENT_APPS_FILE)

    private var _scripts = mutableListOf<DownloadedScript>()
    private var _assignments = mutableMapOf<String, MutableSet<String>>()
    private var _recent = mutableListOf<String>()
    private var _recentApps = mutableListOf<String>()

    private var isInitialized = false

    fun initialize() {
        if (isInitialized) return
        loadAll()
        isInitialized = true
    }

    private fun loadAll() {
        _scripts = loadList(scriptsFile, object : TypeToken<List<DownloadedScript>>() {}.type)
        
        var modified = false
        _scripts.forEachIndexed { index, script ->
            var updatedContent = script.content
            var updatedPath = script.path
            if (script.id.startsWith("reshift/") || script.repository == "ReShift Modules" || script.path.isNotBlank()) {
                val origPath = if (script.path.isNotBlank()) script.path else script.id.removePrefix("reshift/")
                val resolvedAsset = AssetScriptResolver.resolveAssetContent(context, origPath)
                if (resolvedAsset != null) {
                    val (latestAssetContent, resolvedPath) = resolvedAsset
                    if (latestAssetContent.isNotBlank() && (latestAssetContent != script.content || script.path != resolvedPath)) {
                        updatedContent = latestAssetContent
                        updatedPath = resolvedPath
                        modified = true
                        Log.i(TAG, "Syncing updated asset module to cache: ReShiftModules/$resolvedPath")
                    }
                }
            }

            val result = extractMetadata(updatedContent)
            val extractedMetadata = result["metadata"] as ModuleMetadata
            val description = (result["description"] as? String)
            
            val currentPlaceholder = script.description?.contains("Imported from", ignoreCase = true) ?: true
            val newDescription = if (currentPlaceholder && description != null) description else script.description
            
            val mergedMetadata = extractedMetadata.copy(
                runtime = script.metadata.runtime ?: extractedMetadata.runtime,
                useNoPause = script.metadata.useNoPause ?: extractedMetadata.useNoPause,
                useExceptorOff = script.metadata.useExceptorOff ?: extractedMetadata.useExceptorOff,
                scriptParams = if (script.metadata.scriptParams.isNotEmpty()) script.metadata.scriptParams else extractedMetadata.scriptParams
            )

            if (updatedContent != script.content || updatedPath != script.path || script.metadata != mergedMetadata || script.description != newDescription) {
                _scripts[index] = script.copy(
                    content = updatedContent,
                    path = updatedPath,
                    metadata = mergedMetadata,
                    description = newDescription
                )
                modified = true
            }
        }
        syncAssetModulesWithCache()
        if (modified) saveToFile(scriptsFile, _scripts)

        val assignmentData = loadMap<String, List<String>>(assignmentsFile, object : TypeToken<Map<String, List<String>>>() {}.type)
        _assignments = assignmentData.mapValues { it.value.toMutableSet() }.toMutableMap()
        _recent = loadList(recentFile, object : TypeToken<List<String>>() {}.type)
        _recentApps = loadList(recentAppsFile, object : TypeToken<List<String>>() {}.type)
    }

    fun syncAssetModulesWithCache() {
        try {
            val assetModules = listAssetScripts()
            var modified = false
            for (assetPath in assetModules) {
                val resolved = AssetScriptResolver.resolveAssetContent(context, assetPath) ?: continue
                val (content, cleanPath) = resolved
                val scriptId = "reshift/$cleanPath"

                val existingIndex = _scripts.indexOfFirst {
                    it.id == scriptId ||
                    it.path == cleanPath ||
                    (it.path.substringAfterLast("/") == cleanPath.substringAfterLast("/") && (it.repository == "ReShift Modules" || it.id.startsWith("reshift/")))
                }

                val result = extractMetadata(content)
                val extractedName = result["name"] as? String
                val extractedMetadata = result["metadata"] as ModuleMetadata
                val description = (result["description"] as? String) ?: "Module from ReShift asset repository"

                if (existingIndex != -1) {
                    val existing = _scripts[existingIndex]
                    if (existing.content != content || existing.path != cleanPath) {
                        val mergedMetadata = extractedMetadata.copy(
                            runtime = existing.metadata.runtime ?: extractedMetadata.runtime,
                            useNoPause = existing.metadata.useNoPause ?: extractedMetadata.useNoPause,
                            useExceptorOff = existing.metadata.useExceptorOff ?: extractedMetadata.useExceptorOff,
                            scriptParams = if (existing.metadata.scriptParams.isNotEmpty()) existing.metadata.scriptParams else extractedMetadata.scriptParams
                        )
                        _scripts[existingIndex] = existing.copy(
                            id = scriptId,
                            path = cleanPath,
                            content = content,
                            metadata = mergedMetadata,
                            description = description
                        )
                        modified = true
                        Log.i(TAG, "Updated cached module from asset: $cleanPath")
                    }
                }
            }
            if (modified) {
                saveToFile(scriptsFile, _scripts)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to sync asset modules with cache", e)
        }
    }

    private fun <T> loadList(file: File, type: java.lang.reflect.Type): MutableList<T> {
        return try {
            if (file.exists()) {
                val json = file.readText()
                gson.fromJson(json, type) ?: mutableListOf()
            } else {
                mutableListOf()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load list from ${file.name}", e)
            mutableListOf()
        }
    }

    private fun <K, V> loadMap(file: File, type: java.lang.reflect.Type): MutableMap<K, V> {
        return try {
            if (file.exists()) {
                val json = file.readText()
                gson.fromJson(json, type) ?: mutableMapOf()
            } else {
                mutableMapOf()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load map from ${file.name}", e)
            mutableMapOf()
        }
    }

    private fun saveAll() {
        saveToFile(scriptsFile, _scripts)
        saveToFile(assignmentsFile, _assignments.mapValues { it.value.toList() })
        saveToFile(recentFile, _recent)
        saveToFile(recentAppsFile, _recentApps)
    }

    private fun saveToFile(file: File, data: Any) {
        try {
            val json = gson.toJson(data)
            file.writeText(json)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save to ${file.name}", e)
        }
    }

    fun getScripts(): List<DownloadedScript> = _scripts.toList()

    fun updateScriptContent(scriptId: String, newContent: String) {
        val index = _scripts.indexOfFirst { it.id == scriptId }
        if (index != -1) {
            val script = _scripts[index]
            val result = extractMetadata(newContent)
            val metadata = result["metadata"] as ModuleMetadata
            val description = (result["description"] as? String) ?: script.description
            
            _scripts[index] = script.copy(
                content = newContent,
                metadata = metadata,
                description = description
            )
            saveToFile(scriptsFile, _scripts)
        }
    }

    fun addScript(script: DownloadedScript) {
        val result = extractMetadata(script.content)
        val metadata = result["metadata"] as ModuleMetadata
        val description = (result["description"] as? String) ?: script.description
        
        val enrichedScript = script.copy(metadata = metadata, description = description)
        
        _scripts.removeAll { it.id == enrichedScript.id }
        _scripts.add(enrichedScript)
        saveToFile(scriptsFile, _scripts)
        
        metadata.targetPackages.forEach { pkg ->
            assignScriptToApp(pkg, enrichedScript.id)
        }
    }

    fun importScriptFromUri(uri: android.net.Uri, fileName: String) {
        try {
            val content = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            if (content != null) {
                val result = extractMetadata(content)
                val extractedName = result["name"] as? String
                val description = (result["description"] as? String) ?: "Imported from file manager"
                
                val script = DownloadedScript(
                    id = "local/${System.currentTimeMillis()}/$fileName",
                    name = extractedName ?: fileName.removeSuffix(".js"),
                    content = content,
                    repository = "Local Storage",
                    path = fileName,
                    description = description
                )
                addScript(script)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to import script from URI", e)
        }
    }

    fun listAssetScripts(): List<String> {
        return AssetScriptResolver.listBundledScriptNames(context)
    }

    fun importScriptFromAsset(fileName: String) {
        try {
            val resolved = AssetScriptResolver.resolveAssetContent(context, fileName)
            if (resolved != null) {
                val (content, cleanPath) = resolved
                importScriptFromReShift(cleanPath, content)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to import script from ReShiftModules", e)
        }
    }

    fun importScriptFromReShift(relativePath: String, content: String) {
        try {
            val cleanPath = relativePath.replace("MOD - GAME/", "GAMES/")
            val result = extractMetadata(content)
            val extractedName = result["name"] as? String
            val metadata = result["metadata"] as ModuleMetadata
            val description = (result["description"] as? String) ?: "Module from ReShift GitHub repository"

            val script = DownloadedScript(
                id = "reshift/$cleanPath",
                name = extractedName ?: cleanPath.substringAfterLast("/").removeSuffix(".js"),
                content = content,
                repository = "ReShift Modules",
                path = cleanPath,
                description = description
            )
            addScript(script)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to import script from ReShift Modules", e)
        }
    }

    fun deleteScript(scriptId: String) {
        _scripts.removeAll { it.id == scriptId }
        _recent.remove(scriptId)
        _assignments.values.forEach { it.remove(scriptId) }
        saveAll()
    }

    fun setEnabled(scriptId: String, enabled: Boolean) {
        val index = _scripts.indexOfFirst { it.id == scriptId }
        if (index != -1) {
            _scripts[index] = _scripts[index].copy(isEnabled = enabled)
            saveToFile(scriptsFile, _scripts)
        }
    }

    fun getAssignmentsForApp(packageName: String): List<DownloadedScript> {
        val scriptIds = _assignments[packageName] ?: return emptyList()
        return _scripts.filter { it.id in scriptIds && it.isEnabled }
    }

    fun assignScriptToApp(packageName: String, scriptId: String) {
        _assignments.getOrPut(packageName) { mutableSetOf() }.add(scriptId)
        saveToFile(assignmentsFile, _assignments.mapValues { it.value.toList() })
        addToRecent(scriptId)
    }

    fun unassignScriptFromApp(packageName: String, scriptId: String) {
        _assignments[packageName]?.remove(scriptId)
        saveToFile(assignmentsFile, _assignments.mapValues { it.value.toList() })
    }

    private fun addToRecent(scriptId: String) {
        _recent.remove(scriptId)
        _recent.add(0, scriptId)
        if (_recent.size > MAX_RECENT) {
            _recent = _recent.take(MAX_RECENT).toMutableList()
        }
        saveToFile(recentFile, _recent)
    }

    fun getRecent(): List<DownloadedScript> {
        return _recent.mapNotNull { id -> _scripts.find { it.id == id } }
    }

    fun addToRecentApps(packageName: String) {
        _recentApps.remove(packageName)
        _recentApps.add(0, packageName)
        if (_recentApps.size > 5) {
            _recentApps = _recentApps.take(5).toMutableList()
        }
        saveToFile(recentAppsFile, _recentApps)
    }

    fun getRecentApps(): List<String> {
        return _recentApps.toList()
    }

    fun getAppCountForScript(scriptId: String): Int {
        return _assignments.values.count { scriptId in it }
    }

    fun getAppsForScript(scriptId: String): List<String> {
        return _assignments.filter { scriptId in it.value }.map { it.key }
    }

    fun getAppsWithActiveScripts(): Set<String> {
        val activeScriptIds = _scripts.filter { it.isEnabled }.map { it.id }.toSet()
        return _assignments.filter { entry ->
            entry.value.any { it in activeScriptIds }
        }.keys
    }

    fun duplicateScript(scriptId: String): DownloadedScript? {
        val original = _scripts.find { it.id == scriptId } ?: return null
        val timeStamp = System.currentTimeMillis()
        val newId = "local/$timeStamp/${original.name.lowercase().replace(" ", "_")}_copy.js"
        val newScript = original.copy(
            id = newId,
            name = "${original.name} (Copy)",
            repository = "Local Storage",
            path = "${original.path}_copy.js",
            downloadedAt = timeStamp,
            metadata = original.metadata.copy(noEdit = false)
        )
        addScript(newScript)
        return newScript
    }

    fun updateScriptRuntime(
        scriptId: String,
        runtime: String?,
        useNoPause: Boolean?,
        useExceptorOff: Boolean?,
        settingsManager: SettingsManager? = null
    ) {
        val index = _scripts.indexOfFirst { it.id == scriptId }
        if (index != -1) {
            val currentMeta = _scripts[index].metadata
            val updatedMeta = currentMeta.copy(
                runtime = runtime,
                useNoPause = useNoPause,
                useExceptorOff = useExceptorOff
            )
            _scripts[index] = _scripts[index].copy(metadata = updatedMeta)
            saveToFile(scriptsFile, _scripts)

            if (settingsManager != null) {
                val assignedApps = getAppsForScript(scriptId)
                assignedApps.forEach { pkg ->
                    val currentAppConfig = settingsManager.getAppLaunchConfig(pkg)
                    val updatedAppConfig = currentAppConfig.copy(
                        useRuntimeV8 = if (runtime?.equals("v8", ignoreCase = true) == true) true else currentAppConfig.useRuntimeV8,
                        useNoPause = if (useNoPause == true) true else currentAppConfig.useNoPause,
                        useExceptorOff = if (useExceptorOff == true) true else currentAppConfig.useExceptorOff
                    )
                    settingsManager.setAppLaunchConfig(pkg, updatedAppConfig)
                }
            }
        }
    }

    fun setScriptParams(scriptId: String, params: Map<String, String>) {
        val index = _scripts.indexOfFirst { it.id == scriptId }
        if (index != -1) {
            val currentMeta = _scripts[index].metadata
            val updatedMeta = currentMeta.copy(scriptParams = params)
            _scripts[index] = _scripts[index].copy(metadata = updatedMeta)
            saveToFile(scriptsFile, _scripts)
        }
    }

    fun updateScriptMetadata(scriptId: String, metadata: ModuleMetadata) {
        val index = _scripts.indexOfFirst { it.id == scriptId }
        if (index != -1) {
            _scripts[index] = _scripts[index].copy(metadata = metadata)
            saveToFile(scriptsFile, _scripts)
        }
    }

    fun extractMetadata(content: String): Map<String, Any?> {
        var name: String? = null
        var version: String? = null
        var author: String? = null
        var description: String? = null
        var category: String? = null
        var apkPath: String? = null
        var noEdit = false
        var runtime: String? = null
        var useNoPause: Boolean? = null
        var useExceptorOff: Boolean? = null
        val scriptParams = mutableMapOf<String, String>()
        val targetPackages = mutableListOf<String>()

        val lines = content.lines().take(120)
        var inHeaderComment = false
        val headerLines = mutableListOf<String>()

        for (line in lines) {
            val trimmedLine = line.trim()
            if (trimmedLine.startsWith("/*") || trimmedLine.startsWith("*") || (inHeaderComment && trimmedLine.isNotEmpty())) {
                inHeaderComment = true
                val clean = trimmedLine.removePrefix("/*").removePrefix("*").removeSuffix("*/").trim()
                if (clean.isNotEmpty()) {
                    headerLines.add(clean)
                }
                if (trimmedLine.contains("*/")) {
                    inHeaderComment = false
                }
                continue
            }
            if (trimmedLine.startsWith("//")) {
                val clean = trimmedLine.removePrefix("//").trim()
                if (clean.isNotEmpty()) {
                    headerLines.add(clean)
                }
                continue
            }
            if (trimmedLine.isNotEmpty() && !inHeaderComment) break
        }

        for (cleanLine in headerLines) {
            val lower = cleanLine.lowercase()
            when {
                lower.startsWith("@version") || lower.startsWith("version:") -> {
                    val value = cleanLine.substringAfter(":").removePrefix("@version").trim().removePrefix(":").trim()
                    if (value.isNotBlank()) version = value
                }
                lower.startsWith("@author") || lower.startsWith("author:") -> {
                    val value = cleanLine.substringAfter(":").removePrefix("@author").trim().removePrefix(":").trim()
                    if (value.isNotBlank()) author = value
                }
                lower.startsWith("@description") || lower.startsWith("description:") -> {
                    val potential = cleanLine.substringAfter(":").removePrefix("@description").trim().removePrefix(":").trim()
                    if (potential.isGoodDescription()) {
                        description = potential
                    }
                }
                lower.startsWith("@category") || lower.startsWith("category:") -> {
                    val value = cleanLine.substringAfter(":").removePrefix("@category").trim().removePrefix(":").trim()
                    if (value.isNotBlank()) category = value
                }
                lower.startsWith("@apk") || lower.startsWith("apk:") -> {
                    val value = cleanLine.substringAfter(":").removePrefix("@apk").removePrefix("@APK").trim().removePrefix(":").trim()
                    if (value.isNotBlank()) apkPath = value
                }
                lower.equals("@noedit") || lower.startsWith("noedit:") -> {
                    noEdit = true
                }
                lower.startsWith("@runtime") || lower.startsWith("runtime:") -> {
                    val value = cleanLine.substringAfter(":").removePrefix("@runtime").trim().removePrefix(":").removePrefix("=").trim().lowercase()
                    if (value.isNotBlank()) runtime = value
                }
                lower.startsWith("@nopause") || lower.startsWith("nopause:") || lower.contains("--no-pause") -> {
                    useNoPause = true
                }
                lower.startsWith("@exceptor") || lower.startsWith("exceptor:") -> {
                    if (lower.contains("off")) useExceptorOff = true
                }
                lower.startsWith("@param") || lower.startsWith("param:") -> {
                    val pair = cleanLine.substringAfter(":").removePrefix("@param").trim().removePrefix(":").trim()
                    if (pair.contains("=") || pair.contains(":")) {
                        val k = if (pair.contains("=")) pair.substringBefore("=").trim() else pair.substringBefore(":").trim()
                        val v = if (pair.contains("=")) pair.substringAfter("=").trim() else pair.substringAfter(":").trim()
                        if (k.isNotBlank()) scriptParams[k] = v
                    }
                }
                lower.startsWith("@target") || lower.startsWith("target:") -> {
                    val pkg = cleanLine.substringAfter(":").removePrefix("@target").trim().removePrefix(":").trim()
                    if (pkg.isNotEmpty() && !pkg.startsWith("0x")) {
                        pkg.split(",", ";").forEach { p ->
                            val cleanPkg = p.trim()
                            if (cleanPkg.isNotEmpty() && !targetPackages.contains(cleanPkg)) {
                                targetPackages.add(cleanPkg)
                            }
                        }
                    }
                }
                !cleanLine.startsWith("@") && !cleanLine.contains(":") && cleanLine.length in 3..40 && name == null -> {
                    name = cleanLine.trim()
                }
                description == null && !cleanLine.startsWith("@") && cleanLine.length > 20 && cleanLine.isGoodDescription() -> {
                    description = cleanLine
                }
            }
        }

        return mapOf(
            "name" to name,
            "metadata" to ModuleMetadata(
                version = version, 
                author = author, 
                targetPackages = targetPackages,
                noEdit = noEdit,
                category = category,
                apkPath = apkPath,
                runtime = runtime,
                useNoPause = useNoPause,
                useExceptorOff = useExceptorOff,
                scriptParams = scriptParams
            ),
            "description" to description
        )
    }
}
