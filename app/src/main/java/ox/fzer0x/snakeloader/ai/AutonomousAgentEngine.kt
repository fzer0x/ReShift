package ox.fzer0x.snakeloader.ai

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ox.fzer0x.snakeloader.FridaManager
import ox.fzer0x.snakeloader.LogManager
import ox.fzer0x.snakeloader.LogcatReader
import ox.fzer0x.snakeloader.data.TargetArchitecture
import ox.fzer0x.snakeloader.db.Il2CppDatabaseHelper
import ox.fzer0x.snakeloader.ui.viewmodels.AgentLogStep
import ox.fzer0x.snakeloader.ui.viewmodels.AutonomousAgentState
import ox.fzer0x.snakeloader.ui.viewmodels.Il2CppClassData
import ox.fzer0x.snakeloader.ui.viewmodels.Il2CppMethodData
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

data class UserEvaluationOutcome(
    val goalAchieved: Boolean,
    val refinedPrompt: String? = null
)

data class MonitoringResult(
    val error: String? = null,
    val hasSuccessLog: Boolean = false,
    val successLogMessage: String? = null,
    val fullConsoleLogs: String = "",
    val logcatLogs: String = "",
    val isAntiCheatDetected: Boolean = false
)

sealed class AgentTool {
    abstract val toolName: String
    abstract fun describeArguments(): String

    data class QueryDb(
        val keywords: List<String>,
        val offsets: List<String>,
        val limit: Int = 20
    ) : AgentTool() {
        override val toolName: String = "QueryDb"
        override fun describeArguments(): String =
            "keywords=${keywords.take(4)}, offsets=${offsets.take(3)}, limit=$limit"
    }

    data class ListModules(val packageName: String) : AgentTool() {
        override val toolName: String = "ListModules"
        override fun describeArguments(): String = "packageName=$packageName"
    }

    data class InspectMemory(val targetAddress: String, val length: Int = 64) : AgentTool() {
        override val toolName: String = "InspectMemory"
        override fun describeArguments(): String = "address=$targetAddress, length=$length"
    }

    data class DisassembleAt(
        val module: String,
        val rva: String,
        val count: Int = 24,
        val arch: String = "ARM64"
    ) : AgentTool() {
        override val toolName: String = "DisassembleAt"
        override fun describeArguments(): String = "module=$module, rva=$rva, count=$count, arch=$arch"
    }

    data class FindXrefs(
        val symbolOrString: String,
        val module: String? = null,
        val maxResults: Int = 25
    ) : AgentTool() {
        override val toolName: String = "FindXrefs"
        override fun describeArguments(): String =
            "query='$symbolOrString'${module?.let { ", module=$it" } ?: ""}, max=$maxResults"
    }

    data class RunAobScan(
        val pattern: String,
        val module: String? = null,
        val maxResults: Int = 20
    ) : AgentTool() {
        override val toolName: String = "RunAobScan"
        override fun describeArguments(): String =
            "pattern='${pattern.take(32)}'${module?.let { ", module=$it" } ?: ""}"
    }

    data class ScanAroundAnchor(
        val module: String? = null,
        val centerRva: String,
        val windowBytes: Int = 0x4000,
        val maxResults: Int = 20
    ) : AgentTool() {
        override val toolName: String = "ScanAroundAnchor"
        override fun describeArguments(): String =
            "centerRva=$centerRva${module?.let { ", module=$it" } ?: ""}, window=0x${Integer.toHexString(windowBytes)}"
    }

    data class ApplyAndVerifyPatch(
        val module: String,
        val rva: String,
        val patchBytesHex: String,
        val name: String = "AgentPatch",
        val targetArch: TargetArchitecture = TargetArchitecture.ARM64,
        val assembly: String? = null
    ) : AgentTool() {
        override val toolName: String = "ApplyAndVerifyPatch"
        override fun describeArguments(): String =
            "module=$module, rva=$rva, ${assembly?.let { "asm='$it'" } ?: "bytes=$patchBytesHex"}, arch=${targetArch.name}"
    }

    data class CompareCandidates(
        val module: String? = null,
        val rvas: List<String>,
        val maxInstructions: Int = 96
    ) : AgentTool() {
        override val toolName: String = "CompareCandidates"
        override fun describeArguments(): String =
            "rvas=[${rvas.take(6).joinToString(",")}]${module?.let { ", module=$it" } ?: ""}"
    }
}

enum class AgentExecutionMode(val label: String) {
    AUTO("Auto Select (Smart Spawn/Attach)"),
    SPAWN("Spawn Process (-f)"),
    ATTACH("Attach to Process (-n)")
}

