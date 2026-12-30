package ox.fzer0x.snakeloader.ai

import android.content.Context
import android.util.Log
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import ox.fzer0x.snakeloader.FridaManager
import ox.fzer0x.snakeloader.data.MemoryPatch
import ox.fzer0x.snakeloader.data.PatchArchitectureValidator
import ox.fzer0x.snakeloader.data.PatchRepository
import ox.fzer0x.snakeloader.data.PatchStatus
import ox.fzer0x.snakeloader.data.PatchTransactionManager
import ox.fzer0x.snakeloader.data.TargetArchitecture
import ox.fzer0x.snakeloader.db.Il2CppDatabaseHelper
import ox.fzer0x.snakeloader.decompiler.Arm64Disassembler
import ox.fzer0x.snakeloader.decompiler.AsmArch
import ox.fzer0x.snakeloader.decompiler.DexDecompilerEngine
import ox.fzer0x.snakeloader.decompiler.ElfBinaryAnalyzer
import ox.fzer0x.snakeloader.decompiler.ElfParser
import ox.fzer0x.snakeloader.decompiler.HexDumpEngine
import ox.fzer0x.snakeloader.decompiler.NativeAsmEngine
import ox.fzer0x.snakeloader.decompiler.RuntimeUnpackRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID

/**
 * Structured telemetry & observation record for a single Autonomous Agent tool execution.
 */
data class AgentToolExecution(
    val id: String = UUID.randomUUID().toString(),
    val toolName: String,
    val argumentsSummary: String,
    val success: Boolean,
    val output: String,
    val durationMs: Long,
    val timestamp: Long = System.currentTimeMillis(),
    val discoveredAob: RecipeAobSignature? = null,
    val appliedPatch: RecipeMemoryPatch? = null
) {
    fun toAuditRecord(): RecipeToolCallRecord = RecipeToolCallRecord(
        toolName = toolName,
        argumentsSummary = argumentsSummary,
        success = success,
        resultPreview = output.take(400),
        durationMs = durationMs,
        timestamp = timestamp
    )
}

/**
 * Pure Kotlin wildcard AOB scanner & ARM64 prologue AOB signature generator.
 * Supports `??`, `?`, and `**` wildcards and masks PC-relative ARM64 instructions
 * (ADRP, B, BL, CBZ/CBNZ, TBZ/TBNZ, B.cond) so signatures survive minor binary rebuilds.
 */
object StaticAobScanner {

    data class AobMatch(
        val offset: Long,
        val matchedBytesHex: String
    )

    data class PatternByte(val value: Byte, val isWildcard: Boolean)

    fun parsePattern(patternHex: String): List<PatternByte> {
        val tokens = patternHex
            .trim()
            .replace(",", " ")
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }

        val result = mutableListOf<PatternByte>()
        for (token in tokens) {
            val cleaned = token.removePrefix("0x").removePrefix("0X")
            if (cleaned == "?" || cleaned == "??" || cleaned == "**" || cleaned == "*") {
                result.add(PatternByte(0, isWildcard = true))
            } else if (cleaned.length == 2) {
                val parsed = cleaned.toIntOrNull(16)
                    ?: throw IllegalArgumentException("Invalid hex byte in AOB pattern: '$token'")
                result.add(PatternByte(parsed.toByte(), isWildcard = false))
            } else if (cleaned.length > 2 && cleaned.length % 2 == 0 && !cleaned.contains('?')) {
                for (i in cleaned.indices step 2) {
                    val sub = cleaned.substring(i, i + 2)
                    val parsed = sub.toIntOrNull(16)
                        ?: throw IllegalArgumentException("Invalid hex sequence in AOB pattern: '$token'")
                    result.add(PatternByte(parsed.toByte(), isWildcard = false))
                }
            } else {
                throw IllegalArgumentException("Invalid token in AOB pattern: '$token'")
            }
        }
        return result
    }

    fun scan(data: ByteArray, patternHex: String, maxResults: Int = 20): List<AobMatch> {
        val pattern = parsePattern(patternHex)
        if (pattern.isEmpty() || data.size < pattern.size) return emptyList()

        val matches = mutableListOf<AobMatch>()
        val limit = data.size - pattern.size
        val firstNonWildcardIdx = pattern.indexOfFirst { !it.isWildcard }
        if (firstNonWildcardIdx < 0) return emptyList()
        val anchorByte = pattern[firstNonWildcardIdx].value

        var i = 0
        while (i <= limit && matches.size < maxResults) {
            if (data[i + firstNonWildcardIdx] == anchorByte) {
                var allMatch = true
                for (j in pattern.indices) {
                    val pb = pattern[j]
                    if (!pb.isWildcard && data[i + j] != pb.value) {
                        allMatch = false
                        break
                    }
                }
                if (allMatch) {
                    val matchedHex = buildString {
                        for (j in pattern.indices) {
                            if (j > 0) append(' ')
                            append(String.format(Locale.US, "%02X", data[i + j].toInt() and 0xFF))
                        }
                    }
                    matches.add(AobMatch(offset = i.toLong(), matchedBytesHex = matchedHex))
                }
            }
            i++
        }
        return matches
    }

    /**
     * Memory-safe chunked AOB file scanner for large native libraries (e.g. 150-300 MB libUE4.so).
     * Uses ELF `PT_LOAD` mapping so returned offsets are true runtime RVAs (`p_vaddr`), not raw file offsets.
     */
    fun scanFile(
        file: File,
        patternHex: String,
        maxResults: Int = 5,
        segmentMap: ElfBinaryAnalyzer.ElfSegmentMap? = null
    ): List<AobMatch> {
        if (!file.exists() || !file.isFile) return emptyList()
        val resolvedMap = segmentMap ?: ElfBinaryAnalyzer.parseSegmentMap(file)
        return ElfBinaryAnalyzer.scanAobRvas(file, patternHex, maxResults = maxResults, segmentMap = resolvedMap)
            .map { AobMatch(offset = it.rva, matchedBytesHex = it.matchedBytesHex) }
    }

    /**
     * Reads raw ARM64 prologue bytes at runtime [rva] from an ELF file using `PT_LOAD` mapping
     * and generates an update-resilient wildcarded AOB signature.
     */
    fun readArm64PrologueAob(
        file: File,
        rva: Long,
        instructionCount: Int = 6,
        segmentMap: ElfBinaryAnalyzer.ElfSegmentMap? = null
    ): String? {
        if (!file.exists() || !file.isFile || rva <= 0x1000L) return null
        val resolvedMap = segmentMap ?: ElfBinaryAnalyzer.parseSegmentMap(file)
        val byteLen = instructionCount * 4
        val bytes = ElfBinaryAnalyzer.readBytesAtRva(file, rva, byteLen, resolvedMap) ?: return null
        if (bytes.size < 4 || bytes.all { it == 0.toByte() }) return null
        return generateArm64AobSignature(bytes, instructionCount).takeIf { it.isNotBlank() }
    }

    /**
     * Generates an update-resilient ARM64 AOB signature from raw function bytes by properly
     * wildcarding all relocation- and layout-sensitive PC-relative immediates:
     * - `B` / `BL` (imm26 spans b0..b2 + b3[1:0]) -> full 4-byte wildcard
     * - `ADR` / `ADRP` (immlo in b3[6:5], immhi in b0[7:5], b1, b2, b3[0]) -> full 4-byte wildcard
     *   plus register tracking so immediately paired `ADD`/`LDR`/`STR` page-offset imm12 bytes
     *   (`b1`, `b2`) are also wildcarded
     * - `LDR (literal)` (imm19 spans b0[7:5], b1, b2) -> `?? ?? ?? b3`
     * - `B.cond` / `CBZ` / `CBNZ` / `TBZ` / `TBNZ` (imm19/imm14 spans b0[7:5], b1, b2) -> `?? ?? ?? b3`
     *
     * Returns an empty string if the pattern would contain fewer than 4 fixed (non-wildcard) bytes.
     */
    fun generateArm64AobSignature(bytes: ByteArray, instructionCount: Int = 6): String {
        val maxIns = minOf(instructionCount, bytes.size / 4)
        if (maxIns <= 0) return ""

        val tokens = ArrayList<String>(maxIns * 4)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val adrpBaseRegs = HashSet<Int>()
        var fixedByteCount = 0

        for (i in 0 until maxIns) {
            val offset = i * 4
            val ins = buf.getInt(offset)
            val b0 = bytes[offset].toInt() and 0xFF
            val b1 = bytes[offset + 1].toInt() and 0xFF
            val b2 = bytes[offset + 2].toInt() and 0xFF
            val b3 = bytes[offset + 3].toInt() and 0xFF

            val op6 = (ins ushr 26) and 0x3F
            val isBranch26 = op6 == 0x05 || op6 == 0x25 // B / BL
            val isAdrpOrAdr = (ins and 0x1F000000) == 0x10000000 // ADR / ADRP
            val isLdrLiteral = (ins and 0x3B000000) == 0x18000000 // LDR (literal) Wt/Xt/St/Dt/Qt/LDRSW
            val isCondOrCbz = ((ins ushr 24) and 0xFE) == 0x54 || ((ins ushr 24) and 0x7E) == 0x34 // B.cond / CBZ / CBNZ
            val isTbz = ((ins ushr 24) and 0x7E) == 0x36 // TBZ / TBNZ

            // Paired page-offset consumer after ADRP:
            // - ADD Xd, Xn, #imm12 (64-bit, shift=0/1): (ins & 0xFF800000) == 0x91000000
            // - LDR/STR unsigned imm (32/64/SIMD): (ins & 0x3B000000) == 0x39000000
            val rn = (ins ushr 5) and 0x1F
            val rd = ins and 0x1F
            val isAddImm64 = (ins and 0xFF800000.toInt()) == 0x91000000.toInt()
            val isLoadStoreUnsignedImm = (ins and 0x3B000000) == 0x39000000
            val isAdrpPageOffsetConsumer = rn in adrpBaseRegs && (isAddImm64 || isLoadStoreUnsignedImm)

            when {
                isBranch26 -> {
                    // imm26 touches b0..b2 AND b3[1:0] (can flip across 16MB/sign boundary)
                    tokens.add("??"); tokens.add("??"); tokens.add("??"); tokens.add("??")
                    // Call clobbers caller-saved X0..X18
                    if (op6 == 0x25) adrpBaseRegs.removeAll { it <= 18 }
                }
                isAdrpOrAdr -> {
                    // immlo is in b3[6:5], immhi spans b0[7:5], b1, b2, b3[0] -> all 4 bytes shift on relayout
                    tokens.add("??"); tokens.add("??"); tokens.add("??"); tokens.add("??")
                    if ((ins and 0x80000000.toInt()) != 0) { // ADRP
                        adrpBaseRegs.add(rd)
                    } else {
                        adrpBaseRegs.remove(rd)
                    }
                }
                isAdrpPageOffsetConsumer -> {
                    // imm12 spans b1[7:2] and b2[5:0] — wildcard both middle bytes while keeping opcode & registers
                    tokens.add(String.format(Locale.US, "%02X", b0))
                    tokens.add("??")
                    tokens.add("??")
                    tokens.add(String.format(Locale.US, "%02X", b3))
                    fixedByteCount += 2
                    // If destination overwrites the ADRP register (e.g. ADD X0, X0, #off), it now holds the final addr
                    if (isAddImm64 || (ins and 0x00400000) != 0) {
                        adrpBaseRegs.remove(rd)
                    }
                }
                isLdrLiteral || isCondOrCbz || isTbz -> {
                    // imm19/imm14 spans b0[7:5], b1, b2 -> keep opcode byte b3, wildcard b0..b2
                    tokens.add("??")
                    tokens.add("??")
                    tokens.add("??")
                    tokens.add(String.format(Locale.US, "%02X", b3))
                    fixedByteCount += 1
                    if (isLdrLiteral) adrpBaseRegs.remove(rd)
                }
                else -> {
                    tokens.add(String.format(Locale.US, "%02X", b0))
                    tokens.add(String.format(Locale.US, "%02X", b1))
                    tokens.add(String.format(Locale.US, "%02X", b2))
                    tokens.add(String.format(Locale.US, "%02X", b3))
                    fixedByteCount += 4
                    // Conservative invalidation when a tracked ADRP base register is likely overwritten
                    if (rd in adrpBaseRegs) {
                        adrpBaseRegs.remove(rd)
                    }
                }
            }
        }
        return if (fixedByteCount >= 4) tokens.joinToString(" ") else ""
    }
}

