package ox.fzer0x.snakeloader.data

import ox.fzer0x.snakeloader.ui.viewmodels.Il2CppClassData
import ox.fzer0x.snakeloader.ui.viewmodels.Il2CppFieldData
import ox.fzer0x.snakeloader.ui.viewmodels.Il2CppMethodData
import java.util.Locale

data class Il2CppSnapshotMeta(
    val id: Long,
    val packageName: String,
    val label: String,
    val appVersion: String,
    val engineType: String,
    val classCount: Int,
    val createdAt: Long
)

enum class DiffChangeKind {
    ADDED,
    REMOVED,
    MODIFIED
}

enum class DiffEntryFilter(val label: String) {
    ALL("All"),
    SHIFTED_ONLY("Shifted"),
    MODIFIED("Modified"),
    ADDED("Added"),
    REMOVED("Removed")
}

data class MethodOffsetChange(
    val className: String,
    val methodName: String,
    val signature: String,
    val oldOffsetHex: String,
    val newOffsetHex: String,
    val deltaBytes: Long,
    val signatureChanged: Boolean = false
) {
    fun formatDelta(): String = if (deltaBytes >= 0) "+0x${java.lang.Long.toHexString(deltaBytes)}"
    else "-0x${java.lang.Long.toHexString(-deltaBytes)}"
}

data class FieldOffsetChange(
    val className: String,
    val fieldName: String,
    val fieldType: String,
    val oldOffsetHex: String,
    val newOffsetHex: String,
    val deltaBytes: Long,
    val oldFieldType: String? = null
) {
    fun formatDelta(): String = if (deltaBytes >= 0) "+0x${java.lang.Long.toHexString(deltaBytes)}"
    else "-0x${java.lang.Long.toHexString(-deltaBytes)}"
}

data class ClassDiffEntry(
    val fullName: String,
    val assembly: String,
    val changeKind: DiffChangeKind,
    val oldSize: Int = 0,
    val newSize: Int = 0,
    val addedMethods: List<Il2CppMethodData> = emptyList(),
    val removedMethods: List<Il2CppMethodData> = emptyList(),
    val shiftedMethods: List<MethodOffsetChange> = emptyList(),
    val addedFields: List<Il2CppFieldData> = emptyList(),
    val removedFields: List<Il2CppFieldData> = emptyList(),
    val shiftedFields: List<FieldOffsetChange> = emptyList()
)

data class Il2CppDiffReport(
    val baselineLabel: String,
    val targetLabel: String,
    val totalBaselineClasses: Int,
    val totalTargetClasses: Int,
    val addedClassesCount: Int,
    val removedClassesCount: Int,
    val modifiedClassesCount: Int,
    val shiftedMethodsCount: Int,
    val shiftedFieldsCount: Int,
    val entries: List<ClassDiffEntry>,
    val totalMatchingEntries: Int = entries.size
) {
    fun formatMarkdownSummary(maxEntries: Int = 60): String = buildString {
        appendLine("# ReShift Snapshot Diff: $baselineLabel -> $targetLabel")
        appendLine("- Baseline Classes: $totalBaselineClasses | Target Classes: $totalTargetClasses")
        appendLine("- Added: $addedClassesCount | Removed: $removedClassesCount | Modified: $modifiedClassesCount")
        appendLine("- Shifted Methods: $shiftedMethodsCount | Shifted Fields: $shiftedFieldsCount")
        appendLine()
        entries.take(maxEntries).forEach { e ->
            appendLine("## [${e.changeKind}] ${e.fullName} (${e.assembly})")
            if (e.oldSize != e.newSize && e.changeKind == DiffChangeKind.MODIFIED) {
                appendLine("  Size: 0x${Integer.toHexString(e.oldSize)} -> 0x${Integer.toHexString(e.newSize)}")
            }
            e.shiftedMethods.take(15).forEach { m ->
                val sigNote = if (m.signatureChanged) " [sig changed]" else ""
                appendLine("  METHOD ${m.methodName}${m.signature}: ${m.oldOffsetHex} -> ${m.newOffsetHex} (${m.formatDelta()})$sigNote")
            }
            e.shiftedFields.take(15).forEach { f ->
                val typeNote = if (f.oldFieldType != null && f.oldFieldType != f.fieldType) " [type: ${f.oldFieldType} -> ${f.fieldType}]" else ""
                appendLine("  FIELD ${f.fieldType} ${f.fieldName}: ${f.oldOffsetHex} -> ${f.newOffsetHex} (${f.formatDelta()})$typeNote")
            }
            e.addedMethods.take(8).forEach { m ->
                appendLine("  + METHOD ${m.returnType} ${m.name} @ ${m.offset}")
            }
            e.removedMethods.take(8).forEach { m ->
                appendLine("  - METHOD ${m.returnType} ${m.name} @ ${m.offset}")
            }
        }
    }.trim()
}

// ============================================================================
// MODULE SCRIPT AUDIT & AUTO-REBASE MODELS
// ============================================================================

data class ElfSymbolCandidate(
    val mangledName: String,
    val demangledName: String,
    val rva: Long
)

enum class ScriptAuditSeverity {
    BROKEN,
    SHIFTED,
    VERIFIED,
    INFO
}

enum class ScriptAuditVerdict(val label: String) {
    COMPATIBLE("Compatible"),
    NEEDS_REBASE("Needs Rebase"),
    BROKEN("Broken / Missing Symbols")
}

data class ScriptAuditFinding(
    val severity: ScriptAuditSeverity,
    val kind: String,
    val lineNumber: Int,
    val codeSnippet: String,
    val symbolName: String,
    val oldHex: String? = null,
    val newHex: String? = null,
    val deltaFormatted: String? = null,
    val canAutoRebase: Boolean = false,
    val detail: String
)

data class ScriptAuditReport(
    val scriptId: String,
    val scriptName: String,
    val baselineLabel: String,
    val targetLabel: String,
    val verdict: ScriptAuditVerdict,
    val brokenCount: Int,
    val shiftedCount: Int,
    val verifiedCount: Int,
    val autoRebaseableCount: Int,
    val findings: List<ScriptAuditFinding>,
    val rebasedScriptContent: String? = null,
    val elfScanSummary: String? = null,
    val aobStampedCount: Int = 0
) {
    fun formatMarkdownReport(): String = buildString {
        appendLine("# ReShift Script Audit: $scriptName")
        appendLine("- Diff: $baselineLabel -> $targetLabel")
        appendLine("- Verdict: ${verdict.label}")
        appendLine("- Broken: $brokenCount | Shifted: $shiftedCount (Auto-Rebaseable: $autoRebaseableCount) | Verified: $verifiedCount")
        appendLine()
        findings.forEach { f ->
            val offsetPart = if (f.oldHex != null && f.newHex != null) {
                " (${f.oldHex} -> ${f.newHex}${f.deltaFormatted?.let { " $it" } ?: ""})"
            } else if (f.oldHex != null) {
                " (${f.oldHex})"
            } else ""
            appendLine("- [${f.severity}] L${f.lineNumber} [${f.kind}] ${f.symbolName}$offsetPart — ${f.detail}")
        }
    }.trim()
}

/**
 * Pure-Kotlin diff & script audit engine comparing two IL2CPP or UE4/UE5 metadata snapshots.
 * Tracks added/removed classes, struct size changes, method RVA shifts, field offset/type shifts,
 * and audits/auto-rebases Frida module scripts against snapshot updates.
 */
object Il2CppSnapshotDiffEngine {

    private val HEX_LITERAL_REGEX = Regex("\\b0[xX][0-9a-fA-F]{2,10}\\b")
    private val QUOTED_IDENT_REGEX = Regex("[\"']([A-Za-z_][A-Za-z0-9_.:<>]{2,120})[\"']")

    fun computeDiff(
        baselineClasses: List<Il2CppClassData>,
        targetClasses: List<Il2CppClassData>,
        baselineLabel: String,
        targetLabel: String,
        searchFilter: String = "",
        kindFilter: DiffEntryFilter = DiffEntryFilter.ALL,
        maxEntries: Int = 500
    ): Il2CppDiffReport {
        val baseMap = LinkedHashMap<String, Il2CppClassData>(baselineClasses.size)
        for (c in baselineClasses) {
            val key = effectiveClassKey(c)
            if (key.isNotBlank()) baseMap[key] = c
        }

        val targetMap = LinkedHashMap<String, Il2CppClassData>(targetClasses.size)
        for (c in targetClasses) {
            val key = effectiveClassKey(c)
            if (key.isNotBlank()) targetMap[key] = c
        }

        val query = searchFilter.trim().lowercase(Locale.US)
        val hexQuery = query.removePrefix("0x")
        val entries = mutableListOf<ClassDiffEntry>()
        var addedCount = 0
        var removedCount = 0
        var modifiedCount = 0
        var shiftedMethodsTotal = 0
        var shiftedFieldsTotal = 0

        // 1. Added & Modified classes
        for ((fullName, targetClass) in targetMap) {
            val baseClass = baseMap[fullName]
            if (baseClass == null) {
                addedCount++
                val entry = ClassDiffEntry(
                    fullName = fullName,
                    assembly = targetClass.assembly,
                    changeKind = DiffChangeKind.ADDED,
                    newSize = targetClass.size,
                    addedMethods = targetClass.methods,
                    addedFields = targetClass.fields
                )
                if (matchesKind(entry, kindFilter) && matchesEntryFilter(entry, query, hexQuery)) {
                    entries.add(entry)
                }
                continue
            }

            val diff = diffClass(fullName, baseClass, targetClass)
            if (diff != null) {
                modifiedCount++
                shiftedMethodsTotal += diff.shiftedMethods.size
                shiftedFieldsTotal += diff.shiftedFields.size
                if (matchesKind(diff, kindFilter) && matchesEntryFilter(diff, query, hexQuery)) {
                    entries.add(diff)
                }
            }
        }

        // 2. Removed classes
        for ((fullName, baseClass) in baseMap) {
            if (!targetMap.containsKey(fullName)) {
                removedCount++
                val entry = ClassDiffEntry(
                    fullName = fullName,
                    assembly = baseClass.assembly,
                    changeKind = DiffChangeKind.REMOVED,
                    oldSize = baseClass.size,
                    removedMethods = baseClass.methods,
                    removedFields = baseClass.fields
                )
                if (matchesKind(entry, kindFilter) && matchesEntryFilter(entry, query, hexQuery)) {
                    entries.add(entry)
                }
            }
        }

        val totalMatching = entries.size

        // Prioritize MODIFIED classes with shifted offsets first, then ADDED, then REMOVED
        val sortedEntries = entries.sortedWith(
            compareBy<ClassDiffEntry> {
                when (it.changeKind) {
                    DiffChangeKind.MODIFIED -> if (it.shiftedMethods.isNotEmpty() || it.shiftedFields.isNotEmpty()) 0 else 1
                    DiffChangeKind.ADDED -> 2
                    DiffChangeKind.REMOVED -> 3
                }
            }.thenByDescending { it.shiftedMethods.size + it.shiftedFields.size }
                .thenBy { it.fullName }
        ).take(maxEntries)

        return Il2CppDiffReport(
            baselineLabel = baselineLabel,
            targetLabel = targetLabel,
            totalBaselineClasses = baseMap.size,
            totalTargetClasses = targetMap.size,
            addedClassesCount = addedCount,
            removedClassesCount = removedCount,
            modifiedClassesCount = modifiedCount,
            shiftedMethodsCount = shiftedMethodsTotal,
            shiftedFieldsCount = shiftedFieldsTotal,
            entries = sortedEntries,
            totalMatchingEntries = totalMatching
        )
    }

