package ox.fzer0x.snakeloader.ai

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import ox.fzer0x.snakeloader.data.ScriptAuditFinding
import ox.fzer0x.snakeloader.data.ScriptAuditReport
import ox.fzer0x.snakeloader.data.ScriptAuditSeverity
import ox.fzer0x.snakeloader.decompiler.ElfBinaryAnalyzer
import java.io.File
import java.util.Locale
import kotlin.math.abs

/**
 * Known shifted or verified offset from the same script, used as a spatial anchor
 * when estimating where stripped C++ virtual functions moved in the updated binary.
 */
data class AnchorShiftHint(
    val lineNumber: Int,
    val symbolName: String,
    val oldRva: Long,
    val newRva: Long,
    val delta: Long
)

/**
 * Structured request passed from Snapshot Diff Audit to the ReShift AI Agent's
 * dedicated OFFSET_RESOLUTION mode (replaces raw text prompt handoff).
 */
data class AuditResolutionRequest(
    val scriptId: String,
    val scriptName: String,
    val targetPackage: String,
    val targetModule: String,
    val baseScriptContent: String,
    val brokenFindings: List<ScriptAuditFinding>,
    val anchorShifts: List<AnchorShiftHint>,
    val medianShiftDelta: Long?,
    val knownScriptMethodRvas: List<Pair<String, Long>> = emptyList()
) {
    companion object {
        private val hexRegex = Regex("""0[xX][0-9a-fA-F]+""")

        fun fromAuditReport(
            report: ScriptAuditReport,
            originalScriptContent: String,
            targetPackage: String,
            targetModule: String,
            onlyFindings: List<ScriptAuditFinding>? = null
        ): AuditResolutionRequest {
            val broken = onlyFindings ?: report.findings.filter { it.severity == ScriptAuditSeverity.BROKEN }
            // Only use genuinely SHIFTED anchors (delta != 0) so auditing a partially-rebased copy
            // never poisons spatial delta estimation with VERIFIED delta=0 entries.
            val anchors = report.findings.mapNotNull { f ->
                if (f.severity != ScriptAuditSeverity.SHIFTED) return@mapNotNull null
                val oldVal = parseHex(f.oldHex) ?: return@mapNotNull null
                val newVal = parseHex(f.newHex) ?: return@mapNotNull null
                if (oldVal < 0x10000L || newVal < 0x10000L || oldVal == newVal) return@mapNotNull null
                AnchorShiftHint(
                    lineNumber = f.lineNumber,
                    symbolName = f.symbolName,
                    oldRva = oldVal,
                    newRva = newVal,
                    delta = newVal - oldVal
                )
            }
            // Also record all VERIFIED/SHIFTED current RVAs in the script (e.g. HUD.Project @ 0x5E7B794)
            // so same-class C++ cluster estimation works even on already-partially-rebased copies!
            val knownRvas = report.findings.mapNotNull { f ->
                if (f.severity != ScriptAuditSeverity.SHIFTED && f.severity != ScriptAuditSeverity.VERIFIED) return@mapNotNull null
                val curVal = parseHex(f.newHex) ?: parseHex(f.oldHex) ?: return@mapNotNull null
                if (curVal < 0x10000L) return@mapNotNull null
                f.symbolName to curVal
            }
            val sortedDeltas = anchors.map { it.delta }.sorted()
            val median = if (sortedDeltas.isNotEmpty()) sortedDeltas[sortedDeltas.size / 2] else null

            return AuditResolutionRequest(
                scriptId = report.scriptId,
                scriptName = report.scriptName,
                targetPackage = targetPackage,
                targetModule = targetModule,
                baseScriptContent = report.rebasedScriptContent ?: originalScriptContent,
                brokenFindings = broken,
                anchorShifts = anchors,
                medianShiftDelta = median,
                knownScriptMethodRvas = knownRvas
            )
        }

        fun parseHex(raw: String?): Long? {
            if (raw.isNullOrBlank()) return null
            val match = hexRegex.find(raw) ?: return null
            return match.value.removePrefix("0x").removePrefix("0X").toLongOrNull(16)
        }
    }

    /**
     * Estimates the most accurate shift delta for a broken RVA using the closest anchor
     * in the same address region (within 8 MB), falling back to the global median delta.
     */
    fun estimateDeltaFor(oldRva: Long): Pair<Long, String>? {
        if (anchorShifts.isEmpty()) return null
        val regional = anchorShifts
            .filter { abs(it.oldRva - oldRva) <= 0x800000L }
            .sortedBy { abs(it.oldRva - oldRva) }
        if (regional.isNotEmpty()) {
            val closest = regional.first()
            return closest.delta to "nearest anchor ${closest.symbolName} (${AuditOffsetResolutionPipeline.formatHex(closest.oldRva)} -> ${AuditOffsetResolutionPipeline.formatHex(closest.newRva)}, delta=${AuditOffsetResolutionPipeline.formatSignedHex(closest.delta)})"
        }
        return medianShiftDelta?.let { it to "global median shift ${AuditOffsetResolutionPipeline.formatSignedHex(it)}" }
    }
}

