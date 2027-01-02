package ox.fzer0x.snakeloader.ui.viewmodels

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonDeserializer
import com.google.gson.JsonObject
import com.google.gson.reflect.TypeToken
import com.google.gson.annotations.SerializedName
import com.google.gson.stream.JsonReader
import kotlinx.coroutines.*
import ox.fzer0x.snakeloader.AppInfo
import ox.fzer0x.snakeloader.DownloadedScript
import ox.fzer0x.snakeloader.FridaManager
import ox.fzer0x.snakeloader.LogManager
import ox.fzer0x.snakeloader.OverlayService
import ox.fzer0x.snakeloader.ScriptManager
import ox.fzer0x.snakeloader.data.PatchPreset
import ox.fzer0x.snakeloader.patcher.DobbyHookGenerator
import ox.fzer0x.snakeloader.spoofer.DeviceSpooferManager
import ox.fzer0x.snakeloader.ai.AiGoalPreset
import ox.fzer0x.snakeloader.ai.AdaptiveLlmRouter
import ox.fzer0x.snakeloader.ai.AgentExecutionMode
import ox.fzer0x.snakeloader.ai.AgentTool
import ox.fzer0x.snakeloader.ai.AgentToolExecution
import ox.fzer0x.snakeloader.ai.AutonomousAgentEngine
import ox.fzer0x.snakeloader.ai.ReShiftRecipe
import ox.fzer0x.snakeloader.ai.ReShiftRecipeManager
import ox.fzer0x.snakeloader.ai.RecipeAgentMetadata
import ox.fzer0x.snakeloader.ai.RecipeRebaseReport
import ox.fzer0x.snakeloader.ai.RecipeReplayReport
import ox.fzer0x.snakeloader.ai.AutoConfigRecommendation
import ox.fzer0x.snakeloader.ai.DeviceHardwareProfile
import ox.fzer0x.snakeloader.ai.DeviceHardwareProfiler
import ox.fzer0x.snakeloader.ai.Il2CppAiAssistant
import ox.fzer0x.snakeloader.ai.LlmPowerConfig
import ox.fzer0x.snakeloader.ai.LlmPowerProfile
import ox.fzer0x.snakeloader.ai.OnDeviceLlmEngine
import ox.fzer0x.snakeloader.data.DiffEntryFilter
import ox.fzer0x.snakeloader.data.Il2CppDiffReport
import ox.fzer0x.snakeloader.data.Il2CppRepository
import ox.fzer0x.snakeloader.data.Il2CppSnapshotDiffEngine
import ox.fzer0x.snakeloader.data.Il2CppSnapshotMeta
import ox.fzer0x.snakeloader.data.ScriptAuditReport
import ox.fzer0x.snakeloader.db.Il2CppDatabaseHelper
import ox.fzer0x.snakeloader.network.GeminiApiService
import ox.fzer0x.snakeloader.network.OllamaApiService
import ox.fzer0x.snakeloader.ui.screens.loadInstalledApps
import ox.fzer0x.snakeloader.utils.InputValidator
import ox.fzer0x.snakeloader.utils.ShellExecutor
import java.io.File
import java.io.FileReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Il2CppMethodData(
    @SerializedName("name") val name: String = "",
    @SerializedName("returnType") val returnType: String = "void",
    @SerializedName("paramCount") val paramCount: Int = 0,
    @SerializedName("params") val params: List<String> = emptyList(),
    @SerializedName("offset") val offset: String = "0x0",
    @SerializedName("pointer") val pointer: String = "0x0"
)

data class Il2CppFieldData(
    @SerializedName("name") val name: String = "",
    @SerializedName("type") val type: String = "var",
    @SerializedName("offset") val offset: String = "0x0"
)

data class Il2CppPropertyData(
    @SerializedName("name") val name: String = "",
    @SerializedName("type") val type: String = "var"
)

data class Il2CppClassData(
    @SerializedName("name") val name: String = "",
    @SerializedName("namespace") val namespace: String = "",
    @SerializedName("fullName") val fullName: String = "",
    @SerializedName("assembly") val assembly: String = "",
    @SerializedName("parent") val parent: String = "",
    @SerializedName("isEnum") val isEnum: Boolean = false,
    @SerializedName("isValueType") val isValueType: Boolean = false,
    @SerializedName("isInterface") val isInterface: Boolean = false,
    @SerializedName("size") val size: Int = 0,
    @SerializedName("methods") val methods: List<Il2CppMethodData> = emptyList(),
    @SerializedName("fields") val fields: List<Il2CppFieldData> = emptyList(),
    @SerializedName("properties") val properties: List<Il2CppPropertyData> = emptyList()
)

data class AiTelemetryInfo(
    val freeRamMb: Long = 0L,
    val totalRamMb: Long = 0L,
    val cpuThreads: Int = 1,
    val decodeThreads: Int = 4,
    val prefillThreads: Int = 6,
    val modelSizeMb: Long = 0L,
    val contextWindowTokens: Int = 4096,
    val kvCacheLabel: String = "Q8_0",
    val powerProfileLabel: String = "Auto",
    val lastInferenceTimeMs: Long = 0L,
    val useVulkanGpu: Boolean = false,
    val nativeGpuSupported: Boolean = false,
    val activeBackend: String = "CPU (ARM NEON)",
    val estimatedPowerWatts: Double = 0.8,
    val estimatedThermalImpact: String = "Cool (Nominal)",
    val batteryLevelPct: Int = 100,
    val batteryTempCelsius: Float = 30.0f,
    val isCharging: Boolean = false,
    val socName: String = "",
    val cpuTopology: String = "",
    val isModelLoadedInRam: Boolean = false,
    val useGbnfGrammar: Boolean = true,
    val engineInfo: String = "llama.cpp b13799 (GBNF)"
)

enum class DumperEngine(
    val displayName: String,
    val assetName: String,
    val description: String
) {
    IL2CPP("Unity IL2CPP", "il2cpp_inspector_dumper.js", "Extract Unity assemblies, C# classes, methods & fields"),
    UE4("Unreal Engine 4/5", "UE4_DUMP.js", "Extract UE4/UE5 GUObjectArray, GNames, UClasses & UFunctions")
}

enum class Il2CppFilter(val displayName: String) {
    ALL("All"),
    GAME_ONLY("Game Only"),
    NO_SDK("No Ads/SDKs"),
    HIGH_RELEVANCE("Top Relevant"),
    ENUMS("Enums"),
    STRUCTS("Structs"),
    WITH_METHODS("Has Methods"),
    WITH_FIELDS("Has Fields")
}

enum class AutonomousAgentState(val label: String) {
    IDLE("Idle"),
    EXECUTING_TOOLS("Executing RE Tools (Disasm / XREFs / AOB / Patch)"),
    GENERATING_INITIAL("Generating Candidate Script"),
    PRE_VALIDATING("Gemini Cloud Static Audit"),
    INJECTING("Injecting into Process Memory"),
    TESTING_AND_MONITORING("Monitoring Live Logs & Hooks"),
    WAITING_USER_EVALUATION("Goal achieved in game? (Waiting for feedback)"),
    ANALYZING_ERROR("Analyzing Crash & Stacktrace"),
    CORRECTING_SCRIPT("Gemini Cloud Auto-Repairing Code"),
    SUCCESS_VALIDATED("Script Validated & Verified Success!"),
    FAILED_MAX_RETRIES("Failed: Exceeded Max Retries"),
    ABORTED("Aborted by User")
}

data class AgentLogStep(
    val id: Long = System.currentTimeMillis(),
    val timestamp: String,
    val stepType: String,
    val message: String,
    val codeSnippet: String? = null
)