class AutonomousAgentEngine(
    private val fridaManager: FridaManager,
    private val adaptiveLlmRouter: AdaptiveLlmRouter,
    private val aiAssistant: Il2CppAiAssistant
) {

    companion object {
        private const val TAG = "AutonomousAgentEngine"
        private const val MAX_TOOL_ROUNDS = 4
        var activeEngineInstance: WeakReference<AutonomousAgentEngine>? = null
    }

    private var agentJob: Job? = null

    private val _agentState = MutableStateFlow(AutonomousAgentState.IDLE)
    val agentState: StateFlow<AutonomousAgentState> = _agentState.asStateFlow()

    private val _agentLogs = MutableStateFlow<List<AgentLogStep>>(emptyList())
    val agentLogs: StateFlow<List<AgentLogStep>> = _agentLogs.asStateFlow()

    private val _currentIteration = MutableStateFlow(0)
    val currentIteration: StateFlow<Int> = _currentIteration.asStateFlow()

    private val _validatedScript = MutableStateFlow<String?>(null)
    val validatedScript: StateFlow<String?> = _validatedScript.asStateFlow()

    private val _streamingScript = MutableStateFlow<String?>(null)
    val streamingScript: StateFlow<String?> = _streamingScript.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _executionMode = MutableStateFlow(AgentExecutionMode.AUTO)
    val executionMode: StateFlow<AgentExecutionMode> = _executionMode.asStateFlow()

    private val _lastConsoleOutput = MutableStateFlow("")
    val lastConsoleOutput: StateFlow<String> = _lastConsoleOutput.asStateFlow()

    private val _lastSqlAstContext = MutableStateFlow("")
    val lastSqlAstContext: StateFlow<String> = _lastSqlAstContext.asStateFlow()

    private val _lastRepairDiagnosis = MutableStateFlow("")
    val lastRepairDiagnosis: StateFlow<String> = _lastRepairDiagnosis.asStateFlow()

    private val _toolExecutions = MutableStateFlow<List<AgentToolExecution>>(emptyList())
    val toolExecutions: StateFlow<List<AgentToolExecution>> = _toolExecutions.asStateFlow()

    private val _lastGeneratedRecipe = MutableStateFlow<ReShiftRecipe?>(null)
    val lastGeneratedRecipe: StateFlow<ReShiftRecipe?> = _lastGeneratedRecipe.asStateFlow()

    private val _lastAuditResolution = MutableStateFlow<AuditResolutionResult?>(null)
    val lastAuditResolution: StateFlow<AuditResolutionResult?> = _lastAuditResolution.asStateFlow()

    private val collectedAobSignatures = mutableListOf<RecipeAobSignature>()
    private val collectedVerifiedPatches = mutableListOf<RecipeMemoryPatch>()

    private var extensionTimeMs = 0L
    private var userEvaluationDeferred: CompletableDeferred<UserEvaluationOutcome>? = null
    // Monotonic run identifier so callbacks from a cancelled/previous run can NEVER pollute a new run
    private val activeRunId = AtomicLong(0L)

    private fun isActiveRun(runId: Long): Boolean = activeRunId.get() == runId && _isRunning.value

    fun setExecutionMode(mode: AgentExecutionMode) {
        _executionMode.value = mode
    }

    fun extendMonitoringWindow(additionalMs: Long = 15000L) {
        extensionTimeMs += additionalMs
        addLogStep("MONITOR", "Monitoring window extended by user (+${additionalMs / 1000}s). Please interact with target app...")
    }

    fun submitUserEvaluation(goalAchieved: Boolean, refinedPrompt: String? = null) {
        userEvaluationDeferred?.complete(UserEvaluationOutcome(goalAchieved, refinedPrompt))
    }

    fun reset() {
        activeRunId.incrementAndGet()
        adaptiveLlmRouter.cancelActiveOnDeviceGeneration()
        agentJob?.cancel()
        agentJob = null
        userEvaluationDeferred?.cancel()
        userEvaluationDeferred = null
        fridaManager.activeAgentEngine = null
        activeEngineInstance = null
        extensionTimeMs = 0L
        _isRunning.value = false
        _agentState.value = AutonomousAgentState.IDLE
        _currentIteration.value = 0
        _validatedScript.value = null
        _streamingScript.value = null
        _agentLogs.value = emptyList()
        _lastConsoleOutput.value = ""
        _lastSqlAstContext.value = ""
        _lastRepairDiagnosis.value = ""
        _toolExecutions.value = emptyList()
        _lastGeneratedRecipe.value = null
        collectedAobSignatures.clear()
        collectedVerifiedPatches.clear()
    }

    fun abort() {
        activeRunId.incrementAndGet()
        adaptiveLlmRouter.cancelActiveOnDeviceGeneration()
        agentJob?.cancel()
        agentJob = null
        userEvaluationDeferred?.cancel()
        userEvaluationDeferred = null
        fridaManager.activeAgentEngine = null
        activeEngineInstance = null
        _isRunning.value = false
        _agentState.value = AutonomousAgentState.ABORTED
        addLogStep("ABORT", "Autonomous AI Agent execution aborted by user (native inference interrupted & KV-cache invalidated).")
    }

    /**
     * Dedicated OFFSET_RESOLUTION pipeline for Snapshot Diff Audit broken native offsets.
     *
     * Unlike [startLoop] (which generates new cheat scripts and spawns/injects the target app),
     * this mode:
     * 1. Runs deterministic OOM-safe ARM64 pre-recon (ADRP+ADD string XREFs, BL call XREFs, anchor prologues)
     * 2. Executes a focused ReAct tool loop targeting `request.targetModule` (e.g. `libUE4.so` / `libil2cpp.so`)
     * 3. Parses structured ```resolution``` JSON output and verifies every RVA against the ELF binary
     * 4. Deterministically patches only the resolved RVAs + `// @aob:` tags into the original script
     */
    fun startAuditResolutionLoop(
        context: Context,
        scope: CoroutineScope,
        request: AuditResolutionRequest,
        selectedProvider: String = "GEMINI",
        dbHelper: Il2CppDatabaseHelper? = null,
        onTokenProgress: ((Int, String) -> Unit)? = null,
        onResolutionComplete: ((AuditResolutionResult) -> Unit)? = null
    ) {
        reset()
        _lastAuditResolution.value = null
        val runId = activeRunId.incrementAndGet()
        fridaManager.activeAgentEngine = this
        activeEngineInstance = WeakReference(this)
        _isRunning.value = true
        _agentState.value = AutonomousAgentState.EXECUTING_TOOLS

        agentJob = scope.launch(Dispatchers.IO) {
            try {
                if (selectedProvider == "ON_DEVICE_GGUF") {
                    adaptiveLlmRouter.clearOnDeviceKvCache()
                }
                runAuditResolutionPipeline(
                    runId = runId,
                    context = context,
                    request = request,
                    selectedProvider = selectedProvider,
                    dbHelper = dbHelper,
                    onTokenProgress = onTokenProgress,
                    onResolutionComplete = onResolutionComplete
                )
            } catch (_: CancellationException) {
                Log.i(TAG, "Audit resolution run #$runId cancelled cleanly.")
            } catch (e: Exception) {
                if (isActiveRun(runId)) {
                    Log.e(TAG, "Audit resolution error: ${e.message}", e)
                    addLogStep("ERROR", "Offset resolution error: ${e.message ?: e::class.java.simpleName}")
                    withContext(Dispatchers.Main) {
                        _agentState.value = AutonomousAgentState.FAILED_MAX_RETRIES
                        _isRunning.value = false
                    }
                }
            } finally {
                if (activeRunId.get() == runId) {
                    fridaManager.activeAgentEngine = null
                    activeEngineInstance = null
                }
            }
        }
    }

    private suspend fun runAuditResolutionPipeline(
        runId: Long,
        context: Context,
        request: AuditResolutionRequest,
        selectedProvider: String,
        dbHelper: Il2CppDatabaseHelper?,
        onTokenProgress: ((Int, String) -> Unit)?,
        onResolutionComplete: ((AuditResolutionResult) -> Unit)?
    ) {
        val modelLabel = when (selectedProvider) {
            "ON_DEVICE_GGUF" -> "Local Qwen GGUF (${adaptiveLlmRouter.getOnDeviceEngineInfo()})"
            "GEMINI" -> "Gemini Cloud"
            else -> selectedProvider
        }

        addLogStep(
            "INIT",
            "OFFSET_RESOLUTION Mode: Resolving ${request.brokenFindings.size} broken offset(s) in '${request.scriptName}' (${request.targetModule} @ ${request.targetPackage}) via $modelLabel."
        )

        val binaryContext = ox.fzer0x.snakeloader.decompiler.NativeBinaryContextCache.resolve(
            context = context,
            packageName = request.targetPackage,
            moduleName = request.targetModule
        )
        val soFile = binaryContext?.soFile

        // 1. Elite Deterministic Pre-Solver (JS Context + Spatial-Delta DB + 2-Hop ARM64 Call-Graph)
        val preReconStartMs = System.currentTimeMillis()
        val dumpedClasses = runCatching {
            dbHelper?.loadAllClassesForPackage(request.targetPackage).orEmpty()
        }.getOrDefault(emptyList())
        val baselineFingerprints = runCatching {
            dbHelper?.loadFunctionFingerprints(request.targetPackage, request.targetModule).orEmpty()
        }.getOrDefault(emptyList())

        val deterministicOutcome = EliteAutonomousOffsetSolver.solveDeterministically(
            request = request,
            allClasses = dumpedClasses,
            soFile = soFile,
            binaryContext = binaryContext,
            baselineFingerprints = baselineFingerprints,
            onLog = { msg -> addLogStep("RECON", msg) }
        )

        val preReconBlock = deterministicOutcome.enrichedPreReconBlock
        addLogStep(
            "RECON",
            "Elite Pre-Solver finished in ${System.currentTimeMillis() - preReconStartMs}ms: " +
                "${deterministicOutcome.autoResolved.size} auto-resolved deterministically, " +
                "${deterministicOutcome.remainingFindings.size} remaining for AI disambiguation.",
            preReconBlock.take(1500)
        )

        currentCoroutineContext().ensureActive()
        if (!isActiveRun(runId)) return

        // Fast-path: if 100% of broken offsets were deterministically solved & binary-verified, skip LLM completely!
        if (deterministicOutcome.remainingFindings.isEmpty() && deterministicOutcome.autoResolved.isNotEmpty()) {
            val finalEntries = deterministicOutcome.autoResolved
            val patchedScript = AuditOffsetResolutionPipeline.applyResolutionsToScript(
                baseScriptContent = request.baseScriptContent,
                entries = finalEntries,
                requireBinaryVerification = (soFile != null)
            )
            val resolvedCount = finalEntries.count { it.newRva != null }
            val verifiedCount = finalEntries.count { it.binaryVerified }
            val summaryLines = buildString {
                appendLine("=== ELITE AUTONOMOUS OFFSET RESOLUTION (${request.scriptName} @ ${request.targetModule}) ===")
                finalEntries.forEach { e ->
                    appendLine("[VERIFIED | ${e.confidence}] L${e.line} ${e.symbol}: ${e.oldRva} -> ${e.newRva}")
                    if (!e.aob.isNullOrBlank()) appendLine("    @aob: ${e.aob}")
                    if (e.evidence.isNotBlank()) appendLine("    Evidence: ${e.evidence}")
                }
            }.trim()

            val result = AuditResolutionResult(
                scriptId = request.scriptId,
                scriptName = request.scriptName,
                targetModule = request.targetModule,
                entries = finalEntries,
                patchedScriptContent = patchedScript,
                resolvedCount = resolvedCount,
                verifiedCount = verifiedCount,
                unresolvedCount = 0
            )
            withContext(Dispatchers.Main) {
                _lastAuditResolution.value = result
                _validatedScript.value = patchedScript
                _streamingScript.value = patchedScript
                _agentState.value = AutonomousAgentState.SUCCESS_VALIDATED
                _isRunning.value = false
            }
            addLogStep(
                "SUCCESS",
                "100% auto-resolved deterministically ($resolvedCount/$resolvedCount binary-verified, 0 LLM guesses needed). Tap Save Copy / Update Original to patch & re-audit.",
                summaryLines
            )
            onResolutionComplete?.invoke(result)
            return
        }

        // Only send the genuinely ambiguous remaining findings to the AI Agent
        val aiRequest = request.copy(brokenFindings = deterministicOutcome.remainingFindings)
        val isOnDevice = selectedProvider == "ON_DEVICE_GGUF"
        val basePrompt = AuditOffsetResolutionPipeline.buildResolutionPrompt(
            request = aiRequest,
            preReconBlock = preReconBlock,
            compactForOnDevice = isOnDevice
        )

        val toolExecutor = AgentToolExecutor(
            context = context,
            fridaManager = fridaManager,
            dbHelper = dbHelper,
            defaultModule = request.targetModule
        )

        // Dynamic tool budget scaled to remaining broken count (at least 6, up to 12)
        val maxRounds = maxOf(6, aiRequest.brokenFindings.size * 2).coerceAtMost(12)
        var activePrompt = basePrompt
        var lastResponse: Result<String> = Result.failure(IllegalStateException("No LLM response"))
        val accumulatedExecutions = mutableListOf<AgentToolExecution>()
        val seenToolSignatures = mutableSetOf<String>()

        withContext(Dispatchers.Main) {
            _agentState.value = AutonomousAgentState.GENERATING_INITIAL
        }

        for (round in 1..maxRounds) {
            currentCoroutineContext().ensureActive()
            if (!isActiveRun(runId)) return

            withContext(Dispatchers.Main) {
                _currentIteration.value = round
            }

            val gbnfEnabled = isOnDevice && fridaManager.settings.useGbnfGrammarConstrainedTooling
            val roundGrammar = when {
                !gbnfEnabled -> null
                round < maxRounds -> AgentGbnfGrammars.OFFSET_RESOLUTION_OR_TOOL_GRAMMAR
                else -> AgentGbnfGrammars.OFFSET_RESOLUTION_ONLY_GRAMMAR
            }
            val clearKvCache = (round == 1)

            val roundStartMs = System.currentTimeMillis()
            var firstTokenLogged = false
            var lastDecodeLogMs = 0L

            val guardedProgress: (Int, String) -> Unit = { tokens, text ->
                if (isActiveRun(runId)) {
                    val nowMs = System.currentTimeMillis()
                    if (tokens < 0) {
                        upsertLiveLogStep("PREFILL", "[Resolve Round $round/$maxRounds] $text")
                    } else {
                        _streamingScript.value = text
                        if (!firstTokenLogged) {
                            firstTokenLogged = true
                            val ttftSec = (nowMs - roundStartMs) / 1000.0
                            upsertLiveLogStep(
                                "DECODE",
                                String.format(Locale.US, "[Resolve Round $round/$maxRounds] First token (%.1fs) — analyzing binary evidence...", ttftSec)
                            )
                            lastDecodeLogMs = nowMs
                        } else if (nowMs - lastDecodeLogMs >= 1500L) {
                            lastDecodeLogMs = nowMs
                            val elapsedSec = ((nowMs - roundStartMs) / 1000.0).coerceAtLeast(0.1)
                            upsertLiveLogStep(
                                "DECODE",
                                String.format(Locale.US, "[Resolve Round $round/$maxRounds] Reasoning: %d tokens (%.1fs)...", tokens, elapsedSec)
                            )
                        }
                    }
                    onTokenProgress?.invoke(tokens, text)
                }
            }

            val llmResult = if (isOnDevice) {
                adaptiveLlmRouter.executeQwenForScriptGeneration(
                    context = context,
                    prompt = activePrompt,
                    systemInstruction = AuditOffsetResolutionPipeline.SYSTEM_INSTRUCTION,
                    gbnfGrammar = roundGrammar,
                    clearCache = clearKvCache,
                    onProgress = guardedProgress
                )
            } else {
                adaptiveLlmRouter.routeAndExecute(
                    context = context,
                    prompt = activePrompt,
                    systemInstruction = AuditOffsetResolutionPipeline.SYSTEM_INSTRUCTION,
                    selectedProviderSetting = selectedProvider,
                    gbnfGrammar = roundGrammar,
                    clearCache = clearKvCache,
                    onProgress = guardedProgress
                )
            }

            currentCoroutineContext().ensureActive()
            if (!isActiveRun(runId)) return

            lastResponse = llmResult
            if (llmResult.isFailure) break

            val rawOutput = llmResult.getOrThrow()
            val requestedTools = AgentToolParser.extractToolCalls(rawOutput)

            if (requestedTools.isEmpty() || round == maxRounds) {
                break
            }

            withContext(Dispatchers.Main) {
                _agentState.value = AutonomousAgentState.EXECUTING_TOOLS
            }

            var executedNewTool = false
            for (tool in requestedTools) {
                currentCoroutineContext().ensureActive()
                val sig = "${tool.toolName}:${tool.describeArguments()}"
                if (!seenToolSignatures.add(sig)) {
                    addLogStep("TOOL", "[Resolve Round $round/$maxRounds] Skipping duplicate tool $sig.")
                    continue
                }
                executedNewTool = true
                addLogStep("TOOL", "[Resolve Round $round/$maxRounds] Executing ${tool.toolName}(${tool.describeArguments()})...")
                val execution = toolExecutor.execute(tool, request.targetPackage)
                recordToolExecution(execution)
                accumulatedExecutions.add(execution)
            }

            val effectiveRound = if (!executedNewTool) maxRounds else round
            activePrompt = AuditOffsetResolutionPipeline.buildToolFollowUpPrompt(
                originalPrompt = basePrompt,
                toolExecutions = accumulatedExecutions,
                round = effectiveRound,
                maxRounds = maxRounds,
                compactForOnDevice = isOnDevice
            )

            withContext(Dispatchers.Main) {
                _agentState.value = AutonomousAgentState.GENERATING_INITIAL
            }
        }

        if (lastResponse.isFailure && deterministicOutcome.autoResolved.isEmpty()) {
            val err = lastResponse.exceptionOrNull()?.message ?: "Offset resolution failed"
            addLogStep("ERROR", "Offset resolution via $modelLabel failed: $err")
            withContext(Dispatchers.Main) {
                _agentState.value = AutonomousAgentState.FAILED_MAX_RETRIES
                _isRunning.value = false
            }
            return
        } else if (lastResponse.isFailure) {
            val err = lastResponse.exceptionOrNull()?.message ?: "LLM unavailable"
            addLogStep("WARN", "AI disambiguation skipped ($err) — preserving ${deterministicOutcome.autoResolved.size} deterministic binary-verified resolution(s).")
        }

        val parsedEntries = if (lastResponse.isSuccess) {
            AuditOffsetResolutionPipeline.parseResolutionOutput(lastResponse.getOrThrow())
        } else {
            emptyList()
        }

        if (parsedEntries.isEmpty() && deterministicOutcome.autoResolved.isEmpty()) {
            val err = lastResponse.exceptionOrNull()?.message ?: "Model did not emit a parseable ```resolution``` JSON block."
            addLogStep("WARN", "Offset resolution failed: $err", lastResponse.getOrNull()?.take(1200))
            withContext(Dispatchers.Main) {
                _agentState.value = AutonomousAgentState.FAILED_MAX_RETRIES
                _isRunning.value = false
            }
            return
        }

        // 2. Deterministic 3-Gate Verification Firewall (Provenance + Duplicate-Collapse + PT_LOAD ARM64 Prologue)
        withContext(Dispatchers.Main) {
            _agentState.value = AutonomousAgentState.PRE_VALIDATING
        }
        val observedRvas = deterministicOutcome.observedRvas + AuditOffsetResolutionPipeline.extractObservedRvas(
            preReconBlock,
            *accumulatedExecutions.map { it.output }.toTypedArray()
        )
        val knownRvaToSymbol = HashMap<Long, String>(dumpedClasses.size * 4)
        val knownFieldOffsets = HashMap<String, Long>(dumpedClasses.size * 4)
        for (cls in dumpedClasses) {
            val shortCls = cls.fullName.substringBefore('.').ifBlank { cls.name }
            for (m in cls.methods) {
                val rva = AuditResolutionRequest.parseHex(m.offset) ?: AuditResolutionRequest.parseHex(m.pointer) ?: continue
                if (rva > 0x10000L) knownRvaToSymbol.putIfAbsent(rva, "$shortCls.${m.name}")
            }
            for (f in cls.fields) {
                val fOff = AuditResolutionRequest.parseHex(f.offset) ?: continue
                if (fOff in 0x4L..0x10000L) {
                    knownFieldOffsets.putIfAbsent("$shortCls.${f.name}", fOff)
                }
            }
        }
        val findingKindsByLine = request.brokenFindings.associate { it.lineNumber to it.kind }
        val aiVerifiedEntries = AuditOffsetResolutionPipeline.verifyResolutionsAgainstBinary(
            entries = parsedEntries,
            soFile = soFile,
            observedEvidenceRvas = observedRvas,
            knownRvaToSymbol = knownRvaToSymbol,
            segmentMap = binaryContext?.segmentMap,
            findingKindsByLine = findingKindsByLine,
            knownFieldOffsets = knownFieldOffsets
        )

        // Merge deterministic auto-resolutions + AI-verified resolutions
        val mergedEntries = (deterministicOutcome.autoResolved + aiVerifiedEntries)
            .distinctBy { "${it.line}:${it.oldRva.uppercase(Locale.US)}" }
            .sortedBy { it.line }

        val patchedScript = AuditOffsetResolutionPipeline.applyResolutionsToScript(
            baseScriptContent = request.baseScriptContent,
            entries = mergedEntries,
            requireBinaryVerification = (soFile != null)
        )

        val resolvedCount = mergedEntries.count { it.newRva != null }
        val binaryVerifiedCount = mergedEntries.count { it.binaryVerified }
        val unresolvedCount = mergedEntries.count { it.newRva == null }

        val summaryLines = buildString {
            appendLine("=== OFFSET RESOLUTION REPORT (${request.scriptName} @ ${request.targetModule}) ===")
            mergedEntries.forEach { e ->
                val status = when {
                    e.newRva == null -> "UNRESOLVED"
                    e.binaryVerified -> "VERIFIED"
                    else -> "UNVERIFIED"
                }
                appendLine("[$status | ${e.confidence}] L${e.line} ${e.symbol}: ${e.oldRva} -> ${e.newRva ?: "null"}")
                if (!e.aob.isNullOrBlank()) appendLine("    @aob: ${e.aob}")
                if (e.verificationNote.isNotBlank()) appendLine("    Binary Check: ${e.verificationNote}")
                if (e.evidence.isNotBlank()) appendLine("    Evidence: ${e.evidence}")
            }
        }.trim()

        val result = AuditResolutionResult(
            scriptId = request.scriptId,
            scriptName = request.scriptName,
            targetModule = request.targetModule,
            entries = mergedEntries,
            patchedScriptContent = patchedScript,
            resolvedCount = resolvedCount,
            verifiedCount = binaryVerifiedCount,
            unresolvedCount = unresolvedCount
        )

        withContext(Dispatchers.Main) {
            _lastAuditResolution.value = result
            _validatedScript.value = patchedScript
            _streamingScript.value = patchedScript
            _agentState.value = if (resolvedCount > 0) AutonomousAgentState.SUCCESS_VALIDATED else AutonomousAgentState.FAILED_MAX_RETRIES
            _isRunning.value = false
        }

        addLogStep(
            if (resolvedCount > 0) "SUCCESS" else "WARN",
            "Offset Resolution finished: $resolvedCount resolved ($binaryVerifiedCount binary-verified: ${deterministicOutcome.autoResolved.size} deterministic + ${aiVerifiedEntries.count { it.binaryVerified }} AI), $unresolvedCount unresolved. Tap Apply/Save to update '${request.scriptName}' and re-audit.",
            summaryLines
        )
        onResolutionComplete?.invoke(result)
    }

    fun startLoop(
        context: Context,
        scope: CoroutineScope,
        targetPackage: String,
        userInstruction: String,
        targetClass: Il2CppClassData?,
        targetMethod: Il2CppMethodData?,
        allClasses: List<Il2CppClassData>,
        maxIterations: Int,
        cloudValidationEnabled: Boolean,
        injectionDelaySeconds: Int = 0,
        selectedProvider: String = "GEMINI",
        mode: AgentExecutionMode = AgentExecutionMode.AUTO,
        dbHelper: Il2CppDatabaseHelper? = null,
        onTokenProgress: ((Int, String) -> Unit)? = null,
        onScriptSaved: ((String) -> Unit)? = null
    ) {
        reset()
        val runId = activeRunId.incrementAndGet()
        _executionMode.value = mode
        fridaManager.activeAgentEngine = this
        activeEngineInstance = WeakReference(this)
        _isRunning.value = true
        _agentState.value = AutonomousAgentState.GENERATING_INITIAL

        try {
            LogcatReader.start()
        } catch (e: Exception) {
            Log.w(TAG, "LogcatReader start warning: ${e.message}")
        }

        agentJob = scope.launch(Dispatchers.IO) {
            try {
                if (selectedProvider == "ON_DEVICE_GGUF") {
                    adaptiveLlmRouter.clearOnDeviceKvCache()
                }
                runAutonomousPipeline(
                    runId = runId,
                    context = context,
                    targetPackage = targetPackage,
                    userInstruction = userInstruction,
                    targetClass = targetClass,
                    targetMethod = targetMethod,
                    allClasses = allClasses,
                    maxIterations = maxIterations,
                    cloudValidationEnabled = cloudValidationEnabled,
                    injectionDelaySeconds = injectionDelaySeconds,
                    selectedProvider = selectedProvider,
                    dbHelper = dbHelper,
                    onTokenProgress = onTokenProgress,
                    onScriptSaved = onScriptSaved
                )
            } catch (_: CancellationException) {
                Log.i(TAG, "Autonomous agent run #$runId cancelled cleanly.")
            } catch (e: Exception) {
                Log.e(TAG, "Autonomous agent run #$runId crashed unexpectedly", e)
                if (isActiveRun(runId)) {
                    addLogStep("ERROR", "Unexpected agent pipeline error: ${e.message ?: e.javaClass.simpleName}")
                    withContext(Dispatchers.Main) {
                        _agentState.value = AutonomousAgentState.FAILED_MAX_RETRIES
                        _isRunning.value = false
                    }
                }
            }
        }
    }

    private suspend fun runAutonomousPipeline(
        runId: Long,
        context: Context,
        targetPackage: String,
        userInstruction: String,
        targetClass: Il2CppClassData?,
        targetMethod: Il2CppMethodData?,
        allClasses: List<Il2CppClassData>,
        maxIterations: Int,
        cloudValidationEnabled: Boolean,
        injectionDelaySeconds: Int,
        selectedProvider: String,
        dbHelper: Il2CppDatabaseHelper?,
        onTokenProgress: ((Int, String) -> Unit)?,
        onScriptSaved: ((String) -> Unit)?
    ) {
        val modelLabel = when (selectedProvider) {
            "GEMINI" -> "Gemini Cloud API"
            "OLLAMA" -> "Local Ollama Engine"
            else -> "On-Device Qwen GGUF Engine"
        }

        // Deep symbol search in sql.db if allClasses list is empty
        val effectiveClasses = if (allClasses.isEmpty() && dbHelper != null && dbHelper.hasSavedDump(targetPackage)) {
            val (initialKeywords, initialOffsets) = extractDeepSearchKeywordsAndOffsets(userInstruction)
            val queried = dbHelper.searchSymbolsDeep(targetPackage, initialKeywords, initialOffsets, limit = 35)
            addLogStep("SQL_DB", "Queried sql.db (il2cpp_dumper.db) for '$targetPackage' matching keywords [${initialKeywords.take(5).joinToString(", ")}]: Found ${queried.size} AST classes.")
            queried
        } else {
            allClasses
        }

        val formattedAstInitial = formatSqlAstContext(effectiveClasses)
        _lastSqlAstContext.value = formattedAstInitial

        val classContextSummary = if (targetClass != null && targetMethod != null) {
            "Target: ${targetClass.fullName}::${targetMethod.name} at offset ${targetMethod.offset}"
        } else {
            "Target Classes: ${effectiveClasses.size} extracted C# Metadata AST"
        }
        addLogStep("INIT", "Initializing Autonomous Agent ($modelLabel) for target package: $targetPackage. Mode: ${_executionMode.value.label}. Context: $classContextSummary")

        val toolExecutor = AgentToolExecutor(context, fridaManager, dbHelper)
        val recipeManager = ReShiftRecipeManager(context)

        // AUTO-RECONNAISSANCE: If a specific target method with a valid RVA is selected,
        // disassemble its ARM64 prologue & extract an AOB signature before LLM generation.
        var preReconBlock = ""
        val validTargetOffset = targetMethod?.offset?.takeIf {
            it.isNotBlank() && it != "0x0" && it != "0x00"
        }
        if (validTargetOffset != null) {
            withContext(Dispatchers.Main) {
                _agentState.value = AutonomousAgentState.EXECUTING_TOOLS
            }
            val autoDisasmTool = AgentTool.DisassembleAt(
                module = "libil2cpp.so",
                rva = validTargetOffset,
                count = 24
            )
            addLogStep("TOOL", "[Pre-Recon] Auto-executing DisassembleAt(${autoDisasmTool.describeArguments()})...")
            val reconExec = toolExecutor.execute(autoDisasmTool, targetPackage)
            recordToolExecution(reconExec)
            if (reconExec.success) {
                preReconBlock = "\n\n### PRE-RECONNAISSANCE ARM64 DISASSEMBLY & AOB FOR TARGET METHOD (${targetClass?.fullName}::${targetMethod.name} @ $validTargetOffset):\n${reconExec.output}\n"
            }
        }

        // STEP 1: REAL-TIME STREAMING CANDIDATE GENERATION (WITH REACT TOOL-CALLING LOOP)
        withContext(Dispatchers.Main) {
            _agentState.value = AutonomousAgentState.GENERATING_INITIAL
        }
        val isOnDeviceProvider = selectedProvider == "ON_DEVICE_GGUF"
        val promptBuildStartMs = System.currentTimeMillis()
        addLogStep("PROMPT", "Ranking ${effectiveClasses.size} IL2CPP classes & building ${if (isOnDeviceProvider) "compact On-Device" else "full"} prompt...")

        val baseInitialPrompt = if (targetClass != null && targetMethod != null) {
            aiAssistant.buildPrompt(targetPackage, targetClass, targetMethod, AiGoalPreset.CUSTOM, userInstruction)
        } else {
            aiAssistant.buildGlobalPrompt(
                targetPackage = targetPackage,
                allClasses = effectiveClasses,
                userInstruction = userInstruction,
                compactForOnDevice = isOnDeviceProvider
            )
        }
        val initialPrompt = baseInitialPrompt + preReconBlock
        val promptBuildMs = System.currentTimeMillis() - promptBuildStartMs
        addLogStep(
            "GENERATE",
            "Prompt ready (${initialPrompt.length} chars, built in ${promptBuildMs}ms). Dispatching to $modelLabel..."
        )

        val genResult = executeLlmWithToolLoop(
            runId = runId,
            context = context,
            basePrompt = initialPrompt,
            selectedProvider = selectedProvider,
            targetPackage = targetPackage,
            toolExecutor = toolExecutor,
            onTokenProgress = onTokenProgress
        )

        currentCoroutineContext().ensureActive()
        if (!isActiveRun(runId)) return

        if (genResult.isFailure) {
            val err = genResult.exceptionOrNull()?.message ?: "Script generation failed"
            addLogStep("ERROR", "Script generation via $modelLabel failed: $err")
            withContext(Dispatchers.Main) {
                _agentState.value = AutonomousAgentState.FAILED_MAX_RETRIES
                _isRunning.value = false
            }
            return
        }

        var currentScript = aiAssistant.extractJsCode(genResult.getOrThrow())

        // Post-validation: If target is CSR2 or explicit 50M budget request, auto-upgrade template architecture
        val isExplicitBudgetRequest = userInstruction.contains("budget", ignoreCase = true) ||
            userInstruction.contains("50m", ignoreCase = true) ||
            userInstruction.contains("50,000,000", ignoreCase = true) ||
            userInstruction.contains("50000000", ignoreCase = true)
        if (targetPackage.contains("csr", ignoreCase = true) || isExplicitBudgetRequest) {
            if (!currentScript.contains("initIl2cppApi") || !currentScript.contains("applySmartPatch")) {
                addLogStep("UPGRADE", "Auto-upgrading Frida script to Senior Pro Mod Architecture for $targetPackage...")
                currentScript = aiAssistant.getSeniorTemplateScript(currentScript, userInstruction, targetPackage)
            }
        }

        _streamingScript.value = currentScript
        addLogStep("GENERATE", "Candidate script generated by $modelLabel successfully.", currentScript)

        // STEP 2: CLOUD PRE-VALIDATION STATIC ANALYSIS
        if (cloudValidationEnabled) {
            withContext(Dispatchers.Main) {
                _agentState.value = AutonomousAgentState.PRE_VALIDATING
            }
            addLogStep("VALIDATE", "Gemini Cloud performing static analysis & pointer guard validation...")

            val cloudValPrompt = aiAssistant.buildCloudValidationPrompt(currentScript, targetPackage)
            val valResult = adaptiveLlmRouter.routeAndExecute(
                context = context,
                prompt = cloudValPrompt,
                systemInstruction = Il2CppAiAssistant.SYSTEM_INSTRUCTION,
                selectedProviderSetting = "GEMINI",
                onProgress = { tokens, text ->
                    _streamingScript.value = text
                    onTokenProgress?.invoke(tokens, text)
                }
            )

            if (valResult.isSuccess) {
                currentScript = aiAssistant.extractJsCode(valResult.getOrThrow())
                _streamingScript.value = currentScript
                addLogStep("VALIDATE", "Gemini Cloud static analysis completed cleanly.", currentScript)
            } else {
                addLogStep("VALIDATE", "Cloud pre-validation skipped due to network, continuing with candidate.")
            }
        }

        // STEP 3: CLOSED-LOOP INJECTION, DUAL-STREAM MONITORING & SENIOR AUTO-REPAIR
        var iteration = 1
        while (_isRunning.value) {
            if (maxIterations in 1 until iteration) {
                withContext(Dispatchers.Main) {
                    _agentState.value = AutonomousAgentState.FAILED_MAX_RETRIES
                    _isRunning.value = false
                }
                addLogStep("ERROR", "Maximum number of attempts ($maxIterations) reached. Loop stopped.")
                break
            }

            withContext(Dispatchers.Main) {
                _currentIteration.value = iteration
                _agentState.value = AutonomousAgentState.INJECTING
            }

            val iterTag = if (maxIterations > 0) "#$iteration / $maxIterations" else "#$iteration (Unlimited)"

            var scriptToInject = currentScript
            if (injectionDelaySeconds > 0) {
                val delayMs = injectionDelaySeconds * 1000
                addLogStep("TIMER", "[Iteration $iterTag] Delayed Injection Active: Delaying hook activation for $injectionDelaySeconds second(s)...")
                scriptToInject = """
console.log("[AGENT_STATUS] SCRIPT_LOADED: Frida injected. Waiting ${injectionDelaySeconds}s timer before hooking...");
setTimeout(function() {
    console.log("[TIMER] Injection timer expired (${injectionDelaySeconds}s). Activating IL2CPP hooks now...");
    $currentScript
}, $delayMs);
                """.trimIndent()
            }

            val validation = JsSyntaxValidator.validateAndSanitize(scriptToInject)
            scriptToInject = validation.sanitizedScript
            if (!validation.isValid) {
                addLogStep("SYNTAX_WARN", "[Iteration $iterTag] Pre-flight JS validator detected syntax error: ${validation.errorMessage}. Running automatic pre-injection repair...")
                val syntaxFixPrompt = """
The generated Frida JavaScript script has a syntax error before injection:
ERROR: ${validation.errorMessage}

BROKEN SCRIPT:
```javascript
$currentScript
```

Fix ONLY the syntax error (close all brackets/strings/blocks cleanly) and return the complete, valid Frida JavaScript inside ```javascript ... ```.
                """.trimIndent()
                val syntaxFixRes = adaptiveLlmRouter.routeAndExecute(
                    context = context,
                    prompt = syntaxFixPrompt,
                    systemInstruction = if (selectedProvider == "ON_DEVICE_GGUF") {
                        Il2CppAiAssistant.COMPACT_ON_DEVICE_SYSTEM_INSTRUCTION
                    } else {
                        Il2CppAiAssistant.SYSTEM_INSTRUCTION
                    },
                    selectedProviderSetting = selectedProvider,
                    gbnfGrammar = if (selectedProvider == "ON_DEVICE_GGUF") AgentGbnfGrammars.FRIDA_SCRIPT_ONLY_GRAMMAR else null,
                    clearCache = true,
                    onProgress = { tokens, text ->
                        if (isActiveRun(runId)) {
                            if (tokens >= 0) _streamingScript.value = text
                            onTokenProgress?.invoke(tokens, text)
                        }
                    }
                )
                currentCoroutineContext().ensureActive()
                if (!isActiveRun(runId)) return
                if (syntaxFixRes.isSuccess) {
                    val repaired = aiAssistant.extractJsCode(syntaxFixRes.getOrThrow())
                    val recheck = JsSyntaxValidator.validateAndSanitize(repaired)
                    if (recheck.isValid) {
                        currentScript = recheck.sanitizedScript
                        scriptToInject = if (injectionDelaySeconds > 0) {
                            val delayMs = injectionDelaySeconds * 1000
                            """
console.log("[AGENT_STATUS] SCRIPT_LOADED: Frida injected. Waiting ${injectionDelaySeconds}s timer before hooking...");
setTimeout(function() {
    console.log("[TIMER] Injection timer expired (${injectionDelaySeconds}s). Activating IL2CPP hooks now...");
    $currentScript
}, $delayMs);
                            """.trimIndent()
                        } else {
                            currentScript
                        }
                        _streamingScript.value = currentScript
                        addLogStep("SYNTAX_OK", "[Iteration $iterTag] Pre-flight syntax auto-repair succeeded cleanly.")
                    } else {
                        addLogStep("SYNTAX_WARN", "[Iteration $iterTag] Pre-flight syntax repair still has warning: ${recheck.errorMessage}")
                    }
                }
            }

            // Release on-device GGUF model (~1.5-2.2 GB native RSS) before handing focus to target game
            // so Android lmkd does not kill ReShift while the game is running in foreground.
            if (adaptiveLlmRouter.unloadOnDeviceModel("pre_injection_handover")) {
                addLogStep("MEMORY", "[Iteration $iterTag] Unloaded local GGUF model from RAM before target app handover to prevent LMKD kill.")
            }

            // Determine execution strategy: SPAWN (-f) or ATTACH (-n)
            val activeMode = _executionMode.value
            val useAttach = when (activeMode) {
                AgentExecutionMode.ATTACH -> true
                AgentExecutionMode.SPAWN -> false
                AgentExecutionMode.AUTO -> (iteration > 1) // Switch to attach if retry occurs after initial spawn
            }

            val modeName = if (useAttach) "ATTACH (-n)" else "SPAWN (-f)"
            addLogStep("INJECT", "[Iteration $iterTag] Mode $modeName: Injecting Frida script into $targetPackage...")

            val startFridaLogId = LogManager.fridaLogs.maxOfOrNull { it.id } ?: 0L
            val startLogcatId = LogManager.logcatEntries.maxOfOrNull { it.id } ?: 0L

            val attachSuccess = if (useAttach) {
                fridaManager.attachToRunningProcess(targetPackage, scriptToInject)
            } else {
                fridaManager.executeScriptContent(targetPackage, scriptToInject)
            }

            if (!attachSuccess) {
                addLogStep("WARN", "[Iteration $iterTag] $modeName injection failed. Attempting fallback mode...")
                val fallbackSuccess = if (useAttach) {
                    fridaManager.executeScriptContent(targetPackage, scriptToInject)
                } else {
                    fridaManager.attachToRunningProcess(targetPackage, scriptToInject)
                }
                if (!fallbackSuccess) {
                    addLogStep("ERROR", "[Iteration $iterTag] Both SPAWN and ATTACH injection attempts failed.")
                }
            } else {
                addLogStep("INJECT", "[Iteration $iterTag] Injection successful via $modeName.")
            }

            // MONITORING PHASE (Dynamic observation window with Dual Stream Log Fusion)
            withContext(Dispatchers.Main) {
                _agentState.value = AutonomousAgentState.TESTING_AND_MONITORING
            }
            addLogStep("MONITOR", "[Iteration $iterTag] Monitoring live Frida console & Logcat streams for `[AGENT_STATUS] SUCCESS` (15s window). Please interact with target app...")

            val monitorRes = monitorDualStreamLogs(startFridaLogId, startLogcatId, durationMs = 15000)

            _lastConsoleOutput.value = monitorRes.fullConsoleLogs
            val consoleLineCount = monitorRes.fullConsoleLogs.lines().filter { it.isNotBlank() }.size
            addLogStep("CONSOLE", "[Iteration $iterTag] Captured $consoleLineCount lines of Frida Console Output for AI Agent analysis.")

            // AUTO-RECOVERY CLEANUP ON SESSION DETACH / PROCESS CRASH
            if (monitorRes.error != null && (monitorRes.error.contains("failed", ignoreCase = true) || monitorRes.error.contains("crashed", ignoreCase = true) || monitorRes.error.contains("SIGSEGV", ignoreCase = true))) {
                addLogStep("RECOVERY", "Session crash detected (${monitorRes.error}). Cleaning up Frida session...")
                fridaManager.stopScript(keepServer = true)
            }

            // INTERACTIVE USER EVALUATION STEP (YES / NO + OPTIONAL REFINED PROMPT)
            withContext(Dispatchers.Main) {
                _agentState.value = AutonomousAgentState.WAITING_USER_EVALUATION
            }
            addLogStep("EVALUATE", "[Attempt $iterTag] Injection completed. Waiting for developer evaluation: Was your goal in the game achieved?")

            val evalDeferred = CompletableDeferred<UserEvaluationOutcome>()
            userEvaluationDeferred = evalDeferred

            val userOutcome = evalDeferred.await()
            userEvaluationDeferred = null

            if (userOutcome.goalAchieved) {
                // Build & persist versioned `.rshift` recipe bundle automatically on verified success
                val targetMeta = recipeManager.buildTargetMetadata(
                    packageName = targetPackage,
                    engineType = "IL2CPP",
                    primaryModule = "libil2cpp.so",
                    targetClass = targetClass?.fullName,
                    targetMethod = targetMethod?.name,
                    targetOffsetHex = targetMethod?.offset?.takeIf { it.isNotBlank() && it != "0x0" }
                )
                val recipeName = buildString {
                    if (targetClass != null && targetMethod != null) {
                        append("${targetClass.name}_${targetMethod.name}")
                    } else {
                        append(userInstruction.take(36).ifBlank { "Autonomous_Mod" })
                    }
                }
                val generatedRecipe = ReShiftRecipe(
                    name = recipeName,
                    description = userInstruction,
                    tags = buildList {
                        add("autonomous-agent")
                        add(targetMeta.engineType.lowercase(Locale.US))
                        if (collectedAobSignatures.isNotEmpty()) add("aob-resilient")
                        if (collectedVerifiedPatches.isNotEmpty()) add("native-patch")
                    },
                    target = targetMeta,
                    aobSignatures = collectedAobSignatures.distinctBy { "${it.moduleName}:${it.patternHex}" },
                    patches = collectedVerifiedPatches.distinctBy { "${it.moduleName}:${it.rvaOffsetHex}:${it.patchBytesHex}" },
                    fridaScript = currentScript,
                    toolAuditTrail = _toolExecutions.value.map { it.toAuditRecord() },
                    agentMetadata = RecipeAgentMetadata(
                        goal = userInstruction,
                        provider = selectedProvider,
                        iterationsUsed = iteration,
                        executionMode = _executionMode.value.name,
                        injectionDelaySeconds = injectionDelaySeconds,
                        validatedByUser = true
                    )
                ).withComputedChecksum()

                val savedFile = runCatching { recipeManager.saveRecipe(generatedRecipe) }.getOrNull()

                withContext(Dispatchers.Main) {
                    _lastGeneratedRecipe.value = generatedRecipe
                    _agentState.value = AutonomousAgentState.SUCCESS_VALIDATED
                    _validatedScript.value = currentScript
                    _streamingScript.value = currentScript
                    _isRunning.value = false
                }
                addLogStep(
                    "SUCCESS",
                    "[SUCCESS] Script confirmed & `.rshift` recipe saved${savedFile?.let { " (${it.name})" } ?: ""} " +
                        "[${generatedRecipe.aobSignatures.size} AOBs, ${generatedRecipe.patches.size} patches, ${generatedRecipe.toolAuditTrail.size} tool calls]!",
                    currentScript
                )
                onScriptSaved?.invoke(currentScript)
                break
            } else {
                addLogStep("WARN", "[Attempt $iterTag] Developer feedback: Game goal not yet achieved.")

                if (maxIterations in 1..iteration) {
                    withContext(Dispatchers.Main) {
                        _agentState.value = AutonomousAgentState.FAILED_MAX_RETRIES
                        _isRunning.value = false
                    }
                    addLogStep("ERROR", "Maximum number of attempts ($maxIterations) reached. Loop stopped.")
                    break
                }

                // SENIOR REPAIR WITH USER REFINED PROMPT, FULL CONSOLE OUTPUT & DYNAMIC SQL DB SYMBOL SEARCH
                withContext(Dispatchers.Main) {
                    _agentState.value = AutonomousAgentState.CORRECTING_SCRIPT
                }

                // Extract keywords AND hex offsets from instruction, feedback, error, console output, and original script
                val (repairKeywords, repairOffsets) = extractDeepSearchKeywordsAndOffsets(
                    userInstruction,
                    userOutcome.refinedPrompt,
                    monitorRes.error,
                    monitorRes.fullConsoleLogs,
                    currentScript
                )

                // Query sql.db for matching C# classes, methods, and field offsets
                val sqlAstClasses = if (dbHelper != null && dbHelper.hasSavedDump(targetPackage)) {
                    val dbResults = dbHelper.searchSymbolsDeep(targetPackage, repairKeywords, repairOffsets, limit = 25)
                    addLogStep("SQL_DB", "[Attempt #$iteration] Queried sql.db (il2cpp_dumper.db) for symbols [${repairKeywords.take(4).joinToString(", ")}] & offsets [${repairOffsets.take(3).joinToString(", ")}] -> Loaded ${dbResults.size} AST classes.")
                    dbResults
                } else {
                    effectiveClasses
                }

                val sqlAstContext = formatSqlAstContext(sqlAstClasses)
                _lastSqlAstContext.value = sqlAstContext

                val feedbackSummary = if (!userOutcome.refinedPrompt.isNullOrBlank()) {
                    "DEVELOPER FEEDBACK: ${userOutcome.refinedPrompt}"
                } else {
                    "Script injected, but game value/budget has not changed in app UI."
                }

                val diagnosisSummary = "Attempt #$iteration Analysis: ${monitorRes.error ?: "Hook executed without altering game state"}. Repairing script via $modelLabel..."
                _lastRepairDiagnosis.value = diagnosisSummary
                addLogStep("FIX", "[Attempt #$iteration -> #${iteration + 1}] Senior AI Agent analyzing Frida Console Output & sql.db to repair script...")

                val fixPrompt = aiAssistant.buildAutonomousCorrectionPrompt(
                    originalScript = currentScript,
                    errorLog = monitorRes.error ?: feedbackSummary,
                    fullConsoleLogs = monitorRes.fullConsoleLogs,
                    logcatLogs = monitorRes.logcatLogs,
                    sqlAstContext = sqlAstContext,
                    targetPackage = targetPackage,
                    iteration = iteration,
                    maxIterations = maxIterations,
                    userFeedback = userOutcome.refinedPrompt
                )

                val fixResult = executeLlmWithToolLoop(
                    runId = runId,
                    context = context,
                    basePrompt = fixPrompt,
                    selectedProvider = selectedProvider,
                    targetPackage = targetPackage,
                    toolExecutor = toolExecutor,
                    onTokenProgress = onTokenProgress
                )

                currentCoroutineContext().ensureActive()
                if (!isActiveRun(runId)) return

                if (fixResult.isSuccess) {
                    currentScript = aiAssistant.extractJsCode(fixResult.getOrThrow())
                    if (monitorRes.isAntiCheatDetected) {
                        addLogStep("STEALTH_GUARD", "Anti-Cheat crash detected in attempt #$iteration. Auto-injecting ReShift Anti-Cheat Stealth Guard...")
                        currentScript = applyStealthGuard(currentScript)
                    }
                    _streamingScript.value = currentScript
                    addLogStep("FIX", "[Attempt #$iteration] Revised Senior Frida script generated cleanly.", currentScript)
                } else {
                    val fixErr = fixResult.exceptionOrNull()?.message ?: "Revision request failed"
                    addLogStep("ERROR", "$modelLabel revision request failed: $fixErr")
                }
                iteration++
            }
        }
    }

    /**
     * Executes an LLM request with an autonomous ReAct tool-calling loop.
     * If the model emits ```tool_call``` blocks instead of final JS, executes the requested
     * reverse engineering tools ([AgentTool]) and feeds accumulated verified observations back to the LLM.
     *
     * For local GGUF models (`ON_DEVICE_GGUF`):
     * - Round 1 always wipes KV-cache (`clearCache = true`) so no stale/aborted tokens can ever bleed in.
     * - Rounds 2..N reuse the shared system + base prompt prefix (`clearCache = false`) for fast prefill.
     * - Uses compact on-device system instruction + native llama.cpp GBNF grammar constraints.
     * - Deduplicates repeated tool calls to prevent small models from looping.
     */
    private suspend fun executeLlmWithToolLoop(
        runId: Long,
        context: Context,
        basePrompt: String,
        selectedProvider: String,
        targetPackage: String,
        toolExecutor: AgentToolExecutor,
        onTokenProgress: ((Int, String) -> Unit)?
    ): Result<String> {
        var activePrompt = basePrompt
        var lastResponse: Result<String> = Result.failure(IllegalStateException("No LLM response"))
        val accumulatedExecutions = mutableListOf<AgentToolExecution>()
        val seenToolSignatures = mutableSetOf<String>()

        for (round in 1..MAX_TOOL_ROUNDS) {
            currentCoroutineContext().ensureActive()
            if (!isActiveRun(runId)) {
                return Result.failure(CancellationException("Agent run #$runId aborted"))
            }

            val isOnDevice = selectedProvider == "ON_DEVICE_GGUF"
            val gbnfEnabled = isOnDevice && fridaManager.settings.useGbnfGrammarConstrainedTooling
            val roundGrammar = when {
                !gbnfEnabled -> null
                round < MAX_TOOL_ROUNDS -> AgentGbnfGrammars.TOOL_CALL_OR_SCRIPT_GRAMMAR
                else -> AgentGbnfGrammars.FRIDA_SCRIPT_ONLY_GRAMMAR
            }
            val systemPrompt = if (isOnDevice) {
                Il2CppAiAssistant.COMPACT_ON_DEVICE_SYSTEM_INSTRUCTION
            } else {
                Il2CppAiAssistant.SYSTEM_INSTRUCTION
            }
            // Round 1 ALWAYS starts from a clean KV-cache; subsequent rounds in the SAME run reuse the prompt prefix
            val clearKvCache = (round == 1)

            if (roundGrammar != null) {
                val modeLabel = if (round < MAX_TOOL_ROUNDS) "tool_call | javascript" else "javascript-only"
                addLogStep(
                    "GBNF",
                    "[Round $round/$MAX_TOOL_ROUNDS] Grammar-constrained decoding active ($modeLabel, freshKV=$clearKvCache) via ${adaptiveLlmRouter.getOnDeviceEngineInfo()}."
                )
            }

            val roundStartMs = System.currentTimeMillis()
            var loggedFirstToken = false
            var lastDecodeLogMs = 0L

            val guardedProgress: (Int, String) -> Unit = { tokens, text ->
                if (isActiveRun(runId)) {
                    if (tokens < 0) {
                        // tokens < 0 carries live native engine phase telemetry (model load, tokenize, prefill %, GBNF compile)
                        upsertLiveLogStep("PREFILL", "[Round $round/$MAX_TOOL_ROUNDS] $text")
                    } else {
                        _streamingScript.value = text
                        val nowMs = System.currentTimeMillis()
                        if (!loggedFirstToken) {
                            loggedFirstToken = true
                            val ttftSec = (nowMs - roundStartMs) / 1000.0
                            addLogStep(
                                "DECODE",
                                String.format(Locale.US, "[Round $round/$MAX_TOOL_ROUNDS] First token received (TTFT: %.1fs) — coding Frida script...", ttftSec)
                            )
                            lastDecodeLogMs = nowMs
                        } else if (nowMs - lastDecodeLogMs >= 1500L) {
                            lastDecodeLogMs = nowMs
                            val decodeSec = ((nowMs - roundStartMs) / 1000.0).coerceAtLeast(0.1)
                            upsertLiveLogStep(
                                "DECODE",
                                String.format(Locale.US, "[Round $round/$MAX_TOOL_ROUNDS] Generating code: %d tokens (%.1fs elapsed)...", tokens, decodeSec)
                            )
                        }
                    }
                    onTokenProgress?.invoke(tokens, text)
                }
            }

            val llmResult = if (isOnDevice) {
                adaptiveLlmRouter.executeQwenForScriptGeneration(
                    context = context,
                    prompt = activePrompt,
                    systemInstruction = systemPrompt,
                    gbnfGrammar = roundGrammar,
                    clearCache = clearKvCache,
                    onProgress = guardedProgress
                )
            } else {
                adaptiveLlmRouter.routeAndExecute(
                    context = context,
                    prompt = activePrompt,
                    systemInstruction = systemPrompt,
                    selectedProviderSetting = selectedProvider,
                    gbnfGrammar = roundGrammar,
                    clearCache = clearKvCache,
                    onProgress = guardedProgress
                )
            }

            currentCoroutineContext().ensureActive()
            if (!isActiveRun(runId)) {
                return Result.failure(CancellationException("Agent run #$runId aborted"))
            }

            lastResponse = llmResult
            if (llmResult.isFailure) return llmResult

            val rawOutput = llmResult.getOrThrow()
            val requestedTools = AgentToolParser.extractToolCalls(rawOutput)

            // If no tool calls were requested, or we already hit the final round, return this response as script output
            if (requestedTools.isEmpty() || round == MAX_TOOL_ROUNDS) {
                return llmResult
            }

            withContext(Dispatchers.Main) {
                _agentState.value = AutonomousAgentState.EXECUTING_TOOLS
            }

            var executedNewTool = false
            for (tool in requestedTools) {
                currentCoroutineContext().ensureActive()
                val sig = "${tool.toolName}:${tool.describeArguments()}"
                if (!seenToolSignatures.add(sig)) {
                    addLogStep("TOOL", "[Tool Round $round/$MAX_TOOL_ROUNDS] Skipping duplicate tool call $sig (already observed).")
                    continue
                }
                executedNewTool = true
                addLogStep("TOOL", "[Tool Round $round/$MAX_TOOL_ROUNDS] Executing ${tool.toolName}(${tool.describeArguments()})...")
                val execution = toolExecutor.execute(tool, targetPackage)
                recordToolExecution(execution)
                accumulatedExecutions.add(execution)
            }

            // If every requested tool was a duplicate, force final script generation on the next round
            val effectiveRoundForPrompt = if (!executedNewTool) MAX_TOOL_ROUNDS else round
            activePrompt = aiAssistant.buildToolObservationFollowUpPrompt(
                originalPrompt = basePrompt,
                toolExecutions = accumulatedExecutions,
                round = effectiveRoundForPrompt,
                maxRounds = MAX_TOOL_ROUNDS
            )

            withContext(Dispatchers.Main) {
                _agentState.value = AutonomousAgentState.GENERATING_INITIAL
            }
        }

        return lastResponse
    }

    /**
     * Allows power users or UI controls to execute any [AgentTool] directly and record its telemetry.
     */
    suspend fun executeManualTool(
        context: Context,
        targetPackage: String,
        tool: AgentTool,
        dbHelper: Il2CppDatabaseHelper?
    ): AgentToolExecution {
        val executor = AgentToolExecutor(context, fridaManager, dbHelper)
        addLogStep("TOOL", "[Manual Tool] Executing ${tool.toolName}(${tool.describeArguments()})...")
        val result = executor.execute(tool, targetPackage)
        recordToolExecution(result)
        return result
    }

    private fun recordToolExecution(execution: AgentToolExecution) {
        _toolExecutions.value = _toolExecutions.value + execution
        execution.discoveredAob?.let { aob ->
            if (collectedAobSignatures.none { it.moduleName == aob.moduleName && it.patternHex == aob.patternHex }) {
                collectedAobSignatures.add(aob)
            }
        }
        execution.appliedPatch?.let { patch ->
            collectedVerifiedPatches.removeAll { it.moduleName == patch.moduleName && it.rvaOffsetHex == patch.rvaOffsetHex }
            collectedVerifiedPatches.add(patch)
        }
        val statusTag = if (execution.success) "OK" else "FAIL"
        addLogStep(
            "TOOL",
            "[${execution.toolName}] $statusTag (${execution.durationMs}ms) — ${execution.argumentsSummary}",
            execution.output.take(1200)
        )
    }

    private suspend fun monitorDualStreamLogs(
        startFridaLogId: Long,
        startLogcatId: Long,
        durationMs: Long
    ): MonitoringResult = withContext(Dispatchers.IO) {
        var endTime = System.currentTimeMillis() + durationMs
        var detectedSuccessLog: String? = null
        var detectedError: String? = null

        while (System.currentTimeMillis() < endTime) {
            if (extensionTimeMs > 0L) {
                endTime += extensionTimeMs
                extensionTimeMs = 0L
            }

            // Stream 1: Frida JS Console Logs
            val newFridaLogs = LogManager.fridaLogs.filter { it.id > startFridaLogId }

            // Check for Exceptions / Syntax Errors / Crash Signals in Frida Console
            val fridaError = newFridaLogs.find { entry ->
                val msg = entry.message
                msg.contains("SyntaxError", ignoreCase = true) ||
                msg.contains("Unexpected token", ignoreCase = true) ||
                msg.contains("Unexpected identifier", ignoreCase = true) ||
                msg.contains("ReferenceError", ignoreCase = true) ||
                msg.contains("TypeError", ignoreCase = true) ||
                msg.contains("Access violation", ignoreCase = true) ||
                msg.contains("Null pointer", ignoreCase = true) ||
                msg.contains("Error:", ignoreCase = true) ||
                msg.contains("Exception", ignoreCase = true) ||
                msg.contains("Error in Interceptor", ignoreCase = true) ||
                msg.contains("crashed", ignoreCase = true) ||
                msg.contains("SIGSEGV", ignoreCase = true) ||
                msg.contains("cannot read property", ignoreCase = true) ||
                msg.contains("is not a function", ignoreCase = true) ||
                msg.contains("Invalid address", ignoreCase = true) ||
                msg.contains("Process terminated", ignoreCase = true)
            }
            if (fridaError != null && detectedError == null) {
                detectedError = "Frida JS Exception/SyntaxError: ${fridaError.message}"
            }

            // Check for Execution Intercept Signals
            val successEntry = newFridaLogs.find { entry ->
                val msg = entry.message
                val isInterceptSignal = msg.contains("[AGENT_STATUS] SUCCESS", ignoreCase = true) ||
                                        msg.contains("[+] Intercepted", ignoreCase = true) ||
                                        msg.contains("✓ Resolved:", ignoreCase = true) ||
                                        msg.contains("ALL MODS INJECTED", ignoreCase = true) ||
                                        msg.contains("Smart Scan complete", ignoreCase = true) ||
                                        msg.contains("[+] Hooked", ignoreCase = true) ||
                                        msg.contains("returned:", ignoreCase = true)
                val isScriptLoadSignal = msg.contains("Script Loaded", ignoreCase = true) ||
                                         msg.contains("Guard Ready", ignoreCase = true)
                isInterceptSignal && !isScriptLoadSignal
            }
            if (successEntry != null && detectedSuccessLog == null) {
                detectedSuccessLog = successEntry.message
            }

            // Stream 2: System Logcat / Native Crash Signals
            val newLogcat = LogManager.logcatEntries.filter { it.id > startLogcatId }
            val nativeCrash = newLogcat.find { entry ->
                val msg = entry.message
                msg.contains("FATAL EXCEPTION", ignoreCase = true) ||
                msg.contains("SIGSEGV", ignoreCase = true) ||
                msg.contains("SIGBUS", ignoreCase = true) ||
                (msg.contains("libil2cpp", ignoreCase = true) && msg.contains("crash", ignoreCase = true))
            }
            if (nativeCrash != null && detectedError == null) {
                detectedError = "Native Android Logcat Crash: ${nativeCrash.message}"
            }

            delay(300)
        }

        // Capture full Frida console log stream (up to 300 entries, chronologically ordered)
        val allFridaLogs = LogManager.fridaLogs.filter { it.id > startFridaLogId }
            .take(300)
            .reversed()
            .joinToString("\n") { entry ->
                val tagStr = if (!entry.tag.isNullOrBlank()) "[${entry.tag}] " else ""
                "$tagStr${entry.message}"
            }

        val allLogcatLogs = LogManager.logcatEntries.filter { it.id > startLogcatId }
            .take(100)
            .reversed()
            .joinToString("\n") { "[${it.packageName}] ${it.message}" }

        val isAntiCheatSignal = detectedError?.let { err ->
            err.contains("SIGSEGV", ignoreCase = true) ||
            err.contains("SIGTRAP", ignoreCase = true) ||
            err.contains("ptrace", ignoreCase = true) ||
            err.contains("frida", ignoreCase = true) ||
            err.contains("Access violation", ignoreCase = true)
        } ?: false

        return@withContext MonitoringResult(
            error = detectedError,
            hasSuccessLog = detectedSuccessLog != null,
            successLogMessage = detectedSuccessLog,
            fullConsoleLogs = allFridaLogs,
            logcatLogs = allLogcatLogs,
            isAntiCheatDetected = isAntiCheatSignal
        )
    }

    private fun formatSqlAstContext(classes: List<Il2CppClassData>): String {
        if (classes.isEmpty()) return "No matching AST classes found in il2cpp_dumper.db"
        val sb = StringBuilder()
        sb.append("=== IL2CPP DUMPER SQL.DB METADATA AST (SEARCH RESULTS: ${classes.size} CLASSES) ===\n\n")

        for (klass in classes.take(20)) {
            sb.append("Class: ").append(klass.fullName)
            if (klass.parent.isNotBlank()) sb.append(" : ").append(klass.parent)
            sb.append(" (Assembly: ").append(klass.assembly)
            if (klass.size > 0) sb.append(", Size: ").append(klass.size).append(" bytes")
            sb.append(")\n")

            if (klass.methods.isNotEmpty()) {
                sb.append("  [Methods: ${klass.methods.size}]\n")
                for (m in klass.methods) {
                    val validOffset = if (m.offset.isNotBlank() && m.offset != "0x0" && m.offset != "0x00") m.offset else m.pointer
                    sb.append("    - ").append(m.returnType).append(" ").append(m.name)
                        .append("(").append(m.params.joinToString(", ")).append(") -> RVA OFFSET: ").append(validOffset).append("\n")
                }
            }

            if (klass.fields.isNotEmpty()) {
                sb.append("  [Fields: ${klass.fields.size}]\n")
                for (f in klass.fields) {
                    sb.append("    * ").append(f.type).append(" ").append(f.name)
                        .append(" -> FIELD OFFSET: ").append(f.offset).append("\n")
                }
            }

            if (klass.properties.isNotEmpty()) {
                sb.append("  [Properties: ${klass.properties.size}]\n")
                for (p in klass.properties) {
                    sb.append("    # Property: ").append(p.type).append(" ").append(p.name).append("\n")
                }
            }

            sb.append("\n")
        }
        return sb.toString()
    }

    private fun extractDeepSearchKeywordsAndOffsets(vararg texts: String?): Pair<List<String>, List<String>> {
        val keywords = mutableSetOf<String>()
        val offsets = mutableSetOf<String>()

        val hexRegex = Regex("0x[0-9a-fA-F]+")
        val symbolRegex = Regex("[a-zA-Z_][a-zA-Z0-9_]{2,}")

        val ignoreList = setOf(
            "the", "and", "for", "that", "this", "with", "from", "have", "will", "your",
            "script", "failed", "error", "null", "true", "false", "void", "status",
            "interrupted", "intercepted", "frida", "agent", "return", "function", "const", "var", "let"
        )

        for (text in texts) {
            if (text.isNullOrBlank()) continue

            hexRegex.findAll(text).forEach { match ->
                val off = match.value.lowercase()
                if (off != "0x0" && off != "0x00") {
                    offsets.add(off)
                }
            }

            symbolRegex.findAll(text).forEach { match ->
                val word = match.value
                val lower = word.lowercase()
                if (!ignoreList.contains(lower) && word.length >= 3) {
                    keywords.add(word)
                }
            }
        }

        return Pair(keywords.toList(), offsets.toList())
    }

    private fun applyStealthGuard(script: String): String {
        val stealthSnippet = """
// === RESHIFT ANTI-CHEAT STEALTH GUARD PRE-FLIGHT ===
(function() {
    try {
        const ptrace = Module.findExportByName(null, "ptrace");
        if (ptrace) {
            Interceptor.replace(ptrace, new NativeCallback(function() { return 0; }, 'int', ['int', 'int', 'pointer', 'pointer']));
        }
    } catch (e) {}
})();
        """.trimIndent()
        return if (!script.contains("RESHIFT ANTI-CHEAT STEALTH GUARD")) {
            "$stealthSnippet\n\n$script"
        } else {
            script
        }
    }

    private fun addLogStep(stepType: String, message: String, codeSnippet: String? = null) {
        val timeStr = try {
            SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date())
        } catch (e: Exception) {
            "00:00:00"
        }
        val newStep = AgentLogStep(
            timestamp = timeStr,
            stepType = stepType,
            message = message,
            codeSnippet = codeSnippet
        )
        _agentLogs.value = _agentLogs.value + newStep
    }

    /**
     * Updates the latest log entry in-place if it matches [stepType] (e.g. live PREFILL % or DECODE token count),
     * keeping the Agent log timeline clean and real-time without spamming duplicate rows.
     */
    private fun upsertLiveLogStep(stepType: String, message: String) {
        val timeStr = try {
            SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date())
        } catch (e: Exception) {
            "00:00:00"
        }
        val current = _agentLogs.value
        val updatedStep = AgentLogStep(
            timestamp = timeStr,
            stepType = stepType,
            message = message,
            codeSnippet = null
        )
        _agentLogs.value = if (current.isNotEmpty() && current.last().stepType == stepType) {
            current.dropLast(1) + updatedStep
        } else {
            current + updatedStep
        }
    }
}