/**
 * Single resolved (or explicitly unresolved) offset returned by the AI Agent & verified against the binary.
 */
data class ResolvedOffsetEntry(
    val line: Int,
    val symbol: String,
    val oldRva: String,
    val newRva: String?,
    val aob: String?,
    val confidence: String,
    val evidence: String,
    val binaryVerified: Boolean = false,
    val verificationNote: String = "",
    val kind: String = "Method RVA"
)

/**
 * End-to-end result of an Offset-Resolution Agent run, including the deterministically patched script.
 */
data class AuditResolutionResult(
    val scriptId: String,
    val scriptName: String,
    val targetModule: String,
    val entries: List<ResolvedOffsetEntry>,
    val patchedScriptContent: String,
    val resolvedCount: Int,
    val verifiedCount: Int,
    val unresolvedCount: Int
)

object AuditOffsetResolutionPipeline {

    const val SYSTEM_INSTRUCTION = """
You are a Senior Android Reverse Engineer specializing in ARM64 ELF binaries (UE4 libUE4.so, Unity libil2cpp.so, Native C++).
Your task is STRICTLY to resolve broken/stripped native RVAs from an outdated Frida script — DO NOT write a new Frida script or cheat code.

WORKFLOW:
1. Inspect the PRE-RECONNAISSANCE BINARY EVIDENCE provided in the prompt (real ARM64 ADRP+ADD string XREFs, BL call XREFs, and neighbor-anchor function prologues).
2. If you need to verify a candidate RVA before committing, emit a ```tool_call ... ``` block using:
   - CompareCandidates: {"tool":"CompareCandidates","module":"<TARGET_MODULE>","rvas":["<RVA1>","<RVA2>","<RVA3>"]}
   - DisassembleAt: {"tool":"DisassembleAt","module":"<TARGET_MODULE>","rva":"<CANDIDATE_HEX>","count":24,"arch":"ARM64"}
   - FindXrefs: {"tool":"FindXrefs","symbolOrString":"<SYMBOL_NAME>","module":"<TARGET_MODULE>"}
   - ScanAroundAnchor: {"tool":"ScanAroundAnchor","module":"<TARGET_MODULE>","centerRva":"<ANCHOR_HEX>","windowBytes":16384,"maxResults":16}
   - RunAobScan: {"tool":"RunAobScan","pattern":"<HEX_PATTERN>","module":"<TARGET_MODULE>"}
   - QueryDb: {"tool":"QueryDb","keywords":["<SYMBOL_NAME>"],"offsets":[]}
3. CRITICAL ANTI-HALLUCINATION RULE:
   - NEVER guess, invent, or reuse a single RVA for multiple different symbols.
   - Every `newRva` MUST be copied verbatim from the PRE-RECONNAISSANCE or TOOL RESULT output of THIS session.
   - If you do NOT have solid binary evidence for a symbol, you MUST set `"newRva": null, "confidence": "UNRESOLVED"`.
4. When finished, output ONLY a single ```resolution ... ``` JSON block (zero prose outside the fence):
```resolution
{
  "resolutions": [
    {
      "line": 1,
      "symbol": "<SYMBOL_NAME>",
      "oldRva": "<OLD_HEX>",
      "newRva": null,
      "aob": null,
      "confidence": "UNRESOLVED",
      "evidence": "<EXACT_TOOL_OR_PRERECON_EVIDENCE>"
    }
  ]
}
```
    """