/**
 * Parses structured LLM `tool_call` blocks into typed [AgentTool] instances.
 * Supports single JSON objects or JSON arrays inside ```tool_call ... ``` or ```json ... ``` blocks.
 */
object AgentToolParser {

    private val toolBlockRegex = Regex(
        "```(?:tool_call|tool|re_tool)\\s*([\\s\\S]*?)```",
        RegexOption.IGNORE_CASE
    )

    private val jsonToolFallbackRegex = Regex(
        "```json\\s*([\\s\\S]*?)```",
        RegexOption.IGNORE_CASE
    )

    fun extractToolCalls(llmResponse: String): List<AgentTool> {
        if (llmResponse.isBlank()) return emptyList()

        val rawBlocks = toolBlockRegex.findAll(llmResponse)
            .map { it.groupValues[1].trim() }
            .toMutableList()

        if (rawBlocks.isEmpty()) {
            // Only fall back to ```json blocks if they explicitly contain a "tool" key
            jsonToolFallbackRegex.findAll(llmResponse).forEach { match ->
                val content = match.groupValues[1].trim()
                if (content.contains("\"tool\"")) {
                    rawBlocks.add(content)
                }
            }
        }

        val parsedTools = mutableListOf<AgentTool>()
        for (block in rawBlocks) {
            try {
                val element = JsonParser.parseString(block)
                collectToolsFromElement(element, parsedTools)
            } catch (_: Exception) {
                // Resilient line-by-line JSON parsing if LLM emitted multiple JSON objects without array brackets
                block.lines().map { it.trim() }.filter { it.startsWith("{") && it.endsWith("}") }.forEach { line ->
                    runCatching {
                        collectToolsFromElement(JsonParser.parseString(line), parsedTools)
                    }
                }
            }
        }
        return parsedTools
    }

    private fun collectToolsFromElement(element: JsonElement, out: MutableList<AgentTool>) {
        when {
            element.isJsonArray -> {
                element.asJsonArray.forEach { item ->
                    if (item.isJsonObject) {
                        parseSingleObject(item.asJsonObject)?.let { out.add(it) }
                    }
                }
            }
            element.isJsonObject -> {
                val obj = element.asJsonObject
                if (obj.has("tools") && obj.get("tools").isJsonArray) {
                    collectToolsFromElement(obj.get("tools"), out)
                } else {
                    parseSingleObject(obj)?.let { out.add(it) }
                }
            }
        }
    }