    /**
     * Audits a Frida JavaScript module against a Baseline -> Target snapshot transition.
     * Detects broken/removed symbols, shifted hardcoded RVAs & field offsets, and verified symbols,
     * and produces an automatically rebased script preview for unambiguous offset shifts.
     */
    fun auditScriptAgainstSnapshots(
        scriptId: String,
        scriptName: String,
        scriptContent: String,
        baselineClasses: List<Il2CppClassData>,
        targetClasses: List<Il2CppClassData>,
        baselineLabel: String,
        targetLabel: String,
        elfSymbols: List<ElfSymbolCandidate> = emptyList(),
        elfScanSummary: String? = null,
        aobResolver: ((String) -> List<Long>)? = null,
        prologueAobGenerator: ((Long) -> String?)? = null,
        nativeThunkUnwrapper: ((Long) -> Long?)? = null
    ): ScriptAuditReport {
        val baseMap = LinkedHashMap<String, Il2CppClassData>(baselineClasses.size)
        val baseByShortName = HashMap<String, MutableList<Il2CppClassData>>()
        val baseRvaToMethods = HashMap<Long, MutableList<Pair<String, Il2CppMethodData>>>()

        for (c in baselineClasses) {
            val key = effectiveClassKey(c)
            if (key.isBlank()) continue
            baseMap[key] = c
            baseByShortName.getOrPut(c.name) { mutableListOf() }.add(c)
            for (m in c.methods) {
                val rva = normalizeOffset(m.offset, m.pointer)?.let { parseHex(it) } ?: continue
                if (rva > 0x1000L) {
                    baseRvaToMethods.getOrPut(rva) { mutableListOf() }.add(key to m)
                }
            }
        }

        val targetMap = LinkedHashMap<String, Il2CppClassData>(targetClasses.size)
        val targetByShortName = HashMap<String, MutableList<Il2CppClassData>>()
        for (c in targetClasses) {
            val key = effectiveClassKey(c)
            if (key.isBlank()) continue
            targetMap[key] = c
            targetByShortName.getOrPut(c.name) { mutableListOf() }.add(c)
        }

        // Index ELF symbols by short function name for stripped/native fallback matching
        val elfByShortName = HashMap<String, MutableList<ElfSymbolCandidate>>()
        for (sym in elfSymbols) {
            val shortName = sym.demangledName.substringBefore('(').substringAfterLast("::").trim()
            if (shortName.length >= 3) {
                elfByShortName.getOrPut(shortName.lowercase(Locale.US)) { mutableListOf() }.add(sym)
            }
        }

        // Pre-scan which classes are mentioned anywhere in the script (for scoped field-offset lookup)
        val mentionedClasses = LinkedHashSet<String>()
        for (match in QUOTED_IDENT_REGEX.findAll(scriptContent)) {
            val token = match.groupValues[1]
            if (baseMap.containsKey(token)) {
                mentionedClasses.add(token)
            } else {
                baseByShortName[token]?.forEach { mentionedClasses.add(effectiveClassKey(it)) }
            }
        }

        val findings = mutableListOf<ScriptAuditFinding>()
        val seenKeys = HashSet<String>()
        val lines = scriptContent.lines()
        val rebasedLines = lines.toMutableList()
        var rebaseReplacements = 0
        var aobStampedCount = 0
        val aobTagRegex = Regex("""@aob:\s*([0-9a-fA-F?\s]{11,260})""", RegexOption.IGNORE_CASE)
        val propOrVarRegex = Regex("""\b(?:(?:const|let|var)\s+)?([A-Za-z_][A-Za-z0-9_]{2,80})\s*[:=]\s*(?:[A-Za-z0-9_$.]+\.add\(\s*)?(0[xX][0-9a-fA-F]{4,10})""")
        val offsetContextHintRegex = Regex("(add|sub|ptr|rva|offset|addr|hook|attach|patch|il2cpp|ue4|lib|func|method)", RegexOption.IGNORE_CASE)
        val wordRegex = Regex("\\b[A-Za-z_][A-Za-z0-9_]{2,80}\\b")

        for ((idx, rawLine) in lines.withIndex()) {
            val lineNum = idx + 1
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("//") || trimmed.startsWith("*")) continue

            // Strip inline trailing comment for analysis
            val codePart = rawLine.substringBefore("//")
            val inlineComment = if (rawLine.contains("//")) rawLine.substringAfter("//").trim() else ""
            val prevPureComment = if (idx > 0 && lines[idx - 1].trim().startsWith("//")) {
                lines[idx - 1].trim().removePrefix("//").trim()
            } else ""
            var updatedLine = rawLine

            // 1. Audit Hardcoded Hex Offsets (AOB Tags, Baseline Method RVAs, Scoped Field Offsets, ELF Fallback)
            val hexMatches = HEX_LITERAL_REGEX.findAll(codePart).toList()
            for (m in hexMatches) {
                val literal = m.value
                val parsed = parseHex(literal)
                if (parsed <= 0L) continue

                val isMethodRvaScale = parsed > 0x8000L && !isLikelyNonRvaConstant(parsed, codePart)

                // Priority 0: Explicit // @aob: <pattern> tag (works on stripped C++ virtuals even in Baseline mode!)
                val explicitAobPattern = aobTagRegex.find(inlineComment)?.groupValues?.get(1)?.trim()
                    ?: aobTagRegex.find(prevPureComment)?.groupValues?.get(1)?.trim()
                if (isMethodRvaScale && explicitAobPattern != null && (aobResolver != null || prologueAobGenerator != null)) {
                    val labelName = propOrVarRegex.find(codePart)?.groupValues?.get(1)
                        ?: wordRegex.find(inlineComment)?.value
                        ?: "AOB Target ($literal)"
                    val directMatch = prologueAobGenerator?.invoke(parsed)?.equals(explicitAobPattern, ignoreCase = true) == true
                    if (directMatch) {
                        val dedup = "BASE_AOB_OK:$lineNum:$literal"
                        if (seenKeys.add(dedup)) {
                            findings.add(
                                ScriptAuditFinding(
                                    severity = ScriptAuditSeverity.VERIFIED,
                                    kind = "AOB Signature",
                                    lineNumber = lineNum,
                                    codeSnippet = trimmed.take(120),
                                    symbolName = labelName,
                                    oldHex = literal,
                                    newHex = literal,
                                    detail = "Verified at $literal via exact @aob prologue match."
                                )
                            )
                        }
                        continue
                    }
                    val aobHits = aobResolver?.invoke(explicitAobPattern) ?: emptyList()
                    if (aobHits.size == 1) {
                        val newRva = aobHits.first()
                        val dedup = if (newRva == parsed) "BASE_AOB_OK:$lineNum:$literal" else "BASE_AOB_SHIFT:$lineNum:$literal"
                        if (seenKeys.add(dedup)) {
                            if (newRva == parsed) {
                                findings.add(
                                    ScriptAuditFinding(
                                        severity = ScriptAuditSeverity.VERIFIED,
                                        kind = "AOB Signature",
                                        lineNumber = lineNum,
                                        codeSnippet = trimmed.take(120),
                                        symbolName = labelName,
                                        oldHex = literal,
                                        newHex = literal,
                                        detail = "Verified at $literal via unique @aob binary scan."
                                    )
                                )
                            } else {
                                val deltaStr = formatDelta(newRva - parsed)
                                val newHexFormatted = formatHexLike(newRva, literal)
                                findings.add(
                                    ScriptAuditFinding(
                                        severity = ScriptAuditSeverity.SHIFTED,
                                        kind = "AOB Signature",
                                        lineNumber = lineNum,
                                        codeSnippet = trimmed.take(120),
                                        symbolName = labelName,
                                        oldHex = literal,
                                        newHex = newHexFormatted,
                                        deltaFormatted = deltaStr,
                                        canAutoRebase = true,
                                        detail = "Relocated via unique @aob signature ($deltaStr) — ready for 1-click Auto-Rebase."
                                    )
                                )
                                updatedLine = replaceHexToken(updatedLine, literal, newHexFormatted)
                                rebaseReplacements++
                            }
                        }
                        continue
                    }
                }

                // 1a. Check against Baseline Method RVAs
                val baseMethodHits = baseRvaToMethods[parsed]
                if (!baseMethodHits.isNullOrEmpty()) {
                    val resolvedTargets = baseMethodHits.map { (clsKey, bm) ->
                        val tCls = targetMap[clsKey]
                        val tm = tCls?.let { findMatchingMethod(bm, it) }
                        Triple(clsKey, bm, tm)
                    }

                    val surviving = resolvedTargets.filter { it.third != null }
                    if (surviving.isEmpty()) {
                        val (clsKey, bm) = baseMethodHits.first()
                        val dedup = "BROKEN_RVA:$lineNum:$literal"
                        if (seenKeys.add(dedup)) {
                            findings.add(
                                ScriptAuditFinding(
                                    severity = ScriptAuditSeverity.BROKEN,
                                    kind = "Method RVA",
                                    lineNumber = lineNum,
                                    codeSnippet = trimmed.take(120),
                                    symbolName = "$clsKey.${bm.name}",
                                    oldHex = formatHex(parsed),
                                    detail = "Method or class at ${formatHex(parsed)} no longer exists in target snapshot."
                                )
                            )
                        }
                    } else {
                        val targetOffsets = surviving.mapNotNull { (_, _, tm) ->
                            val raw = normalizeOffset(tm?.offset, tm?.pointer)?.let { parseHex(it) } ?: return@mapNotNull null
                            nativeThunkUnwrapper?.invoke(raw) ?: raw
                        }.distinct()

                        val (clsKey, bm, _) = surviving.first()
                        if (targetOffsets.size == 1 && targetOffsets.first() == parsed) {
                            val dedup = "OK_RVA:$lineNum:$literal"
                            if (seenKeys.add(dedup)) {
                                findings.add(
                                    ScriptAuditFinding(
                                        severity = ScriptAuditSeverity.VERIFIED,
                                        kind = "Method RVA",
                                        lineNumber = lineNum,
                                        codeSnippet = trimmed.take(120),
                                        symbolName = "$clsKey.${bm.name}",
                                        oldHex = formatHex(parsed),
                                        newHex = formatHex(parsed),
                                        detail = "RVA unchanged in target snapshot."
                                    )
                                )
                            }
                        } else if (targetOffsets.isNotEmpty()) {
                            val newRva = targetOffsets.first()
                            val delta = newRva - parsed
                            val deltaStr = formatDelta(delta)
                            val unambiguous = targetOffsets.size == 1
                            val newHexFormatted = formatHexLike(newRva, literal)
                            val dedup = "SHIFT_RVA:$lineNum:$literal"
                            if (seenKeys.add(dedup)) {
                                findings.add(
                                    ScriptAuditFinding(
                                        severity = ScriptAuditSeverity.SHIFTED,
                                        kind = "Method RVA",
                                        lineNumber = lineNum,
                                        codeSnippet = trimmed.take(120),
                                        symbolName = "$clsKey.${bm.name}",
                                        oldHex = literal,
                                        newHex = newHexFormatted,
                                        deltaFormatted = deltaStr,
                                        canAutoRebase = unambiguous,
                                        detail = if (unambiguous) {
                                            "Method RVA shifted by $deltaStr — ready for 1-click Auto-Rebase."
                                        } else {
                                            "Multiple methods shared $literal; review manually before rebasing."
                                        }
                                    )
                                )
                                if (unambiguous) {
                                    updatedLine = replaceHexToken(updatedLine, literal, newHexFormatted)
                                    rebaseReplacements++
                                }
                            }
                        }
                    }
                    continue
                }

                // 1b. Check against Field Offsets of classes mentioned in this script
                if (parsed in 0x8L..0x8000L && mentionedClasses.isNotEmpty()) {
                    val matchedFields = mutableListOf<Pair<String, Il2CppFieldData>>()
                    for (clsKey in mentionedClasses) {
                        val bCls = baseMap[clsKey] ?: continue
                        for (f in bCls.fields) {
                            val fOff = normalizeOffset(f.offset, null)?.let { parseHex(it) }
                            if (fOff == parsed) {
                                matchedFields.add(clsKey to f)
                            }
                        }
                    }
                    if (matchedFields.size == 1) {
                        val (clsKey, bf) = matchedFields.first()
                        val tCls = targetMap[clsKey]
                        val tf = tCls?.let { findMatchingField(bf, it) }
                        if (tf == null) {
                            val dedup = "BROKEN_FLD:$lineNum:$literal"
                            if (seenKeys.add(dedup)) {
                                findings.add(
                                    ScriptAuditFinding(
                                        severity = ScriptAuditSeverity.BROKEN,
                                        kind = "Field Offset",
                                        lineNumber = lineNum,
                                        codeSnippet = trimmed.take(120),
                                        symbolName = "$clsKey.${bf.name}",
                                        oldHex = literal,
                                        detail = "Field '${bf.name}' at $literal was removed in target snapshot."
                                    )
                                )
                            }
                        } else {
                            val newOff = normalizeOffset(tf.offset, null)?.let { parseHex(it) }
                            if (newOff != null && newOff != parsed) {
                                val deltaStr = formatDelta(newOff - parsed)
                                val newHexFormatted = formatHexLike(newOff, literal)
                                val dedup = "SHIFT_FLD:$lineNum:$literal"
                                if (seenKeys.add(dedup)) {
                                    findings.add(
                                        ScriptAuditFinding(
                                            severity = ScriptAuditSeverity.SHIFTED,
                                            kind = "Field Offset",
                                            lineNumber = lineNum,
                                            codeSnippet = trimmed.take(120),
                                            symbolName = "$clsKey.${bf.name}",
                                            oldHex = literal,
                                            newHex = newHexFormatted,
                                            deltaFormatted = deltaStr,
                                            canAutoRebase = true,
                                            detail = "Field offset shifted by $deltaStr — ready for 1-click Auto-Rebase."
                                        )
                                    )
                                    updatedLine = replaceHexToken(updatedLine, literal, newHexFormatted)
                                    rebaseReplacements++
                                }
                            } else if (newOff == parsed) {
                                val dedup = "OK_FLD:$lineNum:$literal"
                                if (seenKeys.add(dedup)) {
                                    findings.add(
                                        ScriptAuditFinding(
                                            severity = ScriptAuditSeverity.VERIFIED,
                                            kind = "Field Offset",
                                            lineNumber = lineNum,
                                            codeSnippet = trimmed.take(120),
                                            symbolName = "$clsKey.${bf.name}",
                                            oldHex = literal,
                                            newHex = literal,
                                            detail = "Field offset unchanged."
                                        )
                                    )
                                }
                            }
                        }
                    }
                    continue
                }

                // 1c. Fallback for native/stripped Method RVAs not in Baseline Reflection Dump (ELF Exports or BROKEN for AI Agent)
                if (isMethodRvaScale && (elfByShortName.isNotEmpty() || offsetContextHintRegex.containsMatchIn(rawLine))) {
                    val candidateNames = buildList {
                        if (inlineComment.isNotEmpty()) {
                            wordRegex.findAll(inlineComment).forEach { add(it.value) }
                        }
                        propOrVarRegex.find(codePart)?.groupValues?.get(1)?.let { add(it) }
                        if (prevPureComment.isNotEmpty()) {
                            wordRegex.findAll(prevPureComment).forEach { add(it.value) }
                        }
                    }.distinct()
                    val elfHit = candidateNames.firstNotNullOfOrNull { elfByShortName[it.lowercase(Locale.US)]?.firstOrNull() }
                    val candidateName = candidateNames.firstOrNull()
                    if (elfHit != null) {
                        val newRva = elfHit.rva
                        if (newRva == parsed) {
                            val dedup = "BASE_ELF_OK:$lineNum:$literal"
                            if (seenKeys.add(dedup)) {
                                findings.add(
                                    ScriptAuditFinding(
                                        severity = ScriptAuditSeverity.VERIFIED,
                                        kind = "ELF Export",
                                        lineNumber = lineNum,
                                        codeSnippet = trimmed.take(120),
                                        symbolName = elfHit.demangledName,
                                        oldHex = literal,
                                        newHex = literal,
                                        detail = "Verified via native ELF export."
                                    )
                                )
                            }
                        } else {
                            val deltaStr = formatDelta(newRva - parsed)
                            val newHexFormatted = formatHexLike(newRva, literal)
                            val dedup = "BASE_ELF_SHIFT:$lineNum:$literal"
                            if (seenKeys.add(dedup)) {
                                findings.add(
                                    ScriptAuditFinding(
                                        severity = ScriptAuditSeverity.SHIFTED,
                                        kind = "ELF Export",
                                        lineNumber = lineNum,
                                        codeSnippet = trimmed.take(120),
                                        symbolName = elfHit.demangledName,
                                        oldHex = literal,
                                        newHex = newHexFormatted,
                                        deltaFormatted = deltaStr,
                                        canAutoRebase = true,
                                        detail = "Native ELF export shifted by $deltaStr — ready for 1-click Auto-Rebase."
                                    )
                                )
                                updatedLine = replaceHexToken(updatedLine, literal, newHexFormatted)
                                rebaseReplacements++
                            }
                        }
                        if (prologueAobGenerator != null && !updatedLine.contains("@aob:", ignoreCase = true)) {
                            prologueAobGenerator.invoke(newRva)?.let { aob ->
                                updatedLine = "$updatedLine // @aob: $aob"
                                aobStampedCount++
                            }
                        }
                    } else if (offsetContextHintRegex.containsMatchIn(rawLine) && (aobResolver != null || elfSymbols.isNotEmpty())) {
                        val dedup = "BASE_BROKEN_NATIVE:$lineNum:$literal"
                        if (seenKeys.add(dedup)) {
                            findings.add(
                                ScriptAuditFinding(
                                    severity = ScriptAuditSeverity.BROKEN,
                                    kind = "Method RVA",
                                    lineNumber = lineNum,
                                    codeSnippet = trimmed.take(120),
                                    symbolName = candidateName ?: "Unknown RVA ($literal)",
                                    oldHex = literal,
                                    detail = "Not in baseline reflection dump or ELF exports (stripped C++ function — use AI Agent or @aob tag)."
                                )
                            )
                        }
                    }
                }
            }

            if (updatedLine != rawLine) {
                rebasedLines[idx] = updatedLine
            }

            // 2. Audit Quoted Class / Method Symbol Names
            for (qm in QUOTED_IDENT_REGEX.findAll(codePart)) {
                val ident = qm.groupValues[1]
                // Check exact class fullName or unique short class name
                val matchedBaseClass = baseMap[ident] ?: baseByShortName[ident]?.singleOrNull()
                if (matchedBaseClass != null) {
                    val clsKey = effectiveClassKey(matchedBaseClass)
                    val targetCls = targetMap[clsKey]
                    val dedup = "SYM_CLS:$clsKey"
                    if (seenKeys.add(dedup)) {
                        if (targetCls == null) {
                            findings.add(
                                ScriptAuditFinding(
                                    severity = ScriptAuditSeverity.BROKEN,
                                    kind = "Class Symbol",
                                    lineNumber = lineNum,
                                    codeSnippet = trimmed.take(120),
                                    symbolName = clsKey,
                                    detail = "Class '$clsKey' referenced in script was removed or renamed in target."
                                )
                            )
                        } else {
                            findings.add(
                                ScriptAuditFinding(
                                    severity = ScriptAuditSeverity.VERIFIED,
                                    kind = "Class Symbol",
                                    lineNumber = lineNum,
                                    codeSnippet = trimmed.take(120),
                                    symbolName = clsKey,
                                    detail = "Class exists in target snapshot (${targetCls.methods.size} methods, ${targetCls.fields.size} fields)."
                                )
                            )
                        }
                    }
                    continue
                }

                // Check method names belonging to any mentioned class in the script
                if (mentionedClasses.isNotEmpty()) {
                    for (clsKey in mentionedClasses) {
                        val bCls = baseMap[clsKey] ?: continue
                        val bMethod = bCls.methods.firstOrNull { it.name == ident } ?: continue
                        val dedup = "SYM_MTD:$clsKey.$ident"
                        if (!seenKeys.add(dedup)) break

                        val tCls = targetMap[clsKey]
                        val tMethod = tCls?.let { findMatchingMethod(bMethod, it) }
                        if (tMethod == null) {
                            findings.add(
                                ScriptAuditFinding(
                                    severity = ScriptAuditSeverity.BROKEN,
                                    kind = "Method Symbol",
                                    lineNumber = lineNum,
                                    codeSnippet = trimmed.take(120),
                                    symbolName = "$clsKey.$ident",
                                    oldHex = normalizeOffset(bMethod.offset, bMethod.pointer),
                                    detail = "Method '$ident' on $clsKey was removed in target snapshot."
                                )
                            )
                        } else {
                            val oldOff = normalizeOffset(bMethod.offset, bMethod.pointer)
                            val newOff = normalizeOffset(tMethod.offset, tMethod.pointer)
                            if (oldOff != null && newOff != null && !oldOff.equals(newOff, ignoreCase = true)) {
                                val deltaStr = formatDelta(parseHex(newOff) - parseHex(oldOff))
                                findings.add(
                                    ScriptAuditFinding(
                                        severity = ScriptAuditSeverity.SHIFTED,
                                        kind = "Method Symbol",
                                        lineNumber = lineNum,
                                        codeSnippet = trimmed.take(120),
                                        symbolName = "$clsKey.$ident",
                                        oldHex = oldOff,
                                        newHex = newOff,
                                        deltaFormatted = deltaStr,
                                        canAutoRebase = false,
                                        detail = "Dynamic symbol resolves, but underlying RVA shifted $oldOff -> $newOff ($deltaStr)."
                                    )
                                )
                            } else {
                                findings.add(
                                    ScriptAuditFinding(
                                        severity = ScriptAuditSeverity.VERIFIED,
                                        kind = "Method Symbol",
                                        lineNumber = lineNum,
                                        codeSnippet = trimmed.take(120),
                                        symbolName = "$clsKey.$ident",
                                        oldHex = oldOff,
                                        newHex = newOff,
                                        detail = "Method symbol present and unchanged."
                                    )
                                )
                            }
                        }
                        break
                    }
                }
            }
        }

