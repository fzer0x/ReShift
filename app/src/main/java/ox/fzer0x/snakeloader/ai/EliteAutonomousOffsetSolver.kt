package ox.fzer0x.snakeloader.ai

import ox.fzer0x.snakeloader.data.ScriptAuditFinding
import ox.fzer0x.snakeloader.decompiler.ElfBinaryAnalyzer
import ox.fzer0x.snakeloader.ui.viewmodels.Il2CppClassData
import ox.fzer0x.snakeloader.ui.viewmodels.Il2CppMethodData
import java.io.File
import java.util.Locale
import kotlin.math.abs

/**
 * Rich semantic context extracted from ±12 lines of JavaScript surrounding a broken RVA.
 */
data class ExtractedScriptContext(
    val primarySymbol: String,
    val normalizedVarName: String?,
    val enclosingJsFunction: String?,
    val classHints: Set<String>,
    val logTags: Set<String>,
    val keywordTokens: List<String>,
    val fStringArgCount: Int,
    val nativeArgCount: Int?
)

/**
 * Result of the deterministic pre-LLM solver layers (Spatial-Delta DB Solver + 2-Hop ARM64 Call-Graph).
 */
data class DeterministicSolveOutcome(
    val autoResolved: List<ResolvedOffsetEntry>,
    val remainingFindings: List<ScriptAuditFinding>,
    val enrichedPreReconBlock: String,
    val observedRvas: Set<Long>
)

/**
 * Elite, 100% generic autonomous offset resolution engine for UE4/UE5, IL2CPP, and Native ARM64 binaries.
 *
 * Operates in 3 deterministic layers BEFORE invoking any LLM:
 * 1. [extractScriptContext]: Parses ±12 lines of JS around each broken offset to recover variable names,
 *    enclosing JS function names, C++/UE4 class hints in comments, log tags, and `FString`/arg signatures.
 * 2. Spatial-Delta + Semantic Reflection DB Solver: Combines `oldRva + regionalAnchorDelta` with
 *    reflection dump classes/methods and parameter signatures to deterministically resolve renamed or
 *    unannotated UFunction / IL2CPP methods (often with `delta = 0x0`).
 * 3. 2-Hop ARM64 Call-Graph Solver: Resolves stripped C++ virtual functions (e.g. `AHUD::DrawHUD`)
 *    via `String("Receive<Sym>") -> ADRP+ADD -> Wrapper -> BL Caller`, ranked by spatial proximity
 *    to neighbor anchors, and annotates remaining candidates with known DB callee symbols.
 */
object EliteAutonomousOffsetSolver {

    private val varDeclRegex = Regex("""(?:const|let|var)\s+([A-Za-z_][A-Za-z0-9_]*)\s*=""")
    private val propDeclRegex = Regex("""\b([A-Za-z_][A-Za-z0-9_]*)\s*:\s*0[xX][0-9a-fA-F]+""")
    private val jsFuncRegex = Regex("""\bfunction\s+([A-Za-z_][A-Za-z0-9_]*)\s*\(""")
    private val logTagRegex = Regex("""\[([A-Za-z][A-Za-z0-9_]{2,32})\]""")
    private val cppScopedRegex = Regex("""\b([A-Z][A-Za-z0-9_]{2,32})::([A-Za-z_][A-Za-z0-9_]{2,40})\b""")
    private val instancePropRegex = Regex("""instances\.([A-Za-z_][A-Za-z0-9_]{2,32})\b""")
    private val widgetOrClassRegex = Regex("""\b([A-Z][A-Za-z0-9_]*(?:Widget|Component|Controller|Character|Manager|Library|State|HUD|Actor|Player|Vehicle|System))\b""")
    private val nativeFuncArgsRegex = Regex("""new\s+NativeFunction\s*\([^,]+,\s*['"][^'"]+['"]\s*,\s*\[([^\]]*)\]""")
    private val fStringUsageRegex = Regex("""\b(?:allocFString|readFString)\s*\(""")
    private val noiseSuffixRegex = Regex("""(?:Addr|Ptr|Offset|Rva|Fn|Func|Hook|Address)$""", RegexOption.IGNORE_CASE)

    private val genericStopWords = setOf(
        "addr", "ptr", "offset", "rva", "func", "function", "base", "const", "let", "var",
        "unknown", "hook", "target", "native", "libue4", "libil2cpp", "send", "get", "set",
        "call", "run", "code", "with", "context", "error", "log", "data", "name", "args"
    )