    private fun parseSingleObject(obj: JsonObject): AgentTool? {
        val rawName = (obj.get("tool")?.asString ?: obj.get("name")?.asString ?: return null).trim()
        val args = if (obj.has("args") && obj.get("args").isJsonObject) {
            obj.getAsJsonObject("args")
        } else {
            obj
        }

        return when (rawName.lowercase(Locale.US).replace("_", "")) {
            "querydb" -> {
                val keywords = args.getStringList("keywords")
                val offsets = args.getStringList("offsets")
                val limit = args.getIntOrDefault("limit", 20).coerceIn(1, 50)
                if (keywords.isEmpty() && offsets.isEmpty()) null
                else AgentTool.QueryDb(keywords, offsets, limit)
            }
            "listmodules" -> {
                val pkg = args.getStringOrDefault("packageName", args.getStringOrDefault("package", ""))
                AgentTool.ListModules(pkg)
            }
            "inspectmemory" -> {
                val addr = args.getStringOrDefault("targetAddress", args.getStringOrDefault("address", ""))
                val len = args.getIntOrDefault("length", args.getIntOrDefault("size", 64)).coerceIn(4, 1024)
                if (addr.isBlank()) null else AgentTool.InspectMemory(addr, len)
            }
            "disassembleat", "disassemble" -> {
                val module = args.getStringOrDefault("module", args.getStringOrDefault("moduleName", "libil2cpp.so"))
                val rva = args.getStringOrDefault("rva", args.getStringOrDefault("offset", ""))
                val count = args.getIntOrDefault("count", 24).coerceIn(1, 128)
                val arch = args.getStringOrDefault("arch", args.getStringOrDefault("targetArch", "ARM64"))
                if (rva.isBlank()) null else AgentTool.DisassembleAt(module, rva, count, arch)
            }
            "findxrefs", "xrefs" -> {
                val query = args.getStringOrDefault(
                    "symbolOrString",
                    args.getStringOrDefault("symbol", args.getStringOrDefault("query", ""))
                )
                val module = args.getStringOrNull("module") ?: args.getStringOrNull("moduleName")
                val maxResults = args.getIntOrDefault("maxResults", 25).coerceIn(1, 100)
                if (query.isBlank()) null else AgentTool.FindXrefs(query, module, maxResults)
            }
            "runaobscan", "aobscan", "scanpattern" -> {
                val pattern = args.getStringOrDefault("pattern", args.getStringOrDefault("patternHex", ""))
                val module = args.getStringOrNull("module") ?: args.getStringOrNull("moduleName")
                val maxResults = args.getIntOrDefault("maxResults", 20).coerceIn(1, 100)
                if (pattern.isBlank()) null else AgentTool.RunAobScan(pattern, module, maxResults)
            }
            "scanaroundanchor", "scananchor", "anchorscan" -> {
                val module = args.getStringOrNull("module") ?: args.getStringOrNull("moduleName")
                val centerRva = args.getStringOrDefault("centerRva", args.getStringOrDefault("rva", args.getStringOrDefault("anchorRva", "")))
                val windowBytes = args.getIntOrDefault("windowBytes", 0x4000).coerceIn(0x200, 0x20000)
                val maxResults = args.getIntOrDefault("maxResults", 20).coerceIn(1, 40)
                if (centerRva.isBlank()) null else AgentTool.ScanAroundAnchor(module, centerRva, windowBytes, maxResults)
            }
            "comparecandidates", "compare", "inspectcandidates" -> {
                val module = args.getStringOrNull("module") ?: args.getStringOrNull("moduleName")
                val rvas = args.getStringList("rvas").ifEmpty { args.getStringList("offsets") }.take(8)
                val maxIns = args.getIntOrDefault("maxInstructions", 96).coerceIn(16, 200)
                if (rvas.isEmpty()) null else AgentTool.CompareCandidates(module, rvas, maxIns)
            }
            "applyandverifypatch", "applypatch", "patchmemory" -> {
                val module = args.getStringOrDefault("module", args.getStringOrDefault("moduleName", "libil2cpp.so"))
                val rva = args.getStringOrDefault("rva", args.getStringOrDefault("offset", ""))
                val patchHex = args.getStringOrDefault("patchBytesHex", args.getStringOrDefault("patchHex", args.getStringOrDefault("bytes", "")))
                val assembly = args.getStringOrNull("assembly") ?: args.getStringOrNull("asm")
                val name = args.getStringOrDefault("name", "AgentPatch_$rva")
                val archStr = args.getStringOrDefault("targetArch", args.getStringOrDefault("arch", "ARM64")).uppercase(Locale.US)
                val arch = runCatching { TargetArchitecture.valueOf(archStr) }
                    .getOrElse { AsmArch.fromNameOrDefault(archStr).toTargetArchitecture() }
                if (rva.isBlank() || (patchHex.isBlank() && assembly.isNullOrBlank())) null
                else AgentTool.ApplyAndVerifyPatch(module, rva, patchHex, name, arch, assembly)
            }
            else -> null
        }
    }

    private fun JsonObject.getStringOrNull(key: String): String? {
        val el = get(key) ?: return null
        return if (el.isJsonNull) null else el.asString.takeIf { it.isNotBlank() }
    }

    private fun JsonObject.getStringOrDefault(key: String, default: String): String =
        getStringOrNull(key) ?: default

    private fun JsonObject.getIntOrDefault(key: String, default: Int): Int {
        val el = get(key) ?: return default
        return runCatching { el.asInt }.getOrDefault(default)
    }

    private fun JsonObject.getStringList(key: String): List<String> {
        val el = get(key) ?: return emptyList()
        return when {
            el.isJsonArray -> el.asJsonArray.mapNotNull { runCatching { it.asString.trim() }.getOrNull() }.filter { it.isNotBlank() }
            el.isJsonPrimitive -> el.asString.split(",").map { it.trim() }.filter { it.isNotBlank() }
            else -> emptyList()
        }
    }
}

/**
 * Executes typed [AgentTool] requests using a hybrid Live Frida RPC + Static Binary/SQLite strategy.
 * Returns structured [AgentToolExecution] observations ready for LLM reasoning and UI telemetry.
 */