        val sortedFindings = findings.sortedWith(
            compareBy<ScriptAuditFinding> {
                when (it.severity) {
                    ScriptAuditSeverity.BROKEN -> 0
                    ScriptAuditSeverity.SHIFTED -> 1
                    ScriptAuditSeverity.VERIFIED -> 2
                    ScriptAuditSeverity.INFO -> 3
                }
            }.thenBy { it.lineNumber }
        )

        val brokenCount = sortedFindings.count { it.severity == ScriptAuditSeverity.BROKEN }
        val shiftedCount = sortedFindings.count { it.severity == ScriptAuditSeverity.SHIFTED }
        val verifiedCount = sortedFindings.count { it.severity == ScriptAuditSeverity.VERIFIED }
        val autoRebaseableCount = sortedFindings.count { it.canAutoRebase }

        val verdict = when {
            brokenCount > 0 -> ScriptAuditVerdict.BROKEN
            shiftedCount > 0 -> ScriptAuditVerdict.NEEDS_REBASE
            else -> ScriptAuditVerdict.COMPATIBLE
        }

        return ScriptAuditReport(
            scriptId = scriptId,
            scriptName = scriptName,
            baselineLabel = baselineLabel,
            targetLabel = targetLabel,
            verdict = verdict,
            brokenCount = brokenCount,
            shiftedCount = shiftedCount,
            verifiedCount = verifiedCount,
            autoRebaseableCount = autoRebaseableCount,
            findings = sortedFindings,
            rebasedScriptContent = if (rebaseReplacements > 0 || aobStampedCount > 0) rebasedLines.joinToString("\n") else null,
            elfScanSummary = elfScanSummary,
            aobStampedCount = aobStampedCount
        )
    }

    /**
     * Direct audit of an old Module script against the CURRENTLY EXECUTED dump (no baseline snapshot required).
     * Verifies hardcoded RVAs/offsets & symbol names against the live dump, uses surrounding context
     * (comments, variable names, class/method identifiers) to detect shifted RVAs, and produces a
     * 1-click Auto-Rebase preview wherever an unambiguous new offset is found in the current dump.
     */
    fun auditScriptAgainstCurrentDump(
        scriptId: String,
        scriptName: String,
        scriptContent: String,
        currentClasses: List<Il2CppClassData>,
        currentLabel: String = "Current Dump (${currentClasses.size} classes)",
        elfSymbols: List<ElfSymbolCandidate> = emptyList(),
        elfScanSummary: String? = null,
        aobResolver: ((patternHex: String) -> List<Long>)? = null,
        prologueAobGenerator: ((rva: Long) -> String?)? = null,
        nativeThunkUnwrapper: ((execRva: Long) -> Long?)? = null
    ): ScriptAuditReport {
        val currentMap = LinkedHashMap<String, Il2CppClassData>(currentClasses.size)
        val currentByShortName = HashMap<String, MutableList<Il2CppClassData>>()
        val currentRvaToMethods = HashMap<Long, MutableList<Pair<String, Il2CppMethodData>>>()
        val currentMethodByName = HashMap<String, MutableList<Pair<String, Il2CppMethodData>>>()

        for (c in currentClasses) {
            val key = effectiveClassKey(c)
            if (key.isBlank()) continue
            currentMap[key] = c
            currentByShortName.getOrPut(c.name) { mutableListOf() }.add(c)
            for (m in c.methods) {
                currentMethodByName.getOrPut(m.name) { mutableListOf() }.add(key to m)
                val rva = normalizeOffset(m.offset, m.pointer)?.let { parseHex(it) } ?: continue
                if (rva > 0x1000L) {
                    currentRvaToMethods.getOrPut(rva) { mutableListOf() }.add(key to m)
                }
            }
        }

        // Identify classes referenced anywhere in the script (by fullName or unique short name)
        val mentionedClasses = LinkedHashSet<String>()
        val wordRegex = Regex("\\b[A-Za-z_][A-Za-z0-9_]{2,80}\\b")
        val blockHeaderRegex = Regex("^([A-Za-z_][A-Za-z0-9_]{1,64})\\s*:\\s*\\{\\s*$")
        val propAssignRegex = Regex("\\b([A-Za-z_][A-Za-z0-9_]{2,80})\\s*:\\s*(0[xX][0-9a-fA-F]{2,10})\\b")
        val dottedFallbackRegex = Regex("\\b([A-Za-z_][A-Za-z0-9_]{1,64})\\.([A-Za-z_][A-Za-z0-9_]{2,80})\\s*\\|\\|\\s*(0[xX][0-9a-fA-F]{2,10})\\b")
        val varAssignRegex = Regex("\\b(?:const|let|var)\\s+([A-Za-z_][A-Za-z0-9_]{2,80})\\s*=\\s*(0[xX][0-9a-fA-F]{2,10})\\b")

        for (match in QUOTED_IDENT_REGEX.findAll(scriptContent)) {
            val token = match.groupValues[1]
            if (currentMap.containsKey(token)) {
                mentionedClasses.add(token)
            } else {
                currentByShortName[token]?.forEach { mentionedClasses.add(effectiveClassKey(it)) }
            }
        }
        // Also collect enclosing object block names (e.g. "HUD: {", "MainLuaState: {") as class hints
        for (rawLine in scriptContent.lines()) {
            val blockName = blockHeaderRegex.find(rawLine.trim())?.groupValues?.get(1) ?: continue
            currentByShortName[blockName]?.forEach { mentionedClasses.add(effectiveClassKey(it)) }
            currentMap.keys.firstOrNull { it.endsWith(".$blockName") || it == blockName }?.let { mentionedClasses.add(it) }
        }

        val offsetContextHintRegex = Regex("(add|sub|ptr|rva|offset|addr|hook|attach|patch|il2cpp|ue4|lib|func|method)", RegexOption.IGNORE_CASE)
        val hookApiSymbolRegex = Regex("(?:findClass|fromName|method|field|class)\\s*\\(\\s*[\"']([A-Za-z_][A-Za-z0-9_.:<>]{2,120})[\"']\\s*\\)")

        val findings = mutableListOf<ScriptAuditFinding>()
        val seenKeys = HashSet<String>()
        val lines = scriptContent.lines()
        val rebasedLines = lines.toMutableList()
        var rebaseReplacements = 0
        var aobStampedCount = 0
        val aobTagRegex = Regex("""@aob:\s*([0-9a-fA-F?\s]{11,160})""", RegexOption.IGNORE_CASE)

        // Track enclosing JS object block (e.g., HUD: { ... }, MainLuaState: { ... })
        var activeBlockClassHint: String? = null
        var activeBlockBraceDepth = 0

        for ((idx, rawLine) in lines.withIndex()) {
            val lineNum = idx + 1
            val trimmed = rawLine.trim()

            // Update enclosing block scope
            val openBraces = rawLine.count { it == '{' }
            val closeBraces = rawLine.count { it == '}' }
            val blockMatch = blockHeaderRegex.find(trimmed)
            if (blockMatch != null) {
                activeBlockClassHint = blockMatch.groupValues[1]
                activeBlockBraceDepth = 1
                continue
            } else if (activeBlockClassHint != null) {
                activeBlockBraceDepth += (openBraces - closeBraces)
                if (activeBlockBraceDepth <= 0) {
                    activeBlockClassHint = null
                    activeBlockBraceDepth = 0
                }
            }

            if (trimmed.isEmpty() || trimmed.startsWith("//") || trimmed.startsWith("*")) continue

            val codePart = rawLine.substringBefore("//")
            val inlineComment = if (rawLine.contains("//")) rawLine.substringAfter("//").trim() else ""
            // Only use immediately preceding line if it is a pure comment line
            val prevPureComment = if (idx > 0 && lines[idx - 1].trim().startsWith("//")) {
                lines[idx - 1].trim().removePrefix("//").trim()
            } else ""

            var updatedLine = rawLine

            // Pre-extract strict same-line bindings: literal -> (optionalClassHint, symbolName)
            val strictBindings = HashMap<String, Pair<String?, String>>()
            val baseAddAssignRegex = Regex("""(?:const|let|var)\s+([A-Za-z_][A-Za-z0-9_]{2,64})\s*=\s*[A-Za-z0-9_$.]+\.add\(\s*(0[xX][0-9a-fA-F]{4,10})\s*\)""")
            val genericVarNames = setOf("addr", "address", "ptr", "offset", "rva", "fn", "func", "target", "targetaddr")
            for (dm in dottedFallbackRegex.findAll(codePart)) {
                strictBindings[dm.groupValues[3]] = dm.groupValues[1] to dm.groupValues[2]
            }
            for (pm in propAssignRegex.findAll(codePart)) {
                strictBindings.putIfAbsent(pm.groupValues[2], activeBlockClassHint to pm.groupValues[1])
            }
            for (vm in varAssignRegex.findAll(codePart)) {
                if (vm.groupValues[1].lowercase() !in genericVarNames) {
                    strictBindings.putIfAbsent(vm.groupValues[2], activeBlockClassHint to vm.groupValues[1])
                }
            }
            for (bm in baseAddAssignRegex.findAll(codePart)) {
                if (bm.groupValues[1].lowercase() !in genericVarNames) {
                    strictBindings.putIfAbsent(bm.groupValues[2], activeBlockClassHint to bm.groupValues[1])
                }
            }

            // 1. Audit Hardcoded Hex Offsets against Current Dump
            for (m in HEX_LITERAL_REGEX.findAll(codePart)) {
                val literal = m.value
                val parsed = parseHex(literal)
                if (parsed <= 0L) continue

                // Strict magnitude separation:
                // - Field offsets are small (<= 0x8000); NEVER replace a field offset with a large Method RVA!
                // - Method RVAs are large (> 0x8000); NEVER replace a Method RVA with a small Field offset!
                val isMethodRvaScale = parsed > 0x8000L && !isLikelyNonRvaConstant(parsed, codePart)
                val isFieldOffsetScale = parsed in 0x8L..0x8000L && !isLikelyNonRvaConstant(parsed, codePart)
                val isLikelyOffsetContext = offsetContextHintRegex.containsMatchIn(rawLine) ||
                    strictBindings.containsKey(literal) ||
                    isMethodRvaScale

                // Determine the EXACT target symbol for THIS hex literal (never bleed from neighbor code lines!)
                val strictBinding = strictBindings[literal]
                val lineClassHint = strictBinding?.first ?: activeBlockClassHint
                val rawCandidateWords = mutableListOf<String>()
                // Inline/preceding comments carry explicit symbol annotations (e.g. // LuaCreateTable, // ActivateNitro)
                if (inlineComment.isNotEmpty()) {
                    rawCandidateWords.addAll(wordRegex.findAll(inlineComment).map { it.value })
                }
                if (strictBinding != null) {
                    rawCandidateWords.add(strictBinding.second)
                }
                if (prevPureComment.isNotEmpty()) {
                    rawCandidateWords.addAll(wordRegex.findAll(prevPureComment).map { it.value })
                }
                val suffixStripRegex = Regex("""(?:Addr|Ptr|Offset|Rva|Fn|Func|Hook|Address)$""", RegexOption.IGNORE_CASE)
                val lineCandidateWords: List<String> = rawCandidateWords.flatMap { w ->
                    val stripped = w.replace(suffixStripRegex, "")
                    if (stripped.length >= 3 && stripped != w) listOf(w, stripped) else listOf(w)
                }.distinct()

                val inferredMethod = if (isMethodRvaScale && lineCandidateWords.isNotEmpty()) {
                    findScopedMethodMatch(lineCandidateWords, lineClassHint, mentionedClasses, currentMap, currentByShortName, currentMethodByName)
                } else null

                val inferredField = if (isFieldOffsetScale && lineCandidateWords.isNotEmpty()) {
                    findScopedFieldMatch(lineCandidateWords, lineClassHint, mentionedClasses, currentMap, currentByShortName)
                } else null

                val exactCurrentHits = if (isMethodRvaScale) currentRvaToMethods[parsed] else null

                // Priority 0: Explicit // @aob: <pattern> tag on this line or immediately preceding comment!
                // Works even on completely stripped C++ virtual functions with ZERO reflection or ELF symbols.
                val explicitAobPattern = aobTagRegex.find(inlineComment)?.groupValues?.get(1)?.trim()
                    ?: aobTagRegex.find(prevPureComment)?.groupValues?.get(1)?.trim()
                if (isMethodRvaScale && explicitAobPattern != null && (aobResolver != null || prologueAobGenerator != null)) {
                    val labelName = strictBinding?.let { (c, n) -> if (c != null) "$c.$n" else n }
                        ?: lineCandidateWords.firstOrNull()
                        ?: "AOB Target ($literal)"
                    // Fast O(1) check: if the bytes at `parsed` already match the stamped @aob signature, it's VERIFIED!
                    val directMatch = prologueAobGenerator?.invoke(parsed)?.equals(explicitAobPattern, ignoreCase = true) == true
                    if (directMatch) {
                        val dedup = "CUR_AOB_OK:$lineNum:$literal"
                        if (seenKeys.add(dedup)) {
                            findings.add(
                                ScriptAuditFinding(
                                    severity = ScriptAuditSeverity.VERIFIED,
                                    kind = "AOB Signature",
                                    lineNumber = lineNum,
                                    codeSnippet = trimmed.take(120),
                                    symbolName = labelName,
                                    oldHex = literal,
                                    newHex = literal,
                                    detail = "Verified at $literal via exact @aob prologue match."
                                )
                            )
                        }
                        continue
                    }
                    val aobHits = aobResolver?.invoke(explicitAobPattern) ?: emptyList()
                    if (aobHits.size == 1) {
                        val newRva = aobHits.first()
                        if (newRva != parsed) {
                            val newHex = formatHexLike(newRva, literal)
                            val deltaStr = formatDelta(newRva - parsed)
                            val dedup = "CUR_AOB_SHIFT:$lineNum:$literal"
                            if (seenKeys.add(dedup)) {
                                findings.add(
                                    ScriptAuditFinding(
                                        severity = ScriptAuditSeverity.SHIFTED,
                                        kind = "AOB Signature",
                                        lineNumber = lineNum,
                                        codeSnippet = trimmed.take(120),
                                        symbolName = labelName,
                                        oldHex = literal,
                                        newHex = newHex,
                                        deltaFormatted = deltaStr,
                                        canAutoRebase = true,
                                        detail = "Resolved stripped native offset via @aob signature: $literal → $newHex ($deltaStr)."
                                    )
                                )
                                updatedLine = replaceHexToken(updatedLine, literal, newHex)
                                rebaseReplacements++
                            }
                        } else {
                            val dedup = "CUR_AOB_OK:$lineNum:$literal"
                            if (seenKeys.add(dedup)) {
                                findings.add(
                                    ScriptAuditFinding(
                                        severity = ScriptAuditSeverity.VERIFIED,
                                        kind = "AOB Signature",
                                        lineNumber = lineNum,
                                        codeSnippet = trimmed.take(120),
                                        symbolName = labelName,
                                        oldHex = literal,
                                        newHex = literal,
                                        detail = "Verified uniquely via @aob signature."
                                    )
                                )
                            }
                        }
                        continue
                    } else if (parsed in aobHits) {
                        // AOB matched multiple identical prologues, AND the script's current RVA is one of them -> VERIFIED!
                        val dedup = "CUR_AOB_OK:$lineNum:$literal"
                        if (seenKeys.add(dedup)) {
                            findings.add(
                                ScriptAuditFinding(
                                    severity = ScriptAuditSeverity.VERIFIED,
                                    kind = "AOB Signature",
                                    lineNumber = lineNum,
                                    codeSnippet = trimmed.take(120),
                                    symbolName = labelName,
                                    oldHex = literal,
                                    newHex = literal,
                                    detail = "Verified at $literal via @aob signature (${aobHits.size} binary matches)."
                                )
                            )
                        }
                        continue
                    }
                }

                if (inferredMethod != null) {
                    val (clsKey, curMethod) = inferredMethod
                    val rawDumpRva = normalizeOffset(curMethod.offset, curMethod.pointer)?.let { parseHex(it) }
                    val unwrappedRva = if (rawDumpRva != null && rawDumpRva > 0x8000L && nativeThunkUnwrapper != null) {
                        nativeThunkUnwrapper(rawDumpRva)
                    } else null
                    val newRva = unwrappedRva ?: rawDumpRva
                    val unwrapSuffix = if (unwrappedRva != null && rawDumpRva != null && unwrappedRva != rawDumpRva) {
                        " [unwrapped C++ native from exec* thunk ${formatHexLike(rawDumpRva, literal)}]"
                    } else ""
                    if (newRva != null && newRva > 0x8000L && newRva != parsed) {
                        val newHex = formatHexLike(newRva, literal)
                        val deltaStr = formatDelta(newRva - parsed)
                        val dedup = "CUR_SHIFT_RVA:$lineNum:$literal"
                        if (seenKeys.add(dedup)) {
                            findings.add(
                                ScriptAuditFinding(
                                    severity = ScriptAuditSeverity.SHIFTED,
                                    kind = "Method RVA",
                                    lineNumber = lineNum,
                                    codeSnippet = trimmed.take(120),
                                    symbolName = "$clsKey.${curMethod.name}",
                                    oldHex = literal,
                                    newHex = newHex,
                                    deltaFormatted = deltaStr,
                                    canAutoRebase = true,
                                    detail = "Old RVA $literal → current dump has ${curMethod.name} at $newHex ($deltaStr)$unwrapSuffix."
                                )
                            )
                            updatedLine = replaceHexToken(updatedLine, literal, newHex)
                            if (prologueAobGenerator != null && !updatedLine.contains("@aob:")) {
                                prologueAobGenerator(newRva)?.let { sig ->
                                    updatedLine = "$updatedLine // @aob: $sig"
                                    aobStampedCount++
                                }
                            }
                            rebaseReplacements++
                        }
                        continue
                    } else if (newRva == parsed) {
                        val dedup = "CUR_OK_RVA:$lineNum:$literal"
                        if (seenKeys.add(dedup)) {
                            findings.add(
                                ScriptAuditFinding(
                                    severity = ScriptAuditSeverity.VERIFIED,
                                    kind = "Method RVA",
                                    lineNumber = lineNum,
                                    codeSnippet = trimmed.take(120),
                                    symbolName = "$clsKey.${curMethod.name}",
                                    oldHex = literal,
                                    newHex = literal,
                                    detail = "Matches current dump RVA exactly."
                                )
                            )
                        }
                        continue
                    }
                }

                if (inferredField != null) {
                    val (clsKey, curField) = inferredField
                    val newOff = normalizeOffset(curField.offset, null)?.let { parseHex(it) }
                    if (newOff != null && newOff in 0x8L..0x8000L && newOff != parsed) {
                        val newHex = formatHexLike(newOff, literal)
                        val deltaStr = formatDelta(newOff - parsed)
                        val dedup = "CUR_SHIFT_FLD:$lineNum:$literal"
                        if (seenKeys.add(dedup)) {
                            findings.add(
                                ScriptAuditFinding(
                                    severity = ScriptAuditSeverity.SHIFTED,
                                    kind = "Field Offset",
                                    lineNumber = lineNum,
                                    codeSnippet = trimmed.take(120),
                                    symbolName = "$clsKey.${curField.name}",
                                    oldHex = literal,
                                    newHex = newHex,
                                    deltaFormatted = deltaStr,
                                    canAutoRebase = true,
                                    detail = "Old field offset $literal → current dump has '${curField.name}' at $newHex ($deltaStr)."
                                )
                            )
                            updatedLine = replaceHexToken(updatedLine, literal, newHex)
                            rebaseReplacements++
                        }
                        continue
                    } else if (newOff == parsed) {
                        val dedup = "CUR_OK_FLD:$lineNum:$literal"
                        if (seenKeys.add(dedup)) {
                            findings.add(
                                ScriptAuditFinding(
                                    severity = ScriptAuditSeverity.VERIFIED,
                                    kind = "Field Offset",
                                    lineNumber = lineNum,
                                    codeSnippet = trimmed.take(120),
                                    symbolName = "$clsKey.${curField.name}",
                                    oldHex = literal,
                                    newHex = literal,
                                    detail = "Field offset matches current dump."
                                )
                            )
                        }
                        continue
                    }
                }

                if (!exactCurrentHits.isNullOrEmpty()) {
                    val (clsKey, curMethod) = exactCurrentHits.first()
                    val dedup = "CUR_EXACT_RVA:$lineNum:$literal"
                    if (seenKeys.add(dedup)) {
                        findings.add(
                            ScriptAuditFinding(
                                severity = ScriptAuditSeverity.VERIFIED,
                                kind = "Method RVA",
                                lineNumber = lineNum,
                                codeSnippet = trimmed.take(120),
                                symbolName = "$clsKey.${curMethod.name}",
                                oldHex = literal,
                                newHex = literal,
                                detail = "RVA $literal exists in current dump (${curMethod.returnType} ${curMethod.name})."
                            )
                        )
                    }
                } else if (isMethodRvaScale && elfSymbols.isNotEmpty() && lineCandidateWords.isNotEmpty()) {
                    // Fallback: resolve native C++ virtual / non-UFunction symbols from ELF .dynsym/.symtab!
                    val elfMatch = findScopedElfSymbolMatch(lineCandidateWords, lineClassHint, elfSymbols)
                    if (elfMatch != null && elfMatch.rva > 0x8000L) {
                        if (elfMatch.rva != parsed) {
                            val newHex = formatHexLike(elfMatch.rva, literal)
                            val deltaStr = formatDelta(elfMatch.rva - parsed)
                            val dedup = "CUR_ELF_SHIFT:$lineNum:$literal"
                            if (seenKeys.add(dedup)) {
                                findings.add(
                                    ScriptAuditFinding(
                                        severity = ScriptAuditSeverity.SHIFTED,
                                        kind = "Native ELF Symbol",
                                        lineNumber = lineNum,
                                        codeSnippet = trimmed.take(120),
                                        symbolName = elfMatch.demangledName,
                                        oldHex = literal,
                                        newHex = newHex,
                                        deltaFormatted = deltaStr,
                                        canAutoRebase = true,
                                        detail = "Resolved native C++ symbol '${elfMatch.demangledName}' from ELF table: $literal → $newHex ($deltaStr)."
                                    )
                                )
                                updatedLine = replaceHexToken(updatedLine, literal, newHex)
                                rebaseReplacements++
                            }
                        } else {
                            val dedup = "CUR_ELF_OK:$lineNum:$literal"
                            if (seenKeys.add(dedup)) {
                                findings.add(
                                    ScriptAuditFinding(
                                        severity = ScriptAuditSeverity.VERIFIED,
                                        kind = "Native ELF Symbol",
                                        lineNumber = lineNum,
                                        codeSnippet = trimmed.take(120),
                                        symbolName = elfMatch.demangledName,
                                        oldHex = literal,
                                        newHex = literal,
                                        detail = "Native C++ ELF symbol matches current binary exactly."
                                    )
                                )
                            }
                        }
                    } else if (isLikelyOffsetContext) {
                        val labelName = strictBinding?.let { (c, n) -> if (c != null) "$c.$n" else n }
                            ?: lineCandidateWords.firstOrNull()
                            ?: "Unknown RVA ($literal)"
                        val dedup = "CUR_BROKEN_RVA:$lineNum:$literal"
                        if (seenKeys.add(dedup)) {
                            findings.add(
                                ScriptAuditFinding(
                                    severity = ScriptAuditSeverity.BROKEN,
                                    kind = "Method RVA",
                                    lineNumber = lineNum,
                                    codeSnippet = trimmed.take(120),
                                    symbolName = labelName,
                                    oldHex = literal,
                                    detail = "Not in reflection dump or ELF exports (stripped C++ virtual function — requires AOB signature or vtable hook)."
                                )
                            )
                        }
                    }
                } else if (isLikelyOffsetContext && isMethodRvaScale) {
                    val labelName = strictBinding?.let { (c, n) -> if (c != null) "$c.$n" else n }
                        ?: lineCandidateWords.firstOrNull()
                        ?: "Unknown RVA ($literal)"
                    // Helpful UE4 hint: e.g. DrawHUD (native C++ virtual) -> check if ReceiveDrawHUD UFunction exists
                    val receiveEventHint = lineCandidateWords.firstOrNull()?.let { baseName ->
                        findScopedMethodMatch(
                            listOf("Receive$baseName"),
                            lineClassHint,
                            mentionedClasses,
                            currentMap,
                            currentByShortName,
                            currentMethodByName
                        )
                    }?.let { (hCls, hMethod) ->
                        val hOff = normalizeOffset(hMethod.offset, hMethod.pointer)
                        " Hint: UE4 Blueprint event $hCls.${hMethod.name} found at ${hOff ?: "0x0"}."
                    } ?: ""
                    val dedup = "CUR_BROKEN_RVA:$lineNum:$literal"
                    if (seenKeys.add(dedup)) {
                        findings.add(
                            ScriptAuditFinding(
                                severity = ScriptAuditSeverity.BROKEN,
                                kind = "Method RVA",
                                lineNumber = lineNum,
                                codeSnippet = trimmed.take(120),
                                symbolName = labelName,
                                oldHex = literal,
                                detail = "Not in reflection dump or ELF exports (stripped C++ virtual function — requires AOB signature or vtable hook).$receiveEventHint"
                            )
                        )
                    }
                }
            }

            if (updatedLine != rawLine) {
                rebasedLines[idx] = updatedLine
            }

            // 2. Check explicit hook/lookup API calls (findClass / method / field) for broken/missing symbols
            for (hm in hookApiSymbolRegex.findAll(codePart)) {
                val sym = hm.groupValues[1]
                val existsAsClass = currentMap.containsKey(sym) || !currentByShortName[sym].isNullOrEmpty()
                val existsAsMethod = !currentMethodByName[sym].isNullOrEmpty()
                val existsAsField = mentionedClasses.any { clsKey ->
                    currentMap[clsKey]?.fields?.any { it.name == sym } == true
                }
                val dedup = "CUR_API_SYM:$lineNum:$sym"
                if (!seenKeys.add(dedup)) continue

                if (!existsAsClass && !existsAsMethod && !existsAsField) {
                    findings.add(
                        ScriptAuditFinding(
                            severity = ScriptAuditSeverity.BROKEN,
                            kind = "Hook Symbol",
                            lineNumber = lineNum,
                            codeSnippet = trimmed.take(120),
                            symbolName = sym,
                            detail = "Symbol '$sym' not found in current dump — may have been renamed or removed."
                        )
                    )
                } else if (existsAsMethod) {
                    val (clsKey, curMethod) = currentMethodByName[sym]!!.first()
                    val curRva = normalizeOffset(curMethod.offset, curMethod.pointer)
                    findings.add(
                        ScriptAuditFinding(
                            severity = ScriptAuditSeverity.VERIFIED,
                            kind = "Method Symbol",
                            lineNumber = lineNum,
                            codeSnippet = trimmed.take(120),
                            symbolName = "$clsKey.$sym",
                            newHex = curRva,
                            detail = "Verified in current dump${curRva?.let { " at $it" } ?: ""}."
                        )
                    )
                }
            }

            // 3. Verify general quoted class names against Current Dump
            for (qm in QUOTED_IDENT_REGEX.findAll(codePart)) {
                val ident = qm.groupValues[1]
                val matchedCls = currentMap[ident] ?: currentByShortName[ident]?.singleOrNull()
                if (matchedCls != null) {
                    val clsKey = effectiveClassKey(matchedCls)
                    val dedup = "CUR_CLS:$clsKey"
                    if (seenKeys.add(dedup)) {
                        findings.add(
                            ScriptAuditFinding(
                                severity = ScriptAuditSeverity.VERIFIED,
                                kind = "Class Symbol",
                                lineNumber = lineNum,
                                codeSnippet = trimmed.take(120),
                                symbolName = clsKey,
                                detail = "Present in current dump (${matchedCls.methods.size} methods, ${matchedCls.fields.size} fields)."
                            )
                        )
                    }
                }
            }
        }

        val sortedFindings = findings.sortedWith(
            compareBy<ScriptAuditFinding> {
                when (it.severity) {
                    ScriptAuditSeverity.BROKEN -> 0
                    ScriptAuditSeverity.SHIFTED -> 1
                    ScriptAuditSeverity.VERIFIED -> 2
                    ScriptAuditSeverity.INFO -> 3
                }
            }.thenBy { it.lineNumber }
        )

        val brokenCount = sortedFindings.count { it.severity == ScriptAuditSeverity.BROKEN }
        val shiftedCount = sortedFindings.count { it.severity == ScriptAuditSeverity.SHIFTED }
        val verifiedCount = sortedFindings.count { it.severity == ScriptAuditSeverity.VERIFIED }
        val autoRebaseableCount = sortedFindings.count { it.canAutoRebase }

        val verdict = when {
            brokenCount > 0 -> ScriptAuditVerdict.BROKEN
            shiftedCount > 0 -> ScriptAuditVerdict.NEEDS_REBASE
            else -> ScriptAuditVerdict.COMPATIBLE
        }

        return ScriptAuditReport(
            scriptId = scriptId,
            scriptName = scriptName,
            baselineLabel = "Module Script ($scriptName)",
            targetLabel = currentLabel,
            verdict = verdict,
            brokenCount = brokenCount,
            shiftedCount = shiftedCount,
            verifiedCount = verifiedCount,
            autoRebaseableCount = autoRebaseableCount,
            findings = sortedFindings,
            rebasedScriptContent = if (rebaseReplacements > 0) rebasedLines.joinToString("\n") else null,
            elfScanSummary = elfScanSummary,
            aobStampedCount = aobStampedCount
        )
    }

    private fun isLikelyNonRvaConstant(value: Long, codePart: String): Boolean {
        // Common sentinel / mask / alignment / address-range constants (not function RVAs)
        if (value == 0xFFFFL || value == 0xFFFFFFL || value == 0xFFFFFFFFL || value == 0x7FFFFFFFL) return true
        // Exact powers of two >= 0x10000 (e.g. 0x10000, 0x100000, 0x1000000, 0x10000000) used as bounds/masks
        if (value >= 0x10000L && (value and (value - 1L)) == 0L) return true
        // Pointer validity / bounds comparisons like ptr.compare(ptr(0x10000)) > 0
        if (codePart.contains(".compare(", ignoreCase = true) ||
            codePart.contains("0x10000") && (codePart.contains("<") || codePart.contains(">"))
        ) return true
        return false
    }

    private fun resolveHintedClasses(
        classHint: String?,
        currentMap: Map<String, Il2CppClassData>,
        currentByShortName: Map<String, List<Il2CppClassData>>
    ): List<Pair<String, Il2CppClassData>> {
        if (classHint.isNullOrBlank()) return emptyList()
        val exact = currentMap[classHint]
        if (exact != null) return listOf(classHint to exact)
        val byShort = currentByShortName[classHint]
        if (!byShort.isNullOrEmpty()) return byShort.map { effectiveClassKey(it) to it }
        // UE4 classes often have U/A/F prefix (e.g. HUD -> AHUD, PlayerController -> APlayerController, CharacterMovementComponent -> UCharacterMovementComponent)
        val prefixed = listOf("A$classHint", "U$classHint", "F$classHint")
            .flatMap { currentByShortName[it].orEmpty() }
        if (prefixed.isNotEmpty()) return prefixed.map { effectiveClassKey(it) to it }
        // Case-insensitive suffix match (e.g. MainLuaState -> UMainLuaState or Game.MainLuaState)
        val lower = classHint.lowercase(Locale.US)
        return currentMap.entries
            .filter { it.key.lowercase(Locale.US).endsWith(".$lower") || it.value.name.lowercase(Locale.US) == lower }
            .map { it.key to it.value }
    }

    private fun findScopedMethodMatch(
        candidateNames: List<String>,
        classHint: String?,
        mentionedClasses: Set<String>,
        currentMap: Map<String, Il2CppClassData>,
        currentByShortName: Map<String, List<Il2CppClassData>>,
        currentMethodByName: Map<String, List<Pair<String, Il2CppMethodData>>>
    ): Pair<String, Il2CppMethodData>? {
        val hintedClasses = resolveHintedClasses(classHint, currentMap, currentByShortName)

        // Priority 1: Exact match inside the explicitly hinted class (e.g. HUD.DrawLine -> AHUD.DrawLine)
        for (name in candidateNames) {
            for ((clsKey, cls) in hintedClasses) {
                cls.methods.firstOrNull { it.name.equals(name, ignoreCase = true) }?.let { return clsKey to it }
            }
        }

        // Priority 2: Match inside classes explicitly mentioned in the script
        for (name in candidateNames) {
            val hits = mentionedClasses.mapNotNull { clsKey ->
                currentMap[clsKey]?.methods?.firstOrNull { it.name.equals(name, ignoreCase = true) }?.let { clsKey to it }
            }
            if (hits.size == 1) return hits.first()
        }

        // Priority 3: Global unique method match across the entire dump (case-insensitive fallback when unambiguous!)
        for (name in candidateNames) {
            if (name.length < 4) continue
            val hits = currentMethodByName[name]
                ?: currentMethodByName.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
            if (hits != null && hits.size == 1) {
                return hits.first()
            }
        }
        return null
    }

    private fun findScopedFieldMatch(
        candidateNames: List<String>,
        classHint: String?,
        mentionedClasses: Set<String>,
        currentMap: Map<String, Il2CppClassData>,
        currentByShortName: Map<String, List<Il2CppClassData>>
    ): Pair<String, Il2CppFieldData>? {
        val hintedClasses = resolveHintedClasses(classHint, currentMap, currentByShortName)

        // Priority 1: Exact match inside the explicitly hinted class (e.g. PlayerController.CheatManager -> APlayerController.CheatManager)
        for (name in candidateNames) {
            for ((clsKey, cls) in hintedClasses) {
                cls.fields.firstOrNull { it.name.equals(name, ignoreCase = true) }?.let { return clsKey to it }
            }
        }

        // Priority 2: Unambiguous match inside classes mentioned in the script
        for (name in candidateNames) {
            val hits = mentionedClasses.mapNotNull { clsKey ->
                currentMap[clsKey]?.fields?.firstOrNull { it.name.equals(name, ignoreCase = true) }?.let { clsKey to it }
            }
            if (hits.size == 1) return hits.first()
        }
        return null
    }

    private fun findScopedElfSymbolMatch(
        candidateNames: List<String>,
        classHint: String?,
        elfSymbols: List<ElfSymbolCandidate>
    ): ElfSymbolCandidate? {
        if (elfSymbols.isEmpty()) return null

        val classHints = if (!classHint.isNullOrBlank()) {
            listOf(classHint, "A$classHint", "U$classHint", "F$classHint").map { it.lowercase(Locale.US) }
        } else emptyList()

        // Priority 1: Exact Class::Method match in demangled or Itanium mangled name (e.g. AHUD::DrawHUD)
        if (classHints.isNotEmpty()) {
            for (methodName in candidateNames) {
                val mLower = methodName.lowercase(Locale.US)
                val exactClassMethodHits = elfSymbols.filter { sym ->
                    val dem = sym.demangledName.lowercase(Locale.US)
                    val parts = dem.split("::")
                    parts.size >= 2 &&
                        parts.last() == mLower &&
                        parts[parts.size - 2] in classHints
                }
                if (exactClassMethodHits.size == 1) return exactClassMethodHits.first()
                if (exactClassMethodHits.isNotEmpty()) {
                    // Prefer non-thunk, non-exec wrapper (standard C++ virtual method)
                    val preferred = exactClassMethodHits.firstOrNull { !it.mangledName.startsWith("_ZThn") }
                    return preferred ?: exactClassMethodHits.first()
                }
            }
        }

        // Priority 2: Unambiguous exact method match across ELF symbols
        for (methodName in candidateNames) {
            if (methodName.length < 4) continue
            val mLower = methodName.lowercase(Locale.US)
            val hits = elfSymbols.filter { sym ->
                val dem = sym.demangledName.lowercase(Locale.US)
                dem == mLower || dem.endsWith("::$mLower")
            }.filter { !it.mangledName.startsWith("_ZThn") }
            if (hits.size == 1) return hits.first()
        }
        return null
    }

    private fun diffClass(
        fullName: String,
        baseClass: Il2CppClassData,
        targetClass: Il2CppClassData
    ): ClassDiffEntry? {
        val baseMethodsByKey = baseClass.methods.associateBy { methodKey(it) }
        val targetMethodsByKey = targetClass.methods.associateBy { methodKey(it) }

        val matchedBaseKeys = HashSet<String>()
        val matchedTargetKeys = HashSet<String>()
        val shiftedMethods = mutableListOf<MethodOffsetChange>()

        // Pass 1: Exact signature match
        for ((k, tm) in targetMethodsByKey) {
            val bm = baseMethodsByKey[k] ?: continue
            matchedBaseKeys.add(k)
            matchedTargetKeys.add(k)
            compareMethodOffsets(fullName, bm, tm, signatureChanged = false)?.let { shiftedMethods.add(it) }
        }

        // Pass 2: Fallback match by unique method name (catches signature changes without false remove+add)
        val unmatchedBaseByName = baseMethodsByKey
            .filterKeys { it !in matchedBaseKeys }
            .entries.groupBy { it.value.name }
        val unmatchedTargetByName = targetMethodsByKey
            .filterKeys { it !in matchedTargetKeys }
            .entries.groupBy { it.value.name }

        for ((mName, targetGroup) in unmatchedTargetByName) {
            val baseGroup = unmatchedBaseByName[mName] ?: continue
            if (targetGroup.size == 1 && baseGroup.size == 1) {
                val (bk, bm) = baseGroup.first()
                val (tk, tm) = targetGroup.first()
                matchedBaseKeys.add(bk)
                matchedTargetKeys.add(tk)
                val oldOff = normalizeOffset(bm.offset, bm.pointer)
                val newOff = normalizeOffset(tm.offset, tm.pointer)
                if (oldOff != null && newOff != null) {
                    shiftedMethods.add(
                        MethodOffsetChange(
                            className = fullName,
                            methodName = tm.name,
                            signature = "(${tm.params.joinToString(", ")})",
                            oldOffsetHex = oldOff,
                            newOffsetHex = newOff,
                            deltaBytes = parseHex(newOff) - parseHex(oldOff),
                            signatureChanged = true
                        )
                    )
                }
            }
        }

        val addedMethods = targetMethodsByKey.filterKeys { it !in matchedTargetKeys }.values.toList()
        val removedMethods = baseMethodsByKey.filterKeys { it !in matchedBaseKeys }.values.toList()

        // Field diff: Pass 1 exact name+type, Pass 2 unique name fallback (captures type changes!)
        val baseFieldsByKey = baseClass.fields.associateBy { "${it.name}:${it.type}" }
        val targetFieldsByKey = targetClass.fields.associateBy { "${it.name}:${it.type}" }
        val matchedBaseFieldKeys = HashSet<String>()
        val matchedTargetFieldKeys = HashSet<String>()
        val shiftedFields = mutableListOf<FieldOffsetChange>()

        for ((k, tf) in targetFieldsByKey) {
            val bf = baseFieldsByKey[k] ?: continue
            matchedBaseFieldKeys.add(k)
            matchedTargetFieldKeys.add(k)
            val oldOff = normalizeOffset(bf.offset, "")
            val newOff = normalizeOffset(tf.offset, "")
            if (oldOff != null && newOff != null && !oldOff.equals(newOff, ignoreCase = true)) {
                shiftedFields.add(
                    FieldOffsetChange(
                        className = fullName,
                        fieldName = tf.name,
                        fieldType = tf.type,
                        oldOffsetHex = oldOff,
                        newOffsetHex = newOff,
                        deltaBytes = parseHex(newOff) - parseHex(oldOff)
                    )
                )
            }
        }

        val unmatchedBaseFieldsByName = baseFieldsByKey
            .filterKeys { it !in matchedBaseFieldKeys }
            .entries.groupBy { it.value.name }
        val unmatchedTargetFieldsByName = targetFieldsByKey
            .filterKeys { it !in matchedTargetFieldKeys }
            .entries.groupBy { it.value.name }

        for ((fName, tGroup) in unmatchedTargetFieldsByName) {
            val bGroup = unmatchedBaseFieldsByName[fName] ?: continue
            if (tGroup.size == 1 && bGroup.size == 1) {
                val (bk, bf) = bGroup.first()
                val (tk, tf) = tGroup.first()
                matchedBaseFieldKeys.add(bk)
                matchedTargetFieldKeys.add(tk)
                val oldOff = normalizeOffset(bf.offset, "") ?: "0x0"
                val newOff = normalizeOffset(tf.offset, "") ?: "0x0"
                shiftedFields.add(
                    FieldOffsetChange(
                        className = fullName,
                        fieldName = tf.name,
                        fieldType = tf.type,
                        oldOffsetHex = oldOff,
                        newOffsetHex = newOff,
                        deltaBytes = parseHex(newOff) - parseHex(oldOff),
                        oldFieldType = bf.type
                    )
                )
            }
        }

        val addedFields = targetFieldsByKey.filterKeys { it !in matchedTargetFieldKeys }.values.toList()
        val removedFields = baseFieldsByKey.filterKeys { it !in matchedBaseFieldKeys }.values.toList()

        val sizeChanged = baseClass.size != targetClass.size
        val hasAnyChange = sizeChanged ||
            addedMethods.isNotEmpty() || removedMethods.isNotEmpty() || shiftedMethods.isNotEmpty() ||
            addedFields.isNotEmpty() || removedFields.isNotEmpty() || shiftedFields.isNotEmpty()

        if (!hasAnyChange) return null

        return ClassDiffEntry(
            fullName = fullName,
            assembly = targetClass.assembly,
            changeKind = DiffChangeKind.MODIFIED,
            oldSize = baseClass.size,
            newSize = targetClass.size,
            addedMethods = addedMethods,
            removedMethods = removedMethods,
            shiftedMethods = shiftedMethods,
            addedFields = addedFields,
            removedFields = removedFields,
            shiftedFields = shiftedFields
        )
    }

    private fun compareMethodOffsets(
        fullName: String,
        bm: Il2CppMethodData,
        tm: Il2CppMethodData,
        signatureChanged: Boolean
    ): MethodOffsetChange? {
        val oldOff = normalizeOffset(bm.offset, bm.pointer)
        val newOff = normalizeOffset(tm.offset, tm.pointer)
        if (oldOff != null && newOff != null && !oldOff.equals(newOff, ignoreCase = true)) {
            return MethodOffsetChange(
                className = fullName,
                methodName = tm.name,
                signature = "(${tm.params.joinToString(", ")})",
                oldOffsetHex = oldOff,
                newOffsetHex = newOff,
                deltaBytes = parseHex(newOff) - parseHex(oldOff),
                signatureChanged = signatureChanged
            )
        }
        return null
    }

    private fun findMatchingMethod(baseMethod: Il2CppMethodData, targetClass: Il2CppClassData): Il2CppMethodData? {
        val exactKey = methodKey(baseMethod)
        targetClass.methods.firstOrNull { methodKey(it) == exactKey }?.let { return it }
        val byName = targetClass.methods.filter { it.name == baseMethod.name }
        return if (byName.size == 1) byName.first() else byName.firstOrNull { it.paramCount == baseMethod.paramCount }
    }

    private fun findMatchingField(baseField: Il2CppFieldData, targetClass: Il2CppClassData): Il2CppFieldData? {
        targetClass.fields.firstOrNull { it.name == baseField.name && it.type == baseField.type }?.let { return it }
        return targetClass.fields.firstOrNull { it.name == baseField.name }
    }

    private fun matchesKind(entry: ClassDiffEntry, filter: DiffEntryFilter): Boolean = when (filter) {
        DiffEntryFilter.ALL -> true
        DiffEntryFilter.SHIFTED_ONLY -> entry.shiftedMethods.isNotEmpty() || entry.shiftedFields.isNotEmpty()
        DiffEntryFilter.MODIFIED -> entry.changeKind == DiffChangeKind.MODIFIED
        DiffEntryFilter.ADDED -> entry.changeKind == DiffChangeKind.ADDED
        DiffEntryFilter.REMOVED -> entry.changeKind == DiffChangeKind.REMOVED
    }

    private fun matchesEntryFilter(entry: ClassDiffEntry, query: String, hexQuery: String): Boolean {
        if (query.isEmpty()) return true
        if (entry.fullName.lowercase(Locale.US).contains(query) ||
            entry.assembly.lowercase(Locale.US).contains(query)
        ) return true

        if (entry.shiftedMethods.any {
                it.methodName.lowercase(Locale.US).contains(query) ||
                    it.oldOffsetHex.lowercase(Locale.US).contains(hexQuery) ||
                    it.newOffsetHex.lowercase(Locale.US).contains(hexQuery)
            }
        ) return true

        if (entry.shiftedFields.any {
                it.fieldName.lowercase(Locale.US).contains(query) ||
                    it.fieldType.lowercase(Locale.US).contains(query) ||
                    it.oldOffsetHex.lowercase(Locale.US).contains(hexQuery) ||
                    it.newOffsetHex.lowercase(Locale.US).contains(hexQuery)
            }
        ) return true

        if (entry.addedMethods.any {
                it.name.lowercase(Locale.US).contains(query) ||
                    it.offset.lowercase(Locale.US).contains(hexQuery)
            }
        ) return true

        if (entry.removedMethods.any {
                it.name.lowercase(Locale.US).contains(query) ||
                    it.offset.lowercase(Locale.US).contains(hexQuery)
            }
        ) return true

        if (entry.addedFields.any {
                it.name.lowercase(Locale.US).contains(query) ||
                    it.offset.lowercase(Locale.US).contains(hexQuery)
            }
        ) return true

        if (entry.removedFields.any {
                it.name.lowercase(Locale.US).contains(query) ||
                    it.offset.lowercase(Locale.US).contains(hexQuery)
            }
        ) return true

        return false
    }

    private fun effectiveClassKey(c: Il2CppClassData): String {
        if (c.fullName.isNotBlank()) return c.fullName
        return if (c.namespace.isNotBlank()) "${c.namespace}.${c.name}" else c.name
    }

    private fun methodKey(m: Il2CppMethodData): String =
        "${m.name}(${m.params.joinToString(",")})#${m.paramCount}"

    private fun normalizeOffset(offset: String?, fallbackPointer: String?): String? {
        val raw = when {
            !offset.isNullOrBlank() && offset != "0x0" && offset != "0x00" && offset != "0" -> offset
            !fallbackPointer.isNullOrBlank() && fallbackPointer != "0x0" && fallbackPointer != "0x00" -> fallbackPointer
            else -> return null
        }.trim()
        val parsed = parseHex(raw)
        if (parsed <= 0L) return null
        return "0x${java.lang.Long.toHexString(parsed)}"
    }

    private fun parseHex(hex: String): Long {
        val clean = hex.trim().removePrefix("0x").removePrefix("0X")
        return clean.toLongOrNull(16) ?: 0L
    }

    private fun formatHex(value: Long): String = "0x${java.lang.Long.toHexString(value)}"

    private fun formatHexLike(value: Long, templateLiteral: String): String {
        val digits = templateLiteral.removePrefix("0x").removePrefix("0X")
        val isUpper = digits.any { it in 'A'..'F' } && digits.none { it in 'a'..'f' }
        val raw = java.lang.Long.toHexString(value)
        return "0x${if (isUpper) raw.uppercase(Locale.US) else raw.lowercase(Locale.US)}"
    }

    private fun formatDelta(deltaBytes: Long): String =
        if (deltaBytes >= 0) "+0x${java.lang.Long.toHexString(deltaBytes)}"
        else "-0x${java.lang.Long.toHexString(-deltaBytes)}"

    private fun replaceHexToken(line: String, oldLiteral: String, newLiteral: String): String {
        return Regex("\\b${Regex.escape(oldLiteral)}\\b").replace(line, newLiteral)
    }
}