    /**
     * Runs deterministic, OOM-safe static binary reconnaissance on [soFile] before the LLM's first turn
     * so the agent starts with real ARM64 XREF / anchor candidates instead of guessing blind.
     */
    fun runPreRecon(
        request: AuditResolutionRequest,
        soFile: File?,
        onLog: (String) -> Unit
    ): String {
        val sb = StringBuilder()
        sb.appendLine("### DETERMINISTIC PRE-RECONNAISSANCE (${request.targetModule})")

        if (soFile == null || !soFile.exists()) {
            sb.appendLine("WARNING: Static binary '${request.targetModule}' not found on disk; use Live RPC or ListModules.")
            return sb.toString()
        }

        val segMap = ElfBinaryAnalyzer.parseSegmentMap(soFile)
        sb.appendLine("Binary: ${soFile.name} (${soFile.length() / (1024 * 1024)} MB, ELF64=${segMap.is64Bit})")
        segMap.executableSegments.forEach { seg ->
            sb.appendLine(
                "  PT_LOAD R-X: vaddr=${formatHex(seg.vaddr)}..${formatHex(seg.vaddr + seg.fileSize)} " +
                    "(fileOffset=${formatHex(seg.fileOffset)}, vaddrDelta=${formatSignedHex(seg.vaddrDelta)})"
            )
        }

        if (request.anchorShifts.isNotEmpty()) {
            sb.appendLine("\n[KNOWN SHIFT ANCHORS FROM SAME SCRIPT (${request.anchorShifts.size})]")
            request.anchorShifts.take(12).forEach { a ->
                sb.appendLine("  L${a.lineNumber} ${a.symbolName}: ${formatHex(a.oldRva)} -> ${formatHex(a.newRva)} (delta=${formatSignedHex(a.delta)})")
            }
            request.medianShiftDelta?.let {
                sb.appendLine("  Global Median Shift Delta: ${formatSignedHex(it)}")
            }
        }

        val hintRvaRegex = Regex("""at\s+(0[xX][0-9a-fA-F]{4,10})""")
        for (finding in request.brokenFindings.take(10)) {
            val shortSym = finding.symbolName.substringAfterLast('.').substringAfterLast("::").trim()
            val oldRva = AuditResolutionRequest.parseHex(finding.oldHex)
            sb.appendLine("\n--- BROKEN TARGET: L${finding.lineNumber} ${finding.symbolName} (old=${finding.oldHex ?: "n/a"}) ---")

            // 1. Real ARM64 ADRP+ADD string XREFs for the symbol name (UTF-8 & UTF-16LE)
            if (shortSym.length >= 4 && !shortSym.startsWith("Unknown", ignoreCase = true)) {
                onLog("Pre-Recon: Scanning ARM64 ADRP+ADD string XREFs for '$shortSym' in ${soFile.name}...")
                val strXrefs = ElfBinaryAnalyzer.findCodeXrefsToString(soFile, shortSym, maxResults = 6, segmentMap = segMap)
                if (strXrefs.isNotEmpty()) {
                    sb.appendLine("  [ARM64 String Code-XREFs for '$shortSym' (${strXrefs.size})]")
                    strXrefs.forEach { sx ->
                        sb.appendLine(
                            "    FUNC ${formatHex(sx.functionStartRva)} (xref=${formatHex(sx.xrefSiteRva)}, " +
                                "str=${formatHex(sx.stringVaddr)} [${sx.encoding}])${sx.prologueAob?.let { " | AOB: $it" } ?: ""}"
                        )
                    }
                }
            }

            // 2. If the audit detail included a Blueprint/related RVA hint (e.g. ReceiveDrawHUD @ 0x...), find BL callers!
            val hintRva = hintRvaRegex.find(finding.detail)?.groupValues?.get(1)?.let { AuditResolutionRequest.parseHex(it) }
            if (hintRva != null && hintRva > 0x1000L) {
                onLog("Pre-Recon: Scanning ARM64 BL/B call XREFs to hinted RVA ${formatHex(hintRva)}...")
                val callXrefs = ElfBinaryAnalyzer.findCodeXrefsToRva(soFile, hintRva, maxResults = 6, segmentMap = segMap)
                if (callXrefs.isNotEmpty()) {
                    sb.appendLine("  [ARM64 Call XREFs to Hinted RVA ${formatHex(hintRva)} (${callXrefs.size})]")
                    callXrefs.forEach { cx ->
                        sb.appendLine(
                            "    CALLER ${formatHex(cx.callerFunctionRva)} (${cx.instruction} @ ${formatHex(cx.callSiteRva)})" +
                                (cx.callerPrologueAob?.let { " | AOB: $it" } ?: "")
                        )
                    }
                }
            }

            // 3. Spatial Anchor Estimation: oldRva + regionalShiftDelta -> scan nearby ARM64 prologues!
            if (oldRva != null && oldRva > 0x10000L) {
                val est = request.estimateDeltaFor(oldRva)
                if (est != null) {
                    val (delta, reason) = est
                    val estimatedRva = oldRva + delta
                    if (estimatedRva > 0x10000L) {
                        onLog("Pre-Recon: Scanning ARM64 prologues around anchor estimate ${formatHex(estimatedRva)} for ${finding.symbolName}...")
                        val nearFuncs = ElfBinaryAnalyzer.scanProloguesAroundAnchor(
                            file = soFile,
                            centerRva = estimatedRva,
                            windowBytes = 0x3000,
                            maxResults = 8,
                            segmentMap = segMap
                        )
                        sb.appendLine("  [Spatial Anchor Estimate: ${formatHex(estimatedRva)} via $reason]")
                        if (nearFuncs.isNotEmpty()) {
                            nearFuncs.forEach { cand ->
                                sb.appendLine(
                                    "    CANDIDATE ${formatHex(cand.rva)} (offsetFromEst=${formatSignedHex(cand.deltaFromCenter)}) | AOB: ${cand.prologueAob}"
                                )
                            }
                        } else {
                            sb.appendLine("    No prologues in ±0x3000 window around ${formatHex(estimatedRva)}.")
                        }
                    }
                }
            }
        }

        return sb.toString().trim()
    }

