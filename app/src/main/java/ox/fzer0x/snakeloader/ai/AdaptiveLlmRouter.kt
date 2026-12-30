package ox.fzer0x.snakeloader.ai

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import ox.fzer0x.snakeloader.FridaManager
import ox.fzer0x.snakeloader.network.GeminiApiService
import ox.fzer0x.snakeloader.network.OllamaApiService
import java.io.File

class AdaptiveLlmRouter(
    private val fridaManager: FridaManager,
    private val onDeviceLlmEngine: OnDeviceLlmEngine,
    private val ollamaApiService: OllamaApiService,
    private val geminiApiService: GeminiApiService
) {

    companion object {
        private const val TAG = "AdaptiveLlmRouter"
        private const val ON_DEVICE_MAX_PROMPT_CHARS = 16000
    }

    private fun getAvailableRamMb(context: Context): Long {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return 2000L
        val memoryInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memoryInfo)
        return memoryInfo.availMem / (1024 * 1024)
    }

    fun cancelActiveOnDeviceGeneration() {
        onDeviceLlmEngine.cancelActiveGeneration()
    }

    fun clearOnDeviceKvCache() {
        onDeviceLlmEngine.clearKvCache()
    }

    fun unloadOnDeviceModel(reason: String = "agent_handover"): Boolean {
        return onDeviceLlmEngine.unloadModelIfIdle(reason)
    }

    fun supportsNativeGpuOffload(): Boolean = onDeviceLlmEngine.supportsNativeGpuOffload()

    fun isOnDeviceModelLoadedInRam(): Boolean = onDeviceLlmEngine.isModelLoadedInRam()

    private fun computeMaxPromptChars(powerConfig: LlmPowerConfig): Int {
        // Reserve room for system prompt + output tokens (~3.5 chars/token)
        val promptTokenBudget = (powerConfig.contextSize - 512).coerceAtLeast(1024)
        return (promptTokenBudget * 3.5f).toInt().coerceIn(4000, 48000)
    }

    private fun resolvePreferredOnDeviceModel(context: Context): File? {
        val configuredPath = fridaManager.settings.onDeviceModelPath
        if (configuredPath.isNotBlank()) {
            val configuredFile = File(configuredPath)
            if (configuredFile.isFile &&
                configuredFile.length() >= OnDeviceLlmEngine.MIN_VALID_GGUF_BYTES &&
                onDeviceLlmEngine.validateGgufHeader(configuredFile)
            ) {
                return configuredFile
            }
        }
        val downloadedModels = onDeviceLlmEngine.listDownloadedModels(context)
        return downloadedModels.find { it.name.contains("qwen", ignoreCase = true) }
            ?: downloadedModels.firstOrNull()
    }

    suspend fun routeAndExecute(
        context: Context,
        prompt: String,
        systemInstruction: String?,
        selectedProviderSetting: String,
        gbnfGrammar: String? = null,
        grammarRoot: String = AgentGbnfGrammars.DEFAULT_ROOT_RULE,
        clearCache: Boolean = true,
        onProgress: ((Int, String) -> Unit)? = null
    ): Result<String> {
        val freeRam = getAvailableRamMb(context)
        Log.i(
            TAG,
            "Routing LLM Request. Provider: $selectedProviderSetting | Free RAM: $freeRam MB | Prompt: ${prompt.length} chars | clearCache=$clearCache | GBNF: ${gbnfGrammar != null}"
        )

        if (selectedProviderSetting == "GEMINI") {
            return executeGemini(prompt, systemInstruction, onProgress)
        }

        if (selectedProviderSetting == "OLLAMA") {
            return executeOllama(prompt, systemInstruction, onProgress)
        }

        if (selectedProviderSetting == "ON_DEVICE_GGUF") {
            val selectedModel = resolvePreferredOnDeviceModel(context)

            if (selectedModel == null) {
                Log.w(TAG, "No local GGUF model found on device. Trying fallback to Ollama/Gemini...")
                return fallbackToOllamaOrGemini(prompt, systemInstruction, onProgress)
            }

            val selectedModelName = selectedModel.name.lowercase()
            val minRamMb = when {
                selectedModelName.contains("8b") -> 6000L
                selectedModelName.contains("7b") -> 5500L
                selectedModelName.contains("4b") -> 3200L
                selectedModelName.contains("3b") -> 2500L
                else -> 1200L
            }

            if (freeRam < minRamMb) {
                Log.w(TAG, "Low RAM ($freeRam MB free, required: $minRamMb MB for ${selectedModel.name}). Executing inference carefully...")
            }

            val powerConfig = fridaManager.settings.llmPowerConfig
            val maxPromptChars = computeMaxPromptChars(powerConfig)
            val effectivePrompt = if (prompt.length > maxPromptChars) {
                val truncated = truncatePromptSafely(prompt, maxPromptChars)
                Log.i(TAG, "Prompt truncated safely (${prompt.length} -> ${truncated.length} chars) for On-Device GGUF context window (n_ctx=${powerConfig.contextSize}).")
                truncated
            } else {
                prompt
            }

            val effectiveGrammar = if (fridaManager.settings.useGbnfGrammarConstrainedTooling) gbnfGrammar else null
            Log.i(
                TAG,
                "Executing native On-Device GGUF (${selectedModel.name}) via ${onDeviceLlmEngine.getEngineInfo()} " +
                    "(Profile: ${powerConfig.profile.shortLabel}, n_ctx=${powerConfig.contextSize}, KV=${powerConfig.kvCacheType.label}, GBNF: ${effectiveGrammar != null}, clearCache: $clearCache)..."
            )
            val result = try {
                onDeviceLlmEngine.generateContent(
                    context = context,
                    modelPath = selectedModel.absolutePath,
                    systemInstruction = systemInstruction,
                    prompt = effectivePrompt,
                    useGpu = powerConfig.useGpuOffload,
                    powerConfig = powerConfig,
                    gbnfGrammar = effectiveGrammar,
                    grammarRoot = grammarRoot,
                    clearCache = clearCache,
                    onProgress = onProgress
                )
            } catch (ce: CancellationException) {
                throw ce
            }

            if (result.isSuccess) {
                return result
            }

            Log.e(TAG, "On-Device inference failed (${result.exceptionOrNull()?.message}). Trying fallback...")
            return fallbackToOllamaOrGemini(prompt, systemInstruction, onProgress)
        }

        return executeGemini(prompt, systemInstruction, onProgress)
    }

    suspend fun executeQwenForScriptGeneration(
        context: Context,
        prompt: String,
        systemInstruction: String?,
        gbnfGrammar: String? = null,
        grammarRoot: String = AgentGbnfGrammars.DEFAULT_ROOT_RULE,
        clearCache: Boolean = true,
        onProgress: ((Int, String) -> Unit)? = null
    ): Result<String> {
        val freeRam = getAvailableRamMb(context)
        Log.i(TAG, "Executing On-Device GGUF for Script Generation. Free RAM: $freeRam MB | clearCache=$clearCache | GBNF: ${gbnfGrammar != null}")

        val selectedModel = resolvePreferredOnDeviceModel(context)

        if (selectedModel != null) {
            val powerConfig = fridaManager.settings.llmPowerConfig
            val maxPromptChars = computeMaxPromptChars(powerConfig)
            val effectivePrompt = if (prompt.length > maxPromptChars) {
                truncatePromptSafely(prompt, maxPromptChars)
            } else {
                prompt
            }
            val effectiveGrammar = if (fridaManager.settings.useGbnfGrammarConstrainedTooling) gbnfGrammar else null
            Log.i(
                TAG,
                "Executing On-Device GGUF model (${selectedModel.name}) via ${onDeviceLlmEngine.getEngineInfo()} " +
                    "(Profile: ${powerConfig.profile.shortLabel}, n_ctx=${powerConfig.contextSize}, GBNF: ${effectiveGrammar != null}, clearCache: $clearCache)..."
            )
            val onDeviceRes = try {
                onDeviceLlmEngine.generateContent(
                    context = context,
                    modelPath = selectedModel.absolutePath,
                    systemInstruction = systemInstruction,
                    prompt = effectivePrompt,
                    useGpu = powerConfig.useGpuOffload,
                    powerConfig = powerConfig,
                    gbnfGrammar = effectiveGrammar,
                    grammarRoot = grammarRoot,
                    clearCache = clearCache,
                    onProgress = onProgress
                )
            } catch (ce: CancellationException) {
                throw ce
            }
            if (onDeviceRes.isSuccess) {
                return onDeviceRes
            }
        }

        if (fridaManager.settings.ollamaBaseUrl.isNotBlank()) {
            Log.i(TAG, "Executing Ollama fallback...")
            val ollamaRes = executeOllama(prompt, systemInstruction, onProgress)
            if (ollamaRes.isSuccess) return ollamaRes
        }

        if (fridaManager.settings.geminiApiKey.isNotBlank()) {
            Log.i(TAG, "Fallback to Gemini for generation since On-Device GGUF is unavailable...")
            return executeGemini(prompt, systemInstruction, onProgress)
        }

        return Result.failure(IllegalStateException("No local GGUF model or fallback LLM provider available."))
    }

    fun getOnDeviceEngineInfo(): String = onDeviceLlmEngine.getEngineInfo()

    private suspend fun fallbackToOllamaOrGemini(
        prompt: String,
        systemInstruction: String?,
        onProgress: ((Int, String) -> Unit)? = null
    ): Result<String> {
        if (fridaManager.settings.ollamaBaseUrl.isNotBlank()) {
            val ollamaRes = executeOllama(prompt, systemInstruction, onProgress)
            if (ollamaRes.isSuccess) return ollamaRes
        }

        if (fridaManager.settings.geminiApiKey.isNotBlank()) {
            return executeGemini(prompt, systemInstruction, onProgress)
        }

        return Result.failure(
            IllegalStateException("On-Device GGUF could not be executed and neither Ollama nor a Gemini API Key is configured in settings.")
        )
    }

    private suspend fun executeGemini(
        prompt: String,
        systemInstruction: String?,
        onProgress: ((Int, String) -> Unit)? = null
    ): Result<String> {
        if (fridaManager.settings.geminiApiKey.isBlank()) {
            return Result.failure(IllegalArgumentException("Gemini API Key is not configured in settings."))
        }
        return geminiApiService.generateContent(
            apiKey = fridaManager.settings.geminiApiKey,
            model = fridaManager.settings.geminiModel,
            systemInstructionText = systemInstruction ?: Il2CppAiAssistant.SYSTEM_INSTRUCTION,
            prompt = prompt,
            onProgress = onProgress
        )
    }

    private suspend fun executeOllama(
        prompt: String,
        systemInstruction: String?,
        onProgress: ((Int, String) -> Unit)? = null
    ): Result<String> {
        return ollamaApiService.generateContent(
            baseUrl = fridaManager.settings.ollamaBaseUrl,
            model = fridaManager.settings.ollamaModel,
            systemInstructionText = systemInstruction ?: Il2CppAiAssistant.SYSTEM_INSTRUCTION,
            prompt = prompt,
            onProgress = onProgress
        )
    }

    private fun truncatePromptSafely(prompt: String, maxChars: Int = ON_DEVICE_MAX_PROMPT_CHARS): String {
        if (prompt.length <= maxChars) return prompt

        // Preserve head (65%) and tail (30%) so final instructions/directives at the end are never lost
        val headBudget = (maxChars * 65) / 100
        val tailBudget = (maxChars * 30) / 100
        val marker = "\n\n[... Middle context truncated cleanly for local context window ...]\n\n"

        val headSlice = prompt.substring(0, headBudget)
        val cleanHeadEnd = headSlice.lastIndexOf("\n\n").takeIf { it > headBudget - 1500 }
            ?: headSlice.lastIndexOf('\n').takeIf { it > headBudget - 500 }
            ?: headBudget

        val rawTailStart = (prompt.length - tailBudget).coerceAtLeast(cleanHeadEnd + 1)
        val cleanTailStart = prompt.indexOf('\n', rawTailStart).let { idx ->
            if (idx in rawTailStart until (prompt.length - 1)) idx + 1 else rawTailStart
        }

        return prompt.substring(0, cleanHeadEnd).trimEnd() + marker + prompt.substring(cleanTailStart).trimStart()
    }
}