class AgentToolExecutor(
    private val context: Context,
    private val fridaManager: FridaManager,
    private val dbHelper: Il2CppDatabaseHelper?,
    private val defaultModule: String = "libil2cpp.so"
) {
    companion object {
        private const val TAG = "AgentToolExecutor"
    }

    private val decompilerEngine = DexDecompilerEngine(context)
    private val elfParser = ElfParser()
    private val arm64Disassembler = Arm64Disassembler()
    private val hexDumpEngine = HexDumpEngine()

    // Lightweight per-run caches (never stores full 150-300 MB .so ByteArrays on JVM heap)
    private val resolvedSoFileCache = mutableMapOf<String, File?>()
    private val segmentMapCache = mutableMapOf<String, ElfBinaryAnalyzer.ElfSegmentMap>()
    private val smallElfBytesCache = mutableMapOf<String, ByteArray>()

    suspend fun execute(
        tool: AgentTool,
        targetPackage: String
    ): AgentToolExecution = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        try {
            when (tool) {
                is AgentTool.QueryDb -> executeQueryDb(tool, targetPackage, startMs)
                is AgentTool.ListModules -> executeListModules(tool, targetPackage, startMs)
                is AgentTool.InspectMemory -> executeInspectMemory(tool, startMs)
                is AgentTool.DisassembleAt -> executeDisassembleAt(tool, targetPackage, startMs)
                is AgentTool.FindXrefs -> executeFindXrefs(tool, targetPackage, startMs)
                is AgentTool.RunAobScan -> executeRunAobScan(tool, targetPackage, startMs)
                is AgentTool.ScanAroundAnchor -> executeScanAroundAnchor(tool, targetPackage, startMs)
                is AgentTool.CompareCandidates -> executeCompareCandidates(tool, targetPackage, startMs)
                is AgentTool.ApplyAndVerifyPatch -> executeApplyAndVerifyPatch(tool, targetPackage, startMs)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Tool execution failed for ${tool.toolName}: ${e.message}", e)
            AgentToolExecution(
                toolName = tool.toolName,
                argumentsSummary = tool.describeArguments(),
                success = false,
                output = "ERROR: ${e.message ?: e::class.java.simpleName}",
                durationMs = System.currentTimeMillis() - startMs
            )
        }
    }

    private fun executeQueryDb(
        tool: AgentTool.QueryDb,
        targetPackage: String,
        startMs: Long
    ): AgentToolExecution {
        val db = dbHelper
            ?: return AgentToolExecution(
                toolName = tool.toolName,
                argumentsSummary = tool.describeArguments(),
                success = false,
                output = "SQLite metadata database helper is unavailable.",
                durationMs = System.currentTimeMillis() - startMs
            )

        if (!db.hasSavedDump(targetPackage)) {
            return AgentToolExecution(
                toolName = tool.toolName,
                argumentsSummary = tool.describeArguments(),
                success = false,
                output = "No saved IL2CPP/UE4 metadata dump found in il2cpp_dumper.db for $targetPackage.",
                durationMs = System.currentTimeMillis() - startMs
            )
        }

        val matches = db.searchSymbolsDeep(targetPackage, tool.keywords, tool.offsets, limit = tool.limit)
        val sb = StringBuilder()
        sb.appendLine("QueryDb found ${matches.size} classes for $targetPackage:")
        matches.forEach { klass ->
            sb.appendLine("CLASS ${klass.fullName}")
            klass.fields.take(8).forEach { f ->
                sb.appendLine("  FIELD ${f.type} ${f.name} @ ${f.offset}")
            }
            klass.methods.take(12).forEach { m ->
                val off = if (m.offset.isNotBlank() && m.offset != "0x0") m.offset else m.pointer
                sb.appendLine("  METHOD ${m.returnType} ${m.name}(${m.params.joinToString(", ")}) @ $off")
            }
        }

        return AgentToolExecution(
            toolName = tool.toolName,
            argumentsSummary = tool.describeArguments(),
            success = true,
            output = sb.toString().trim(),
            durationMs = System.currentTimeMillis() - startMs
        )
    }

    private suspend fun executeListModules(
        tool: AgentTool.ListModules,
        targetPackage: String,
        startMs: Long
    ): AgentToolExecution {
        val pkg = tool.packageName.ifBlank { targetPackage }
        val rpcBridge = fridaManager.getRpcManager()
        val sb = StringBuilder()

        val liveModules = if (rpcBridge != null) {
            runCatching { rpcBridge.listModules() }.getOrDefault(emptyList())
        } else emptyList()

        if (liveModules.isNotEmpty()) {
            sb.appendLine("LIVE MODULES (${liveModules.size} loaded in process):")
            liveModules.take(40).forEach { mod ->
                sb.appendLine("  ${mod["name"]} | base=${mod["base"]} | size=${mod["size"]} | path=${mod["path"]}")
            }
        } else {
            val staticLibs = decompilerEngine.getNativeLibraries(pkg)
            sb.appendLine("STATIC NATIVE LIBRARIES (${staticLibs.size} in APK/disk for $pkg):")
            staticLibs.take(40).forEach { lib ->
                sb.appendLine("  ${lib.name} | arch=${lib.architecture} | size=${lib.fileSizeMb}MB | exports=${lib.exportsCount} | path=${lib.path}")
            }
        }

        return AgentToolExecution(
            toolName = tool.toolName,
            argumentsSummary = tool.describeArguments(),
            success = true,
            output = sb.toString().trim(),
            durationMs = System.currentTimeMillis() - startMs
        )
    }

    private suspend fun executeInspectMemory(
        tool: AgentTool.InspectMemory,
        startMs: Long
    ): AgentToolExecution {
        val rpcBridge = fridaManager.getRpcManager()
            ?: return AgentToolExecution(
                toolName = tool.toolName,
                argumentsSummary = tool.describeArguments(),
                success = false,
                output = "InspectMemory requires an active Frida RPC session. Use DisassembleAt(module, rva, count) for static ELF inspection.",
                durationMs = System.currentTimeMillis() - startMs
            )

        val bytes = rpcBridge.dumpMemory(tool.targetAddress, tool.length)
            ?: return AgentToolExecution(
                toolName = tool.toolName,
                argumentsSummary = tool.describeArguments(),
                success = false,
                output = "Failed to read ${tool.length} bytes at ${tool.targetAddress}.",
                durationMs = System.currentTimeMillis() - startMs
            )

        val baseAddr = parseHexLong(tool.targetAddress)
        val hexDump = hexDumpEngine.generateHexDumpString(bytes, baseAddr)
        return AgentToolExecution(
            toolName = tool.toolName,
            argumentsSummary = tool.describeArguments(),
            success = true,
            output = "LIVE MEMORY DUMP @ ${tool.targetAddress} (${bytes.size} bytes):\n$hexDump",
            durationMs = System.currentTimeMillis() - startMs
        )
    }

    private suspend fun executeDisassembleAt(
        tool: AgentTool.DisassembleAt,
        targetPackage: String,
        startMs: Long
    ): AgentToolExecution {
        val rvaLong = parseHexLong(tool.rva)
        if (rvaLong < 0L) {
            return AgentToolExecution(
                toolName = tool.toolName,
                argumentsSummary = tool.describeArguments(),
                success = false,
                output = "Invalid RVA offset: '${tool.rva}'",
                durationMs = System.currentTimeMillis() - startMs
            )
        }

        val byteCount = (tool.count * 4).coerceIn(16, 512)
        var sourceMode = "STATIC_ELF"
        var runtimeAddrHex: String? = null
        var rawBytes: ByteArray? = null

        // 1. Prefer live process memory via Frida RPC (sees decrypted/runtime-patched code)
        val rpcBridge = fridaManager.getRpcManager()
        if (rpcBridge != null) {
            val modInfo = runCatching { rpcBridge.getModuleInfo(tool.module) }.getOrNull()
            val baseStr = modInfo?.get("base")?.toString()
            if (!baseStr.isNullOrBlank()) {
                val baseLong = parseHexLong(baseStr)
                if (baseLong > 0L) {
                    val targetRuntime = baseLong + rvaLong
                    runtimeAddrHex = "0x${java.lang.Long.toHexString(targetRuntime)}"
                    rawBytes = runCatching { rpcBridge.dumpMemory(runtimeAddrHex, byteCount) }.getOrNull()
                    if (rawBytes != null && rawBytes.isNotEmpty()) {
                        sourceMode = "LIVE_RPC"
                    }
                }
            }
        }

        // 2. Fallback to OOM-safe, PT_LOAD-accurate static ELF read from nativeLibraryDir / APK
        val effectiveModule = tool.module.ifBlank { defaultModule }
        if (rawBytes == null || rawBytes.isEmpty()) {
            val soFile = resolveStaticSoFile(targetPackage, effectiveModule)
            if (soFile != null) {
                val segMap = getSegmentMapCached(soFile)
                rawBytes = ElfBinaryAnalyzer.readBytesAtRva(soFile, rvaLong, byteCount, segMap)
                if (rawBytes != null && rawBytes.isNotEmpty()) {
                    sourceMode = "STATIC_ELF(PT_LOAD)"
                }
            } else {
                val elfBytes = loadSmallElfBytesCached(targetPackage, effectiveModule)
                if (elfBytes != null && rvaLong < elfBytes.size) {
                    val safeEnd = minOf(elfBytes.size, rvaLong.toInt() + byteCount)
                    rawBytes = elfBytes.copyOfRange(rvaLong.toInt(), safeEnd)
                    sourceMode = "STATIC_ELF"
                }
            }
        }

        if (rawBytes == null || rawBytes.isEmpty()) {
            return AgentToolExecution(
                toolName = tool.toolName,
                argumentsSummary = tool.describeArguments(),
                success = false,
                output = "Unable to read ${tool.module}+${tool.rva} via Live RPC or Static ELF extraction.",
                durationMs = System.currentTimeMillis() - startMs
            )
        }

        val asmArch = AsmArch.fromNameOrDefault(tool.arch, AsmArch.ARM64)
        val disasm = arm64Disassembler.disassemble(rawBytes, rvaLong, arch = asmArch, maxInstructions = tool.count)
        val pseudoC = arm64Disassembler.generatePseudoCode("sub_${java.lang.Long.toHexString(rvaLong)}", disasm)
        val aobPattern = if (asmArch == AsmArch.ARM64) {
            StaticAobScanner.generateArm64AobSignature(rawBytes, instructionCount = minOf(6, disasm.size))
        } else {
            rawBytes.take(16).joinToString(" ") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }
        }
        val rawHex = rawBytes.take(24).joinToString(" ") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }

        val sb = StringBuilder()
        sb.appendLine("=== DISASSEMBLY [$sourceMode | ${asmArch.label} | ${NativeAsmEngine.getEngineVersions()}] ${tool.module} + ${tool.rva}${runtimeAddrHex?.let { " (runtime $it)" } ?: ""} ===")
        disasm.forEach { line ->
            val commentSuffix = if (!line.comment.isNullOrBlank()) "  ${line.comment}" else ""
            sb.appendLine("${line.addressHex}:  ${line.bytesHex}   ${line.mnemonic.padEnd(8)} ${line.operands}$commentSuffix")
        }
        sb.appendLine("\n=== PROLOGUE AOB SIGNATURE (Update-Resilient) ===")
        sb.appendLine("AOB: $aobPattern")
        sb.appendLine("RAW: $rawHex")
        sb.appendLine("\n=== PSEUDO-C ===")
        sb.appendLine(pseudoC.trim())

        val sig = if (aobPattern.isNotBlank()) {
            RecipeAobSignature(
                moduleName = tool.module,
                patternHex = aobPattern,
                rvaOffsetHex = tool.rva,
                matchedBytesHex = rawHex,
                label = "${tool.module}+${tool.rva}",
                notes = "Auto-generated ARM64 prologue signature during DisassembleAt ($sourceMode)"
            )
        } else null

        return AgentToolExecution(
            toolName = tool.toolName,
            argumentsSummary = tool.describeArguments(),
            success = true,
            output = sb.toString().trim(),
            durationMs = System.currentTimeMillis() - startMs,
            discoveredAob = sig
        )
    }

    private suspend fun executeFindXrefs(
        tool: AgentTool.FindXrefs,
        targetPackage: String,
        startMs: Long
    ): AgentToolExecution {
        val query = tool.symbolOrString.trim()
        val sb = StringBuilder()
        var totalHits = 0

        sb.appendLine("=== XREF ANALYSIS for '$query' in $targetPackage ===")

        // 1. SQLite Metadata AST XREFs (methods, fields, classes, hex offsets)
        if (dbHelper != null && dbHelper.hasSavedDump(targetPackage)) {
            val isHex = query.startsWith("0x", ignoreCase = true)
            val keywords = if (isHex) emptyList() else listOf(query)
            val offsets = if (isHex) listOf(query) else emptyList()
            val dbClasses = dbHelper.searchSymbolsDeep(targetPackage, keywords, offsets, limit = tool.maxResults)
            if (dbClasses.isNotEmpty()) {
                sb.appendLine("\n[SQLite Metadata XREFs: ${dbClasses.size} classes]")
                dbClasses.forEach { klass ->
                    val matchingMethods = klass.methods.filter {
                        it.name.contains(query, ignoreCase = true) ||
                            it.offset.equals(query, ignoreCase = true) ||
                            it.returnType.contains(query, ignoreCase = true) ||
                            klass.fullName.contains(query, ignoreCase = true)
                    }
                    val matchingFields = klass.fields.filter {
                        it.name.contains(query, ignoreCase = true) ||
                            it.offset.equals(query, ignoreCase = true) ||
                            it.type.contains(query, ignoreCase = true)
                    }
                    sb.appendLine("  CLASS ${klass.fullName}")
                    matchingMethods.take(8).forEach { m ->
                        totalHits++
                        val off = if (m.offset.isNotBlank() && m.offset != "0x0") m.offset else m.pointer
                        sb.appendLine("    -> METHOD ${m.returnType} ${m.name}(${m.params.joinToString(", ")}) @ $off")
                    }
                    matchingFields.take(6).forEach { f ->
                        totalHits++
                        sb.appendLine("    -> FIELD ${f.type} ${f.name} @ ${f.offset}")
                    }
                }
            }
        }

        // 2. OOM-safe Static ELF ARM64 Code-XREFs (ADRP+ADD for strings, BL/B for RVAs) + ELF Symbols
        val moduleName = tool.module?.takeIf { it.isNotBlank() } ?: defaultModule
        val soFile = resolveStaticSoFile(targetPackage, moduleName)
        if (soFile != null) {
            val segMap = getSegmentMapCached(soFile)
            if (query.startsWith("0x", ignoreCase = true)) {
                val targetRva = parseHexLong(query)
                if (targetRva > 0x1000L) {
                    val callXrefs = ElfBinaryAnalyzer.findCodeXrefsToRva(soFile, targetRva, maxResults = minOf(tool.maxResults, 15), segmentMap = segMap)
                    if (callXrefs.isNotEmpty()) {
                        sb.appendLine("\n[ARM64 Code Call XREFs (BL/B -> $query) in $moduleName: ${callXrefs.size}]")
                        callXrefs.forEach { cx ->
                            totalHits++
                            val callerHex = "0x${java.lang.Long.toHexString(cx.callerFunctionRva).uppercase(Locale.US)}"
                            val siteHex = "0x${java.lang.Long.toHexString(cx.callSiteRva).uppercase(Locale.US)}"
                            sb.appendLine("  ${cx.instruction} @ $siteHex inside func $callerHex${cx.callerPrologueAob?.let { " | AOB: $it" } ?: ""}")
                        }
                    }
                }
            } else if (query.length >= 3) {
                val codeXrefs = ElfBinaryAnalyzer.findCodeXrefsToString(soFile, query, maxResults = minOf(tool.maxResults, 12), segmentMap = segMap)
                if (codeXrefs.isNotEmpty()) {
                    sb.appendLine("\n[ARM64 Code String XREFs (ADRP+ADD -> \"$query\") in $moduleName: ${codeXrefs.size}]")
                    codeXrefs.forEach { sx ->
                        totalHits++
                        val funcHex = "0x${java.lang.Long.toHexString(sx.functionStartRva).uppercase(Locale.US)}"
                        val siteHex = "0x${java.lang.Long.toHexString(sx.xrefSiteRva).uppercase(Locale.US)}"
                        val strHex = "0x${java.lang.Long.toHexString(sx.stringVaddr).uppercase(Locale.US)}"
                        sb.appendLine("  FUNC $funcHex (xref=$siteHex, str=$strHex [${sx.encoding}])${sx.prologueAob?.let { " | AOB: $it" } ?: ""}")
                    }
                }
            }

            // ELF symbol table scan (only when file size is safe or via disk path)
            val elfModule = runCatching {
                elfParser.parseElfModule(targetPackage, soFile.absolutePath, soFile.absolutePath, searchQuery = query, limit = 15)
            }.getOrNull()
            if (elfModule != null && elfModule.symbols.isNotEmpty()) {
                sb.appendLine("\n[ELF Symbol Table Matches in $moduleName: ${elfModule.symbols.size}]")
                elfModule.symbols.take(15).forEach { sym ->
                    totalHits++
                    sb.appendLine("  SYM ${sym.demangledName} @ ${sym.offsetHex} (section=${sym.section}, size=${sym.size})")
                }
            }
        } else {
            val elfBytes = loadSmallElfBytesCached(targetPackage, moduleName)
            if (elfBytes != null) {
                val apkPath = decompilerEngine.extractApkPath(targetPackage)
                val elfModule = elfParser.parseElfModule(targetPackage, apkPath, moduleName, searchQuery = query, limit = 15)
                if (elfModule.symbols.isNotEmpty()) {
                    sb.appendLine("\n[ELF Symbol XREFs in $moduleName: ${elfModule.symbols.size}]")
                    elfModule.symbols.take(15).forEach { sym ->
                        totalHits++
                        sb.appendLine("  SYM ${sym.demangledName} @ ${sym.offsetHex} (section=${sym.section}, size=${sym.size})")
                    }
                }
            }
        }

        // 3. Live RegisterNatives JNI Auto-Mapper XREFs
        val jniMatches = RuntimeUnpackRegistry.getJniMappingsForPackage(targetPackage).filter { m ->
            m.normalizedClassName.contains(query, ignoreCase = true) ||
                m.methodName.contains(query, ignoreCase = true) ||
                m.moduleName.contains(query, ignoreCase = true) ||
                m.rvaHex.equals(query, ignoreCase = true)
        }
        if (jniMatches.isNotEmpty()) {
            sb.appendLine("\n[Runtime JNI RegisterNatives Mappings: ${jniMatches.size}]")
            jniMatches.take(15).forEach { m ->
                totalHits++
                sb.appendLine("  JNI ${m.normalizedClassName}.${m.methodName}${m.signature} -> ${m.moduleName} + ${m.rvaHex} (${m.fnPtrHex})")
            }
        }

        // 4. Live RPC class search if attached
        val rpcBridge = fridaManager.getRpcManager()
        if (rpcBridge != null) {
            val liveClasses = runCatching { rpcBridge.findClasses(query) }.getOrDefault(emptyList())
            if (liveClasses.isNotEmpty()) {
                sb.appendLine("\n[Live Frida RPC Class Matches: ${liveClasses.size}]")
                liveClasses.take(10).forEach { cls ->
                    totalHits++
                    sb.appendLine("  LIVE ${cls["name"] ?: cls}")
                }
            }
        }

        if (totalHits == 0) {
            sb.appendLine("No direct XREFs found for '$query'. Try a shorter root keyword or a hex RVA offset.")
        }

        return AgentToolExecution(
            toolName = tool.toolName,
            argumentsSummary = tool.describeArguments(),
            success = totalHits > 0,
            output = sb.toString().trim(),
            durationMs = System.currentTimeMillis() - startMs
        )
    }

    private suspend fun executeRunAobScan(
        tool: AgentTool.RunAobScan,
        targetPackage: String,
        startMs: Long
    ): AgentToolExecution {
        val moduleName = tool.module?.takeIf { it.isNotBlank() } ?: defaultModule
        val rpcBridge = fridaManager.getRpcManager()
        val sb = StringBuilder()
        var firstSig: RecipeAobSignature? = null

        // 1. Live RPC AOB Scan (preferred when attached)
        if (rpcBridge != null) {
            val startResp = runCatching {
                rpcBridge.startAobScan(moduleName, tool.pattern, minFixedBytes = 2, maxResults = tool.maxResults)
            }.getOrNull()

            val startMap = startResp?.result as? Map<*, *>
            val scanId = startMap?.get("scanId")?.toString()
            if (!scanId.isNullOrBlank()) {
                var finalResults: List<Map<*, *>> = emptyList()
                for (poll in 0 until 12) {
                    delay(250)
                    val statusResp = rpcBridge.getAobScanStatus(scanId)
                    val statusMap = statusResp.result as? Map<*, *>
                    val status = statusMap?.get("status")?.toString()?.uppercase(Locale.US) ?: ""
                    @Suppress("UNCHECKED_CAST")
                    val results = statusMap?.get("results") as? List<Map<*, *>> ?: emptyList()
                    if (status == "COMPLETED" || status == "DONE" || results.isNotEmpty()) {
                        finalResults = results
                        break
                    }
                    if (status == "FAILED" || status == "CANCELLED") break
                }

                if (finalResults.isNotEmpty()) {
                    sb.appendLine("=== LIVE RPC AOB SCAN in $moduleName (${finalResults.size} matches) ===")
                    sb.appendLine("Pattern: ${tool.pattern}")
                    finalResults.take(tool.maxResults).forEachIndexed { idx, r ->
                        val addr = r["address"]?.toString() ?: r["addressHex"]?.toString() ?: "?"
                        val rva = r["rva"]?.toString() ?: r["rvaOffsetHex"]?.toString() ?: "?"
                        val matched = r["matchedBytesHex"]?.toString() ?: tool.pattern
                        sb.appendLine("  [${idx + 1}] addr=$addr | rva=$rva | bytes=$matched")
                        if (idx == 0) {
                            firstSig = RecipeAobSignature(
                                moduleName = moduleName,
                                patternHex = tool.pattern,
                                rvaOffsetHex = rva,
                                matchedBytesHex = matched,
                                label = "Live AOB #1 ($moduleName+$rva)",
                                notes = "Discovered via Live RPC RunAobScan"
                            )
                        }
                    }
                    return AgentToolExecution(
                        toolName = tool.toolName,
                        argumentsSummary = tool.describeArguments(),
                        success = true,
                        output = sb.toString().trim(),
                        durationMs = System.currentTimeMillis() - startMs,
                        discoveredAob = firstSig
                    )
                }
            }
        }

        // 2. Fallback: OOM-safe Chunked Static ELF AOB Scan with PT_LOAD RVA mapping
        val soFile = resolveStaticSoFile(targetPackage, moduleName)
        if (soFile != null) {
            val segMap = getSegmentMapCached(soFile)
            val staticMatches = ElfBinaryAnalyzer.scanAobRvas(
                file = soFile,
                patternHex = tool.pattern,
                maxResults = tool.maxResults,
                executableOnly = true,
                segmentMap = segMap
            )
            sb.appendLine("=== STATIC ELF AOB SCAN [PT_LOAD] in $moduleName (${staticMatches.size} matches) ===")
            sb.appendLine("Pattern: ${tool.pattern}")
            staticMatches.forEachIndexed { idx, m ->
                val rvaHex = "0x${java.lang.Long.toHexString(m.rva).uppercase(Locale.US)}"
                sb.appendLine("  [${idx + 1}] rva=$rvaHex | matched=${m.matchedBytesHex}")
                if (idx == 0) {
                    firstSig = RecipeAobSignature(
                        moduleName = moduleName,
                        patternHex = tool.pattern,
                        rvaOffsetHex = rvaHex,
                        matchedBytesHex = m.matchedBytesHex,
                        label = "Static AOB #1 ($moduleName+$rvaHex)",
                        notes = "Discovered via Static ELF RunAobScan (PT_LOAD)"
                    )
                }
            }
            return AgentToolExecution(
                toolName = tool.toolName,
                argumentsSummary = tool.describeArguments(),
                success = staticMatches.isNotEmpty(),
                output = sb.toString().trim(),
                durationMs = System.currentTimeMillis() - startMs,
                discoveredAob = firstSig
            )
        }

        val elfBytes = loadSmallElfBytesCached(targetPackage, moduleName)
            ?: return AgentToolExecution(
                toolName = tool.toolName,
                argumentsSummary = tool.describeArguments(),
                success = false,
                output = "Could not locate '$moduleName' in nativeLibraryDir or APK for AOB scan.",
                durationMs = System.currentTimeMillis() - startMs
            )

        val staticMatches = StaticAobScanner.scan(elfBytes, tool.pattern, maxResults = tool.maxResults)
        sb.appendLine("=== STATIC ELF AOB SCAN in $moduleName (${staticMatches.size} matches) ===")
        sb.appendLine("Pattern: ${tool.pattern}")
        staticMatches.forEachIndexed { idx, m ->
            val rvaHex = "0x${java.lang.Long.toHexString(m.offset).uppercase(Locale.US)}"
            sb.appendLine("  [${idx + 1}] rva=$rvaHex | matched=${m.matchedBytesHex}")
            if (idx == 0) {
                firstSig = RecipeAobSignature(
                    moduleName = moduleName,
                    patternHex = tool.pattern,
                    rvaOffsetHex = rvaHex,
                    matchedBytesHex = m.matchedBytesHex,
                    label = "Static AOB #1 ($moduleName+$rvaHex)",
                    notes = "Discovered via Static ELF RunAobScan"
                )
            }
        }

        return AgentToolExecution(
            toolName = tool.toolName,
            argumentsSummary = tool.describeArguments(),
            success = staticMatches.isNotEmpty(),
            output = sb.toString().trim(),
            durationMs = System.currentTimeMillis() - startMs,
            discoveredAob = firstSig
        )
    }

    private suspend fun executeScanAroundAnchor(
        tool: AgentTool.ScanAroundAnchor,
        targetPackage: String,
        startMs: Long
    ): AgentToolExecution {
        val moduleName = tool.module?.takeIf { it.isNotBlank() } ?: defaultModule
        val centerRva = parseHexLong(tool.centerRva)
        if (centerRva <= 0x1000L) {
            return AgentToolExecution(
                toolName = tool.toolName,
                argumentsSummary = tool.describeArguments(),
                success = false,
                output = "Invalid centerRva '${tool.centerRva}' for ScanAroundAnchor.",
                durationMs = System.currentTimeMillis() - startMs
            )
        }
        val soFile = resolveStaticSoFile(targetPackage, moduleName)
            ?: return AgentToolExecution(
                toolName = tool.toolName,
                argumentsSummary = tool.describeArguments(),
                success = false,
                output = "Could not locate '$moduleName' on disk for ScanAroundAnchor.",
                durationMs = System.currentTimeMillis() - startMs
            )

        val segMap = getSegmentMapCached(soFile)
        val candidates = ElfBinaryAnalyzer.scanProloguesAroundAnchor(
            file = soFile,
            centerRva = centerRva,
            windowBytes = tool.windowBytes,
            maxResults = tool.maxResults,
            segmentMap = segMap
        )
        val sb = StringBuilder()
        sb.appendLine("=== ANCHOR PROLOGUE SCAN in $moduleName around ${tool.centerRva} (±0x${Integer.toHexString(tool.windowBytes)}) ===")
        sb.appendLine("Found ${candidates.size} ARM64 function prologues (sorted by proximity):")
        candidates.forEachIndexed { idx, c ->
            val rvaHex = "0x${java.lang.Long.toHexString(c.rva).uppercase(Locale.US)}"
            val sign = if (c.deltaFromCenter >= 0) "+" else "-"
            val deltaHex = "${sign}0x${java.lang.Long.toHexString(kotlin.math.abs(c.deltaFromCenter)).uppercase(Locale.US)}"
            sb.appendLine("  [${idx + 1}] rva=$rvaHex (delta=$deltaHex) | AOB: ${c.prologueAob}")
        }
        return AgentToolExecution(
            toolName = tool.toolName,
            argumentsSummary = tool.describeArguments(),
            success = candidates.isNotEmpty(),
            output = sb.toString().trim(),
            durationMs = System.currentTimeMillis() - startMs
        )
    }

    private suspend fun executeCompareCandidates(
        tool: AgentTool.CompareCandidates,
        targetPackage: String,
        startMs: Long
    ): AgentToolExecution {
        val targetModule = tool.module?.takeIf { it.isNotBlank() } ?: defaultModule
        val soFile = resolveStaticSoFile(targetPackage, targetModule)
            ?: return AgentToolExecution(
                toolName = tool.toolName,
                argumentsSummary = tool.describeArguments(),
                success = false,
                output = "Static binary '$targetModule' not found on disk for $targetPackage.",
                durationMs = System.currentTimeMillis() - startMs
            )

        val segMap = getSegmentMapCached(soFile)
        val rvaToSymbol = HashMap<Long, String>()
        runCatching {
            dbHelper?.loadAllClassesForPackage(targetPackage)?.forEach { cls ->
                val shortCls = cls.fullName.substringBefore('.').ifBlank { cls.name }
                cls.methods.forEach { m ->
                    val r = AuditResolutionRequest.parseHex(m.offset) ?: AuditResolutionRequest.parseHex(m.pointer) ?: return@forEach
                    if (r > 0x10000L) rvaToSymbol.putIfAbsent(r, "$shortCls.${m.name}")
                }
            }
        }

        val sb = StringBuilder()
        sb.appendLine("CompareCandidates on ${soFile.name} (${tool.rvas.size} candidate(s)):")
        var validCount = 0
        for (rawRva in tool.rvas.take(8)) {
            val rva = parseHexLong(rawRva)
            if (rva <= 0x1000L) {
                sb.appendLine("- $rawRva: INVALID RVA")
                continue
            }
            val summary = ElfBinaryAnalyzer.summarizeArm64Function(soFile, rva, tool.maxInstructions, segMap)
            if (summary == null) {
                sb.appendLine("- 0x${java.lang.Long.toHexString(rva).uppercase(Locale.US)}: OUTSIDE PT_LOAD")
                continue
            }
            if (summary.entryKind != "INVALID") validCount++
            val rvaHex = "0x${java.lang.Long.toHexString(rva).uppercase(Locale.US)}"
            val knownSym = rvaToSymbol[rva]?.let { " [REFLECTION: $it]" } ?: ""
            val fieldsStr = if (summary.fieldOffsets.isNotEmpty()) {
                summary.fieldOffsets.joinToString(", ") { "0x${Integer.toHexString(it).uppercase(Locale.US)}" }
            } else "none"
            val calleesStr = if (summary.callees.isNotEmpty()) {
                summary.callees.take(6).joinToString(", ") { tgt ->
                    rvaToSymbol[tgt]?.let { "$it(0x${java.lang.Long.toHexString(tgt).uppercase(Locale.US)})" }
                        ?: "0x${java.lang.Long.toHexString(tgt).uppercase(Locale.US)}"
                }
            } else "none"
            val aobStr = summary.adaptiveAob?.let { a ->
                "${a.pattern}${if (a.isUnique) " [UNIQUE ${a.instructionCount}ins]" else " [${a.hitCount}+ hits]"}"
            } ?: "n/a"

            sb.appendLine("- $rvaHex [$knownSym${summary.entryKind}] size=${summary.sizeBytes}B stack=0x${Integer.toHexString(summary.stackFrameBytes)} fpSaves=${summary.fpSaves}")
            sb.appendLine("    fields=[$fieldsStr] | calls=[$calleesStr]")
            sb.appendLine("    AOB: $aobStr")
        }

        return AgentToolExecution(
            toolName = tool.toolName,
            argumentsSummary = tool.describeArguments(),
            success = validCount > 0,
            output = sb.toString().trim(),
            durationMs = System.currentTimeMillis() - startMs
        )
    }

    private suspend fun executeApplyAndVerifyPatch(
        tool: AgentTool.ApplyAndVerifyPatch,
        targetPackage: String,
        startMs: Long
    ): AgentToolExecution {
        val asmArch = AsmArch.fromTargetArchitecture(tool.targetArch)
        val rvaLong = parseHexLong(tool.rva)

        val cleanedHex = if (!tool.assembly.isNullOrBlank() && tool.patchBytesHex.isBlank()) {
            val assembled = NativeAsmEngine.assemble(tool.assembly, maxOf(0L, rvaLong), asmArch)
            if (!assembled.success) {
                return AgentToolExecution(
                    toolName = tool.toolName,
                    argumentsSummary = tool.describeArguments(),
                    success = false,
                    output = "Inline assembly failed for '${tool.assembly}' (${asmArch.label}): ${assembled.error}",
                    durationMs = System.currentTimeMillis() - startMs
                )
            }
            assembled.hexBytes
        } else {
            tool.patchBytesHex.replace(Regex("[\\s,]+"), "").uppercase(Locale.US)
        }

        if (cleanedHex.isEmpty() || cleanedHex.length % 2 != 0 || !cleanedHex.matches(Regex("^[0-9A-F]+$"))) {
            return AgentToolExecution(
                toolName = tool.toolName,
                argumentsSummary = tool.describeArguments(),
                success = false,
                output = "Invalid patchBytesHex: '${tool.patchBytesHex}'. Must be even-length hexadecimal string.",
                durationMs = System.currentTimeMillis() - startMs
            )
        }

        if ((tool.targetArch == TargetArchitecture.ARM64 || tool.targetArch == TargetArchitecture.ARM32) &&
            (cleanedHex.length / 2) % 4 != 0
        ) {
            return AgentToolExecution(
                toolName = tool.toolName,
                argumentsSummary = tool.describeArguments(),
                success = false,
                output = "${tool.targetArch.name} patch length (${cleanedHex.length / 2} bytes) must be a multiple of 4 bytes.",
                durationMs = System.currentTimeMillis() - startMs
            )
        }

        val sysArch = android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a"
        if (!PatchArchitectureValidator.validateArchitecture(tool.targetArch, sysArch)) {
            return AgentToolExecution(
                toolName = tool.toolName,
                argumentsSummary = tool.describeArguments(),
                success = false,
                output = "Architecture mismatch: patch targets ${tool.targetArch} but device primary ABI is $sysArch.",
                durationMs = System.currentTimeMillis() - startMs
            )
        }

        val rpcBridge = fridaManager.getRpcManager()
            ?: return AgentToolExecution(
                toolName = tool.toolName,
                argumentsSummary = tool.describeArguments(),
                success = false,
                output = "ApplyAndVerifyPatch requires an active Frida RPC session. Generate a Frida Memory.patchCode script instead or attach first.",
                durationMs = System.currentTimeMillis() - startMs
            )

        val txManager = PatchTransactionManager(rpcBridge)
        val patchRepo = PatchRepository(context, txManager)
        patchRepo.loadPatchesForPackage(targetPackage)

        val patchBytes = hexToBytes(cleanedHex)
        val patchedDisasm = arm64Disassembler.disassemble(patchBytes, maxOf(0L, rvaLong), arch = asmArch, maxInstructions = 16)

        val patch = MemoryPatch(
            id = UUID.randomUUID().toString(),
            name = tool.name,
            packageName = targetPackage,
            moduleName = tool.module,
            rvaOffsetHex = tool.rva,
            patchBytesHex = cleanedHex,
            assemblySource = tool.assembly,
            targetArch = tool.targetArch
        )

        val applied = txManager.applyPatch(patch)
        val verifiedStatus = txManager.verifyPatchState(applied)
        val finalPatch = applied.copy(status = verifiedStatus)

        val isVerifiedActive = verifiedStatus == PatchStatus.ACTIVE
        if (isVerifiedActive) {
            patchRepo.savePatch(finalPatch)
        }

        // Generate AOB from original bytes if available so recipe survives app updates
        val origAob = finalPatch.originalBytesHex?.let { origHex ->
            runCatching {
                StaticAobScanner.generateArm64AobSignature(hexToBytes(origHex), instructionCount = 4)
            }.getOrNull()
        }

        val sb = StringBuilder()
        sb.appendLine("=== APPLY & VERIFY PATCH: ${tool.name} ===")
        sb.appendLine("Target: ${tool.module} + ${tool.rva} (runtime=${finalPatch.lastRuntimeAddressHex ?: "n/a"})")
        sb.appendLine("Status: $verifiedStatus (verifiedActive=$isVerifiedActive)")
        sb.appendLine("Original Bytes: ${finalPatch.originalBytesHex ?: "unknown"}")
        sb.appendLine("Patched Bytes : $cleanedHex")
        sb.appendLine("Patched ARM64 Instructions:")
        patchedDisasm.forEach { line ->
            sb.appendLine("  ${line.addressHex}: ${line.mnemonic} ${line.operands}")
        }

        val recipePatch = if (isVerifiedActive) {
            RecipeMemoryPatch(
                id = finalPatch.id,
                name = finalPatch.name,
                moduleName = finalPatch.moduleName,
                rvaOffsetHex = finalPatch.rvaOffsetHex,
                aobPatternHex = origAob?.takeIf { it.isNotBlank() },
                originalBytesHex = finalPatch.originalBytesHex,
                patchBytesHex = finalPatch.patchBytesHex,
                targetArch = finalPatch.targetArch.name,
                verified = true
            )
        } else null

        return AgentToolExecution(
            toolName = tool.toolName,
            argumentsSummary = tool.describeArguments(),
            success = isVerifiedActive,
            output = sb.toString().trim(),
            durationMs = System.currentTimeMillis() - startMs,
            appliedPatch = recipePatch
        )
    }

    private suspend fun resolveStaticSoFile(packageName: String, moduleName: String): File? {
        val cacheKey = "$packageName::$moduleName"
        if (resolvedSoFileCache.containsKey(cacheKey)) return resolvedSoFileCache[cacheKey]

        // Prefer shared NativeBinaryContextCache (handles nativeLibraryDir + Split-APK extraction + PT_LOAD cache)
        val binaryCtx = ox.fzer0x.snakeloader.decompiler.NativeBinaryContextCache.resolve(context, packageName, moduleName)
        if (binaryCtx != null) {
            resolvedSoFileCache[cacheKey] = binaryCtx.soFile
            segmentMapCache[binaryCtx.soFile.absolutePath] = binaryCtx.segmentMap
            return binaryCtx.soFile
        }

        val resolved = runCatching {
            val direct = File(moduleName)
            if (direct.exists() && direct.isFile) return@runCatching direct

            decompilerEngine.getNativeLibraries(packageName)
                .firstOrNull { it.name.equals(moduleName, ignoreCase = true) }
                ?.let { lib -> File(lib.path).takeIf { it.exists() && it.isFile } }
        }.getOrNull()

        resolvedSoFileCache[cacheKey] = resolved
        return resolved
    }

    private fun getSegmentMapCached(file: File): ElfBinaryAnalyzer.ElfSegmentMap {
        return segmentMapCache.getOrPut(file.absolutePath) {
            ElfBinaryAnalyzer.parseSegmentMap(file)
        }
    }

    private fun loadSmallElfBytesCached(packageName: String, moduleName: String): ByteArray? {
        val cacheKey = "$packageName::$moduleName"
        smallElfBytesCache[cacheKey]?.let { return it }

        val apkPath = decompilerEngine.extractApkPath(packageName)
        val bytes = elfParser.extractElfBytes(apkPath, moduleName)
        if (bytes != null && bytes.size <= 32 * 1024 * 1024) {
            smallElfBytesCache[cacheKey] = bytes
        }
        return bytes
    }

    private fun parseHexLong(hex: String): Long {
        val clean = hex.trim().removePrefix("0x").removePrefix("0X")
        return clean.toLongOrNull(16) ?: -1L
    }

    private fun hexToBytes(hex: String): ByteArray {
        val clean = hex.replace(Regex("[\\s,]+"), "")
        return ByteArray(clean.length / 2) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }
}