    /**
     * Builds the focused prompt for OFFSET_RESOLUTION mode (includes surrounding script context,
     * broken findings, anchor shifts, and deterministic pre-recon binary evidence).
     */
    fun buildResolutionPrompt(
        request: AuditResolutionRequest,
        preReconBlock: String,
        compactForOnDevice: Boolean
    ): String {
        val scriptLines = request.baseScriptContent.lines()
        val brokenContext = buildString {
            request.brokenFindings.forEach { f ->
                appendLine("- Line ${f.lineNumber} | Symbol: ${f.symbolName} | Old RVA: ${f.oldHex ?: "n/a"} | Kind: ${f.kind}")
                appendLine("  Audit Detail: ${f.detail}")
                val ctxRadius = if (compactForOnDevice) 2 else 4
                val start = maxOf(0, f.lineNumber - 1 - ctxRadius)
                val end = minOf(scriptLines.size - 1, f.lineNumber - 1 + ctxRadius)
                if (start <= end) {
                    appendLine("  Script Context:")
                    for (idx in start..end) {
                        val marker = if (idx == f.lineNumber - 1) ">>>" else "   "
                        appendLine("    $marker L${idx + 1}: ${scriptLines[idx]}")
                    }
                }
            }
        }

        return """
TASK: Resolve ${request.brokenFindings.size} broken/stripped native offset(s) in Frida module script '${request.scriptName}'.
Target Package: ${request.targetPackage}
Target Native Module: ${request.targetModule}

BROKEN OFFSETS TO RESOLVE:
$brokenContext

$preReconBlock

INSTRUCTIONS:
1. Analyze the pre-recon candidates above. Use `DisassembleAt`, `FindXrefs`, `ScanAroundAnchor`, or `RunAobScan` on `${request.targetModule}` to confirm exact function prologues and behavior.
2. NEVER invent an RVA. If a symbol cannot be verified with binary evidence, return `"newRva": null, "confidence": "UNRESOLVED"`.
3. Output ONLY a ```tool_call ... ``` block (if more verification is needed) OR the final ```resolution ... ``` JSON block.
        """.trimIndent()
    }

    /**
     * Follow-up prompt after executing RE tool calls during OFFSET_RESOLUTION mode.
     *
     * Uses sliding-window compaction: the most recent [recentFullCount] tool executions are included
     * in full detail, while older rounds are compacted to single-line summaries preserving all observed
     * RVAs so compact on-device GGUF models never overflow their context window.
     */
    fun buildToolFollowUpPrompt(
        originalPrompt: String,
        toolExecutions: List<AgentToolExecution>,
        round: Int,
        maxRounds: Int,
        compactForOnDevice: Boolean = false
    ): String {
        val recentFullCount = if (compactForOnDevice) 1 else 2
        val maxRecentChars = if (compactForOnDevice) 1400 else 2200
        val compactCutoff = (toolExecutions.size - recentFullCount).coerceAtLeast(0)

        val observations = buildString {
            if (compactCutoff > 0) {
                appendLine("### PRIOR TOOL SUMMARY (compacted ${compactCutoff} earlier call(s)):")
                for (idx in 0 until compactCutoff) {
                    val exec = toolExecutions[idx]
                    val observedHex = extractObservedRvas(exec.output)
                        .take(6)
                        .joinToString(", ") { formatHex(it) }
                    val firstMeaningful = exec.output
                        .lineSequence()
                        .map { it.trim() }
                        .firstOrNull { it.isNotBlank() && !it.startsWith("===") }
                        ?.take(120)
                        ?: ""
                    val rvaPart = if (observedHex.isNotBlank()) " | rvas=[$observedHex]" else ""
                    appendLine("- #${idx + 1} ${exec.toolName}(${exec.argumentsSummary}) [ok=${exec.success}]$rvaPart :: $firstMeaningful")
                }
                appendLine()
            }

            for (idx in compactCutoff until toolExecutions.size) {
                val exec = toolExecutions[idx]
                appendLine("### TOOL #${idx + 1}: ${exec.toolName}(${exec.argumentsSummary}) [ok=${exec.success}, ${exec.durationMs}ms]")
                appendLine(exec.output.take(maxRecentChars))
                appendLine()
            }
        }
        val directive = if (round >= maxRounds) {
            "FINAL ROUND ($round/$maxRounds): You MUST now output ONLY the ```resolution ... ``` JSON block with all verified RVAs/AOBs (or null/UNRESOLVED if unverified)."
        } else {
            "Round $round/$maxRounds complete. Emit another ```tool_call``` (e.g. CompareCandidates or DisassembleAt) if needed to verify remaining broken offsets, OR output the final ```resolution ... ``` JSON block."
        }
        return """
$originalPrompt

=====================================================================
VERIFIED RE TOOL OBSERVATIONS (ROUND $round / $maxRounds):
=====================================================================
$observations
$directive
        """.trimIndent()
    }