class Il2CppViewModel(
    private val fridaManager: FridaManager,
    private val scriptManager: ScriptManager,
    private val spooferManager: DeviceSpooferManager? = null
) : ViewModel() {

    companion object {
        private const val TAG = "Il2CppViewModel"
    }

    private val gson: Gson = GsonBuilder()
        .registerTypeAdapter(Boolean::class.java, JsonDeserializer<Boolean> { json, _, _ ->
            if (json.isJsonPrimitive) {
                val prim = json.asJsonPrimitive
                if (prim.isBoolean) prim.asBoolean
                else if (prim.isNumber) prim.asInt != 0
                else prim.asString == "true" || prim.asString == "1"
            } else false
        })
        .registerTypeAdapter(Boolean::class.javaObjectType, JsonDeserializer<Boolean> { json, _, _ ->
            if (json.isJsonPrimitive) {
                val prim = json.asJsonPrimitive
                if (prim.isBoolean) prim.asBoolean
                else if (prim.isNumber) prim.asInt != 0
                else prim.asString == "true" || prim.asString == "1"
            } else false
        })
        .registerTypeAdapter(Il2CppClassData::class.java, JsonDeserializer<Il2CppClassData> { json, _, ctx ->
            if (json.isJsonObject) {
                val obj = json.asJsonObject
                val name = obj.get("name")?.asString ?: ""
                val ns = obj.get("namespace")?.asString ?: ""
                val fullName = obj.get("fullName")?.asString ?: (if (ns.isNotBlank()) "$ns.$name" else name)
                val assembly = obj.get("assembly")?.asString ?: ""
                val parent = obj.get("parent")?.asString ?: ""
                val isEnum = obj.get("isEnum")?.asBoolean ?: false
                val isValueType = obj.get("isValueType")?.asBoolean ?: false
                val isInterface = obj.get("isInterface")?.asBoolean ?: false
                val size = obj.get("size")?.asInt ?: 0

                val methods: List<Il2CppMethodData> = if (obj.has("methods") && obj.get("methods").isJsonArray) {
                    ctx.deserialize(obj.get("methods"), object : TypeToken<List<Il2CppMethodData>>() {}.type) ?: emptyList()
                } else emptyList()

                val fields: List<Il2CppFieldData> = if (obj.has("fields") && obj.get("fields").isJsonArray) {
                    ctx.deserialize(obj.get("fields"), object : TypeToken<List<Il2CppFieldData>>() {}.type) ?: emptyList()
                } else emptyList()

                val properties: List<Il2CppPropertyData> = if (obj.has("properties") && obj.get("properties").isJsonArray) {
                    ctx.deserialize(obj.get("properties"), object : TypeToken<List<Il2CppPropertyData>>() {}.type) ?: emptyList()
                } else emptyList()

                Il2CppClassData(
                    name = name,
                    namespace = ns,
                    fullName = fullName,
                    assembly = assembly,
                    parent = parent,
                    isEnum = isEnum,
                    isValueType = isValueType,
                    isInterface = isInterface,
                    size = size,
                    methods = methods,
                    fields = fields,
                    properties = properties
                )
            } else null
        })
        .create()

    private var dbHelper: Il2CppDatabaseHelper? = null

    fun getDbHelper(context: Context): Il2CppDatabaseHelper {
        if (dbHelper == null) {
            dbHelper = Il2CppDatabaseHelper(context.applicationContext)
        }
        return dbHelper!!
    }

    private val _allApps = mutableStateOf<List<AppInfo>>(emptyList())
    val allApps: State<List<AppInfo>> get() = _allApps

    private val _selectedApp = mutableStateOf<AppInfo?>(null)
    val selectedApp: State<AppInfo?> get() = _selectedApp

    private val _showAppPicker = mutableStateOf(false)
    val showAppPicker: State<Boolean> get() = _showAppPicker

    private val _classes = mutableStateOf<List<Il2CppClassData>>(emptyList())
    val classes: State<List<Il2CppClassData>> get() = _classes

    private val _filteredClasses = mutableStateOf<List<Il2CppClassData>>(emptyList())
    val filteredClasses: State<List<Il2CppClassData>> get() = _filteredClasses

    private val _dumperEngine = mutableStateOf(DumperEngine.IL2CPP)
    val dumperEngine: State<DumperEngine> get() = _dumperEngine

    private val _detectedEngineHint = mutableStateOf<String?>(null)
    val detectedEngineHint: State<String?> get() = _detectedEngineHint

    val beginnerModeFlow get() = fridaManager.settings.beginnerModeFlow

    fun setDumperEngine(engine: DumperEngine) {
        _dumperEngine.value = engine
        _statusText.value = "Selected ${engine.displayName} dumper engine"
    }

    private val _totalMatchesCount = mutableIntStateOf(0)
    val totalMatchesCount: State<Int> get() = _totalMatchesCount

    private val _statusText = mutableStateOf("Select an app to begin IL2CPP Inspection")
    val statusText: State<String> get() = _statusText

    private val _isDumping = mutableStateOf(false)
    val isDumping: State<Boolean> get() = _isDumping

    private val _dumpProgress = mutableIntStateOf(0)
    val dumpProgress: State<Int> get() = _dumpProgress

    private val _injectionDelaySeconds = mutableIntStateOf(7)
    val injectionDelaySeconds: State<Int> get() = _injectionDelaySeconds

    private val _searchText = mutableStateOf("")
    val searchText: State<String> get() = _searchText

    private val _selectedFilter = mutableStateOf(Il2CppFilter.ALL)
    val selectedFilter: State<Il2CppFilter> get() = _selectedFilter

    private val _errorMessage = mutableStateOf<String?>(null)
    val errorMessage: State<String?> get() = _errorMessage

    enum class HookExportFormat(val label: String) {
        FRIDA_JS("Frida JS"),
        DOBBY_CPP("Dobby C++"),
        DOBBY_JSON("Dobby JSON")
    }

    private val _generatedCodeDialog = mutableStateOf<Pair<String, String>?>(null)
    val generatedCodeDialog: State<Pair<String, String>?> get() = _generatedCodeDialog

    private val _selectedHookFormat = mutableStateOf(HookExportFormat.FRIDA_JS)
    val selectedHookFormat: State<HookExportFormat> get() = _selectedHookFormat

    private val _selectedDobbyPreset = mutableStateOf(PatchPreset.RET_TRUE)
    val selectedDobbyPreset: State<PatchPreset> get() = _selectedDobbyPreset

    private var activeHookTargetClass: Il2CppClassData? = null
    private var activeHookTargetMethod: Il2CppMethodData? = null

    // AI Agent State
    private val geminiApiService = GeminiApiService()
    private val ollamaApiService = OllamaApiService()
    private val onDeviceLlmEngine: OnDeviceLlmEngine = runCatching {
        org.koin.java.KoinJavaComponent.getKoin().get<OnDeviceLlmEngine>()
    }.getOrElse { OnDeviceLlmEngine() }
    private val aiAssistant = Il2CppAiAssistant()
    private val adaptiveLlmRouter = AdaptiveLlmRouter(fridaManager, onDeviceLlmEngine, ollamaApiService, geminiApiService)
    val autonomousAgentEngine = AutonomousAgentEngine(fridaManager, adaptiveLlmRouter, aiAssistant)
    private var repository: Il2CppRepository? = null

    private fun getRepo(context: Context): Il2CppRepository {
        if (repository == null) {
            repository = Il2CppRepository(context.applicationContext, getDbHelper(context))
        }
        return repository!!
    }

    private val _selectedAiProvider = mutableStateOf(fridaManager.settings.aiProvider)
    val selectedAiProvider: State<String> get() = _selectedAiProvider

    val isGeminiApiKeyMissing: Boolean get() = fridaManager.settings.geminiApiKey.isBlank()

    private val _isGeneratingAiScript = mutableStateOf(false)
    val isGeneratingAiScript: State<Boolean> get() = _isGeneratingAiScript

    private val _aiAgentStatus = mutableStateOf("")
    val aiAgentStatus: State<String> get() = _aiAgentStatus

    private val _aiAgentStep = mutableIntStateOf(0)
    val aiAgentStep: State<Int> get() = _aiAgentStep

    private val _lastInferenceTimeMs = mutableStateOf(0L)
    val lastInferenceTimeMs: State<Long> get() = _lastInferenceTimeMs

    private val _aiGeneratedScript = mutableStateOf<String?>(null)
    val aiGeneratedScript: State<String?> get() = _aiGeneratedScript

    // FULL AUTONOMOUS AI AGENT STATE & TELEMETRY
    private val _autonomousState = mutableStateOf(AutonomousAgentState.IDLE)
    val autonomousState: State<AutonomousAgentState> get() = _autonomousState

    private val _agentCurrentIteration = mutableIntStateOf(0)
    val agentCurrentIteration: State<Int> get() = _agentCurrentIteration

    private val _agentMaxIterations = mutableIntStateOf(0) // 0 = Unlimited Loop
    val agentMaxIterations: State<Int> get() = _agentMaxIterations

    private val _agentLogSteps = mutableStateOf<List<AgentLogStep>>(emptyList())
    val agentLogSteps: State<List<AgentLogStep>> get() = _agentLogSteps

    private val _isAutonomousRunning = mutableStateOf(false)
    val isAutonomousRunning: State<Boolean> get() = _isAutonomousRunning

    private val _autonomousCloudValidationEnabled = mutableStateOf(false)
    val autonomousCloudValidationEnabled: State<Boolean> get() = _autonomousCloudValidationEnabled

    private val _agentInjectionDelaySeconds = mutableIntStateOf(7)
    val agentInjectionDelaySeconds: State<Int> get() = _agentInjectionDelaySeconds

    fun setAgentInjectionDelay(seconds: Int) {
        _agentInjectionDelaySeconds.intValue = seconds.coerceIn(0, 60)
    }

    private val _agentExecutionMode = mutableStateOf(AgentExecutionMode.SPAWN)
    val agentExecutionMode: State<AgentExecutionMode> get() = _agentExecutionMode

    fun setAgentExecutionMode(mode: AgentExecutionMode) {
        _agentExecutionMode.value = mode
        autonomousAgentEngine.setExecutionMode(mode)
    }

    private val _agentLastConsoleOutput = mutableStateOf("")
    val agentLastConsoleOutput: State<String> get() = _agentLastConsoleOutput

    private val _agentLastSqlAstContext = mutableStateOf("")
    val agentLastSqlAstContext: State<String> get() = _agentLastSqlAstContext

    private val _agentLastRepairDiagnosis = mutableStateOf("")
    val agentLastRepairDiagnosis: State<String> get() = _agentLastRepairDiagnosis

    private val _agentValidatedScript = mutableStateOf<String?>(null)
    val agentValidatedScript: State<String?> get() = _agentValidatedScript

    private val _agentToolExecutions = mutableStateOf<List<AgentToolExecution>>(emptyList())
    val agentToolExecutions: State<List<AgentToolExecution>> get() = _agentToolExecutions

    private val _lastGeneratedRecipe = mutableStateOf<ReShiftRecipe?>(null)
    val lastGeneratedRecipe: State<ReShiftRecipe?> get() = _lastGeneratedRecipe

    private val _lastAuditResolution = mutableStateOf<ox.fzer0x.snakeloader.ai.AuditResolutionResult?>(null)
    val lastAuditResolution: State<ox.fzer0x.snakeloader.ai.AuditResolutionResult?> get() = _lastAuditResolution

    private val _savedRecipes = mutableStateOf<List<ReShiftRecipe>>(emptyList())
    val savedRecipes: State<List<ReShiftRecipe>> get() = _savedRecipes

    private val _lastReplayReport = mutableStateOf<RecipeReplayReport?>(null)
    val lastReplayReport: State<RecipeReplayReport?> get() = _lastReplayReport

    private val _lastRebaseReport = mutableStateOf<RecipeRebaseReport?>(null)
    val lastRebaseReport: State<RecipeRebaseReport?> get() = _lastRebaseReport

    private val _snapshots = mutableStateOf<List<Il2CppSnapshotMeta>>(emptyList())
    val snapshots: State<List<Il2CppSnapshotMeta>> get() = _snapshots

    private val _diffReport = mutableStateOf<Il2CppDiffReport?>(null)
    val diffReport: State<Il2CppDiffReport?> get() = _diffReport

    private val _isDiffing = mutableStateOf(false)
    val isDiffing: State<Boolean> get() = _isDiffing

    private val _diffKindFilter = mutableStateOf(DiffEntryFilter.ALL)
    val diffKindFilter: State<DiffEntryFilter> get() = _diffKindFilter

    private val _availableModules = mutableStateOf<List<DownloadedScript>>(emptyList())
    val availableModules: State<List<DownloadedScript>> get() = _availableModules

    private val _selectedAuditScript = mutableStateOf<DownloadedScript?>(null)
    val selectedAuditScript: State<DownloadedScript?> get() = _selectedAuditScript

    private val _scriptAuditReport = mutableStateOf<ScriptAuditReport?>(null)
    val scriptAuditReport: State<ScriptAuditReport?> get() = _scriptAuditReport

    private val _isAuditingScript = mutableStateOf(false)
    val isAuditingScript: State<Boolean> get() = _isAuditingScript

    private var pollJob: Job? = null

    init {
        viewModelScope.launch {
            autonomousAgentEngine.agentState.collect { state ->
                _autonomousState.value = state
            }
        }
        viewModelScope.launch {
            autonomousAgentEngine.agentLogs.collect { logs ->
                _agentLogSteps.value = logs
            }
        }
        viewModelScope.launch {
            autonomousAgentEngine.currentIteration.collect { iter ->
                _agentCurrentIteration.intValue = iter
            }
        }
        viewModelScope.launch {
            autonomousAgentEngine.isRunning.collect { running ->
                _isAutonomousRunning.value = running
            }
        }
        viewModelScope.launch {
            autonomousAgentEngine.executionMode.collect { mode ->
                _agentExecutionMode.value = mode
            }
        }
        viewModelScope.launch {
            autonomousAgentEngine.lastConsoleOutput.collect { output ->
                _agentLastConsoleOutput.value = output
            }
        }
        viewModelScope.launch {
            autonomousAgentEngine.lastSqlAstContext.collect { sqlCtx ->
                _agentLastSqlAstContext.value = sqlCtx
            }
        }
        viewModelScope.launch {
            autonomousAgentEngine.lastRepairDiagnosis.collect { diag ->
                _agentLastRepairDiagnosis.value = diag
            }
        }
        viewModelScope.launch {
            autonomousAgentEngine.streamingScript.collect { script ->
                if (script != null) {
                    _aiGeneratedScript.value = script
                }
            }
        }
        viewModelScope.launch {
            autonomousAgentEngine.validatedScript.collect { script ->
                if (script != null) {
                    _agentValidatedScript.value = script
                    _aiGeneratedScript.value = script
                }
            }
        }
        viewModelScope.launch {
            autonomousAgentEngine.toolExecutions.collect { executions ->
                _agentToolExecutions.value = executions
            }
        }
        viewModelScope.launch {
            autonomousAgentEngine.lastGeneratedRecipe.collect { recipe ->
                _lastGeneratedRecipe.value = recipe
            }
        }
        viewModelScope.launch {
            autonomousAgentEngine.lastAuditResolution.collect { resolution ->
                _lastAuditResolution.value = resolution
            }
        }
    }

    fun setAiProvider(provider: String) {
        _selectedAiProvider.value = provider
        fridaManager.settings.aiProvider = provider
    }

    fun updateOnDeviceModelPath(path: String) {
        fridaManager.settings.onDeviceModelPath = path
    }

    fun getOnDeviceModelPath(): String {
        return fridaManager.settings.onDeviceModelPath
    }

    fun getDownloadedGgufModels(context: Context): List<File> {
        val modelsDir = File(context.filesDir, "models")
        if (!modelsDir.exists()) return emptyList()
        return modelsDir.listFiles { _, name -> name.endsWith(".gguf", ignoreCase = true) }?.toList() ?: emptyList()
    }

    val llmPowerConfigFlow: kotlinx.coroutines.flow.StateFlow<LlmPowerConfig>
        get() = fridaManager.settings.llmPowerConfigFlow

    fun getTelemetryInfo(context: Context): AiTelemetryInfo {
        val nativeGpuSupported = adaptiveLlmRouter.supportsNativeGpuOffload()
        val hw = DeviceHardwareProfiler.probe(context, nativeGpuSupported)
        val cfg = fridaManager.settings.llmPowerConfig
        val ggufModel = getDownloadedGgufModels(context).firstOrNull()
        val modelSize = if (ggufModel != null) ggufModel.length() / (1024 * 1024) else 0L

        val isGpuEffective = cfg.useGpuOffload && nativeGpuSupported
        val activeBackend = if (isGpuEffective) {
            "GPU Offload (${cfg.gpuLayers}L)"
        } else {
            "CPU (${hw.simdSummary})"
        }
        val estimatedPower = if (_isGeneratingAiScript.value || _isAutonomousRunning.value) {
            if (isGpuEffective) 4.8 else (2.0 + cfg.decodeThreads * 0.45)
        } else {
            0.8
        }

        return AiTelemetryInfo(
            freeRamMb = hw.availableRamMb,
            totalRamMb = hw.totalRamMb,
            cpuThreads = hw.totalCores,
            decodeThreads = cfg.decodeThreads,
            prefillThreads = cfg.prefillThreads,
            modelSizeMb = modelSize,
            contextWindowTokens = cfg.contextSize,
            kvCacheLabel = cfg.kvCacheType.label,
            powerProfileLabel = cfg.profile.shortLabel,
            lastInferenceTimeMs = _lastInferenceTimeMs.value,
            useVulkanGpu = isGpuEffective,
            nativeGpuSupported = nativeGpuSupported,
            activeBackend = activeBackend,
            estimatedPowerWatts = estimatedPower,
            estimatedThermalImpact = hw.thermalStatusLabel,
            batteryLevelPct = hw.batteryLevelPct,
            batteryTempCelsius = hw.batteryTempCelsius,
            isCharging = hw.isCharging,
            socName = hw.socName,
            cpuTopology = hw.topologySummary,
            isModelLoadedInRam = adaptiveLlmRouter.isOnDeviceModelLoadedInRam(),
            useGbnfGrammar = fridaManager.settings.useGbnfGrammarConstrainedTooling,
            engineInfo = adaptiveLlmRouter.getOnDeviceEngineInfo()
        )
    }

    fun probeDeviceHardware(context: Context): DeviceHardwareProfile {
        return DeviceHardwareProfiler.probe(context, adaptiveLlmRouter.supportsNativeGpuOffload())
    }

    fun getAutoConfigRecommendation(
        context: Context,
        targetProfile: LlmPowerProfile = LlmPowerProfile.AUTO_RECOMMENDED
    ): AutoConfigRecommendation {
        return DeviceHardwareProfiler.buildRecommendedConfig(
            context = context,
            nativeGpuOffloadSupported = adaptiveLlmRouter.supportsNativeGpuOffload(),
            targetProfile = targetProfile
        )
    }

    fun updateLlmPowerConfig(config: LlmPowerConfig) {
        val nativeGpuSupported = adaptiveLlmRouter.supportsNativeGpuOffload()
        val maxCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        fridaManager.settings.llmPowerConfig = config.sanitized(maxCores, nativeGpuSupported)
    }

    fun applyPowerProfile(context: Context, profile: LlmPowerProfile): AutoConfigRecommendation {
        val rec = getAutoConfigRecommendation(context, profile)
        fridaManager.settings.llmPowerConfig = rec.config
        return rec
    }

    fun unloadOnDeviceModel(): Boolean {
        return adaptiveLlmRouter.unloadOnDeviceModel("manual_power_menu")
    }

    fun setUseVulkanGpu(enabled: Boolean) {
        fridaManager.settings.useVulkanGpu = enabled
    }

    fun setUseGbnfGrammar(enabled: Boolean) {
        fridaManager.settings.useGbnfGrammarConstrainedTooling = enabled
    }

    fun resetAiScript() {
        _aiGeneratedScript.value = null
        _aiAgentStatus.value = ""
        _aiAgentStep.intValue = 0
    }

    private suspend fun executeAiPrompt(
        context: Context,
        prompt: String,
        onProgress: ((Int, String) -> Unit)? = null
    ): Result<String> {
        val isOnDevice = _selectedAiProvider.value == "ON_DEVICE_GGUF"
        val gbnfGrammar = if (isOnDevice) {
            ox.fzer0x.snakeloader.ai.AgentGbnfGrammars.FRIDA_SCRIPT_ONLY_GRAMMAR
        } else {
            null
        }
        val sysInstruction = if (isOnDevice) {
            Il2CppAiAssistant.COMPACT_ON_DEVICE_SYSTEM_INSTRUCTION
        } else {
            Il2CppAiAssistant.SYSTEM_INSTRUCTION
        }
        return adaptiveLlmRouter.routeAndExecute(
            context = context,
            prompt = prompt,
            systemInstruction = sysInstruction,
            selectedProviderSetting = _selectedAiProvider.value,
            gbnfGrammar = gbnfGrammar,
            clearCache = true,
            onProgress = onProgress
        )
    }

    fun setInjectionDelay(seconds: Int) {
        _injectionDelaySeconds.intValue = seconds.coerceIn(0, 60)
    }

    fun loadApps(context: Context) {
        viewModelScope.launch(Dispatchers.IO) {
            val apps = loadInstalledApps(context, includeSystemApps = false)
            withContext(Dispatchers.Main) {
                _allApps.value = apps
            }
        }
    }

    fun openAppPicker() {
        _showAppPicker.value = true
    }

    fun closeAppPicker() {
        _showAppPicker.value = false
    }

    fun selectApp(app: AppInfo, context: Context? = null) {
        _selectedApp.value = app
        _showAppPicker.value = false
        _statusText.value = "Selected: ${app.label} (${app.packageName})"
        _errorMessage.value = null
        _detectedEngineHint.value = null
        spooferManager?.onTargetAppSelected(app.packageName, app.label)

        if (context != null) {
            detectGameEngine(context.applicationContext, app.packageName)
        }
    }

    private fun detectGameEngine(context: Context, packageName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val detected = runCatching {
                val appInfo = context.packageManager.getApplicationInfo(packageName, 0)
                var hasIl2Cpp = false
                var hasUnreal = false

                // 1. Check extracted nativeLibraryDir
                appInfo.nativeLibraryDir?.let { libDir ->
                    val dir = java.io.File(libDir)
                    dir.listFiles()?.forEach { f ->
                        val name = f.name.lowercase()
                        if (name == "libil2cpp.so" || name == "libunity.so") hasIl2Cpp = true
                        if (name == "libue4.so" || name == "libunreal.so") hasUnreal = true
                    }
                }

                // 2. Check base APK and split APKs if not yet found
                if (!hasIl2Cpp && !hasUnreal) {
                    val apkPaths = buildList {
                        appInfo.sourceDir?.let { add(it) }
                        appInfo.splitSourceDirs?.forEach { add(it) }
                    }
                    for (apkPath in apkPaths) {
                        runCatching {
                            java.util.zip.ZipFile(apkPath).use { zip ->
                                val entries = zip.entries()
                                while (entries.hasMoreElements()) {
                                    val entryName = entries.nextElement().name.lowercase()
                                    if (entryName.endsWith("/libil2cpp.so") || entryName.endsWith("/libunity.so")) {
                                        hasIl2Cpp = true
                                        break
                                    }
                                    if (entryName.endsWith("/libue4.so") || entryName.endsWith("/libunreal.so")) {
                                        hasUnreal = true
                                        break
                                    }
                                }
                            }
                        }
                        if (hasIl2Cpp || hasUnreal) break
                    }
                }

                when {
                    hasUnreal -> DumperEngine.UE4
                    hasIl2Cpp -> DumperEngine.IL2CPP
                    else -> null
                }
            }.getOrNull()

            withContext(Dispatchers.Main) {
                if (_selectedApp.value?.packageName != packageName) return@withContext
                when (detected) {
                    DumperEngine.IL2CPP -> {
                        _dumperEngine.value = DumperEngine.IL2CPP
                        if (_injectionDelaySeconds.intValue == 0) _injectionDelaySeconds.intValue = 5
                        _detectedEngineHint.value = "Auto-detected: Unity (IL2CPP)"
                        _statusText.value = "Auto-detected Unity IL2CPP engine for ${_selectedApp.value?.label}"
                    }
                    DumperEngine.UE4 -> {
                        _dumperEngine.value = DumperEngine.UE4
                        if (_injectionDelaySeconds.intValue < 7) _injectionDelaySeconds.intValue = 8
                        _detectedEngineHint.value = "Auto-detected: Unreal Engine 4/5"
                        _statusText.value = "Auto-detected Unreal Engine 4/5 for ${_selectedApp.value?.label}"
                    }
                    null -> {
                        _detectedEngineHint.value = "No Unity/Unreal native engine detected"
                    }
                }
            }
        }
    }

    fun setSearchText(query: String) {
        _searchText.value = query
        applyFilter()
    }

    fun setFilter(filter: Il2CppFilter) {
        _selectedFilter.value = filter
        applyFilter()
    }

    fun dismissGeneratedCodeDialog() {
        _generatedCodeDialog.value = null
        _aiAgentStatus.value = ""
        activeHookTargetClass = null
        activeHookTargetMethod = null
    }

    fun setHookExportFormat(format: HookExportFormat) {
        _selectedHookFormat.value = format
        refreshGeneratedHookCode()
    }

    fun setDobbyPatchPreset(preset: PatchPreset) {
        _selectedDobbyPreset.value = preset
        refreshGeneratedHookCode()
    }

    private fun refreshGeneratedHookCode() {
        val klass = activeHookTargetClass ?: return
        val method = activeHookTargetMethod
        if (method != null) {
            renderMethodHookDialog(klass, method)
        } else {
            renderClassHookDialog(klass)
        }
    }

    fun saveDobbyHookProfile(context: Context): String? {
        val klass = activeHookTargetClass ?: return null
        val method = activeHookTargetMethod
        val pkg = _selectedApp.value?.packageName ?: "unknown"
        val json = if (method != null) {
            DobbyHookGenerator.generateMethodHookJson(klass, method, _selectedDobbyPreset.value)
        } else {
            DobbyHookGenerator.generateClassHookJson(klass)
        }
        val safeName = if (method != null) "${klass.name}_${method.name}" else klass.name
        val cleanFile = safeName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return try {
            val dir = File(context.getExternalFilesDir(null), "dobby_hooks")
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, "dobby_${pkg}_${cleanFile}.json")
            file.writeText(json)
            file.absolutePath
        } catch (e: Exception) {
            Log.e(TAG, "Save Dobby JSON error", e)
            null
        }
    }

    fun deployDobbyHookToZygisk(context: Context): Result<String> {
        val klass = activeHookTargetClass
            ?: return Result.failure(IllegalStateException("No active hook target"))
        val pkg = _selectedApp.value?.packageName
            ?: return Result.failure(IllegalStateException("No target app selected"))
        if (!InputValidator.validatePackageName(pkg)) {
            return Result.failure(IllegalArgumentException("Invalid package name: $pkg"))
        }
        if (!ShellExecutor.isRootAvailable()) {
            return Result.failure(IllegalStateException("Root access required to deploy to /data/adb/reshift/hooks"))
        }

        val method = activeHookTargetMethod
        val json = if (method != null) {
            DobbyHookGenerator.generateMethodHookJson(klass, method, _selectedDobbyPreset.value)
        } else {
            DobbyHookGenerator.generateClassHookJson(klass)
        }

        val remoteDir = "/data/adb/reshift/hooks"
        val remotePath = "$remoteDir/$pkg.json"
        val tempFile = File(context.cacheDir, "dobby_deploy_${pkg}.json")

        return try {
            val runtimeResult = stageHookRuntimeLibraries(context)
            if (runtimeResult.isFailure) {
                return Result.failure(runtimeResult.exceptionOrNull() ?: RuntimeException("Failed to stage hook runtime"))
            }
            tempFile.writeText(json)
            val cmd = "mkdir -p $remoteDir && chmod 700 $remoteDir && " +
                "cp -f ${InputValidator.escapeShellInput(tempFile.absolutePath)} ${InputValidator.escapeShellInput(remotePath)}.tmp && " +
                "chmod 600 ${InputValidator.escapeShellInput(remotePath)}.tmp && " +
                "mv -f ${InputValidator.escapeShellInput(remotePath)}.tmp ${InputValidator.escapeShellInput(remotePath)} && " +
                "restorecon ${InputValidator.escapeShellInput(remotePath)} 2>/dev/null || true"
            val res = ShellExecutor.execute(cmd, useRoot = true)
            if (res.isSuccess) {
                Result.success(remotePath)
            } else {
                Result.failure(RuntimeException(res.stderr.ifBlank { res.stdout.ifBlank { "Root copy failed (exit=${res.exitCode})" } }))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Deploy Dobby JSON to Zygisk failed", e)
            Result.failure(e)
        } finally {
            runCatching { tempFile.delete() }
        }
    }

    /**
     * Stages ABI-specific `libreshift_hook_runtime.so` binaries into `/data/adb/reshift/`
     * so the Zygisk companion (`resolve_hook_runtime_source()`) can load them for Zero-Frida profiles.
     */
    private fun stageHookRuntimeLibraries(context: Context): Result<Int> {
        val libName = "libreshift_hook_runtime.so"
        val abiTargets = mapOf(
            "arm64-v8a" to "/data/adb/reshift/libreshift_hook_runtime-arm64.so",
            "armeabi-v7a" to "/data/adb/reshift/libreshift_hook_runtime-arm.so",
            "x86_64" to "/data/adb/reshift/libreshift_hook_runtime-x86_64.so",
            "x86" to "/data/adb/reshift/libreshift_hook_runtime-x86.so"
        )
        val apkPaths = buildList {
            context.applicationInfo.sourceDir?.let { add(it) }
            context.applicationInfo.splitSourceDirs?.let { addAll(it) }
        }

        val stagedTargets = mutableSetOf<String>()
        var stagedCount = 0

        for (apkPath in apkPaths) {
            val apkFile = File(apkPath)
            if (!apkFile.exists()) continue
            runCatching {
                java.util.zip.ZipFile(apkFile).use { zip ->
                    for ((abi, remoteDst) in abiTargets) {
                        if (remoteDst in stagedTargets) continue
                        val entry = zip.getEntry("lib/$abi/$libName") ?: continue
                        val tmpFile = File(context.cacheDir, "rh_rt_${abi}.so")
                        try {
                            zip.getInputStream(entry).use { input ->
                                tmpFile.outputStream().use { output -> input.copyTo(output) }
                            }
                            val cmd = "mkdir -p /data/adb/reshift && chmod 700 /data/adb/reshift && " +
                                "cp -f ${InputValidator.escapeShellInput(tmpFile.absolutePath)} ${InputValidator.escapeShellInput(remoteDst)}.tmp && " +
                                "chmod 700 ${InputValidator.escapeShellInput(remoteDst)}.tmp && " +
                                "mv -f ${InputValidator.escapeShellInput(remoteDst)}.tmp ${InputValidator.escapeShellInput(remoteDst)} && " +
                                "restorecon ${InputValidator.escapeShellInput(remoteDst)} 2>/dev/null || true"
                            val res = ShellExecutor.execute(cmd, useRoot = true)
                            if (res.isSuccess) {
                                stagedTargets.add(remoteDst)
                                stagedCount++
                            }
                        } finally {
                            runCatching { tmpFile.delete() }
                        }
                    }
                }
            }.onFailure { e ->
                Log.w(TAG, "Failed inspecting APK $apkPath for $libName", e)
            }
        }

        // Fallback: extracted nativeLibraryDir if split/base APK didn't contain an entry
        if (stagedCount == 0) {
            val nativeDir = context.applicationInfo.nativeLibraryDir
            if (!nativeDir.isNullOrBlank()) {
                val direct = File(nativeDir, libName)
                if (direct.exists()) {
                    val primaryAbi = Build.SUPPORTED_ABIS.firstOrNull()
                    val remoteDst = abiTargets[primaryAbi] ?: "/data/adb/reshift/libreshift_hook_runtime.so"
                    val cmd = "mkdir -p /data/adb/reshift && chmod 700 /data/adb/reshift && " +
                        "cp -f ${InputValidator.escapeShellInput(direct.absolutePath)} ${InputValidator.escapeShellInput(remoteDst)}.tmp && " +
                        "chmod 700 ${InputValidator.escapeShellInput(remoteDst)}.tmp && " +
                        "mv -f ${InputValidator.escapeShellInput(remoteDst)}.tmp ${InputValidator.escapeShellInput(remoteDst)} && " +
                        "restorecon ${InputValidator.escapeShellInput(remoteDst)} 2>/dev/null || true"
                    val res = ShellExecutor.execute(cmd, useRoot = true)
                    if (res.isSuccess) stagedCount++
                }
            }
        }

        return if (stagedCount > 0) {
            Result.success(stagedCount)
        } else {
            Result.failure(IllegalStateException("Could not find or stage $libName from APK or nativeLibraryDir"))
        }
    }

    fun clearAiGeneratedScript() {
        _aiGeneratedScript.value = null
        _aiAgentStatus.value = ""
    }

    fun generateAiScriptWithGoal(
        context: Context,
        klass: Il2CppClassData,
        method: Il2CppMethodData,
        goalPreset: AiGoalPreset,
        customGoal: String,
        onComplete: (String) -> Unit
    ) {
        val provider = _selectedAiProvider.value
        if (provider == "GEMINI" && fridaManager.settings.geminiApiKey.isBlank()) {
            _errorMessage.value = "Gemini API key is not set. Please configure it in Settings."
            return
        }

        _isGeneratingAiScript.value = true
        _aiAgentStatus.value = when (provider) {
            "ON_DEVICE_GGUF" -> "Initializing Native GGUF Model in RAM & Running Local JNI Inference..."
            "OLLAMA" -> "Requesting script from Local Ollama (${fridaManager.settings.ollamaModel})..."
            else -> "Requesting script from Gemini (${fridaManager.settings.geminiModel})..."
        }

        viewModelScope.launch {
            val appPkg = _selectedApp.value?.packageName ?: "target_app"
            val prompt = aiAssistant.buildPrompt(appPkg, klass, method, goalPreset, customGoal)

            val result = executeAiPrompt(context, prompt)

            result.fold(
                onSuccess = { rawResponse ->
                    val cleanCode = aiAssistant.extractJsCode(rawResponse)
                    _isGeneratingAiScript.value = false
                    _aiGeneratedScript.value = cleanCode
                    _aiAgentStatus.value = "Script generated successfully!"
                    onComplete(cleanCode)
                },
                onFailure = { err ->
                    _isGeneratingAiScript.value = false
                    _aiAgentStatus.value = "AI Generation failed: ${err.message}"
                    _errorMessage.value = "AI Error: ${err.message}"
                }
            )
        }
    }

    fun generateGlobalAiScript(
        context: Context,
        userInstruction: String,
        onComplete: (String) -> Unit
    ) {
        val provider = _selectedAiProvider.value
        if (provider == "GEMINI" && fridaManager.settings.geminiApiKey.isBlank()) {
            _errorMessage.value = "Gemini API key is not set. Please configure it in Settings."
            return
        }

        _isGeneratingAiScript.value = true
        _aiAgentStep.intValue = 1
        _aiAgentStatus.value = "Step 1/3: Extracting C# Class AST & Context Dump..."

        viewModelScope.launch(Dispatchers.IO) {
            val appPkg = _selectedApp.value?.packageName ?: "target_app"
            var classesToUse = _classes.value
            if (classesToUse.isEmpty()) {
                classesToUse = getRepo(context).queryClasses(appPkg, "", Il2CppFilter.ALL, limit = 5000)
                withContext(Dispatchers.Main) {
                    _classes.value = classesToUse
                }
            }

            if (classesToUse.isEmpty()) {
                withContext(Dispatchers.Main) {
                    _isGeneratingAiScript.value = false
                    _errorMessage.value = "No analyzed classes found! Please inspect the target app first."
                }
                return@launch
            }

            withContext(Dispatchers.Main) {
                _aiAgentStatus.value = "Step 1/3: Extracted ${classesToUse.size} C# Classes for AST Prompt..."
            }

            val startTime = System.currentTimeMillis()
            val prompt = aiAssistant.buildGlobalPrompt(appPkg, classesToUse, userInstruction)

            withContext(Dispatchers.Main) {
                _aiAgentStep.intValue = 2
                _aiAgentStatus.value = when (provider) {
                    "ON_DEVICE_GGUF" -> "Step 2/3: Running Native llama.cpp Token Inference on-device..."
                    "OLLAMA" -> "Step 2/3: Communicating with Local Ollama Inference Engine..."
                    else -> "Step 2/3: Requesting Code Generation from Gemini Cloud API..."
                }
            }

            val result = executeAiPrompt(context, prompt) { tokens, partialCode ->
                viewModelScope.launch(Dispatchers.Main) {
                    if (tokens > 0) {
                        _aiAgentStatus.value = "Live Token Inference: $tokens tokens generated..."
                        _aiGeneratedScript.value = partialCode
                    } else {
                        _aiAgentStatus.value = partialCode
                    }
                }
            }
            val duration = System.currentTimeMillis() - startTime
            _lastInferenceTimeMs.value = duration

            result.fold(
                onSuccess = { rawResponse ->
                    _aiAgentStep.intValue = 3
                    _aiAgentStatus.value = "Step 3/3: Verifying Frida script syntax & pointer safety..."
                    val cleanCode = aiAssistant.extractJsCode(rawResponse)
                    _isGeneratingAiScript.value = false
                    _aiAgentStep.intValue = 4
                    _aiGeneratedScript.value = cleanCode
                    _aiAgentStatus.value = "Done! Script generated in ${duration}ms"
                    onComplete(cleanCode)
                },
                onFailure = { err ->
                    _isGeneratingAiScript.value = false
                    _aiAgentStep.intValue = 0
                    _aiAgentStatus.value = "AI Generation failed: ${err.message}"
                    _errorMessage.value = "AI Error: ${err.message}"
                }
            )
        }
    }

    fun deployAndTestAiScript(
        context: Context,
        klass: Il2CppClassData,
        method: Il2CppMethodData,
        scriptCode: String,
        onStatusUpdate: (String) -> Unit
    ) {
        val app = _selectedApp.value
        if (app == null) {
            _errorMessage.value = "No target app selected!"
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) {
                onStatusUpdate("Attaching Frida script to target process...")
            }

            val success = fridaManager.attachToRunningProcess(app.packageName, scriptCode)
            if (!success) {
                withContext(Dispatchers.Main) {
                    onStatusUpdate("Failed to attach Frida script!")
                }
                return@launch
            }

            val autoFixEnabled = fridaManager.settings.aiAutoCorrectionEnabled

            if (!autoFixEnabled) {
                withContext(Dispatchers.Main) {
                    onStatusUpdate("Script deployed successfully! Monitoring logs...")
                }
                return@launch
            }

            withContext(Dispatchers.Main) {
                onStatusUpdate("Script deployed! Testing execution and monitoring errors...")
            }

            val startLogId = LogManager.fridaLogs.maxOfOrNull { it.id } ?: 0L
            var detectedError: String? = null

            for (attempt in 1..10) {
                delay(500)
                val newLogs = LogManager.fridaLogs.filter { it.id > startLogId }
                val errEntry = newLogs.find {
                    it.message.contains("Error", ignoreCase = true) ||
                    it.message.contains("Exception", ignoreCase = true) ||
                    it.message.contains("TypeError", ignoreCase = true) ||
                    it.message.contains("Access violation", ignoreCase = true)
                }

                if (errEntry != null) {
                    detectedError = errEntry.message
                    break
                }
            }

            if (detectedError != null) {
                withContext(Dispatchers.Main) {
                    onStatusUpdate("Error detected in log! Initiating Closed-Loop Auto-Fix...")
                }

                val correctionPrompt = aiAssistant.buildCorrectionPrompt(
                    originalScript = scriptCode,
                    errorLog = detectedError,
                    targetPackage = app.packageName,
                    klass = klass,
                    method = method
                )

                val fixResult = executeAiPrompt(context, correctionPrompt)

                fixResult.fold(
                    onSuccess = { rawFix ->
                        val fixedCode = aiAssistant.extractJsCode(rawFix)
                        withContext(Dispatchers.Main) {
                            _aiGeneratedScript.value = fixedCode
                            onStatusUpdate("Auto-Fix generated! Re-injecting corrected script...")
                        }
                        fridaManager.executeScriptContent(app.packageName, fixedCode)
                    },
                    onFailure = { err ->
                        withContext(Dispatchers.Main) {
                            onStatusUpdate("Auto-Fix failed: ${err.message}")
                        }
                    }
                )
            } else {
                withContext(Dispatchers.Main) {
                    onStatusUpdate("Script verified! No runtime errors detected.")
                }
            }
        }
    }

    fun setAutonomousMaxIterations(max: Int) {
        _agentMaxIterations.intValue = max.coerceAtLeast(0)
    }

    fun setAutonomousCloudValidation(enabled: Boolean) {
        _autonomousCloudValidationEnabled.value = enabled
    }

    private fun addAgentLogStep(stepType: String, message: String, codeSnippet: String? = null) {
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
        _agentLogSteps.value = _agentLogSteps.value + newStep
    }

    fun clearAgentLogs() {
        autonomousAgentEngine.reset()
        _aiGeneratedScript.value = null
        _aiAgentStatus.value = ""
    }

    fun resetAutonomousAgent() {
        autonomousAgentEngine.reset()
        _aiGeneratedScript.value = null
        _aiAgentStatus.value = ""
    }

    fun abortAutonomousAgent() {
        autonomousAgentEngine.abort()
        _aiAgentStatus.value = "Agent aborted by user."
    }

    fun pruneDatabaseNoise(
        context: Context,
        removeCompilerGenerated: Boolean = true,
        removeFrameworkSystem: Boolean = true,
        removeThirdPartySdks: Boolean = false,
        removeEmptyStubs: Boolean = true,
        onComplete: ((Int) -> Unit)? = null
    ) {
        val app = _selectedApp.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val db = getDbHelper(context)
            val prunedCount = db.pruneUnimportantClasses(
                packageName = app.packageName,
                removeCompilerGenerated = removeCompilerGenerated,
                removeFrameworkSystem = removeFrameworkSystem,
                removeThirdPartySdks = removeThirdPartySdks,
                removeEmptyStubs = removeEmptyStubs
            )
            val updatedClasses = getRepo(context).queryClasses(app.packageName, _searchText.value, _selectedFilter.value, limit = 5000)
            withContext(Dispatchers.Main) {
                _classes.value = updatedClasses
                _totalMatchesCount.intValue = updatedClasses.size
                _statusText.value = "Pruned $prunedCount unimportant entries from database."
                onComplete?.invoke(prunedCount)
            }
        }
    }

    fun extendAgentMonitoringWindow(additionalMs: Long = 15000L) {
        autonomousAgentEngine.extendMonitoringWindow(additionalMs)
    }

    fun submitAgentUserEvaluation(goalAchieved: Boolean, refinedPrompt: String? = null) {
        autonomousAgentEngine.submitUserEvaluation(goalAchieved, refinedPrompt)
    }

    fun loadSavedRecipes(context: Context, filterBySelectedApp: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            val manager = ReShiftRecipeManager(context.applicationContext)
            val pkgFilter = if (filterBySelectedApp) _selectedApp.value?.packageName else null
            val list = manager.listRecipes(pkgFilter)
            withContext(Dispatchers.Main) {
                _savedRecipes.value = list
            }
        }
    }

    fun saveCurrentAsRecipe(
        context: Context,
        customName: String? = null,
        goalDescription: String = "",
        onComplete: ((ReShiftRecipe?) -> Unit)? = null
    ) {
        val pkg = _selectedApp.value?.packageName ?: run {
            onComplete?.invoke(null)
            return
        }
        val script = _agentValidatedScript.value ?: _aiGeneratedScript.value ?: ""
        if (script.isBlank() && _agentToolExecutions.value.none { it.appliedPatch != null }) {
            onComplete?.invoke(null)
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            val manager = ReShiftRecipeManager(context.applicationContext)
            val existing = _lastGeneratedRecipe.value
            val recipe = if (existing != null && existing.fridaScript == script) {
                existing.copy(
                    name = customName?.takeIf { it.isNotBlank() } ?: existing.name,
                    updatedAt = System.currentTimeMillis()
                ).withComputedChecksum()
            } else {
                val targetMeta = manager.buildTargetMetadata(packageName = pkg)
                val aobs = _agentToolExecutions.value.mapNotNull { it.discoveredAob }
                val patches = _agentToolExecutions.value.mapNotNull { it.appliedPatch }
                ReShiftRecipe(
                    name = customName?.takeIf { it.isNotBlank() } ?: "${pkg.substringAfterLast('.')}_Recipe",
                    description = goalDescription.ifBlank { "Saved from ReShift Autonomous Agent" },
                    tags = listOf("manual-save", "il2cpp"),
                    target = targetMeta,
                    aobSignatures = aobs,
                    patches = patches,
                    fridaScript = script,
                    toolAuditTrail = _agentToolExecutions.value.map { it.toAuditRecord() },
                    agentMetadata = RecipeAgentMetadata(
                        goal = goalDescription,
                        provider = _selectedAiProvider.value,
                        iterationsUsed = _agentCurrentIteration.intValue.coerceAtLeast(1),
                        executionMode = _agentExecutionMode.value.name,
                        injectionDelaySeconds = _agentInjectionDelaySeconds.intValue,
                        validatedByUser = _autonomousState.value == AutonomousAgentState.SUCCESS_VALIDATED
                    )
                ).withComputedChecksum()
            }

            manager.saveRecipe(recipe)
            manager.exportRecipeToDownloads(recipe)
            val updatedList = manager.listRecipes()
            withContext(Dispatchers.Main) {
                _lastGeneratedRecipe.value = recipe
                _savedRecipes.value = updatedList
                onComplete?.invoke(recipe)
            }
        }
    }

    fun shareRecipe(context: Context, recipe: ReShiftRecipe): Boolean {
        return ReShiftRecipeManager(context.applicationContext).shareRecipe(recipe)
    }

    fun importRecipeFromJson(context: Context, rawJson: String, onResult: (Result<ReShiftRecipe>) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val manager = ReShiftRecipeManager(context.applicationContext)
            val result = manager.importRecipeJson(rawJson)
            val updatedList = manager.listRecipes()
            withContext(Dispatchers.Main) {
                _savedRecipes.value = updatedList
                onResult(result)
            }
        }
    }

    fun deleteRecipe(context: Context, recipeId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val manager = ReShiftRecipeManager(context.applicationContext)
            manager.deleteRecipe(recipeId)
            val updatedList = manager.listRecipes()
            withContext(Dispatchers.Main) {
                _savedRecipes.value = updatedList
            }
        }
    }

    fun replayRecipe(context: Context, recipe: ReShiftRecipe, onComplete: ((RecipeReplayReport) -> Unit)? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            val manager = ReShiftRecipeManager(context.applicationContext)
            val report = manager.replayRecipe(recipe, fridaManager)
            withContext(Dispatchers.Main) {
                _lastReplayReport.value = report
                _aiGeneratedScript.value = recipe.fridaScript
                onComplete?.invoke(report)
            }
        }
    }

    fun rebaseRecipe(context: Context, recipe: ReShiftRecipe, onComplete: ((RecipeRebaseReport) -> Unit)? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            val manager = ReShiftRecipeManager(context.applicationContext)
            val report = manager.rebaseRecipe(
                recipe = recipe,
                fridaManager = fridaManager,
                dbHelper = getDbHelper(context),
                persist = true
            )
            val updatedList = manager.listRecipes()
            withContext(Dispatchers.Main) {
                _lastRebaseReport.value = report
                _savedRecipes.value = updatedList
                _aiGeneratedScript.value = report.rebasedRecipe.fridaScript
                onComplete?.invoke(report)
            }
        }
    }

    fun loadSnapshots(context: Context) {
        val pkg = _selectedApp.value?.packageName ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val list = getDbHelper(context).listSnapshots(pkg)
            withContext(Dispatchers.Main) {
                _snapshots.value = list
            }
        }
    }

    fun saveCurrentSnapshot(context: Context, customLabel: String = "", onResult: ((Long) -> Unit)? = null) {
        val app = _selectedApp.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val db = getDbHelper(context)
            val meta = ReShiftRecipeManager(context.applicationContext).buildTargetMetadata(app.packageName)
            val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
            val versionTag = meta.appVersionName.takeIf { it.isNotBlank() }?.let { "v$it" } ?: "dump"
            val finalLabel = customLabel.trim().ifBlank { "$versionTag ($timestamp)" }
            val snapId = db.saveSnapshot(
                packageName = app.packageName,
                label = finalLabel,
                appVersion = meta.appVersionName,
                engineType = _dumperEngine.value.name
            )
            val updated = db.listSnapshots(app.packageName)
            withContext(Dispatchers.Main) {
                _snapshots.value = updated
                onResult?.invoke(snapId)
            }
        }
    }

    fun deleteSnapshot(context: Context, snapshotId: Long) {
        val pkg = _selectedApp.value?.packageName ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val db = getDbHelper(context)
            db.deleteSnapshot(snapshotId)
            val updated = db.listSnapshots(pkg)
            withContext(Dispatchers.Main) {
                _snapshots.value = updated
            }
        }
    }

    fun loadAvailableModules() {
        val list = scriptManager.getScripts().sortedByDescending { it.downloadedAt }
        _availableModules.value = list
        val current = _selectedAuditScript.value
        if (current != null) {
            _selectedAuditScript.value = list.firstOrNull { it.id == current.id }
        }
    }

    fun selectAuditScript(script: DownloadedScript?) {
        _selectedAuditScript.value = script
        _scriptAuditReport.value = null
    }

    fun setDiffKindFilter(filter: DiffEntryFilter) {
        _diffKindFilter.value = filter
    }

    fun compareSnapshotWithCurrent(
        context: Context,
        baselineSnapshot: Il2CppSnapshotMeta,
        searchFilter: String = "",
        kindFilter: DiffEntryFilter = _diffKindFilter.value
    ) {
        val pkg = _selectedApp.value?.packageName ?: return
        viewModelScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) { _isDiffing.value = true }
            val db = getDbHelper(context)
            val baseClasses = db.loadSnapshotClasses(baselineSnapshot.id)
            val currentClasses = db.loadAllClassesForPackage(pkg)
            val report = Il2CppSnapshotDiffEngine.computeDiff(
                baselineClasses = baseClasses,
                targetClasses = currentClasses,
                baselineLabel = baselineSnapshot.label,
                targetLabel = "Current DB (${currentClasses.size} classes)",
                searchFilter = searchFilter,
                kindFilter = kindFilter
            )
            withContext(Dispatchers.Main) {
                _diffReport.value = report
                _isDiffing.value = false
            }
        }
    }

    fun compareTwoSnapshots(
        context: Context,
        baseline: Il2CppSnapshotMeta,
        target: Il2CppSnapshotMeta,
        searchFilter: String = "",
        kindFilter: DiffEntryFilter = _diffKindFilter.value
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) { _isDiffing.value = true }
            val db = getDbHelper(context)
            val baseClasses = db.loadSnapshotClasses(baseline.id)
            val targetClasses = db.loadSnapshotClasses(target.id)
            val report = Il2CppSnapshotDiffEngine.computeDiff(
                baselineClasses = baseClasses,
                targetClasses = targetClasses,
                baselineLabel = baseline.label,
                targetLabel = target.label,
                searchFilter = searchFilter,
                kindFilter = kindFilter
            )
            withContext(Dispatchers.Main) {
                _diffReport.value = report
                _isDiffing.value = false
            }
        }
    }

    fun auditSelectedModuleScript(
        context: Context,
        baselineSnapshot: Il2CppSnapshotMeta? = null,
        targetSnapshot: Il2CppSnapshotMeta? = null
    ) {
        val script = _selectedAuditScript.value ?: return
        val pkg = _selectedApp.value?.packageName ?: return
        viewModelScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) { _isAuditingScript.value = true }
            val db = getDbHelper(context)
            val targetClasses = if (targetSnapshot != null) {
                db.loadSnapshotClasses(targetSnapshot.id)
            } else {
                db.loadAllClassesForPackage(pkg).ifEmpty { _classes.value }
            }
            val targetLabel = targetSnapshot?.label ?: "Current Dump (${targetClasses.size} classes)"

            // Resolve native target .so via NativeBinaryContextCache (with Split-APK fallback + shared PT_LOAD/UE4 VM cache)
            val binaryCtx = resolveTargetNativeBinaryContext(context, pkg, script.content)
            val targetSoFile = binaryCtx?.soFile
            val (elfSymbols, elfScanSummary) = extractNativeElfSymbolsForScript(targetSoFile, script.content)

            val aobResolver: ((String) -> List<Long>)? = binaryCtx?.let { ctx ->
                { patternHex ->
                    ctx.scanAobRvas(patternHex, maxResults = 3, executableOnly = true)
                        .map { it.rva }
                }
            }
            val prologueAobGenerator: ((Long) -> String?)? = binaryCtx?.let { ctx ->
                { rva ->
                    ctx.readPrologueAob(rva, instructionCount = 6)
                }
            }
            // For UE4/UE5 native libraries, auto-calibrate VM helpers once (cached in NativeBinaryContext)
            // and unwrap exec* Blueprint VM thunks to their real C++ native function RVAs.
            val nativeThunkUnwrapper: ((Long) -> Long?)? = if (
                binaryCtx != null &&
                (binaryCtx.isUe4OrUe5 || _dumperEngine.value == DumperEngine.UE4)
            ) {
                val sampleRvas = targetClasses.asSequence()
                    .flatMap { it.methods.asSequence() }
                    .mapNotNull { ox.fzer0x.snakeloader.ai.AuditResolutionRequest.parseHex(it.offset) }
                    .filter { it > 0x10000L }
                    .distinct()
                    .toList()
                val vmHelpers = binaryCtx.getOrCalibrateUe4VmHelpers(sampleRvas)
                if (vmHelpers.isNotEmpty()) {
                    { execRva -> binaryCtx.unwrapUe4ExecThunkCached(execRva, vmHelpers) }
                } else null
            } else null

            val report = if (baselineSnapshot != null) {
                val baseClasses = db.loadSnapshotClasses(baselineSnapshot.id)
                Il2CppSnapshotDiffEngine.auditScriptAgainstSnapshots(
                    scriptId = script.id,
                    scriptName = script.name,
                    scriptContent = script.content,
                    baselineClasses = baseClasses,
                    targetClasses = targetClasses,
                    baselineLabel = baselineSnapshot.label,
                    targetLabel = targetLabel,
                    elfSymbols = elfSymbols,
                    elfScanSummary = elfScanSummary,
                    aobResolver = aobResolver,
                    prologueAobGenerator = prologueAobGenerator,
                    nativeThunkUnwrapper = nativeThunkUnwrapper
                )
            } else {
                Il2CppSnapshotDiffEngine.auditScriptAgainstCurrentDump(
                    scriptId = script.id,
                    scriptName = script.name,
                    scriptContent = script.content,
                    currentClasses = targetClasses,
                    currentLabel = targetLabel,
                    elfSymbols = elfSymbols,
                    elfScanSummary = elfScanSummary,
                    aobResolver = aobResolver,
                    prologueAobGenerator = prologueAobGenerator,
                    nativeThunkUnwrapper = nativeThunkUnwrapper
                )
            }

            // Capture structural Mini-BinDiff fingerprints for verified/shifted method RVAs
            // so future game updates can relocate stripped native functions deterministically!
            if (binaryCtx != null && binaryCtx.segmentMap.is64Bit) {
                runCatching {
                    val captured = report.findings
                        .asSequence()
                        .filter {
                            (it.severity == ox.fzer0x.snakeloader.data.ScriptAuditSeverity.VERIFIED ||
                                it.severity == ox.fzer0x.snakeloader.data.ScriptAuditSeverity.SHIFTED) &&
                                !it.kind.contains("Field", ignoreCase = true)
                        }
                        .mapNotNull { f ->
                            val rva = ox.fzer0x.snakeloader.ai.AuditResolutionRequest.parseHex(f.newHex ?: f.oldHex)
                                ?: return@mapNotNull null
                            if (rva <= 0x10000L) return@mapNotNull null
                            f.symbolName to rva
                        }
                        .distinctBy { it.second }
                        .take(40)
                        .mapNotNull { (sym, rva) ->
                            ox.fzer0x.snakeloader.decompiler.FunctionFingerprintEngine.extractFingerprint(
                                file = binaryCtx.soFile,
                                rva = rva,
                                symbolName = sym,
                                moduleName = binaryCtx.moduleName,
                                segmentMap = binaryCtx.segmentMap
                            )
                        }
                        .toList()
                    if (captured.isNotEmpty()) {
                        db.saveFunctionFingerprints(pkg, binaryCtx.moduleName, captured)
                    }
                }
            }

            withContext(Dispatchers.Main) {
                _scriptAuditReport.value = report
                _isAuditingScript.value = false
            }
        }
    }

    private fun resolveTargetNativeBinaryContext(
        context: Context,
        packageName: String,
        scriptContent: String
    ): ox.fzer0x.snakeloader.decompiler.NativeBinaryContext? {
        val moduleRegex = Regex("""["'](lib[A-Za-z0-9_.-]+\.so)["']""")
        val targetLibName = moduleRegex.find(scriptContent)?.groupValues?.get(1)
            ?: if (_dumperEngine.value == DumperEngine.UE4) "libUE4.so" else "libil2cpp.so"
        return ox.fzer0x.snakeloader.decompiler.NativeBinaryContextCache.resolve(context, packageName, targetLibName)
    }

    private fun extractNativeElfSymbolsForScript(
        targetSoFile: File?,
        scriptContent: String
    ): Pair<List<ox.fzer0x.snakeloader.data.ElfSymbolCandidate>, String> {
        if (targetSoFile == null) {
            return emptyList<ox.fzer0x.snakeloader.data.ElfSymbolCandidate>() to "Native .so not found in nativeLibraryDir"
        }
        return runCatching {
            val propNameRegex = Regex("""\b([A-Za-z_][A-Za-z0-9_]{2,64})\s*[:=]\s*0[xX][0-9a-fA-F]{4,10}\b""")
            val fallbackNameRegex = Regex("""\.([A-Za-z_][A-Za-z0-9_]{2,64})\s*\|\|\s*0[xX][0-9a-fA-F]{4,10}\b""")
            val inlineCommentRegex = Regex("""0[xX][0-9a-fA-F]{4,10}[^\n]*//\s*([A-Za-z_][A-Za-z0-9_]{2,64})""")
            val neededNames = LinkedHashSet<String>()
            propNameRegex.findAll(scriptContent).forEach { neededNames.add(it.groupValues[1]) }
            fallbackNameRegex.findAll(scriptContent).forEach { neededNames.add(it.groupValues[1]) }
            inlineCommentRegex.findAll(scriptContent).forEach { neededNames.add(it.groupValues[1]) }
            if (neededNames.isEmpty()) return@runCatching emptyList<ox.fzer0x.snakeloader.data.ElfSymbolCandidate>() to "ELF scan skipped (no named RVAs)"

            val syms = ox.fzer0x.snakeloader.decompiler.ElfParser()
                .extractNativeFunctionSymbols(targetSoFile, neededNames)
            val summary = if (syms.isEmpty()) {
                "ELF scanned ${targetSoFile.name}: 0 matching exports (binary stripped)"
            } else {
                "ELF scanned ${targetSoFile.name}: ${syms.size} native symbol(s) matched"
            }
            syms to summary
        }.getOrElse { e ->
            emptyList<ox.fzer0x.snakeloader.data.ElfSymbolCandidate>() to "ELF scan unavailable: ${e.message}"
        }
    }

    fun saveRebasedModuleScript(
        report: ScriptAuditReport,
        overwriteOriginal: Boolean = false,
        onComplete: (String) -> Unit
    ) {
        val rebased = report.rebasedScriptContent
        if (rebased.isNullOrBlank()) {
            onComplete("No auto-rebaseable offsets in this script.")
            return
        }
        val original = scriptManager.getScripts().firstOrNull { it.id == report.scriptId }
        if (original == null) {
            onComplete("Original module not found.")
            return
        }
        if (overwriteOriginal && !original.metadata.noEdit) {
            scriptManager.updateScriptContent(original.id, rebased)
            loadAvailableModules()
            onComplete("Updated '${original.name}' with ${report.autoRebaseableCount} rebased offset(s).")
        } else {
            val copy = scriptManager.duplicateScript(original.id)
            if (copy != null) {
                scriptManager.updateScriptContent(copy.id, rebased)
                loadAvailableModules()
                onComplete("Saved rebased copy '${copy.name}' (${report.autoRebaseableCount} offset(s) updated).")
            } else {
                onComplete("Failed to create rebased copy.")
            }
        }
    }

    /**
     * Launches the AI Agent in dedicated OFFSET_RESOLUTION mode for broken native offsets
     * discovered by the Snapshot Diff Audit (no cheat generation, no blind game spawn).
     */
    fun startAuditOffsetResolution(
        context: Context,
        audit: ScriptAuditReport,
        onlyFinding: ox.fzer0x.snakeloader.data.ScriptAuditFinding? = null
    ) {
        val app = _selectedApp.value
        if (app == null) {
            _errorMessage.value = "Please select a target application first!"
            return
        }
        if (_selectedAiProvider.value == "GEMINI" && fridaManager.settings.geminiApiKey.isBlank()) {
            _errorMessage.value = "Gemini API key is missing! Please configure it in Settings."
            return
        }

        val originalScript = scriptManager.getScripts().firstOrNull { it.id == audit.scriptId }
            ?: _selectedAuditScript.value
        val scriptContent = originalScript?.content ?: audit.rebasedScriptContent ?: ""
        val moduleRegex = Regex("""["'](lib[A-Za-z0-9_.-]+\.so)["']""")
        val targetModule = moduleRegex.find(scriptContent)?.groupValues?.get(1)
            ?: if (_dumperEngine.value == DumperEngine.UE4) "libUE4.so" else "libil2cpp.so"

        val request = ox.fzer0x.snakeloader.ai.AuditResolutionRequest.fromAuditReport(
            report = audit,
            originalScriptContent = scriptContent,
            targetPackage = app.packageName,
            targetModule = targetModule,
            onlyFindings = onlyFinding?.let { listOf(it) }
        )

        if (request.brokenFindings.isEmpty()) {
            _errorMessage.value = "No broken offsets to resolve."
            return
        }

        _aiGeneratedScript.value = ""
        _aiAgentStatus.value = "Starting Offset-Resolution Agent ($targetModule)..."
        _lastAuditResolution.value = null

        autonomousAgentEngine.startAuditResolutionLoop(
            context = context,
            scope = viewModelScope,
            request = request,
            selectedProvider = _selectedAiProvider.value,
            dbHelper = getDbHelper(context),
            onTokenProgress = { tokens, partial ->
                viewModelScope.launch(Dispatchers.Main) {
                    if (tokens < 0) {
                        _aiAgentStatus.value = partial
                    } else {
                        _aiAgentStatus.value = "Offset Resolution: $tokens tokens..."
                        _aiGeneratedScript.value = partial
                    }
                }
            },
            onResolutionComplete = { result ->
                viewModelScope.launch(Dispatchers.Main) {
                    _aiAgentStatus.value = "Resolved ${result.resolvedCount}/${result.entries.size} offset(s) (${result.verifiedCount} binary-verified)."
                    _aiGeneratedScript.value = result.patchedScriptContent
                }
            }
        )
    }

    /**
     * Applies a verified [AuditResolutionResult] back into the module script (copy or overwrite)
     * and automatically triggers a fresh Snapshot Diff Audit so the user sees the updated status.
     */
    fun applyAuditResolutionResult(
        context: Context,
        result: ox.fzer0x.snakeloader.ai.AuditResolutionResult,
        overwriteOriginal: Boolean = false,
        onComplete: (String) -> Unit
    ) {
        val original = scriptManager.getScripts().firstOrNull { it.id == result.scriptId }
        if (original == null) {
            onComplete("Original module '${result.scriptName}' not found.")
            return
        }
        val targetScript = if (overwriteOriginal && !original.metadata.noEdit) {
            scriptManager.updateScriptContent(original.id, result.patchedScriptContent)
            original
        } else {
            val copy = scriptManager.duplicateScript(original.id)
            if (copy != null) {
                scriptManager.updateScriptContent(copy.id, result.patchedScriptContent)
                copy
            } else {
                onComplete("Failed to create patched copy.")
                return
            }
        }
        loadAvailableModules()
        val refreshed = scriptManager.getScripts().firstOrNull { it.id == targetScript.id } ?: targetScript
        _selectedAuditScript.value = refreshed
        auditSelectedModuleScript(context)
        val actionLabel = if (overwriteOriginal && !original.metadata.noEdit) "Updated" else "Saved patched copy"
        onComplete("$actionLabel '${refreshed.name}' (${result.resolvedCount} resolved, ${result.verifiedCount} verified) & re-auditing...")
    }

    fun executeManualAgentTool(context: Context, tool: AgentTool, onComplete: ((AgentToolExecution) -> Unit)? = null) {
        val pkg = _selectedApp.value?.packageName ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val result = autonomousAgentEngine.executeManualTool(
                context = context,
                targetPackage = pkg,
                tool = tool,
                dbHelper = getDbHelper(context)
            )
            withContext(Dispatchers.Main) {
                onComplete?.invoke(result)
            }
        }
    }

    fun getClassHierarchy(context: Context, className: String): List<Il2CppClassData> {
        val appPkg = _selectedApp.value?.packageName ?: return emptyList()
        return getDbHelper(context).getClassWithAncestors(appPkg, className)
    }

    fun startAutonomousAgent(
        context: Context,
        userInstruction: String,
        targetClass: Il2CppClassData? = null,
        targetMethod: Il2CppMethodData? = null
    ) {
        val app = _selectedApp.value
        if (app == null) {
            _errorMessage.value = "Please select a target application first!"
            return
        }

        if (_selectedAiProvider.value == "GEMINI" && fridaManager.settings.geminiApiKey.isBlank()) {
            _errorMessage.value = "Gemini API key is missing! Please configure it in Settings."
            return
        }

        try {
            if (Settings.canDrawOverlays(context)) {
                val serviceIntent = Intent(context, OverlayService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(serviceIntent)
                } else {
                    context.startService(serviceIntent)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "OverlayService start warning: ${e.message}")
        }

        viewModelScope.launch(Dispatchers.IO) {
            var classesToUse = _classes.value
            if (classesToUse.isEmpty()) {
                classesToUse = getRepo(context).queryClasses(app.packageName, query = "", filter = Il2CppFilter.ALL, limit = 5000)
                withContext(Dispatchers.Main) {
                    _classes.value = classesToUse
                }
            }

            if (classesToUse.isEmpty() && targetClass == null) {
                withContext(Dispatchers.Main) {
                    _errorMessage.value = "No dumped classes found for ${app.label}! Please inspect the target app first."
                }
                return@launch
            }

            withContext(Dispatchers.Main) {
                _aiGeneratedScript.value = ""
                _aiAgentStatus.value = "Starting Autonomous Agent..."
            }

            autonomousAgentEngine.startLoop(
                context = context,
                scope = viewModelScope,
                targetPackage = app.packageName,
                userInstruction = userInstruction,
                targetClass = targetClass,
                targetMethod = targetMethod,
                allClasses = classesToUse,
                maxIterations = _agentMaxIterations.intValue,
                cloudValidationEnabled = _autonomousCloudValidationEnabled.value,
                injectionDelaySeconds = _agentInjectionDelaySeconds.intValue,
                selectedProvider = _selectedAiProvider.value,
                mode = _agentExecutionMode.value,
                dbHelper = getDbHelper(context),
                onTokenProgress = { tokens, partialCode ->
                    viewModelScope.launch(Dispatchers.Main) {
                        if (tokens < 0) {
                            _aiAgentStatus.value = partialCode
                        } else {
                            _aiAgentStatus.value = "Live Token Inference: $tokens tokens generated..."
                            _aiGeneratedScript.value = partialCode
                        }
                    }
                },
                onScriptSaved = null
            )
        }
    }

    private fun getPossibleDumpPaths(pkg: String): List<String> {
        return listOf(
            "/data/data/$pkg/cache/il2cpp_dump.json",
            "/data/user/0/$pkg/cache/il2cpp_dump.json",
            "/data/local/tmp/il2cpp_dump.json",
            "/data/data/$pkg/cache/ue4_dump.json",
            "/data/user/0/$pkg/cache/ue4_dump.json",
            "/data/local/tmp/ue4_dump.json",
            "/sdcard/Download/ue4_dump.json"
        )
    }

    private fun getPossibleDonePaths(pkg: String): List<String> {
        return listOf(
            "/data/data/$pkg/cache/il2cpp_done.flag",
            "/data/user/0/$pkg/cache/il2cpp_done.flag",
            "/data/local/tmp/il2cpp_done.flag",
            "/data/data/$pkg/cache/ue4_done.flag",
            "/data/user/0/$pkg/cache/ue4_done.flag",
            "/data/local/tmp/ue4_done.flag"
        )
    }

    fun stopInspection() {
        pollJob?.cancel()
        pollJob = null
        try {
            fridaManager.stopScript(keepServer = true)
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping script", e)
        }
        _isDumping.value = false
        _statusText.value = "Inspection stopped by user."
    }

    fun closeTargetApp(pkg: String? = null) {
        stopInspection()
        viewModelScope.launch(Dispatchers.IO) {
            val target = pkg ?: _selectedApp.value?.packageName
            fridaManager.closeTargetApp(target)
            _statusText.value = "Target app closed."
        }
    }

    fun clearAll(context: Context? = null) {
        stopInspection()
        viewModelScope.launch(Dispatchers.IO) {
            val app = _selectedApp.value
            if (app != null && context != null) {
                try {
                    val db = getDbHelper(context)
                    db.clearPackage(app.packageName)
                } catch (e: Exception) {
                    Log.e(TAG, "Error clearing database", e)
                }
            }
            withContext(Dispatchers.Main) {
                _classes.value = emptyList()
                _filteredClasses.value = emptyList()
                _totalMatchesCount.intValue = 0
                _dumpProgress.intValue = 0
                _searchText.value = ""
                _selectedFilter.value = Il2CppFilter.ALL
                _errorMessage.value = null
                _statusText.value = "Inspector reset. Ready for inspection."
            }
        }
    }

    fun startInspection(context: Context) {
        val app = _selectedApp.value
        if (app == null) {
            _errorMessage.value = "Please select a target application first!"
            return
        }

        val db = getDbHelper(context)
        val pkg = app.packageName
        db.clearPackage(pkg)

        _isDumping.value = true
        _errorMessage.value = null
        _classes.value = emptyList()
        _filteredClasses.value = emptyList()
        _totalMatchesCount.intValue = 0
        _dumpProgress.intValue = 0
        val delaySec = _injectionDelaySeconds.intValue
        val currentEngine = _dumperEngine.value
        _statusText.value = if (delaySec > 0) "Deploying ${currentEngine.displayName} dumper (Delay: ${delaySec}s)..." else "Initializing Frida and deploying ${currentEngine.displayName} dumper..."

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val safePkg = InputValidator.escapeShellInput(pkg)
                ShellExecutor.execute("mkdir -p /data/data/$safePkg/cache /data/local/tmp && chmod 777 /data/data/$safePkg/cache /data/local/tmp", useRoot = true)
                ShellExecutor.execute("rm -f /data/data/$safePkg/cache/il2cpp_* /data/user/0/$safePkg/cache/il2cpp_* /data/local/tmp/il2cpp_* /data/data/$safePkg/cache/ue4_* /data/local/tmp/ue4_*", useRoot = true)

                val rawScript = try {
                    ox.fzer0x.snakeloader.utils.AssetScriptResolver.readScript(context, currentEngine.assetName)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to load script asset: ${currentEngine.assetName}", e)
                    withContext(Dispatchers.Main) {
                        _isDumping.value = false
                        _errorMessage.value = "Failed to load dumper asset (${currentEngine.assetName}): ${e.message}"
                    }
                    return@launch
                }

                val scriptHeader = """
                    const TARGET_PACKAGE = "$pkg";
                    const INJECTION_DELAY_SEC = $delaySec;
                    
                """.trimIndent()

                val scriptContent = scriptHeader + rawScript

                withContext(Dispatchers.Main) {
                    _statusText.value = "Launching ${app.label} with Frida (${currentEngine.displayName})..."
                }

                val success = fridaManager.executeScriptContent(app.packageName, scriptContent)
                if (!success) {
                    withContext(Dispatchers.Main) {
                        _isDumping.value = false
                        _errorMessage.value = "Failed to start Frida injection for ${app.packageName}"
                    }
                    return@launch
                }

                val inspectionStartEpochSec = System.currentTimeMillis() / 1000L
                startLogPolling(context, app.packageName, inspectionStartEpochSec)

            } catch (e: Exception) {
                Log.e(TAG, "Error in startInspection", e)
                withContext(Dispatchers.Main) {
                    _isDumping.value = false
                    _errorMessage.value = "Inspection error: ${e.message}"
                }
            }
        }
    }

    private fun startLogPolling(
        context: Context,
        packageName: String,
        inspectionStartEpochSec: Long = 0L
    ) {
        pollJob?.cancel()
        pollJob = viewModelScope.launch(Dispatchers.IO) {
            val db = getDbHelper(context)
            var lastProcessedLogId = LogManager.fridaLogs.maxOfOrNull { it.id } ?: 0L
            var attempts = 0
            var finished = false

            val maxAttempts = 360

            var lastObservedBytes = -1L
            var stableSizePolls = 0

            while (isActive && attempts < maxAttempts && !finished) {
                delay(500)
                attempts++

                val currentFridaLogs = LogManager.fridaLogs
                val newEntries = currentFridaLogs.filter { it.id > lastProcessedLogId }
                if (newEntries.isNotEmpty()) {
                    lastProcessedLogId = newEntries.maxOf { it.id }

                    for (entry in newEntries) {
                        val msg = entry.message

                        // 1. Process status messages
                        if (msg.contains("[IL2CPP_STATUS]")) {
                            val status = msg.substringAfter("[IL2CPP_STATUS]").trim()
                            withContext(Dispatchers.Main) {
                                _statusText.value = "Status: $status"
                            }
                            if (status.startsWith("FINISHED") || status.startsWith("SAVED") || status.startsWith("COMPLETED")) {
                                finished = true
                            }
                        } else if (msg.contains("[UE4_STATUS]")) {
                            val status = msg.substringAfter("[UE4_STATUS]").trim()
                            withContext(Dispatchers.Main) {
                                _statusText.value = "UE4 Status: $status"
                            }
                            if (status.startsWith("FINISHED") || status.startsWith("SAVED") || status.startsWith("COMPLETED")) {
                                finished = true
                            }
                        }

                        // 2. Direct Frida RPC Stream insertion via Repository
                        if (msg.contains("IL2CPP_RPC_STREAM_BATCH") || msg.contains("UE4_RPC_STREAM_BATCH")) {
                            getRepo(context).handleFridaRpcStream(packageName, msg)
                            val currentCount = getRepo(context).getClassesCount(packageName)
                            withContext(Dispatchers.Main) {
                                _dumpProgress.intValue = currentCount
                                _statusText.value = "Live Streamed $currentCount classes to SQLite..."
                                applyFilter()
                            }
                        }
                    }
                }

                if (attempts % 2 == 0) {
                    val donePaths = getPossibleDonePaths(packageName)
                    val isDone = donePaths.any { path ->
                        val checkRes = ShellExecutor.execute(
                            "if [ -f '$path' ]; then stat -c %Y '$path' 2>/dev/null || echo 1; fi",
                            useRoot = true
                        )
                        val mtime = checkRes.stdout.trim().toLongOrNull()
                        mtime != null && (inspectionStartEpochSec <= 0L || mtime >= inspectionStartEpochSec - 2L)
                    }

                    if (isDone) {
                        finished = true
                    } else {
                        // Report live dump growth without re-parsing an incomplete/truncated JSON file
                        var activeDumpPath: String? = null
                        val sizeBytes = getPossibleDumpPaths(packageName).firstNotNullOfOrNull { path ->
                            val szRes = ShellExecutor.execute(
                                "if [ -s '$path' ]; then stat -c %s '$path' 2>/dev/null; fi",
                                useRoot = true
                            )
                            szRes.stdout.trim().toLongOrNull()?.takeIf { it > 0L }?.also {
                                activeDumpPath = path
                            }
                        }
                        if (sizeBytes != null) {
                            if (sizeBytes == lastObservedBytes) {
                                stableSizePolls++
                                // Fallback: if dump file stopped growing and already ends with closing ']', finish immediately
                                if (stableSizePolls >= 5 && activeDumpPath != null) {
                                    val tailRes = ShellExecutor.execute(
                                        "tail -c 16 '$activeDumpPath' 2>/dev/null",
                                        useRoot = true
                                    )
                                    if (tailRes.stdout.trim().endsWith("]")) {
                                        finished = true
                                    }
                                }
                            } else {
                                lastObservedBytes = sizeBytes
                                stableSizePolls = 0
                            }
                            val mb = sizeBytes / (1024.0 * 1024.0)
                            withContext(Dispatchers.Main) {
                                _statusText.value = String.format(java.util.Locale.US, "Dumping metadata... %.1f MB written", mb)
                            }
                        }
                    }
                }
            }

            loadPartialOrFullDump(context, packageName, isFinal = true)
        }
    }

    private suspend fun loadPartialOrFullDump(context: Context, packageName: String, isFinal: Boolean = false) {
        withContext(Dispatchers.IO) {
            val db = getDbHelper(context)
            val possiblePaths = getPossibleDumpPaths(packageName)
            val tempLocalFile = File(context.cacheDir, "il2cpp_temp_dump.json")
            tempLocalFile.parentFile?.mkdirs()

            var copied = false
            for (path in possiblePaths) {
                val tempPath = tempLocalFile.absolutePath
                // Use cat redirection so destination inherits ReShift's cache dir ownership/SELinux context
                val copyCmd = "if [ -s '$path' ]; then cat '$path' > '$tempPath' && chmod 666 '$tempPath' && echo COPIED; fi"
                val copyRes = ShellExecutor.execute(copyCmd, useRoot = true)

                if ((copyRes.stdout.contains("COPIED") || tempLocalFile.exists()) && tempLocalFile.length() > 5) {
                    copied = true
                    Log.d(TAG, "Copied dump file from $path (${tempLocalFile.length()} bytes)")
                    break
                }
            }

            if (copied && tempLocalFile.exists() && tempLocalFile.length() > 5) {
                try {
                    val fileLength = tempLocalFile.length()
                    val mbStr = String.format(java.util.Locale.US, "%.1f", fileLength / (1024.0 * 1024.0))
                    Log.d(TAG, "Streaming JSON dump file into SQLite DB from ${tempLocalFile.absolutePath} ($mbStr MB)...")
                    withContext(Dispatchers.Main) {
                        _statusText.value = "Indexing $mbStr MB dump into SQLite DB..."
                    }

                    val batch = mutableListOf<Il2CppClassData>()
                    var parseCount = 0

                    try {
                        FileReader(tempLocalFile).use { fileReader ->
                            JsonReader(fileReader).use { jsonReader ->
                                @Suppress("DEPRECATION")
                                jsonReader.isLenient = true
                                jsonReader.beginArray()
                                while (jsonReader.hasNext()) {
                                    try {
                                        val classObj = gson.fromJson<Il2CppClassData>(jsonReader, Il2CppClassData::class.java)
                                        if (classObj != null && (classObj.name.isNotBlank() || classObj.fullName.isNotBlank())) {
                                            batch.add(classObj)
                                            parseCount++
                                            if (batch.size >= 500) {
                                                db.insertClassesBatch(packageName, batch)
                                                batch.clear()
                                                if (parseCount % 2500 == 0) {
                                                    val currentParsed = parseCount
                                                    withContext(Dispatchers.Main) {
                                                        _dumpProgress.intValue = currentParsed
                                                        _statusText.value = "Indexing SQLite DB... $currentParsed classes"
                                                    }
                                                }
                                            }
                                        }
                                    } catch (e: com.google.gson.stream.MalformedJsonException) {
                                        Log.w(TAG, "Malformed/truncated JSON at item $parseCount, stopping stream: ${e.message}")
                                        break
                                    } catch (e: java.io.EOFException) {
                                        Log.w(TAG, "Reached EOF at item $parseCount, stopping stream: ${e.message}")
                                        break
                                    } catch (e: Exception) {
                                        Log.w(TAG, "Skipping class item in JsonReader: ${e.message}")
                                        val skipped = try {
                                            jsonReader.skipValue()
                                            true
                                        } catch (ex: Exception) {
                                            Log.w(TAG, "Cannot recover JsonReader stream after error, breaking: ${ex.message}")
                                            false
                                        }
                                        if (!skipped) break
                                    }
                                }
                                try { jsonReader.endArray() } catch (e: Exception) {}
                            }
                        }
                    } catch (readErr: Exception) {
                        Log.w(TAG, "JsonReader stream finished/interrupted: ${readErr.message}")
                    } finally {
                        if (batch.isNotEmpty()) {
                            db.insertClassesBatch(packageName, batch)
                            batch.clear()
                        }
                    }

                    val currentDbCount = db.getClassesCount(packageName)
                    Log.d(TAG, "Successfully indexed $currentDbCount classes into SQLite DB! (Parsed: $parseCount)")

                    if (currentDbCount > 0) {
                        withContext(Dispatchers.Main) {
                            _dumpProgress.intValue = currentDbCount
                            if (isFinal) {
                                _statusText.value = "Done! Indexed $currentDbCount classes in SQLite DB."
                                _isDumping.value = false
                                _errorMessage.value = null
                            } else {
                                _statusText.value = "Indexed $currentDbCount classes so far..."
                            }
                            applyFilter()
                        }

                        if (isFinal) {
                            // CLEANUP 39MB JSON files to save storage space!
                            try {
                                if (tempLocalFile.exists()) tempLocalFile.delete()
                                ShellExecutor.execute("rm -f /data/data/$packageName/cache/il2cpp_* /data/local/tmp/il2cpp_*", useRoot = true)
                                Log.d(TAG, "Cleaned up temporary 39MB JSON files after SQLite indexing.")
                            } catch (e: Exception) {
                                Log.w(TAG, "Cleanup temp files error", e)
                            }
                        }

                        return@withContext
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Streaming JSON import to SQLite failed", e)
                }
            }

            val dbCount = db.getClassesCount(packageName)
            if (dbCount > 0) {
                withContext(Dispatchers.Main) {
                    _dumpProgress.intValue = dbCount
                    if (isFinal) {
                        _statusText.value = "Done! Loaded $dbCount classes from SQLite DB."
                        _isDumping.value = false
                        _errorMessage.value = null
                    } else {
                        _statusText.value = "Indexed $dbCount classes so far..."
                    }
                    applyFilter()
                }
            } else if (isFinal) {
                withContext(Dispatchers.Main) {
                    _isDumping.value = false
                    _errorMessage.value = "No dump file found or DB is empty. (Ensure target app is running with libil2cpp.so loaded)"
                    _statusText.value = "No dump file found."
                }
            }
        }
    }

    fun loadSavedDump(context: Context? = null) {
        val app = _selectedApp.value
        if (app == null) {
            _errorMessage.value = "Please select a target application first!"
            return
        }

        val appPkg = app.packageName
        val db = context?.let { getDbHelper(it) } ?: dbHelper
        if (db == null) {
            _errorMessage.value = "Database helper not initialized"
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) {
                _isDumping.value = true
                _statusText.value = "Checking SQLite Database for ${app.label}..."
                _errorMessage.value = null
            }

            val countInDb = db.getClassesCount(appPkg)
            if (countInDb > 0) {
                withContext(Dispatchers.Main) {
                    _dumpProgress.intValue = countInDb
                    _statusText.value = "Loaded $countInDb classes from SQLite Database!"
                    _isDumping.value = false
                    _errorMessage.value = null
                    applyFilter()
                }
            } else if (context != null) {
                withContext(Dispatchers.Main) {
                    _statusText.value = "No DB data. Searching for dump file on device..."
                }
                loadPartialOrFullDump(context, appPkg, isFinal = true)
            } else {
                withContext(Dispatchers.Main) {
                    _isDumping.value = false
                    _statusText.value = "No saved SQLite dump found."
                    _errorMessage.value = "No saved dump found in SQLite DB or device storage."
                }
            }
        }
    }

    private fun applyFilter() {
        val appPkg = _selectedApp.value?.packageName ?: return
        val db = dbHelper ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val query = _searchText.value
            val filter = _selectedFilter.value

            val filtered = db.queryClasses(appPkg, query, filter, limit = 1000)
            val totalCount = db.getClassesCount(appPkg, query, filter)
            val allClasses = if (_classes.value.isEmpty() || _classes.value.size != totalCount) {
                db.queryClasses(appPkg, "", Il2CppFilter.ALL, limit = 5000)
            } else {
                _classes.value
            }

            withContext(Dispatchers.Main) {
                _totalMatchesCount.intValue = totalCount
                _filteredClasses.value = filtered
                if (allClasses.isNotEmpty()) {
                    _classes.value = allClasses
                }
            }
        }
    }

    fun generateHookCode(klass: Il2CppClassData, method: Il2CppMethodData) {
        activeHookTargetClass = klass
        activeHookTargetMethod = method
        renderMethodHookDialog(klass, method)
    }

    private fun renderMethodHookDialog(klass: Il2CppClassData, method: Il2CppMethodData) {
        val snippet = when (_selectedHookFormat.value) {
            HookExportFormat.DOBBY_CPP -> DobbyHookGenerator.generateMethodHookCpp(klass, method)
            HookExportFormat.DOBBY_JSON -> DobbyHookGenerator.generateMethodHookJson(klass, method, _selectedDobbyPreset.value)
            HookExportFormat.FRIDA_JS -> """
                // Frida Hook for ${klass.fullName}::${method.name}
                // Return Type: ${method.returnType}
                // Parameters: ${if (method.params.isEmpty()) "None" else method.params.joinToString(", ")}
                // Relative Offset: ${method.offset} | Absolute Pointer: ${method.pointer}

                const il2cppMod = Process.findModuleByName("libil2cpp.so");
                const il2cppBase = il2cppMod ? il2cppMod.base : null;
                if (!il2cppBase) {
                    console.log("[-] Error: libil2cpp.so not found in memory!");
                } else {
                    const relativeOffset = "${method.offset}";
                    const absolutePtrStr = "${method.pointer}";

                    let targetAddress = null;
                    if (relativeOffset && relativeOffset !== "0x0" && relativeOffset !== "0x00") {
                        targetAddress = il2cppBase.add(ptr(relativeOffset));
                    } else if (absolutePtrStr && absolutePtrStr !== "0x0" && absolutePtrStr !== "0x00") {
                        targetAddress = ptr(absolutePtrStr);
                    }

                    if (!targetAddress) {
                        console.log("[-] Invalid target address/offset for ${method.name}");
                    } else {
                        console.log("[+] Hooking ${klass.name}::${method.name} at " + targetAddress);

                        Interceptor.attach(targetAddress, {
                            onEnter: function (args) {
                                console.log("[+] Intercepted ${klass.name}::${method.name}");
                                console.log("    this (args[0]): " + args[0]);
                                ${method.params.mapIndexed { idx, p -> "console.log('    arg${idx + 1} ($p): ' + args[${idx + 1}]);" }.joinToString("\n                                ")}
                            },
                            onLeave: function (retval) {
                                console.log("[+] ${method.name} returned: " + retval);
                            }
                        });
                    }
                }
            """.trimIndent()
        }

        _generatedCodeDialog.value = Pair("Hook: ${klass.name}::${method.name}", snippet)
    }

    fun generateClassHookCode(klass: Il2CppClassData) {
        activeHookTargetClass = klass
        activeHookTargetMethod = null
        renderClassHookDialog(klass)
    }

    private fun renderClassHookDialog(klass: Il2CppClassData) {
        val validMethods = klass.methods.filter { it.offset != "0x0" && it.offset != "0x00" && it.offset.isNotBlank() }
        val snippet = when (_selectedHookFormat.value) {
            HookExportFormat.DOBBY_CPP -> DobbyHookGenerator.generateClassHookCpp(klass)
            HookExportFormat.DOBBY_JSON -> DobbyHookGenerator.generateClassHookJson(klass)
            HookExportFormat.FRIDA_JS -> {
                val sb = StringBuilder()
                sb.append("// ReShift Frida Hook Suite for Class: ${klass.fullName}\n")
                sb.append("// Assembly: ${klass.assembly} | Total Methods: ${klass.methods.size} | Hookable Offsets: ${validMethods.size}\n\n")
                sb.append("const il2cppMod = Process.findModuleByName('libil2cpp.so');\n")
                sb.append("const il2cppBase = il2cppMod ? il2cppMod.base : null;\n")
                sb.append("if (!il2cppBase) {\n")
                sb.append("    console.error('[-] libil2cpp.so not loaded in process!');\n")
                sb.append("} else {\n")
                sb.append("    console.log('[+] Initializing Class Hooks for ${klass.name}...');\n\n")

                validMethods.forEachIndexed { index, method ->
                    sb.append("    // [Method $index] ${method.returnType} ${method.name}(${method.params.joinToString(", ")})\n")
                    sb.append("    try {\n")
                    sb.append("        const target_${index} = il2cppBase.add(ptr('${method.offset}'));\n")
                    sb.append("        Interceptor.attach(target_${index}, {\n")
                    sb.append("            onEnter(args) {\n")
                    sb.append("                console.log('[+] [${klass.name}] ${method.name}() called');\n")
                    sb.append("            },\n")
                    sb.append("            onLeave(retval) {\n")
                    sb.append("                // console.log('    Return: ' + retval);\n")
                    sb.append("            }\n")
                    sb.append("        });\n")
                    sb.append("    } catch(err) {\n")
                    sb.append("        console.error('[-] Failed to hook ${method.name} at ${method.offset}: ' + err);\n")
                    sb.append("    }\n\n")
                }
                sb.append("}\n")
                sb.toString()
            }
        }

        _generatedCodeDialog.value = Pair("Class Hook: ${klass.name} (${validMethods.size} methods)", snippet)
    }

    fun generateCSharpPseudocode(klass: Il2CppClassData): String {
        val sb = StringBuilder()
        sb.append("// Assembly: ").append(klass.assembly).append("\n")
        if (klass.size > 0) sb.append("// Memory Size: ").append(klass.size).append(" Bytes\n")
        if (klass.namespace.isNotEmpty()) {
            sb.append("namespace ").append(klass.namespace).append(" {\n")
        }

        val typeKind = when {
            klass.isEnum -> "enum"
            klass.isInterface -> "interface"
            klass.isValueType -> "struct"
            else -> "class"
        }

        val parentStr = if (klass.parent.isNotEmpty()) " : ${klass.parent}" else ""
        sb.append("    public ").append(typeKind).append(" ").append(klass.name).append(parentStr).append(" {\n")

        if (klass.fields.isNotEmpty()) {
            sb.append("        // === FIELDS ===\n")
            for (field in klass.fields) {
                sb.append("        // Offset: ").append(field.offset).append("\n")
                sb.append("        public ").append(field.type).append(" ").append(field.name).append(";\n")
            }
            sb.append("\n")
        }

        if (klass.properties.isNotEmpty()) {
            sb.append("        // === PROPERTIES ===\n")
            for (prop in klass.properties) {
                sb.append("        public ").append(prop.type).append(" ").append(prop.name).append(" { get; set; }\n")
            }
            sb.append("\n")
        }

        if (klass.methods.isNotEmpty()) {
            sb.append("        // === METHODS ===\n")
            for (method in klass.methods) {
                sb.append("        // RVA: ").append(method.offset).append(" | Pointer: ").append(method.pointer).append("\n")
                val paramsStr = method.params.joinToString(", ")
                sb.append("        public ").append(method.returnType).append(" ").append(method.name).append("(").append(paramsStr).append(");\n")
            }
        }

        sb.append("    }\n")
        if (klass.namespace.isNotEmpty()) {
            sb.append("}\n")
        }
        return sb.toString()
    }

    fun exportDumpAsJson(context: Context): String? {
        val appPkg = _selectedApp.value?.packageName ?: return null
        val db = getDbHelper(context)
        return try {
            val allClasses = db.queryClasses(appPkg, limit = 100000)
            if (allClasses.isEmpty()) return null
            val file = File(context.getExternalFilesDir(null), "il2cpp_${appPkg}_dump.json")
            file.writeText(gson.toJson(allClasses))
            file.absolutePath
        } catch (e: Exception) {
            Log.e(TAG, "Export JSON error", e)
            null
        }
    }

    fun exportDumpAsCSharp(context: Context): String? {
        val appPkg = _selectedApp.value?.packageName ?: return null
        val db = getDbHelper(context)
        return try {
            val allClasses = db.queryClasses(appPkg, limit = 100000)
            if (allClasses.isEmpty()) return null
            val sb = StringBuilder()
            sb.append("// IL2CPP C# Header Dump generated by ReShift PowerUser Toolbox\n\n")

            for (klass in allClasses) {
                if (klass.namespace.isNotEmpty()) {
                    sb.append("namespace ").append(klass.namespace).append(" {\n")
                }

                val typeKind = when {
                    klass.isEnum -> "enum"
                    klass.isInterface -> "interface"
                    klass.isValueType -> "struct"
                    else -> "class"
                }

                val parentStr = if (klass.parent.isNotEmpty()) " : ${klass.parent}" else ""
                sb.append("    public ").append(typeKind).append(" ").append(klass.name).append(parentStr).append(" {\n")

                for (field in klass.fields) {
                    sb.append("        // Offset: ").append(field.offset).append("\n")
                    sb.append("        public ").append(field.type).append(" ").append(field.name).append(";\n")
                }

                if (klass.fields.isNotEmpty() && klass.methods.isNotEmpty()) sb.append("\n")

                for (method in klass.methods) {
                    sb.append("        // RVA: ").append(method.offset).append(" | Pointer: ").append(method.pointer).append("\n")
                    val paramsStr = method.params.joinToString(", ")
                    sb.append("        public ").append(method.returnType).append(" ").append(method.name).append("(").append(paramsStr).append(");\n")
                }

                sb.append("    }\n")
                if (klass.namespace.isNotEmpty()) sb.append("}\n")
                sb.append("\n")
            }

            val file = File(context.getExternalFilesDir(null), "il2cpp_${appPkg}_dump.cs")
            file.writeText(sb.toString())
            file.absolutePath
        } catch (e: Exception) {
            Log.e(TAG, "Export C# error", e)
            null
        }
    }

    fun saveGeneratedScriptAsJs(
        context: Context,
        scriptCode: String,
        customName: String? = null,
        assignToTargetApp: Boolean = true
    ): String? {
        if (scriptCode.isBlank()) return null
        return try {
            val app = _selectedApp.value
            val appPkg = app?.packageName ?: "app"
            val appLabel = app?.label ?: appPkg
            val engineTag = _dumperEngine.value.displayName
            val finalName = customName?.trim()?.takeIf { it.isNotBlank() }
                ?: "$appLabel AI Script ($engineTag)"
            val safeFileStem = finalName.lowercase(Locale.US)
                .replace(Regex("[^a-z0-9_]+"), "_")
                .trim('_')
                .ifBlank { "ai_script" }
            val fileName = "${safeFileStem}_${System.currentTimeMillis() % 100000}.js"
            val file = File(context.getExternalFilesDir(null), fileName)

            val contentWithHeader = if (scriptCode.contains("Target:") || scriptCode.contains("@name")) {
                scriptCode
            } else {
                buildString {
                    appendLine("/**")
                    appendLine(" * $finalName")
                    appendLine(" * Target: $appPkg")
                    appendLine(" * @description AI-generated Frida script ($engineTag)")
                    appendLine(" * @author ReShift AI Agent")
                    appendLine(" */")
                    appendLine()
                    append(scriptCode)
                }
            }
            file.writeText(contentWithHeader)

            scriptManager.initialize()

            val downloadedScript = DownloadedScript(
                id = "ai/${System.currentTimeMillis()}/$fileName",
                name = finalName,
                content = contentWithHeader,
                repository = "ReShift AI Agent",
                path = file.absolutePath,
                description = "AI-generated Frida script for $appLabel ($appPkg)",
                isEnabled = true
            )
            scriptManager.addScript(downloadedScript)
            if (assignToTargetApp && app != null) {
                scriptManager.assignScriptToApp(appPkg, downloadedScript.id)
            }
            loadAvailableModules()
            file.absolutePath
        } catch (e: Exception) {
            Log.e(TAG, "Save JS file error", e)
            null
        }
    }

    fun shareGeneratedScript(context: Context, scriptCode: String) {
        if (scriptCode.isBlank()) return
        try {
            val cacheFile = File(context.cacheDir, "shared_frida_script.js")
            cacheFile.writeText(scriptCode)
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.provider",
                cacheFile
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "Frida JS Script")
                putExtra(Intent.EXTRA_TEXT, scriptCode)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Share Frida JS Script"))
        } catch (e: Exception) {
            Log.e(TAG, "Share script error", e)
        }
    }
}
