package ox.fzer0x.snakeloader.ai

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.util.Log
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ox.fzer0x.snakeloader.FridaManager
import ox.fzer0x.snakeloader.data.MemoryPatch
import ox.fzer0x.snakeloader.data.PatchRepository
import ox.fzer0x.snakeloader.data.PatchStatus
import ox.fzer0x.snakeloader.data.PatchTransactionManager
import ox.fzer0x.snakeloader.data.TargetArchitecture
import ox.fzer0x.snakeloader.db.Il2CppDatabaseHelper
import ox.fzer0x.snakeloader.decompiler.DexDecompilerEngine
import ox.fzer0x.snakeloader.decompiler.ElfParser
import ox.fzer0x.snakeloader.ui.viewmodels.Il2CppClassData
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Manages persistence, sharing, import, integrity verification, and deterministic replay
 * of `.rshift` recipe bundles.
 */
class ReShiftRecipeManager(private val context: Context) {

    companion object {
        private const val TAG = "ReShiftRecipeManager"
        private const val RECIPES_DIR_NAME = "recipes"
        private const val EXPORT_DIR_NAME = "ReShift_Recipes"
    }

    private fun getRecipesDir(): File {
        val dir = File(context.filesDir, RECIPES_DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun buildTargetMetadata(
        packageName: String,
        engineType: String = "IL2CPP",
        primaryModule: String = "libil2cpp.so",
        targetClass: String? = null,
        targetMethod: String? = null,
        targetOffsetHex: String? = null
    ): RecipeTargetMetadata {
        var versionName = ""
        var versionCode = 0L
        try {
            val pm = context.packageManager
            val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, 0)
            }
            versionName = pkgInfo.versionName ?: ""
            versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pkgInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                pkgInfo.versionCode.toLong()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not resolve PackageInfo for $packageName: ${e.message}")
        }

        val arch = Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a"
        return RecipeTargetMetadata(
            packageName = packageName,
            appVersionName = versionName,
            appVersionCode = versionCode,
            architecture = arch,
            engineType = engineType,
            primaryModule = primaryModule,
            targetClass = targetClass,
            targetMethod = targetMethod,
            targetOffsetHex = targetOffsetHex
        )
    }

    fun saveRecipe(recipe: ReShiftRecipe): File {
        val signed = recipe.copy(updatedAt = System.currentTimeMillis()).withComputedChecksum()
        val fileName = buildSafeFileName(signed)
        val file = File(getRecipesDir(), fileName)
        file.writeText(ReShiftRecipe.serialize(signed), Charsets.UTF_8)
        Log.i(TAG, "Saved .rshift recipe '${signed.name}' (${signed.id}) to ${file.absolutePath}")
        return file
    }

    fun listRecipes(packageFilter: String? = null): List<ReShiftRecipe> {
        val dir = getRecipesDir()
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(ReShiftRecipe.FILE_EXTENSION) }
            ?: return emptyList()