    /**
     * Parses the LLM's ```resolution ... ``` (or fallback ```json ... ```) block into typed entries.
     */
    fun parseResolutionOutput(rawResponse: String): List<ResolvedOffsetEntry> {
        if (rawResponse.isBlank()) return emptyList()
        val cleaned = rawResponse
            .replace(Regex("<think>[\\s\\S]*?</think>", RegexOption.IGNORE_CASE), "")
            .replace(Regex("<think>[\\s\\S]*$", RegexOption.IGNORE_CASE), "")
            .trim()

        val blockRegex = Regex("```(?:resolution|json)\\s*([\\s\\S]*?)```", RegexOption.IGNORE_CASE)
        val candidateBlocks = blockRegex.findAll(cleaned).map { it.groupValues[1].trim() }.toMutableList()
        if (candidateBlocks.isEmpty()) {
            val startIdx = cleaned.indexOf('{')
            val endIdx = cleaned.lastIndexOf('}')
            if (startIdx >= 0 && endIdx > startIdx) {
                candidateBlocks.add(cleaned.substring(startIdx, endIdx + 1))
            }
        }

        val entries = mutableListOf<ResolvedOffsetEntry>()
        for (block in candidateBlocks) {
            val root = runCatching { JsonParser.parseString(block) }.getOrNull() ?: continue
            collectResolutionEntries(root, entries)
            if (entries.isNotEmpty()) break
        }
        return entries
    }

    private fun collectResolutionEntries(el: JsonElement, out: MutableList<ResolvedOffsetEntry>) {
        when {
            el.isJsonObject -> {
                val obj = el.asJsonObject
                val arr = obj.getAsJsonArray("resolutions")
                if (arr != null) {
                    arr.forEach { item ->
                        if (item.isJsonObject) parseSingleEntry(item.asJsonObject)?.let { out.add(it) }
                    }
                } else if (obj.has("symbol") || obj.has("oldRva")) {
                    parseSingleEntry(obj)?.let { out.add(it) }
                }
            }
            el.isJsonArray -> {
                el.asJsonArray.forEach { item ->
                    if (item.isJsonObject) parseSingleEntry(item.asJsonObject)?.let { out.add(it) }
                }
            }
        }
    }

    private fun parseSingleEntry(obj: JsonObject): ResolvedOffsetEntry? {
        val line = runCatching { obj.get("line")?.asInt }.getOrNull() ?: 0
        val symbol = obj.getStringOrNull("symbol") ?: return null
        val oldRva = obj.getStringOrNull("oldRva") ?: ""
        val newRva = obj.getStringOrNull("newRva")?.takeUnless { it.equals("null", ignoreCase = true) }
        val aob = obj.getStringOrNull("aob")?.takeUnless { it.equals("null", ignoreCase = true) }
        val confidence = obj.getStringOrNull("confidence")?.uppercase(Locale.US)
            ?: if (newRva != null) "MEDIUM" else "UNRESOLVED"
        val evidence = obj.getStringOrNull("evidence") ?: ""
        return ResolvedOffsetEntry(
            line = line,
            symbol = symbol,
            oldRva = oldRva,
            newRva = newRva,
            aob = aob,
            confidence = confidence,
            evidence = evidence
        )
    }

    /**
     * Extracts all hex RVAs and field offsets (`0x4`..`0xFFFFFFFF`) actually observed in pre-recon
     * or tool execution outputs so the verification firewall can reject fabricated/hallucinated values.
     */
    fun extractObservedRvas(vararg evidenceTexts: String): Set<Long> {
        val hexRegex = Regex("""\b0[xX][0-9a-fA-F]{1,10}\b""")
        val out = HashSet<Long>()
        for (text in evidenceTexts) {
            hexRegex.findAll(text).forEach { m ->
                val value = m.value.removePrefix("0x").removePrefix("0X").toLongOrNull(16)
                if (value != null && value >= 0x4L) {
                    out.add(value)
                }
            }
        }
        return out
    }