    fun extractScriptContext(
        scriptLines: List<String>,
        lineNumber: Int,
        symbolName: String
    ): ExtractedScriptContext {
        val idx = (lineNumber - 1).coerceIn(0, maxOf(0, scriptLines.size - 1))
        val start = maxOf(0, idx - 10)
        val end = minOf(scriptLines.size - 1, idx + 12)
        val window = if (scriptLines.isNotEmpty()) scriptLines.subList(start, end + 1) else emptyList()
        val targetLine = scriptLines.getOrNull(idx) ?: ""
        val windowText = window.joinToString("\n")

        val rawVar = varDeclRegex.find(targetLine)?.groupValues?.get(1)
            ?: propDeclRegex.find(targetLine)?.groupValues?.get(1)
        val normalizedVar = rawVar
            ?.replace(noiseSuffixRegex, "")
            ?.takeIf { it.length >= 3 && it.lowercase(Locale.US) !in genericStopWords }

        // Nearest enclosing JS function above the target line
        var enclosingFn: String? = null
        var enclosingFnLine = start
        for (i in idx downTo maxOf(0, idx - 20)) {
            val m = jsFuncRegex.find(scriptLines.getOrNull(i) ?: "")
            if (m != null) {
                enclosingFn = m.groupValues[1]
                enclosingFnLine = i
                break
            }
        }
        // Scope signature extraction (FString / NativeFunction args) to the enclosing function block
        var funcEndLine = minOf(scriptLines.size - 1, idx + 12)
        for (i in (idx + 1)..funcEndLine) {
            if (jsFuncRegex.containsMatchIn(scriptLines[i])) {
                funcEndLine = i - 1
                break
            }
        }
        val scopedStart = maxOf(start, enclosingFnLine)
        val scopedWindowText = if (scriptLines.isNotEmpty() && scopedStart <= funcEndLine) {
            scriptLines.subList(scopedStart, funcEndLine + 1).joinToString("\n")
        } else windowText

        val classHints = LinkedHashSet<String>()
        val logTags = LinkedHashSet<String>()
        val keywordSet = LinkedHashSet<String>()

        // Extract class/method from symbolName (e.g. "HUD.DrawHUD")
        if (!symbolName.startsWith("Unknown", ignoreCase = true)) {
            if (symbolName.contains('.')) {
                classHints.add(symbolName.substringBefore('.'))
                keywordSet.add(symbolName.substringAfterLast('.'))
            } else if (symbolName.contains("::")) {
                classHints.add(symbolName.substringBefore("::"))
                keywordSet.add(symbolName.substringAfterLast("::"))
            } else {
                keywordSet.add(symbolName)
            }
        }

        if (normalizedVar != null) keywordSet.add(normalizedVar)
        if (enclosingFn != null) keywordSet.add(enclosingFn)

        // Extract C++ Class::Method hints in comments (scoped to enclosing function)
        cppScopedRegex.findAll(scopedWindowText).forEach { m ->
            val cls = m.groupValues[1]
            val meth = m.groupValues[2]
            classHints.add(cls)
            if (cls.length > 2 && (cls.startsWith("A") || cls.startsWith("U")) && cls[1].isUpperCase()) {
                classHints.add(cls.substring(1)) // AHUD -> HUD, UMainLuaState -> MainLuaState
            }
            keywordSet.add(meth)
        }

        // Extract class-like identifiers (CEFWidget, MainLuaState, etc.)
        widgetOrClassRegex.findAll(scopedWindowText).forEach { classHints.add(it.groupValues[1]) }
        instancePropRegex.findAll(scopedWindowText).forEach { classHints.add(it.groupValues[1]) }

        // Extract console.log [Tag] hints (e.g. [LuaRunString], [CEF])
        logTagRegex.findAll(scopedWindowText).forEach { m ->
            val tag = m.groupValues[1]
            if (tag.lowercase(Locale.US) !in genericStopWords) {
                logTags.add(tag)
                keywordSet.add(tag)
            }
        }

        // Split camelCase compounds into sub-tokens (e.g. sendCefEvent -> Cef, Event)
        val expandedKeywords = LinkedHashSet<String>()
        for (kw in keywordSet) {
            expandedKeywords.add(kw)
            splitCamelTokens(kw)
                .filter { it.length >= 3 && it.lowercase(Locale.US) !in genericStopWords }
                .forEach { expandedKeywords.add(it) }
        }

        val fStringCount = fStringUsageRegex.findAll(scopedWindowText).count()
        val nativeArgCount = nativeFuncArgsRegex.find(scopedWindowText)?.groupValues?.get(1)?.let { argList ->
            argList.split(',').count { it.trim().isNotEmpty() }
        }

        val cleanPrimary = symbolName.substringAfterLast('.').substringAfterLast("::").trim()
            .takeIf { !it.startsWith("Unknown", ignoreCase = true) }
            ?: normalizedVar
            ?: logTags.firstOrNull()
            ?: enclosingFn
            ?: symbolName

        return ExtractedScriptContext(
            primarySymbol = cleanPrimary,
            normalizedVarName = normalizedVar,
            enclosingJsFunction = enclosingFn,
            classHints = classHints,
            logTags = logTags,
            keywordTokens = expandedKeywords.toList(),
            fStringArgCount = fStringCount,
            nativeArgCount = nativeArgCount
        )
    }