data class JsValidationResult(
    val isValid: Boolean,
    val sanitizedScript: String,
    val errorMessage: String? = null
)

object JsSyntaxValidator {

    fun validateAndSanitize(script: String): JsValidationResult {
        if (script.isBlank()) {
            return JsValidationResult(false, "", "Script is empty")
        }

        var cleaned = script.trim()
        if (cleaned.startsWith("```")) {
            cleaned = cleaned.substringAfter("\n").trimStart()
        }
        if (cleaned.endsWith("```")) {
            cleaned = cleaned.substringBeforeLast("```").trimEnd()
        }

        // De-duplicate top-level `const TAG = ...;` declarations if LLM produced duplicates
        val tagMatches = Regex("const\\s+TAG\\s*=").findAll(cleaned).toList()
        if (tagMatches.size > 1) {
            var replacedFirst = false
            cleaned = Regex("const\\s+TAG\\s*=[^;]+;").replace(cleaned) { match ->
                if (!replacedFirst) {
                    replacedFirst = true
                    match.value
                } else {
                    "// duplicate TAG removed: ${match.value}"
                }
            }
        }

        // Bracket & string literal lexer state machine
        val curlyStack = mutableListOf<Int>()
        val parenStack = mutableListOf<Int>()
        val squareStack = mutableListOf<Int>()

        var inSingleComment = false
        var inMultiComment = false
        var inSingleQuote = false
        var inDoubleQuote = false
        var inTemplateLiteral = false
        var isEscaped = false

        var currentLine = 1
        val len = cleaned.length
        var i = 0

        while (i < len) {
            val c = cleaned[i]
            val nextC = if (i + 1 < len) cleaned[i + 1] else ' '

            if (c == '\n') {
                currentLine++
                inSingleComment = false
                isEscaped = false
                i++
                continue
            }

            if (inSingleComment) {
                i++
                continue
            }

            if (inMultiComment) {
                if (c == '*' && nextC == '/') {
                    inMultiComment = false
                    i += 2
                } else {
                    i++
                }
                continue
            }

            if (isEscaped) {
                isEscaped = false
                i++
                continue
            }

            if (c == '\\') {
                isEscaped = true
                i++
                continue
            }

            if (inSingleQuote) {
                if (c == '\'') inSingleQuote = false
                i++
                continue
            }

            if (inDoubleQuote) {
                if (c == '"') inDoubleQuote = false
                i++
                continue
            }

            if (inTemplateLiteral) {
                if (c == '`') inTemplateLiteral = false
                i++
                continue
            }

            if (c == '/' && nextC == '/') {
                inSingleComment = true
                i += 2
                continue
            }
            if (c == '/' && nextC == '*') {
                inMultiComment = true
                i += 2
                continue
            }

            if (c == '\'') {
                inSingleQuote = true
                i++
                continue
            }
            if (c == '"') {
                inDoubleQuote = true
                i++
                continue
            }
            if (c == '`') {
                inTemplateLiteral = true
                i++
                continue
            }

            when (c) {
                '{' -> curlyStack.add(currentLine)
                '}' -> if (curlyStack.isNotEmpty()) curlyStack.removeAt(curlyStack.size - 1) else return JsValidationResult(false, cleaned, "Unmatched closing brace '}' at line $currentLine")
                '(' -> parenStack.add(currentLine)
                ')' -> if (parenStack.isNotEmpty()) parenStack.removeAt(parenStack.size - 1) else return JsValidationResult(false, cleaned, "Unmatched closing parenthesis ')' at line $currentLine")
                '[' -> squareStack.add(currentLine)
                ']' -> if (squareStack.isNotEmpty()) squareStack.removeAt(squareStack.size - 1) else return JsValidationResult(false, cleaned, "Unmatched closing bracket ']' at line $currentLine")
            }

            i++
        }

        if (inMultiComment) {
            return JsValidationResult(false, cleaned, "Unclosed multi-line comment '/* ...'")
        }
        if (inSingleQuote || inDoubleQuote) {
            return JsValidationResult(false, cleaned, "Unclosed string quote")
        }
        if (inTemplateLiteral) {
            return JsValidationResult(false, cleaned, "Unclosed template literal '`'")
        }
        if (curlyStack.isNotEmpty()) {
            return JsValidationResult(false, cleaned, "Unclosed opening brace '{' opened at line ${curlyStack.last()}")
        }
        if (parenStack.isNotEmpty()) {
            return JsValidationResult(false, cleaned, "Unclosed opening parenthesis '(' opened at line ${parenStack.last()}")
        }
        if (squareStack.isNotEmpty()) {
            return JsValidationResult(false, cleaned, "Unclosed opening bracket '[' opened at line ${squareStack.last()}")
        }

        return JsValidationResult(true, cleaned)
    }
}