    internal fun isFieldOffsetEntry(entry: ResolvedOffsetEntry, findingKind: String? = null): Boolean {
        val effectiveKind = findingKind ?: entry.kind
        if (effectiveKind.contains("Field", ignoreCase = true)) return true
        if (effectiveKind.contains("Method", ignoreCase = true) || effectiveKind.contains("AOB", ignoreCase = true)) {
            return false
        }
        val oldVal = AuditResolutionRequest.parseHex(entry.oldRva)
        return oldVal != null && oldVal in 0x4L..0x8000L
    }

    /**
     * Deterministically verifies every LLM-proposed RVA against the real target `.so` binary
     * and the observed provenance set:
     * 1. Provenance Gate: `newRva` must appear in [observedEvidenceRvas] (if non-empty) — blocks hallucinations!
     * 2. Duplicate Target Gate: distinct `oldRva` targets cannot collapse to the exact same `newRva`.
     * 3. PT_LOAD + ARM64 Prologue Gate: `newRva` must map inside an executable `PT_LOAD` segment and start
     *    with a valid ARM64 function prologue.
     */
    fun verifyResolutionsAgainstBinary(
        entries: List<ResolvedOffsetEntry>,
        soFile: File?,
        observedEvidenceRvas: Set<Long> = emptySet(),
        knownRvaToSymbol: Map<Long, String> = emptyMap(),
        segmentMap: ElfBinaryAnalyzer.ElfSegmentMap? = null,
        findingKindsByLine: Map<Int, String> = emptyMap(),
        knownFieldOffsets: Map<String, Long> = emptyMap()
    ): List<ResolvedOffsetEntry> {
        val segMap = segmentMap ?: soFile?.takeIf { it.exists() }?.let { ElfBinaryAnalyzer.parseSegmentMap(it) }

        // Detect hallucinated collapse where the model assigns the exact same newRva to different oldRvas
        val newRvaToDistinctOlds = HashMap<Long, MutableSet<String>>()
        entries.forEach { e ->
            val nr = AuditResolutionRequest.parseHex(e.newRva) ?: return@forEach
            newRvaToDistinctOlds.getOrPut(nr) { HashSet() }.add(e.oldRva.uppercase(Locale.US))
        }

        return entries.map { rawEntry ->
            val effectiveKind = findingKindsByLine[rawEntry.line] ?: rawEntry.kind
            val entry = if (rawEntry.kind != effectiveKind) rawEntry.copy(kind = effectiveKind) else rawEntry
            val isField = isFieldOffsetEntry(entry, effectiveKind)

            val newValLong = AuditResolutionRequest.parseHex(entry.newRva)
            val isValidMagnitude = when {
                newValLong == null -> false
                isField -> newValLong in 0x4L..0x10000L
                else -> newValLong > 0x1000L
            }
            if (!isValidMagnitude || newValLong == null) {
                return@map entry.copy(
                    newRva = null,
                    aob = null,
                    confidence = "UNRESOLVED",
                    binaryVerified = false,
                    verificationNote = when {
                        entry.newRva == null -> "Unresolved"
                        isField -> "Rejected: Field offset ${entry.newRva} outside valid range (0x4..0x10000)"
                        else -> "Rejected: Invalid RVA format"
                    }
                )
            }

            // Gate 1: Provenance Guard (anti-hallucination)
            if (observedEvidenceRvas.isNotEmpty() && newValLong !in observedEvidenceRvas) {
                return@map entry.copy(
                    newRva = null,
                    aob = null,
                    confidence = "UNRESOLVED",
                    binaryVerified = false,
                    verificationNote = "REJECTED: ${entry.newRva} was never observed in pre-recon or tool outputs (hallucination blocked)"
                )
            }

            // Gate 2: Duplicate-collapse guard
            if ((newRvaToDistinctOlds[newValLong]?.size ?: 0) > 1) {
                return@map entry.copy(
                    newRva = null,
                    aob = null,
                    confidence = "UNRESOLVED",
                    binaryVerified = false,
                    verificationNote = "REJECTED: ${entry.newRva} was assigned to multiple different offsets (hallucination collapse blocked)"
                )
            }

            // Field-Offset Verification Path (no PT_LOAD prologue / AOB check applies to struct field offsets)
            if (isField) {
                val exactDbOffset = knownFieldOffsets[entry.symbol]
                    ?: knownFieldOffsets.entries.firstOrNull { (k, _) ->
                        k.equals(entry.symbol, ignoreCase = true) ||
                            k.substringAfterLast('.').equals(entry.symbol.substringAfterLast('.'), ignoreCase = true)
                    }?.value

                if (exactDbOffset != null && exactDbOffset != newValLong) {
                    return@map entry.copy(
                        newRva = null,
                        aob = null,
                        confidence = "UNRESOLVED",
                        binaryVerified = false,
                        verificationNote = "REJECTED: Field '${entry.symbol}' is at ${formatHex(exactDbOffset)} in reflection dump, not ${entry.newRva}"
                    )
                }

                val note = if (exactDbOffset == newValLong) {
                    "Valid field offset • Confirmed in reflection dump"
                } else {
                    "Valid field offset • Confirmed by tool/binary evidence"
                }
                return@map entry.copy(
                    aob = null,
                    binaryVerified = true,
                    verificationNote = note
                )
            }

            // Gate 4: Reflection Collision Guard — reject if newRva already belongs to a completely unrelated dump symbol!
            val knownSym = knownRvaToSymbol[newValLong]
            if (knownSym != null && !symbolsAreCompatible(entry.symbol, knownSym)) {
                return@map entry.copy(
                    newRva = null,
                    aob = null,
                    confidence = "UNRESOLVED",
                    binaryVerified = false,
                    verificationNote = "REJECTED: ${entry.newRva} belongs to unrelated reflection symbol '$knownSym'"
                )
            }

            if (soFile == null || !soFile.exists() || segMap == null) {
                return@map entry.copy(
                    binaryVerified = false,
                    verificationNote = "Binary unavailable on disk for prologue verification"
                )
            }

            // Gate 3: PT_LOAD bounds + ARM64 function entry check (prologues, UE4 exec*, and leaf functions)
            val bytes = ElfBinaryAnalyzer.readBytesAtRva(soFile, newValLong, 24, segMap)
            if (bytes == null || bytes.size < 8) {
                return@map entry.copy(
                    newRva = null,
                    aob = null,
                    confidence = "UNRESOLVED",
                    binaryVerified = false,
                    verificationNote = "REJECTED: ${entry.newRva} is outside executable PT_LOAD range of ${soFile.name}"
                )
            }

            val isValidEntry = ElfBinaryAnalyzer.isPlausibleArm64FunctionEntry(soFile, newValLong, segMap)
            if (!isValidEntry) {
                return@map entry.copy(
                    newRva = null,
                    aob = null,
                    confidence = "UNRESOLVED",
                    binaryVerified = false,
                    verificationNote = "REJECTED: ${entry.newRva} does not start with a valid ARM64 function entry"
                )
            }

            val adaptiveAob = ElfBinaryAnalyzer.generateAdaptiveUniqueArm64Aob(soFile, newValLong, segMap)
            val finalAob = adaptiveAob?.pattern ?: entry.aob
            val entryKindLabel = if (ElfBinaryAnalyzer.isPlausibleArm64Prologue(bytes)) {
                "Valid ARM64 prologue"
            } else {
                "Valid ARM64 leaf function entry"
            }
            val note = buildString {
                append(entryKindLabel)
                if (adaptiveAob != null) {
                    append(
                        when {
                            adaptiveAob.isUnique -> " • Unique AOB verified (${adaptiveAob.instructionCount} ins)"
                            adaptiveAob.hitCount > 0 -> " • AOB matches (${adaptiveAob.hitCount}+ hits, ${adaptiveAob.instructionCount} ins)"
                            else -> " • AOB generated (${adaptiveAob.instructionCount} ins)"
                        }
                    )
                }
            }

            entry.copy(
                aob = finalAob,
                binaryVerified = true,
                verificationNote = note
            )
        }
    }