        return files.mapNotNull { file ->
            try {
                ReShiftRecipe.deserialize(file.readText(Charsets.UTF_8)).getOrNull()
            } catch (e: Exception) {
                Log.w(TAG, "Skipping unreadable recipe ${file.name}: ${e.message}")
                null
            }
        }
            .filter { packageFilter.isNullOrBlank() || it.target.packageName == packageFilter }
            .sortedByDescending { it.updatedAt }
    }

    fun deleteRecipe(recipeId: String): Boolean {
        val dir = getRecipesDir()
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(ReShiftRecipe.FILE_EXTENSION) }
            ?: return false
        var deleted = false
        for (file in files) {
            val parsed = runCatching {
                ReShiftRecipe.deserialize(file.readText(Charsets.UTF_8)).getOrNull()
            }.getOrNull()
            if (parsed?.id == recipeId) {
                deleted = file.delete() || deleted
            }
        }
        return deleted
    }

    fun importRecipeJson(rawJson: String): Result<ReShiftRecipe> {
        return ReShiftRecipe.deserialize(rawJson).map { recipe ->
            saveRecipe(recipe)
            recipe
        }
    }

    fun importRecipeFromUri(uri: Uri): Result<ReShiftRecipe> {
        return runCatching {
            val content = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }
                ?: throw IllegalStateException("Cannot read recipe from URI: $uri")
            importRecipeJson(content).getOrThrow()
        }
    }

    fun exportRecipeToDownloads(recipe: ReShiftRecipe): File? {
        return try {
            val signed = recipe.withComputedChecksum()
            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val exportDir = File(downloadsDir, EXPORT_DIR_NAME)
            if (!exportDir.exists()) exportDir.mkdirs()

            val outFile = File(exportDir, buildSafeFileName(signed))
            outFile.writeText(ReShiftRecipe.serialize(signed), Charsets.UTF_8)
            Log.i(TAG, "Exported .rshift recipe to ${outFile.absolutePath}")
            outFile
        } catch (e: Exception) {
            Log.e(TAG, "Failed to export recipe to Downloads: ${e.message}", e)
            null
        }
    }

    fun shareRecipe(recipe: ReShiftRecipe): Boolean {
        return try {
            val file = saveRecipe(recipe)
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.provider",
                file
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "ReShift Recipe: ${recipe.name}")
                putExtra(
                    Intent.EXTRA_TEXT,
                    "ReShift .rshift Recipe for ${recipe.target.packageName} " +
                        "(${recipe.aobSignatures.size} AOBs, ${recipe.patches.size} patches)"
                )
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(
                Intent.createChooser(intent, "Share .rshift Recipe").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to share recipe: ${e.message}", e)
            false
        }
    }

    /**
     * Deterministically replays a `.rshift` recipe against its target application:
     * 1. Resolves AOB patterns (if RPC is connected) to compensate for RVA drift across app updates.
     * 2. Re-applies verified memory patches via [PatchTransactionManager] & records them in [PatchRepository].
     * 3. Injects the recipe's Frida JS script via [FridaManager].
     */
    suspend fun replayRecipe(
        recipe: ReShiftRecipe,
        fridaManager: FridaManager
    ): RecipeReplayReport = withContext(Dispatchers.IO) {
        val logs = mutableListOf<String>()
        var aobResolved = 0
        var patchesApplied = 0
        var patchesFailed = 0
        var scriptInjected = false

        val pkg = recipe.target.packageName
        logs.add("[RECIPE] Replaying '${recipe.name}' for $pkg (schema v${recipe.schemaVersion}, integrity=${if (recipe.verifyIntegrity()) "VERIFIED" else "UNVERIFIED"})")

        val rpcBridge = fridaManager.getRpcManager()

        // 1. Resolve AOB signatures to detect shifted RVAs on updated app builds
        val resolvedRvaByPattern = mutableMapOf<String, String>()
        if (rpcBridge != null && recipe.aobSignatures.isNotEmpty()) {
            for (sig in recipe.aobSignatures) {
                try {
                    val matches = rpcBridge.findPattern(sig.moduleName, sig.patternHex)
                    val first = matches.firstOrNull()
                    val matchedRva = (first?.get("rva") ?: first?.get("offset") ?: first?.get("address"))?.toString()
                    if (!matchedRva.isNullOrBlank()) {
                        resolvedRvaByPattern[sig.patternHex] = matchedRva
                        aobResolved++
                        logs.add("[AOB] Resolved '${sig.label.ifBlank { sig.patternHex.take(20) }}' in ${sig.moduleName} -> $matchedRva")
                    } else {
                        logs.add("[AOB] No live match for '${sig.label.ifBlank { sig.patternHex.take(20) }}'; falling back to stored RVA ${sig.rvaOffsetHex}")
                    }
                } catch (e: Exception) {
                    logs.add("[AOB] Scan skipped (${e.message}); using stored RVA ${sig.rvaOffsetHex}")
                }
            }
        }

        // 2. Apply memory patches if RPC bridge is live
        if (rpcBridge != null && recipe.patches.isNotEmpty()) {
            val txManager = PatchTransactionManager(rpcBridge)
            val patchRepo = PatchRepository(context, txManager)
            patchRepo.loadPatchesForPackage(pkg)

            for (rp in recipe.patches) {
                val effectiveRva = rp.aobPatternHex?.let { resolvedRvaByPattern[it] } ?: rp.rvaOffsetHex
                val arch = runCatching { TargetArchitecture.valueOf(rp.targetArch) }
                    .getOrDefault(TargetArchitecture.ARM64)
                val memPatch = MemoryPatch(
                    id = rp.id,
                    name = rp.name,
                    packageName = pkg,
                    moduleName = rp.moduleName,
                    rvaOffsetHex = effectiveRva,
                    originalBytesHex = rp.originalBytesHex,
                    patchBytesHex = rp.patchBytesHex,
                    targetArch = arch
                )
                val applied = txManager.applyPatch(memPatch)
                if (applied.status == PatchStatus.ACTIVE) {
                    patchesApplied++
                    patchRepo.savePatch(applied)
                    logs.add("[PATCH] Applied & verified '${rp.name}' at ${rp.moduleName}+$effectiveRva")
                } else {
                    patchesFailed++
                    logs.add("[PATCH] Failed '${rp.name}' at ${rp.moduleName}+$effectiveRva (status=${applied.status})")
                }
            }
        } else if (recipe.patches.isNotEmpty()) {
            logs.add("[PATCH] RPC bridge inactive; ${recipe.patches.size} native patches queued for script-assisted execution.")
        }

        // 3. Inject Frida script
        if (recipe.fridaScript.isNotBlank()) {
            val execMode = recipe.agentMetadata.executionMode.uppercase(Locale.US)
            val useAttach = execMode == "ATTACH"
            scriptInjected = if (useAttach) {
                fridaManager.attachToRunningProcess(pkg, recipe.fridaScript) ||
                    fridaManager.executeScriptContent(pkg, recipe.fridaScript)
            } else {
                fridaManager.executeScriptContent(pkg, recipe.fridaScript) ||
                    fridaManager.attachToRunningProcess(pkg, recipe.fridaScript)
            }
            logs.add(
                if (scriptInjected) "[FRIDA] Recipe script injected successfully into $pkg"
                else "[FRIDA] Failed to inject recipe script into $pkg"
            )
        }

        RecipeReplayReport(
            recipeId = recipe.id,
            recipeName = recipe.name,
            aobResolvedCount = aobResolved,
            patchesAppliedCount = patchesApplied,
            patchesFailedCount = patchesFailed,
            scriptInjected = scriptInjected,
            logs = logs
        )
    }

    /**
     * Automatically migrates ("rebases") a `.rshift` recipe after an app update by:
     * 1. Scanning live RPC memory or offline static APK `.so` binaries for each stored AOB signature.
     * 2. Falling back to updated `il2cpp_dumper.db` symbol lookup for `targetClass` + `targetMethod`.
     * 3. Rewriting shifted hex RVAs inside `fridaScript`, updating app version metadata, and
     *    re-signing the SHA-256 checksum.
     */
    suspend fun rebaseRecipe(
        recipe: ReShiftRecipe,
        fridaManager: FridaManager? = null,
        dbHelper: Il2CppDatabaseHelper? = null,
        persist: Boolean = true
    ): RecipeRebaseReport = withContext(Dispatchers.IO) {
        val pkg = recipe.target.packageName
        val rpcBridge = fridaManager?.getRpcManager()
        val decompilerEngine = DexDecompilerEngine(context)
        val elfParser = ElfParser()
        val apkPath = decompilerEngine.extractApkPath(pkg)
        val elfCache = mutableMapOf<String, ByteArray?>()

        val updatedTargetMeta = buildTargetMetadata(
            packageName = pkg,
            engineType = recipe.target.engineType,
            primaryModule = recipe.target.primaryModule,
            targetClass = recipe.target.targetClass,
            targetMethod = recipe.target.targetMethod,
            targetOffsetHex = recipe.target.targetOffsetHex
        )

        val report = ReShiftRecipeRebaser.rebase(
            recipe = recipe,
            newAppVersionName = updatedTargetMeta.appVersionName.ifBlank { recipe.target.appVersionName },
            newAppVersionCode = if (updatedTargetMeta.appVersionCode > 0L) updatedTargetMeta.appVersionCode else recipe.target.appVersionCode,
            aobResolver = { moduleName, patternHex ->
                // 1. Try live Frida RPC scan first when attached
                if (rpcBridge != null) {
                    val liveMatches = runCatching { rpcBridge.findPattern(moduleName, patternHex) }.getOrNull()
                    val liveRva = liveMatches?.firstOrNull()?.let { m ->
                        (m["rva"] ?: m["offset"])?.toString()
                    }
                    if (!liveRva.isNullOrBlank()) {
                        return@rebase RebaseMatch(liveRva, "AOB_LIVE")
                    }
                }
                // 2. Fallback: Offline static ELF wildcard AOB scan against installed APK .so
                val elfBytes = elfCache.getOrPut(moduleName) {
                    elfParser.extractElfBytes(apkPath, moduleName)
                }
                if (elfBytes != null) {
                    val matches = StaticAobScanner.scan(elfBytes, patternHex, maxResults = 2)
                    if (matches.isNotEmpty()) {
                        val rvaHex = "0x${java.lang.Long.toHexString(matches.first().offset)}"
                        return@rebase RebaseMatch(rvaHex, "AOB_STATIC_ELF")
                    }
                }
                null
            },
            symbolResolver = { targetClass, targetMethod ->
                if (dbHelper != null && !targetClass.isNullOrBlank() && !targetMethod.isNullOrBlank()) {
                    val klass = dbHelper.getClassByName(pkg, targetClass)
                    val matchedMethod = klass?.methods?.firstOrNull {
                        it.name.equals(targetMethod, ignoreCase = true)
                    }
                    val newOff = matchedMethod?.offset?.takeIf { it.isNotBlank() && it != "0x0" }
                        ?: matchedMethod?.pointer?.takeIf { it.isNotBlank() && it != "0x0" }
                    newOff?.let { RebaseMatch(it, "SYMBOL_DB") }
                } else null
            }
        )

        if (persist && (report.rebasedByAob > 0 || report.rebasedBySymbol > 0 || report.scriptOffsetsRewritten > 0)) {
            saveRecipe(report.rebasedRecipe)
        }
        report
    }

    private fun buildSafeFileName(recipe: ReShiftRecipe): String {
        val pkgShort = recipe.target.packageName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val safeName = recipe.name
            .replace(Regex("[^a-zA-Z0-9_-]"), "_")
            .take(40)
            .ifBlank { "recipe" }
        val shortId = recipe.id.take(8)
        val dateStamp = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(recipe.createdAt))
        return "${pkgShort}_${safeName}_${dateStamp}_${shortId}${ReShiftRecipe.FILE_EXTENSION}"
    }
}