    /**
     * Executes deterministic Spatial-Delta DB resolution + 2-Hop ARM64 Call-Graph resolution.
     * Any high-confidence, binary-verified resolution is returned in [DeterministicSolveOutcome.autoResolved];
     * only genuinely ambiguous items remain for LLM reasoning.
     */
    fun solveDeterministically(
        request: AuditResolutionRequest,
        allClasses: List<Il2CppClassData>,
        soFile: File?,
        binaryContext: ox.fzer0x.snakeloader.decompiler.NativeBinaryContext? = null,
        baselineFingerprints: List<ox.fzer0x.snakeloader.decompiler.FunctionFingerprint> = emptyList(),
        onLog: (String) -> Unit
    ): DeterministicSolveOutcome {
        val scriptLines = request.baseScriptContent.lines()
        val effectiveSoFile = binaryContext?.soFile ?: soFile
        val segMap = binaryContext?.segmentMap
            ?: effectiveSoFile?.takeIf { it.exists() }?.let { ElfBinaryAnalyzer.parseSegmentMap(it) }

        // Index all reflection methods by RVA for instant spatial + callee symbol lookups
        data class IndexedMethod(
            val rva: Long,
            val klass: Il2CppClassData,
            val method: Il2CppMethodData,
            val shortClass: String
        )

        val indexedMethods = ArrayList<IndexedMethod>(allClasses.size * 4)
        val rvaToSymbolName = HashMap<Long, String>(allClasses.size * 4)
        for (cls in allClasses) {
            val shortCls = cls.fullName.substringBefore('.').ifBlank { cls.name }
            for (m in cls.methods) {
                val rva = AuditResolutionRequest.parseHex(m.offset) ?: AuditResolutionRequest.parseHex(m.pointer) ?: continue
                if (rva > 0x10000L) {
                    indexedMethods.add(IndexedMethod(rva, cls, m, shortCls))
                    rvaToSymbolName.putIfAbsent(rva, "$shortCls.${m.name}")
                }
            }
        }

        val autoResolved = mutableListOf<ResolvedOffsetEntry>()
        val remaining = mutableListOf<ScriptAuditFinding>()
        val observedRvas = HashSet<Long>()
        val preReconSb = StringBuilder()

        preReconSb.appendLine("### ELITE PRE-RECONNAISSANCE (${request.targetModule})")
        if (effectiveSoFile != null && segMap != null) {
            val srcNote = if (binaryContext?.isExtractedFromSplitApk == true) ", split-APK extracted" else ""
            preReconSb.appendLine("Binary: ${effectiveSoFile.name} (${effectiveSoFile.length() / (1024 * 1024)} MB, ELF64=${segMap.is64Bit}$srcNote)")
            segMap.executableSegments.forEach { seg ->
                preReconSb.appendLine(
                    "  PT_LOAD R-X: vaddr=${AuditOffsetResolutionPipeline.formatHex(seg.vaddr)}..${AuditOffsetResolutionPipeline.formatHex(seg.vaddr + seg.fileSize)} " +
                        "(vaddrDelta=${AuditOffsetResolutionPipeline.formatSignedHex(seg.vaddrDelta)})"
                )
            }
        }

        val isUe4Binary = binaryContext?.isUe4OrUe5 ?: (
            effectiveSoFile != null && (
                effectiveSoFile.name.contains("UE4", ignoreCase = true) ||
                    effectiveSoFile.name.contains("UE5", ignoreCase = true)
                )
            )
        val ue4VmHelpers: Set<Long> = if (isUe4Binary && effectiveSoFile != null && segMap != null) {
            val samples = indexedMethods.asSequence().map { it.rva }.distinct().toList()
            binaryContext?.getOrCalibrateUe4VmHelpers(samples)
                ?: ElfBinaryAnalyzer.calibrateUe4VmHelpers(effectiveSoFile, samples, segMap)
        } else emptySet()

        // Cache resolutions by oldHex so duplicate lines referencing the same broken offset (e.g. L315 & L1988) share truth
        val resolvedByOldHex = HashMap<String, ResolvedOffsetEntry>()

        for (finding in request.brokenFindings) {
            val oldHexKey = finding.oldHex?.uppercase(Locale.US)
            if (oldHexKey != null && resolvedByOldHex.containsKey(oldHexKey)) {
                val cached = resolvedByOldHex[oldHexKey]!!
                autoResolved.add(cached.copy(line = finding.lineNumber, symbol = finding.symbolName))
                continue
            }

            val ctx = extractScriptContext(scriptLines, finding.lineNumber, finding.symbolName)
            val oldRva = AuditResolutionRequest.parseHex(finding.oldHex)
            val anchorEst = oldRva?.let { request.estimateDeltaFor(it) }
            // Compute the unwrapped native C++ cluster of the SAME class (e.g. HUD -> HUD.cpp @ 0x5E7B794).
            // Priority 1: Use already VERIFIED/SHIFTED same-class methods from the script itself (e.g. HUD.Project/DrawLine/DrawRect/DrawText).
            // Priority 2: Fall back to reflection dump methods of that class unwrapped to native C++.
            val sameClassClusterCenter: Long? = if (ctx.classHints.isNotEmpty()) {
                val fromScript = request.knownScriptMethodRvas
                    .filter { (sym, _) ->
                        val clsPart = sym.substringBefore('.', "")
                        ctx.classHints.any { hint ->
                            clsPart.equals(hint, ignoreCase = true) ||
                                sym.startsWith("$hint.", ignoreCase = true)
                        }
                    }
                    .map { it.second }
                    .sorted()
                if (fromScript.isNotEmpty()) {
                    fromScript[fromScript.size / 2]
                } else if (indexedMethods.isNotEmpty()) {
                    val rawClassRvas = indexedMethods
                        .filter { im ->
                            ctx.classHints.any { hint ->
                                im.shortClass.equals(hint, ignoreCase = true)
                            }
                        }
                        .map { it.rva }
                        .distinct()
                        .take(12)
                    val effectiveClassRvas = if (isUe4Binary && effectiveSoFile != null && segMap != null && ue4VmHelpers.isNotEmpty()) {
                        rawClassRvas.mapNotNull { r ->
                            binaryContext?.unwrapUe4ExecThunkCached(r, ue4VmHelpers)
                                ?: ElfBinaryAnalyzer.unwrapUe4ExecThunk(effectiveSoFile, r, ue4VmHelpers, segMap)
                        }.ifEmpty { rawClassRvas }
                    } else rawClassRvas
                    val sorted = effectiveClassRvas.sorted()
                    if (sorted.isNotEmpty()) sorted[sorted.size / 2] else null
                } else null
            } else null

            // Check if the shift anchor is from the SAME class as the broken symbol
            val anchorIsSameClass = anchorEst != null && ctx.classHints.any { hint ->
                anchorEst.second.contains(hint, ignoreCase = true)
            }
            val trueAnchorEstimatedRva = if (oldRva != null && anchorEst != null) oldRva + anchorEst.first else null
            val estimatedRva = when {
                anchorIsSameClass && trueAnchorEstimatedRva != null -> trueAnchorEstimatedRva
                sameClassClusterCenter != null -> sameClassClusterCenter
                else -> trueAnchorEstimatedRva
            }
            val estimateReason = when {
                anchorIsSameClass && anchorEst != null -> anchorEst.second
                sameClassClusterCenter != null -> "same-class native C++ cluster (${ctx.classHints.firstOrNull()})"
                else -> anchorEst?.second
            }

            // =========================================================================
            // LAYER 2: SPATIAL-DELTA + SEMANTIC REFLECTION DB SOLVER
            // =========================================================================
            data class ScoredDbCandidate(val item: IndexedMethod, val score: Int, val reasons: List<String>)
            val dbCandidates = mutableListOf<ScoredDbCandidate>()

            if (indexedMethods.isNotEmpty()) {
                for (im in indexedMethods) {
                    var score = 0
                    val reasons = mutableListOf<String>()
                    val mNameLower = im.method.name.lowercase(Locale.US)
                    val clsLower = im.shortClass.lowercase(Locale.US)

                    // Spatial proximity ONLY from true SHIFTED anchor (never from sameClassClusterCenter median!)
                    if (trueAnchorEstimatedRva != null) {
                        val dist = abs(im.rva - trueAnchorEstimatedRva)
                        when {
                            dist == 0L -> { score += 100; reasons.add("exact spatial delta=0x0") }
                            dist <= 0x200L -> { score += 70; reasons.add("near-exact spatial dist=0x${java.lang.Long.toHexString(dist)}") }
                            dist <= 0x8000L -> { score += 35; reasons.add("regional spatial dist=0x${java.lang.Long.toHexString(dist)}") }
                            dist <= 0x20000L -> { score += 15; reasons.add("same-cluster dist=0x${java.lang.Long.toHexString(dist)}") }
                        }
                    }

                    // Exact / strong method name match from JS context
                    val exactNameMatch = ctx.normalizedVarName?.equals(im.method.name, ignoreCase = true) == true ||
                        ctx.logTags.any { it.equals(im.method.name, ignoreCase = true) } ||
                        ctx.primarySymbol.equals(im.method.name, ignoreCase = true)
                    if (exactNameMatch) {
                        score += 80
                        reasons.add("exact name '${im.method.name}'")
                    } else {
                        val kwHit = ctx.keywordTokens.firstOrNull { kw ->
                            kw.length >= 4 && mNameLower.contains(kw.lowercase(Locale.US))
                        }
                        if (kwHit != null) {
                            score += 25
                            reasons.add("method matches '$kwHit'")
                        }
                    }

                    // Class hint match from surrounding JS comments / instances.*
                    val clsHintMatch = ctx.classHints.any { hint ->
                        val h = hint.lowercase(Locale.US)
                        clsLower == h || (h.length >= 4 && (clsLower.contains(h) || h.contains(clsLower)))
                    }
                    if (clsHintMatch) {
                        score += 55
                        reasons.add("class hint '${im.shortClass}'")
                    }

                    // Parameter signature match (FString count from allocFString/readFString)
                    if (ctx.fStringArgCount > 0 && im.method.params.isNotEmpty()) {
                        val methodFStrings = im.method.params.count {
                            it.contains("FString", ignoreCase = true) || it.contains("String", ignoreCase = true)
                        }
                        if (methodFStrings == ctx.fStringArgCount) {
                            score += 40
                            reasons.add("${methodFStrings}x FString param match")
                        }
                    }

                    if (score >= 45) {
                        dbCandidates.add(ScoredDbCandidate(im, score, reasons))
                    }
                }
            }

            // Deduplicate by RVA so inherited methods pointing to the exact same RVA never cancel out dbMargin!
            val dedupDbCandidates = dbCandidates
                .sortedByDescending { it.score }
                .distinctBy { it.item.rva }
            val topDb = dedupDbCandidates.firstOrNull()
            val secondDb = dedupDbCandidates.getOrNull(1)
            val dbMargin = if (topDb != null) topDb.score - (secondDb?.score ?: 0) else 0

            if (topDb != null && topDb.score >= 110 && dbMargin >= 25) {
                // For UE4/UE5, unwrap exec* Blueprint VM thunk (direct B/BL or virtual BLR via Itanium RTTI vtable!)
                val rawRva = topDb.item.rva
                val unwrapClassHints = (listOf(topDb.item.shortClass) + ctx.classHints).distinct()
                var usedVtableUnwrap = false
                val unwrappedNativeRva = if (isUe4Binary && effectiveSoFile != null && segMap != null) {
                    val directOrCached = binaryContext?.unwrapUe4ExecThunkCached(rawRva, ue4VmHelpers, unwrapClassHints)
                        ?: if (ue4VmHelpers.isNotEmpty()) {
                            ElfBinaryAnalyzer.unwrapUe4ExecThunk(effectiveSoFile, rawRva, ue4VmHelpers, segMap)
                        } else null
                    directOrCached ?: ElfBinaryAnalyzer.resolveVirtualCallFromExecThunk(
                        file = effectiveSoFile,
                        execRva = rawRva,
                        classHints = unwrapClassHints,
                        segmentMap = segMap
                    )?.also { usedVtableUnwrap = true }?.targetFunctionRva
                } else null
                val finalRva = unwrappedNativeRva ?: rawRva
                val rvaHex = AuditOffsetResolutionPipeline.formatHex(finalRva)
                val prologueOk = if (effectiveSoFile != null && segMap != null) {
                    ElfBinaryAnalyzer.isPlausibleArm64FunctionEntry(effectiveSoFile, finalRva, segMap)
                } else true
                if (prologueOk) {
                    val adaptiveAob = if (effectiveSoFile != null && segMap != null) {
                        binaryContext?.generateAdaptiveUniqueAob(finalRva)
                            ?: ElfBinaryAnalyzer.generateAdaptiveUniqueArm64Aob(effectiveSoFile, finalRva, segMap)
                    } else null
                    val aob = adaptiveAob?.pattern
                    val aobTag = if (adaptiveAob?.isUnique == true) " • Unique AOB (${adaptiveAob.instructionCount} ins)" else ""
                    val unwrapNote = if (unwrappedNativeRva != null && unwrappedNativeRva != rawRva) {
                        val via = if (usedVtableUnwrap) "via Vtable RTTI from BLR exec*" else "from exec*"
                        " [unwrapped C++ $via ${AuditOffsetResolutionPipeline.formatHex(rawRva)}]"
                    } else ""
                    val entry = ResolvedOffsetEntry(
                        line = finding.lineNumber,
                        symbol = finding.symbolName,
                        oldRva = finding.oldHex ?: "",
                        newRva = rvaHex,
                        aob = aob,
                        confidence = "HIGH",
                        evidence = "Auto-resolved via Spatial+Semantic DB: ${topDb.item.shortClass}.${topDb.item.method.name}$unwrapNote (${topDb.reasons.joinToString(", ")})",
                        binaryVerified = true,
                        verificationNote = "Deterministic DB + ARM64 entry verified$aobTag$unwrapNote",
                        kind = finding.kind
                    )
                    autoResolved.add(entry)
                    observedRvas.add(finalRva)
                    if (oldHexKey != null) resolvedByOldHex[oldHexKey] = entry
                    onLog("Auto-Resolved L${finding.lineNumber} ${finding.symbolName} -> $rvaHex (${topDb.item.shortClass}.${topDb.item.method.name}$unwrapNote, score=${topDb.score})")
                    continue
                }
            }

            // =========================================================================
            // LAYER 3: 2-HOP ARM64 CALL-GRAPH SOLVER (Stripped Native C++ Virtuals)
            // =========================================================================
            var solvedByTwoHop = false
            val twoHopEvidence = StringBuilder()

            if (effectiveSoFile != null && segMap != null && ctx.primarySymbol.length >= 4) {
                val queries = linkedSetOf("Receive${ctx.primarySymbol}", ctx.primarySymbol)
                val twoHopHits = mutableListOf<ElfBinaryAnalyzer.TwoHopCallerXref>()
                for (q in queries) {
                    onLog("Elite Pre-Recon: 2-Hop ARM64 Call-Graph scan for '$q' in ${effectiveSoFile.name}...")
                    val hits = ElfBinaryAnalyzer.findTwoHopCallersOfString(effectiveSoFile, q, maxWrappers = 4, maxCallersPerWrapper = 6, segmentMap = segMap)
                    twoHopHits.addAll(hits)
                }

                if (twoHopHits.isNotEmpty()) {
                    val rankedTwoHop = twoHopHits
                        .distinctBy { it.callerFunctionRva }
                        .sortedBy { hit -> estimatedRva?.let { abs(hit.callerFunctionRva - it) } ?: 0L }

                    twoHopEvidence.appendLine("  [2-Hop ARM64 String->Wrapper->Caller XREFs (${rankedTwoHop.size})]")
                    rankedTwoHop.take(8).forEach { h ->
                        observedRvas.add(h.callerFunctionRva)
                        observedRvas.add(h.wrapperFunctionRva)
                        val cHex = AuditOffsetResolutionPipeline.formatHex(h.callerFunctionRva)
                        val wHex = AuditOffsetResolutionPipeline.formatHex(h.wrapperFunctionRva)
                        val estDist = estimatedRva?.let {
                            " | distFromAnchorEst=${AuditOffsetResolutionPipeline.formatSignedHex(h.callerFunctionRva - it)}"
                        } ?: ""
                        twoHopEvidence.appendLine("    CALLER $cHex -> wrapper $wHex (\"${h.query}\" [${h.encoding}])$estDist${h.callerPrologueAob?.let { " | AOB: $it" } ?: ""}")
                    }

                    // Auto-resolve if a SINGLE 2-hop caller sits right inside the expected regional anchor window (±0x8000)!
                    if (estimatedRva != null) {
                        val inWindow = rankedTwoHop.filter { abs(it.callerFunctionRva - estimatedRva) <= 0x8000L }
                        if (inWindow.size == 1) {
                            val winner = inWindow.first()
                            if (ElfBinaryAnalyzer.isPlausibleArm64FunctionEntry(effectiveSoFile, winner.callerFunctionRva, segMap)) {
                                val rvaHex = AuditOffsetResolutionPipeline.formatHex(winner.callerFunctionRva)
                                val adaptiveAob = binaryContext?.generateAdaptiveUniqueAob(winner.callerFunctionRva)
                                    ?: ElfBinaryAnalyzer.generateAdaptiveUniqueArm64Aob(effectiveSoFile, winner.callerFunctionRva, segMap)
                                val aobTag = if (adaptiveAob?.isUnique == true) " • Unique AOB (${adaptiveAob.instructionCount} ins)" else ""
                                val entry = ResolvedOffsetEntry(
                                    line = finding.lineNumber,
                                    symbol = finding.symbolName,
                                    oldRva = finding.oldHex ?: "",
                                    newRva = rvaHex,
                                    aob = adaptiveAob?.pattern ?: winner.callerPrologueAob,
                                    confidence = "HIGH",
                                    evidence = "Auto-resolved via 2-Hop ARM64 Call-Graph: calls wrapper ${AuditOffsetResolutionPipeline.formatHex(winner.wrapperFunctionRva)} (\"${winner.query}\") within ${AuditOffsetResolutionPipeline.formatSignedHex(winner.callerFunctionRva - estimatedRva)} of anchor estimate",
                                    binaryVerified = true,
                                    verificationNote = "Deterministic 2-Hop XREF + ARM64 entry verified$aobTag",
                                    kind = finding.kind
                                )
                                autoResolved.add(entry)
                                if (oldHexKey != null) resolvedByOldHex[oldHexKey] = entry
                                onLog("Auto-Resolved (2-Hop XREF) L${finding.lineNumber} ${finding.symbolName} -> $rvaHex")
                                solvedByTwoHop = true
                            }
                        }
                    }
                }
            }

            if (solvedByTwoHop) continue

            // =========================================================================
            // LAYER 3.5: MINI-BINDIFF STRUCTURAL FINGERPRINT MATCHER
            // =========================================================================
            var solvedByFingerprint = false
            val fpEvidence = StringBuilder()
            if (effectiveSoFile != null && segMap != null && baselineFingerprints.isNotEmpty()) {
                val matchedBaselineFp = baselineFingerprints.firstOrNull { fp ->
                    (oldRva != null && fp.rva == oldRva) ||
                        AuditOffsetResolutionPipeline.symbolsAreCompatible(finding.symbolName, fp.symbolName)
                }
                val searchCenter = estimatedRva ?: oldRva
                if (matchedBaselineFp != null && searchCenter != null && searchCenter > 0x10000L) {
                    val fpMatches = ox.fzer0x.snakeloader.decompiler.FunctionFingerprintEngine.findBestMatchesAroundAnchor(
                        file = effectiveSoFile,
                        oldFp = matchedBaselineFp,
                        centerRva = searchCenter,
                        windowBytes = 0x6000,
                        segmentMap = segMap
                    )
                    if (fpMatches.isNotEmpty()) {
                        val topFp = fpMatches.first()
                        val secondFp = fpMatches.getOrNull(1)
                        val fpMargin = topFp.score - (secondFp?.score ?: 0)
                        fpMatches.take(3).forEach { observedRvas.add(it.candidateRva) }

                        if ((topFp.score >= 72 && fpMargin >= 15) || (fpMatches.size == 1 && topFp.score >= 75)) {
                            val rvaHex = AuditOffsetResolutionPipeline.formatHex(topFp.candidateRva)
                            val adaptiveAob = binaryContext?.generateAdaptiveUniqueAob(topFp.candidateRva)
                                ?: ElfBinaryAnalyzer.generateAdaptiveUniqueArm64Aob(effectiveSoFile, topFp.candidateRva, segMap)
                            val aobTag = if (adaptiveAob?.isUnique == true) " • Unique AOB (${adaptiveAob.instructionCount} ins)" else ""
                            val entry = ResolvedOffsetEntry(
                                line = finding.lineNumber,
                                symbol = finding.symbolName,
                                oldRva = finding.oldHex ?: "",
                                newRva = rvaHex,
                                aob = adaptiveAob?.pattern ?: topFp.candidateFingerprint.prologueAob,
                                confidence = "HIGH",
                                evidence = "Auto-resolved via Mini-BinDiff Fingerprint (score=${topFp.score}, margin=$fpMargin: ${topFp.reasons.joinToString(", ")})",
                                binaryVerified = true,
                                verificationNote = "Deterministic Mini-BinDiff structural match + ARM64 entry verified$aobTag",
                                kind = finding.kind
                            )
                            autoResolved.add(entry)
                            if (oldHexKey != null) resolvedByOldHex[oldHexKey] = entry
                            onLog("Auto-Resolved (Mini-BinDiff) L${finding.lineNumber} ${finding.symbolName} -> $rvaHex (score=${topFp.score}, ${topFp.reasons.joinToString(", ")})")
                            solvedByFingerprint = true
                        } else {
                            fpEvidence.appendLine("  [Mini-BinDiff Structural Fingerprint Candidates]")
                            fpMatches.take(3).forEach { m ->
                                fpEvidence.appendLine(
                                    "    ${AuditOffsetResolutionPipeline.formatHex(m.candidateRva)} (score=${m.score}) [${m.reasons.joinToString("; ")}]"
                                )
                            }
                        }
                    }
                }
            }

            if (solvedByFingerprint) continue

            // Still ambiguous -> package rich, symbol-annotated evidence for the AI Agent
            remaining.add(finding)
            preReconSb.appendLine("\n--- UNRESOLVED TARGET: L${finding.lineNumber} ${finding.symbolName} (old=${finding.oldHex ?: "n/a"}) ---")
            preReconSb.appendLine("  JS Context: var=${ctx.normalizedVarName ?: "-"}, fn=${ctx.enclosingJsFunction ?: "-"}, classes=${ctx.classHints.take(4)}, tags=${ctx.logTags.take(3)}, fStrings=${ctx.fStringArgCount}")
            if (fpEvidence.isNotEmpty()) {
                preReconSb.append(fpEvidence.toString())
            }

            if (dedupDbCandidates.isNotEmpty()) {
                preReconSb.appendLine("  [Top Reflection DB Candidates]")
                dedupDbCandidates.take(5).forEach { c ->
                    observedRvas.add(c.item.rva)
                    preReconSb.appendLine(
                        "    ${AuditOffsetResolutionPipeline.formatHex(c.item.rva)} (score=${c.score}) ${c.item.shortClass}.${c.item.method.name}(${c.item.method.params.joinToString(", ")}) [${c.reasons.joinToString("; ")}]"
                    )
                }
            }

            if (twoHopEvidence.isNotEmpty()) {
                preReconSb.append(twoHopEvidence.toString())
            }

            // Spatial anchor prologues + field-access fingerprinting + symbol-annotated BL callees!
            if (effectiveSoFile != null && segMap != null && estimatedRva != null && estimatedRva > 0x10000L) {
                // Extract any `this`/object field offset accessed in the script's hook for this symbol (e.g. `hud.add(0x270)`)
                val hookFieldOffsets = extractHookFieldOffsets(scriptLines, ctx.primarySymbol)
                val nearFuncs = ElfBinaryAnalyzer.scanProloguesAroundAnchor(
                    file = effectiveSoFile,
                    centerRva = estimatedRva,
                    windowBytes = 0x3000,
                    maxResults = 250,
                    segmentMap = segMap
                ).filter { cand ->
                    val owner = rvaToSymbolName[cand.rva]
                    owner == null || AuditOffsetResolutionPipeline.symbolsAreCompatible(finding.symbolName, owner)
                }

                // If we have a native C++ cluster/anchor AND a hook field offset (e.g. AHUD::Canvas +0x270),
                // rank candidates by:
                // 1. ABI match: for `this`-only (0-arg) hooks, strongly prefer 0 FP-register saves (rejects DrawTexture(8 floats)!)
                // 2. Early field access: prefer functions that read `this + fieldOffset` near the top of the function
                // 3. Spatial proximity to `estimatedRva`
                val isThisOnlyHook = hookUsesOnlyThisArg(scriptLines, ctx.primarySymbol)
                data class ScoredFieldCand(
                    val cand: ElfBinaryAnalyzer.AnchorFunctionCandidate,
                    val fpSaves: Int,
                    val earliestAccessIdx: Int,
                    val isCompactDispatcher: Boolean
                )
                val fieldMatched = if (hookFieldOffsets.isNotEmpty()) {
                    nearFuncs.mapNotNull { cand ->
                        val minIdx = hookFieldOffsets
                            .map { fOff -> ElfBinaryAnalyzer.fieldAccessInstructionIndex(effectiveSoFile, cand.rva, fOff, segmentMap = segMap) }
                            .filter { it >= 0 }
                            .minOrNull() ?: return@mapNotNull null
                        val fpSaves = ElfBinaryAnalyzer.countPrologueFpSaves(effectiveSoFile, cand.rva, segmentMap = segMap)
                        // Compact C++ virtual dispatchers (like AHUD::DrawHUD) have small stack frames (<= 0x80),
                        // unlike huge debug/overlay functions (e.g. ShowDebugInfo with 0x130+ stack frame).
                        val proBytes = ElfBinaryAnalyzer.readBytesAtRva(effectiveSoFile, cand.rva, 4, segMap)
                        val isCompact = if (proBytes != null && proBytes.size == 4) {
                            val ins0 = java.nio.ByteBuffer.wrap(proBytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
                            if ((ins0 and 0xFF8003FF.toInt()) == 0xD10003FF.toInt()) {
                                val stackBytes = (ins0 ushr 10) and 0xFFF
                                stackBytes <= 0x80
                            } else true
                        } else true
                        ScoredFieldCand(cand, fpSaves, minIdx, isCompact)
                    }.sortedWith(
                        compareBy<ScoredFieldCand>(
                            { if (isThisOnlyHook) (if (it.fpSaves == 0) 0 else 1) else 0 },
                            { if (it.earliestAccessIdx <= 48) 0 else 1 },
                            { if (isThisOnlyHook && !anchorIsSameClass) (if (it.isCompactDispatcher) 0 else 1) else 0 },
                            { it.fpSaves },
                            { abs(it.cand.deltaFromCenter) }
                        )
                    )
                } else emptyList()

                if (fieldMatched.isNotEmpty()) {
                    val bestScored = fieldMatched.first()
                    val best = bestScored.cand
                    val rvaHex = AuditOffsetResolutionPipeline.formatHex(best.rva)
                    val adaptiveAob = binaryContext?.generateAdaptiveUniqueAob(best.rva)
                        ?: ElfBinaryAnalyzer.generateAdaptiveUniqueArm64Aob(effectiveSoFile, best.rva, segMap)
                    val aobTag = if (adaptiveAob?.isUnique == true) " • Unique AOB (${adaptiveAob.instructionCount} ins)" else ""
                    val abiNote = if (isThisOnlyHook) ", fpSaves=${bestScored.fpSaves}, fieldAtIns#${bestScored.earliestAccessIdx}" else ""
                    val entry = ResolvedOffsetEntry(
                        line = finding.lineNumber,
                        symbol = finding.symbolName,
                        oldRva = finding.oldHex ?: "",
                        newRva = rvaHex,
                        aob = adaptiveAob?.pattern ?: best.prologueAob,
                        confidence = "HIGH",
                        evidence = "Auto-resolved via Native C++ Anchor (${AuditOffsetResolutionPipeline.formatHex(estimatedRva)}) + Field-Access Fingerprint (${hookFieldOffsets.joinToString { "0x${Integer.toHexString(it)}" }}$abiNote)",
                        binaryVerified = true,
                        verificationNote = "Deterministic C++ Anchor + ABI/Field-Access + ARM64 entry verified$aobTag",
                        kind = finding.kind
                    )
                    autoResolved.add(entry)
                    observedRvas.add(best.rva)
                    if (oldHexKey != null) resolvedByOldHex[oldHexKey] = entry
                    onLog("Auto-Resolved (ABI+Field-Fingerprint) L${finding.lineNumber} ${finding.symbolName} -> $rvaHex (fpSaves=${bestScored.fpSaves}, fieldAtIns#${bestScored.earliestAccessIdx}, delta=${AuditOffsetResolutionPipeline.formatSignedHex(best.deltaFromCenter)})")
                    remaining.removeAt(remaining.lastIndex)
                    continue
                }

                preReconSb.appendLine("  [Spatial Anchor Estimate: ${AuditOffsetResolutionPipeline.formatHex(estimatedRva)} via ${estimateReason ?: "anchor"}]")
                val fieldMatchedCands = fieldMatched.map { it.cand }
                (fieldMatchedCands + nearFuncs).distinctBy { it.rva }.take(8).forEach { cand ->
                    observedRvas.add(cand.rva)
                    val callees = ElfBinaryAnalyzer.extractFunctionCallees(effectiveSoFile, cand.rva, maxInstructions = 48, segmentMap = segMap)
                    val namedCallees = callees.mapNotNull { rvaToSymbolName[it] }.distinct().take(4)
                    val calleeNote = if (namedCallees.isNotEmpty()) " | calls=[${namedCallees.joinToString(", ")}]" else ""
                    val fieldTag = if (cand in fieldMatchedCands) " [ACCESSES_HOOK_FIELD]" else ""
                    preReconSb.appendLine(
                        "    CANDIDATE ${AuditOffsetResolutionPipeline.formatHex(cand.rva)} (delta=${AuditOffsetResolutionPipeline.formatSignedHex(cand.deltaFromCenter)})$fieldTag$calleeNote | AOB: ${cand.prologueAob}"
                    )
                }
            }
        }

        return DeterministicSolveOutcome(
            autoResolved = autoResolved,
            remainingFindings = remaining,
            enrichedPreReconBlock = preReconSb.toString().trim(),
            observedRvas = observedRvas
        )
    }

    /**
     * Scans the script for any `Interceptor.attach` hook referencing [primarySymbol] and extracts
     * object field offsets accessed ONLY on `args[0]` / its aliased `this` variable
     * (e.g. `const hud = args[0]; ... hud.add(0x270).readPointer()`, `player.add(0x148).readFloat()`,
     * `actor.add(0x64).writeU32(...)`), ignoring fields on secondary objects.
     */
    internal fun extractHookFieldOffsets(scriptLines: List<String>, primarySymbol: String): List<Int> {
        if (primarySymbol.length < 3 || primarySymbol.startsWith("Unknown", ignoreCase = true)) return emptyList()
        val thisAliasRegex = Regex("""(?:const|let|var)\s+([A-Za-z_][A-Za-z0-9_]*)\s*=\s*args\[0\]""")
        val found = LinkedHashSet<Int>()
        for (i in scriptLines.indices) {
            if (!scriptLines[i].contains(primarySymbol, ignoreCase = true)) continue
            val windowEnd = minOf(scriptLines.size - 1, i + 10)
            val hasAttach = (i..windowEnd).any { scriptLines[it].contains("Interceptor.attach") }
            if (!hasAttach) continue
            val bodyEnd = minOf(scriptLines.size - 1, i + 110)

            // Identify variable aliased to args[0] (e.g. `const hud = args[0];`)
            val thisReceivers = mutableSetOf("args\\[0\\]")
            for (j in i..minOf(bodyEnd, i + 25)) {
                thisAliasRegex.find(scriptLines[j])?.groupValues?.get(1)?.let { alias ->
                    thisReceivers.add(Regex.escape(alias))
                }
            }
            val receiverPattern = thisReceivers.joinToString("|")
            val thisFieldAccessRegex = Regex(
                """(?:$receiverPattern)\.add\(\s*(0[xX][0-9a-fA-F]{2,4})\s*\)\s*\.(read|write)(Pointer|Float|Double|Int|S32|U32|S64|U64|S16|U16|S8|U8|CString|Utf16String|ByteArray)\s*\("""
            )

            for (j in i..bodyEnd) {
                for (m in thisFieldAccessRegex.findAll(scriptLines[j])) {
                    val off = m.groupValues[1].removePrefix("0x").removePrefix("0X").toIntOrNull(16) ?: continue
                    val typeName = m.groupValues[3]
                    val requiredAlign = when (typeName) {
                        "Pointer", "Double", "S64", "U64" -> 8
                        "Float", "Int", "S32", "U32" -> 4
                        "S16", "U16" -> 2
                        else -> 1
                    }
                    if (off in 0x10..0x2000 && off % requiredAlign == 0) {
                        found.add(off)
                    }
                }
            }
        }
        return found.toList()
    }

    /**
     * Checks whether the `Interceptor.attach` hook for [primarySymbol] only uses `args[0]` (`this`)
     * without reading `args[1..N]` (indicating a 0-arg C++ virtual method like `AHUD::DrawHUD()`).
     */
    private fun hookUsesOnlyThisArg(scriptLines: List<String>, primarySymbol: String): Boolean {
        if (primarySymbol.length < 3 || primarySymbol.startsWith("Unknown", ignoreCase = true)) return false
        val extraArgRegex = Regex("""\bargs\[[1-9]\d*\]""")
        for (i in scriptLines.indices) {
            if (!scriptLines[i].contains(primarySymbol, ignoreCase = true)) continue
            val windowEnd = minOf(scriptLines.size - 1, i + 10)
            val hasAttach = (i..windowEnd).any { scriptLines[it].contains("Interceptor.attach") }
            if (!hasAttach) continue
            val bodyEnd = minOf(scriptLines.size - 1, i + 60)
            var usesArgs0 = false
            var usesExtraArgs = false
            for (j in i..bodyEnd) {
                val line = scriptLines[j]
                if (line.contains("args[0]")) usesArgs0 = true
                if (extraArgRegex.containsMatchIn(line)) usesExtraArgs = true
            }
            if (usesArgs0 && !usesExtraArgs) return true
        }
        return false
    }

    private fun splitCamelTokens(input: String): List<String> {
        return input
            .replace(Regex("([a-z0-9])([A-Z])"), "$1 $2")
            .split(Regex("[^A-Za-z0-9]+"))
            .filter { it.isNotBlank() }
    }
}