    /**
     * Deterministically patches ONLY binary-verified RVAs (and verified field offsets) + `// @aob:`
     * signatures into [baseScriptContent] without asking the LLM to rewrite the full script.
     */
    fun applyResolutionsToScript(
        baseScriptContent: String,
        entries: List<ResolvedOffsetEntry>,
        requireBinaryVerification: Boolean = true
    ): String {
        val lines = baseScriptContent.lines().toMutableList()
        val aobTagRegex = Regex("""//\s*@aob\s*:.*$""")

        for (entry in entries) {
            val newRva = entry.newRva ?: continue
            val newRvaLong = AuditResolutionRequest.parseHex(newRva) ?: continue
            val isField = isFieldOffsetEntry(entry)
            if (isField) {
                if (newRvaLong !in 0x4L..0x10000L) continue
            } else {
                if (newRvaLong <= 0x1000L) continue
            }
            if (requireBinaryVerification && !entry.binaryVerified) continue

            val targetLineIdx = findBestLineIndex(lines, entry)
            if (targetLineIdx !in lines.indices) continue

            var line = lines[targetLineIdx]
            val oldHex = entry.oldRva.takeIf { it.startsWith("0x", ignoreCase = true) }
            if (oldHex != null && line.contains(oldHex, ignoreCase = true)) {
                val formattedNew = formatHexLike(newRvaLong, oldHex)
                line = line.replace(Regex("\\b${Regex.escape(oldHex)}\\b", RegexOption.IGNORE_CASE), formattedNew)
            }

            // Stamp or update inline `// @aob: <pattern>` for Method RVAs so future audits auto-rebase deterministically!
            val aob = if (!isField) entry.aob?.takeIf { it.isNotBlank() } else null
            if (aob != null) {
                line = if (aobTagRegex.containsMatchIn(line)) {
                    aobTagRegex.replace(line, "// @aob: $aob")
                } else {
                    "$line // @aob: $aob"
                }
            }
            lines[targetLineIdx] = line
        }

        return lines.joinToString("\n")
    }