data class RebaseMatch(
    val offsetHex: String,
    val method: String
)

data class RebaseOffsetChange(
    val label: String,
    val moduleName: String,
    val oldOffsetHex: String,
    val newOffsetHex: String,
    val resolutionMethod: String
)

data class RecipeRebaseReport(
    val originalRecipe: ReShiftRecipe,
    val rebasedRecipe: ReShiftRecipe,
    val rebasedByAob: Int,
    val rebasedBySymbol: Int,
    val unchangedCount: Int,
    val unresolvedCount: Int,
    val scriptOffsetsRewritten: Int,
    val changes: List<RebaseOffsetChange>,
    val logs: List<String>
)

/**
 * Pure-Kotlin core engine for updating `.rshift` recipe offsets across app updates using
 * AOB signature scanning, symbol database lookup, and script hex-offset rewriting.
 */
object ReShiftRecipeRebaser {

    suspend fun rebase(
        recipe: ReShiftRecipe,
        newAppVersionName: String = recipe.target.appVersionName,
        newAppVersionCode: Long = recipe.target.appVersionCode,
        aobResolver: suspend (moduleName: String, patternHex: String) -> RebaseMatch?,
        symbolResolver: (targetClass: String?, targetMethod: String?) -> RebaseMatch? = { _, _ -> null }
    ): RecipeRebaseReport {
        val logs = mutableListOf<String>()
        val changes = mutableListOf<RebaseOffsetChange>()
        val oldToNewOffset = linkedMapOf<String, String>()
        val resolvedByPattern = mutableMapOf<String, RebaseMatch>()

        var rebasedByAob = 0
        var rebasedBySymbol = 0
        var unchanged = 0
        var unresolved = 0

        logs.add("[REBASE] Migrating '${recipe.name}' (${recipe.target.packageName} ${recipe.target.appVersionName} -> $newAppVersionName)")

        // 1. Rebase AOB Signatures
        val updatedSigs = recipe.aobSignatures.map { sig ->
            val match = if (sig.patternHex.isNotBlank()) aobResolver(sig.moduleName, sig.patternHex) else null
            if (match != null) {
                resolvedByPattern[sig.patternHex] = match
                val normalizedOld = normalizeHex(sig.rvaOffsetHex)
                val normalizedNew = normalizeHex(match.offsetHex)
                if (normalizedOld != normalizedNew && normalizedOld.isNotBlank()) {
                    oldToNewOffset[normalizedOld] = normalizedNew
                    rebasedByAob++
                    changes.add(RebaseOffsetChange(sig.label.ifBlank { "AOB" }, sig.moduleName, normalizedOld, normalizedNew, match.method))
                    logs.add("[AOB] Shifted '${sig.label.ifBlank { sig.patternHex.take(18) }}': $normalizedOld -> $normalizedNew (${match.method})")
                    sig.copy(rvaOffsetHex = normalizedNew)
                } else {
                    unchanged++
                    logs.add("[AOB] Confirmed unchanged '${sig.label.ifBlank { sig.patternHex.take(18) }}' @ $normalizedNew")
                    sig.copy(rvaOffsetHex = normalizedNew)
                }
            } else {
                unresolved++
                changes.add(RebaseOffsetChange(sig.label.ifBlank { "AOB" }, sig.moduleName, sig.rvaOffsetHex, sig.rvaOffsetHex, "UNRESOLVED"))
                logs.add("[AOB] Unresolved '${sig.label.ifBlank { sig.patternHex.take(18) }}' (kept ${sig.rvaOffsetHex})")
                sig
            }
        }

        // 2. Rebase Memory Patches
        val updatedPatches = recipe.patches.map { patch ->
            val aobPattern = patch.aobPatternHex
            val match = when {
                !aobPattern.isNullOrBlank() && resolvedByPattern.containsKey(aobPattern) -> resolvedByPattern[aobPattern]
                !aobPattern.isNullOrBlank() -> aobResolver(patch.moduleName, aobPattern)
                else -> null
            }

            if (match != null) {
                val normalizedOld = normalizeHex(patch.rvaOffsetHex)
                val normalizedNew = normalizeHex(match.offsetHex)
                if (normalizedOld != normalizedNew && normalizedOld.isNotBlank()) {
                    oldToNewOffset[normalizedOld] = normalizedNew
                    rebasedByAob++
                    changes.add(RebaseOffsetChange(patch.name, patch.moduleName, normalizedOld, normalizedNew, match.method))
                    logs.add("[PATCH] Shifted '${patch.name}': $normalizedOld -> $normalizedNew (${match.method})")
                    patch.copy(rvaOffsetHex = normalizedNew)
                } else {
                    unchanged++
                    patch.copy(rvaOffsetHex = normalizedNew)
                }
            } else {
                val normalizedOld = normalizeHex(patch.rvaOffsetHex)
                val shiftedFromMap = oldToNewOffset[normalizedOld]
                if (shiftedFromMap != null) {
                    rebasedByAob++
                    changes.add(RebaseOffsetChange(patch.name, patch.moduleName, normalizedOld, shiftedFromMap, "AOB_MAPPED"))
                    patch.copy(rvaOffsetHex = shiftedFromMap)
                } else {
                    unresolved++
                    changes.add(RebaseOffsetChange(patch.name, patch.moduleName, patch.rvaOffsetHex, patch.rvaOffsetHex, "UNRESOLVED"))
                    logs.add("[PATCH] Could not auto-rebase '${patch.name}' (no AOB match; kept ${patch.rvaOffsetHex})")
                    patch
                }
            }
        }

        // 3. Rebase primary target offset via AOB map or IL2CPP/UE4 Symbol DB
        var newTargetOffset = recipe.target.targetOffsetHex
        val oldTargetNorm = normalizeHex(recipe.target.targetOffsetHex)
        if (oldTargetNorm.isNotBlank() && oldToNewOffset.containsKey(oldTargetNorm)) {
            newTargetOffset = oldToNewOffset[oldTargetNorm]
        } else {
            val symMatch = symbolResolver(recipe.target.targetClass, recipe.target.targetMethod)
            if (symMatch != null) {
                val normalizedNew = normalizeHex(symMatch.offsetHex)
                if (oldTargetNorm.isNotBlank() && oldTargetNorm != normalizedNew) {
                    oldToNewOffset[oldTargetNorm] = normalizedNew
                    rebasedBySymbol++
                    changes.add(
                        RebaseOffsetChange(
                            label = "${recipe.target.targetClass}.${recipe.target.targetMethod}",
                            moduleName = recipe.target.primaryModule,
                            oldOffsetHex = oldTargetNorm,
                            newOffsetHex = normalizedNew,
                            resolutionMethod = symMatch.method
                        )
                    )
                    logs.add("[SYM] Rebased ${recipe.target.targetClass}.${recipe.target.targetMethod}: $oldTargetNorm -> $normalizedNew (${symMatch.method})")
                } else if (oldTargetNorm == normalizedNew) {
                    unchanged++
                }
                newTargetOffset = normalizedNew
            }
        }

        // 4. Rewrite shifted hex offsets inside bundled Frida script
        var updatedScript = recipe.fridaScript
        var rewrittenCount = 0
        if (updatedScript.isNotBlank() && oldToNewOffset.isNotEmpty()) {
            for ((oldHex, newHex) in oldToNewOffset) {
                if (oldHex.equals(newHex, ignoreCase = true) || oldHex == "0x0") continue
                val regex = Regex("\\b${Regex.escape(oldHex)}\\b", RegexOption.IGNORE_CASE)
                val hits = regex.findAll(updatedScript).count()
                if (hits > 0) {
                    updatedScript = regex.replace(updatedScript, newHex)
                    rewrittenCount += hits
                    logs.add("[SCRIPT] Rewrote $hits occurrence(s) of $oldHex -> $newHex in Frida script")
                }
            }
        }

        val rebased = recipe.copy(
            updatedAt = System.currentTimeMillis(),
            target = recipe.target.copy(
                appVersionName = newAppVersionName,
                appVersionCode = newAppVersionCode,
                targetOffsetHex = newTargetOffset
            ),
            aobSignatures = updatedSigs,
            patches = updatedPatches,
            fridaScript = updatedScript
        ).withComputedChecksum()

        return RecipeRebaseReport(
            originalRecipe = recipe,
            rebasedRecipe = rebased,
            rebasedByAob = rebasedByAob,
            rebasedBySymbol = rebasedBySymbol,
            unchangedCount = unchanged,
            unresolvedCount = unresolved,
            scriptOffsetsRewritten = rewrittenCount,
            changes = changes,
            logs = logs
        )
    }

    private fun normalizeHex(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val clean = raw.trim().removePrefix("0x").removePrefix("0X")
        val value = clean.toLongOrNull(16) ?: return raw.trim()
        return "0x${java.lang.Long.toHexString(value)}"
    }
}