    private fun findBestLineIndex(lines: List<String>, entry: ResolvedOffsetEntry): Int {
        val zeroBased = entry.line - 1
        val oldHex = entry.oldRva.takeIf { it.startsWith("0x", ignoreCase = true) }
        if (zeroBased in lines.indices) {
            if (oldHex == null || lines[zeroBased].contains(oldHex, ignoreCase = true)) {
                return zeroBased
            }
        }
        // Fallback: search by oldHex + symbol name
        if (oldHex != null) {
            val shortSym = entry.symbol.substringAfterLast('.').substringAfterLast("::")
            val exactSymIdx = lines.indexOfFirst {
                it.contains(oldHex, ignoreCase = true) && shortSym.isNotBlank() && it.contains(shortSym, ignoreCase = true)
            }
            if (exactSymIdx >= 0) return exactSymIdx
            val hexOnlyIdx = lines.indexOfFirst { it.contains(oldHex, ignoreCase = true) }
            if (hexOnlyIdx >= 0) return hexOnlyIdx
        }
        return -1
    }

    private fun formatHexLike(value: Long, template: String): String {
        val body = template.removePrefix("0x").removePrefix("0X")
        val isUpper = body.any { it in 'A'..'F' } || body.none { it in 'a'..'f' }
        val raw = java.lang.Long.toHexString(value).let { if (isUpper) it.uppercase(Locale.US) else it.lowercase(Locale.US) }
        val padded = if (body.length > raw.length && body.startsWith("0")) raw.padStart(body.length, '0') else raw
        return "0x$padded"
    }

    private fun JsonObject.getStringOrNull(key: String): String? {
        val el = get(key) ?: return null
        return if (el.isJsonNull) null else runCatching { el.asString.trim() }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    internal fun symbolsAreCompatible(requestedSymbol: String, knownReflectionSymbol: String): Boolean {
        val reqClean = requestedSymbol.trim()
        if (reqClean.isBlank() || reqClean.startsWith("Unknown", ignoreCase = true)) return true

        val noiseSuffix = Regex("""(?:Addr|Ptr|Offset|Rva|Fn|Func|Hook|Address)$""", RegexOption.IGNORE_CASE)
        val reqMethod = reqClean.substringAfterLast('.').substringAfterLast("::").replace(noiseSuffix, "")
        val knownMethod = knownReflectionSymbol.substringAfterLast('.').substringAfterLast("::")

        if (reqMethod.equals(knownMethod, ignoreCase = true)) return true
        if (reqMethod.length >= 4 && knownMethod.contains(reqMethod, ignoreCase = true)) return true
        if (knownMethod.length >= 4 && reqMethod.contains(knownMethod, ignoreCase = true)) return true

        val genericTokens = setOf("get", "set", "has", "add", "run", "call", "send", "on", "do", "is")
        fun tokenize(s: String): Set<String> = s
            .replace(Regex("([a-z0-9])([A-Z])"), "$1 $2")
            .split(Regex("[^A-Za-z0-9]+"))
            .map { it.lowercase(Locale.US) }
            .filter { it.length >= 3 && it !in genericTokens }
            .toSet()

        val reqTokens = tokenize(reqMethod)
        val knownTokens = tokenize(knownMethod)
        if (reqTokens.isEmpty() || knownTokens.isEmpty()) return false
        return reqTokens.any { it in knownTokens }
    }

    internal fun formatHex(value: Long): String =
        "0x${java.lang.Long.toHexString(value).uppercase(Locale.US)}"

    internal fun formatSignedHex(delta: Long): String {
        val sign = if (delta >= 0L) "+" else "-"
        return "${sign}0x${java.lang.Long.toHexString(abs(delta)).uppercase(Locale.US)}"
    }
}
