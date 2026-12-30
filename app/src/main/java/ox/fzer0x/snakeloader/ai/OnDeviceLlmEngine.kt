package ox.fzer0x.snakeloader.ai

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import androidx.annotation.Keep
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class OnDeviceLlmEngine : AutoCloseable {

    @Keep
    fun interface NativeProgressCallback {
        @Keep
        fun onProgress(tokensGenerated: Int, partialText: String)
    }

    companion object {
        private const val TAG = "OnDeviceLlmEngine"
        const val MIN_VALID_GGUF_BYTES = 50L * 1024 * 1024 // 50 MB sanity minimum for any valid LLM GGUF
        private var nativeLibraryLoaded = false

        fun isValidGgufHeader(file: File): Boolean {
            if (!file.exists() || file.length() < 16) return false
            return try {
                FileInputStream(file).use { fis ->
                    val header = ByteArray(4)
                    val read = fis.read(header)
                    read >= 4 &&
                        header[0] == 'G'.code.toByte() &&
                        header[1] == 'G'.code.toByte() &&
                        header[2] == 'U'.code.toByte() &&
                        header[3] == 'F'.code.toByte()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error validating GGUF header for ${file.name}", e)
                false
            }
        }

        init {
            try {
                System.loadLibrary("reshift_llama")
                nativeLibraryLoaded = true
                Log.i(TAG, "Successfully loaded native library libreshift_llama.so")
            } catch (e: UnsatisfiedLinkError) {
                Log.e(TAG, "Failed to load native library libreshift_llama.so", e)
                nativeLibraryLoaded = false
            }
        }
    }

    private external fun nativeGetEngineInfo(): String

    private external fun nativeSupportsGpuOffload(): Boolean

    private external fun nativeInitModel(
        modelPath: String,
        nGpuLayers: Int,
        requestedCtx: Int,
        requestedThreads: Int,
        requestedThreadsBatch: Int,
        requestedBatch: Int,
        requestedUbatch: Int,
        kvCacheType: Int,
        flashAttn: Boolean,
        useMmap: Boolean,
        useMlock: Boolean
    ): Long

    private external fun nativeCancelGeneration(contextPtr: Long, generationId: Long)

    private external fun nativeClearKvCache(contextPtr: Long)

    private external fun nativeGenerate(
        contextPtr: Long,
        generationId: Long,
        clearCache: Boolean,
        prompt: String,
        systemInstruction: String?,
        maxTokens: Int,
        temperature: Float,
        gbnfGrammar: String?,
        grammarRoot: String?,
        callback: NativeProgressCallback?
    ): String?

    private external fun nativeFreeModel(contextPtr: Long)

    fun getEngineInfo(): String {
        if (!nativeLibraryLoaded) return "llama.cpp (native library unavailable)"
        return runCatching { nativeGetEngineInfo() }
            .getOrDefault("llama.cpp (GBNF enabled)")
    }

    fun supportsNativeGpuOffload(): Boolean {
        if (!nativeLibraryLoaded) return false
        return runCatching { nativeSupportsGpuOffload() }.getOrDefault(false)
    }

    fun isModelLoadedInRam(): Boolean = cachedContextPtr != 0L

    fun getModelsDir(context: Context): File {
        val dir = File(context.filesDir, "models")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun listDownloadedModels(context: Context): List<File> {
        val dir = getModelsDir(context)
        return dir.listFiles { file ->
            file.isFile &&
                file.name.endsWith(".gguf", ignoreCase = true) &&
                file.length() >= MIN_VALID_GGUF_BYTES &&
                validateGgufHeader(file)
        }?.toList() ?: emptyList()
    }

    fun validateGgufHeader(file: File): Boolean = isValidGgufHeader(file)

    private val sessionLock = Any()

    @Volatile
    private var cachedContextPtr: Long = 0L
    @Volatile
    private var cachedModelPath: String = ""
    @Volatile
    private var cachedConfigSignature: String = ""
    @Volatile
    private var cachedContextSize: Int = 0

    // Tracks active nativeGenerate() execution so onTrimMemory() / handover unloads never UAF
    private val isGenerating = AtomicBoolean(false)
    @Volatile
    private var unloadRequestedDuringGeneration = false

    // Monotonic generation counter to tie cancellation strictly to the active generation
    private val generationCounter = AtomicLong(0L)

    /**
     * Immediately interrupts any in-flight native llama.cpp prefill or decode loop.
     * Safe to call from any thread (including Main thread on Abort button press).
     */
    fun cancelActiveGeneration() {
        val ptr = cachedContextPtr
        if (ptr != 0L && nativeLibraryLoaded) {
            val currentGen = generationCounter.get()
            if (currentGen > 0L) {
                runCatching { nativeCancelGeneration(ptr, currentGen) }
                    .onFailure { Log.w(TAG, "Error cancelling native generation: ${it.message}") }
            }
        }
    }

    /**
     * Explicitly wipes the native KV cache and cached prompt tokens so the next generation
     * starts from a 100% clean slate.
     */
    fun clearKvCache() {
        val ptr = cachedContextPtr
        if (ptr != 0L && nativeLibraryLoaded) {
            runCatching { nativeClearKvCache(ptr) }
                .onFailure { Log.w(TAG, "Error clearing native KV cache: ${it.message}") }
        }
    }

    fun getOrInitSession(modelPath: String, config: LlmPowerConfig): Long {
        val signature = config.nativeSessionSignature()
        val effectiveGpuLayers = if (config.useGpuOffload && supportsNativeGpuOffload()) {
            config.gpuLayers.coerceIn(0, 99)
        } else {
            0
        }

        synchronized(sessionLock) {
            if (cachedContextPtr != 0L) {
                if (cachedModelPath == modelPath && cachedConfigSignature == signature) {
                    Log.i(TAG, "Reusing cached native GGUF session at pointer 0x${cachedContextPtr.toString(16)} (n_ctx=$cachedContextSize, sig=$signature)")
                    return cachedContextPtr
                } else {
                    Log.i(TAG, "Model path or Power Config changed ($cachedConfigSignature -> $signature). Unloading existing cached session...")
                    unloadModelLocked()
                }
            }

            Log.i(
                TAG,
                "Initializing new native GGUF session: $modelPath | gpuLayers=$effectiveGpuLayers | " +
                    "n_ctx=${config.contextSize} | threads=${config.decodeThreads}/${config.prefillThreads} | " +
                    "batch=${config.batchSize}/${config.ubatchSize} | kv=${config.kvCacheType.label} | " +
                    "flashAttn=${config.flashAttention} | mmap=${config.useMmap} | mlock=${config.useMlock}"
            )
            val ptr = nativeInitModel(
                modelPath = modelPath,
                nGpuLayers = effectiveGpuLayers,
                requestedCtx = config.contextSize,
                requestedThreads = config.decodeThreads,
                requestedThreadsBatch = config.prefillThreads,
                requestedBatch = config.batchSize,
                requestedUbatch = config.ubatchSize,
                kvCacheType = config.kvCacheType.nativeCode,
                flashAttn = config.flashAttention,
                useMmap = config.useMmap,
                useMlock = config.useMlock
            )
            if (ptr != 0L) {
                cachedContextPtr = ptr
                cachedModelPath = modelPath
                cachedConfigSignature = signature
                cachedContextSize = config.contextSize
            }
            return ptr
        }
    }

    /**
     * Thread-safely unloads the cached GGUF model to release ~1.5-2.2 GB native RSS when
     * ReShift moves to the background or hands over focus to a heavy target game.
     * If native inference is currently running, defers the unload until generation completes
     * so we never free the native context while llama.cpp is decoding.
     */
    fun unloadModelIfIdle(reason: String = "background"): Boolean {
        synchronized(sessionLock) {
            if (cachedContextPtr == 0L) {
                unloadRequestedDuringGeneration = false
                return false
            }
            if (isGenerating.get()) {
                unloadRequestedDuringGeneration = true
                Log.i(TAG, "Deferring GGUF unload ($reason) until active generation finishes")
                return false
            }
            Log.i(TAG, "Unloading GGUF model ($reason) to free native RAM")
            unloadModelLocked()
            return true
        }
    }

    fun unloadModel() {
        synchronized(sessionLock) {
            if (isGenerating.get()) {
                unloadRequestedDuringGeneration = true
                cancelActiveGeneration()
                Log.i(TAG, "Requested GGUF unload while generating; cancelled generation and deferred free")
                return
            }
            unloadModelLocked()
        }
    }

    override fun close() {
        unloadModel()
    }

    @Suppress("removal")
    protected fun finalize() {
        unloadModel()
    }

    private fun unloadModelLocked() {
        if (cachedContextPtr != 0L) {
            val ptr = cachedContextPtr
            try {
                Log.i(TAG, "Unloading cached native GGUF session (0x${ptr.toString(16)})...")
                nativeFreeModel(ptr)
            } catch (e: Exception) {
                Log.e(TAG, "Error freeing native model session", e)
            } finally {
                cachedContextPtr = 0L
                cachedModelPath = ""
                cachedConfigSignature = ""
                cachedContextSize = 0
            }
        }
    }

    suspend fun generateContent(
        context: Context,
        modelPath: String,
        systemInstruction: String?,
        prompt: String,
        useGpu: Boolean = false,
        powerConfig: LlmPowerConfig? = null,
        gbnfGrammar: String? = null,
        grammarRoot: String = AgentGbnfGrammars.DEFAULT_ROOT_RULE,
        temperature: Float = 0.2f,
        maxTokens: Int? = null,
        clearCache: Boolean = true,
        onProgress: ((Int, String) -> Unit)? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()

        if (!nativeLibraryLoaded) {
            return@withContext Result.failure(
                IllegalStateException("Native JNI inference library (libreshift_llama.so) could not be loaded. Please check system architecture (arm64-v8a / armeabi-v7a / x86).")
            )
        }

        val downloadedModels = listDownloadedModels(context)
        val selectedFile = if (modelPath.isNotBlank()) {
            File(modelPath)
        } else {
            downloadedModels.firstOrNull()
        }

        if (selectedFile == null || !selectedFile.exists() || selectedFile.length() < 1000) {
            return@withContext Result.failure(
                IllegalArgumentException("No local GGUF model found on phone. Please download a model (e.g. qwen2.5-coder-1.5b.gguf) in Settings.")
            )
        }

        if (!validateGgufHeader(selectedFile)) {
            return@withContext Result.failure(
                IllegalArgumentException("File '${selectedFile.name}' is not a valid GGUF model or is incomplete. Invalid magic bytes.")
            )
        }

        val nativeGpuSupported = supportsNativeGpuOffload()
        val baseConfig = powerConfig ?: DeviceHardwareProfiler.buildRecommendedConfig(
            context = context,
            nativeGpuOffloadSupported = nativeGpuSupported
        ).config.copy(
            useGpuOffload = useGpu && nativeGpuSupported,
            gpuLayers = if (useGpu && nativeGpuSupported) 99 else 0
        )

        val (effectiveConfig, guardNote) = DeviceHardwareProfiler.applyRuntimeThermalAndBatteryGuard(
            context = context,
            config = baseConfig,
            nativeGpuOffloadSupported = nativeGpuSupported
        )
        val effectiveMaxTokens = maxTokens ?: effectiveConfig.maxOutputTokens
        val effectiveGrammar = gbnfGrammar?.takeIf { it.isNotBlank() }
        val modelSizeMb = selectedFile.length() / (1024 * 1024)
        val targetSignature = effectiveConfig.nativeSessionSignature()
        val willReuseSession = cachedContextPtr != 0L &&
            cachedModelPath == selectedFile.absolutePath &&
            cachedConfigSignature == targetSignature

        val guardSuffix = if (guardNote != null) " | [$guardNote]" else ""
        onProgress?.invoke(
            -1,
            if (willReuseSession) {
                "Using warm GGUF session: ${selectedFile.name} (n_ctx=$cachedContextSize, ${effectiveConfig.decodeThreads}/${effectiveConfig.prefillThreads}T, ${effectiveConfig.kvCacheType.label})$guardSuffix"
            } else {
                "Loading GGUF model: ${selectedFile.name} ($modelSizeMb MB, n_ctx=${effectiveConfig.contextSize}, ${effectiveConfig.decodeThreads}/${effectiveConfig.prefillThreads}T, ${effectiveConfig.kvCacheType.label})$guardSuffix"
            }
        )

        Log.i(
            TAG,
            "Starting Native On-Device GGUF Inference: ${selectedFile.absolutePath} " +
                "($modelSizeMb MB) | Profile: ${effectiveConfig.profile.name} " +
                "| Backend: ${if (effectiveConfig.useGpuOffload && nativeGpuSupported) "GPU (${effectiveConfig.gpuLayers}L)" else "CPU NEON"} " +
                "| n_ctx=${effectiveConfig.contextSize} | threads=${effectiveConfig.decodeThreads}/${effectiveConfig.prefillThreads} " +
                "| batch=${effectiveConfig.batchSize}/${effectiveConfig.ubatchSize} | KV=${effectiveConfig.kvCacheType.label} " +
                "| clearCache=$clearCache | GBNF: ${if (effectiveGrammar != null) "ON" else "OFF"}$guardSuffix"
        )

        val loadStartMs = System.currentTimeMillis()
        val contextPtr = synchronized(sessionLock) {
            unloadRequestedDuringGeneration = false
            val ptr = getOrInitSession(selectedFile.absolutePath, effectiveConfig)
            if (ptr != 0L) {
                isGenerating.set(true)
            }
            ptr
        }
        if (contextPtr == 0L) {
            return@withContext Result.failure(
                IllegalStateException("Native GGUF model initialization in RAM failed. Try lowering Context Window or switching KV Cache to Q4_0 in Power Management.")
            )
        }
        val loadElapsedMs = System.currentTimeMillis() - loadStartMs
        onProgress?.invoke(
            -1,
            if (willReuseSession) {
                "Model ready (warm RAM cache). Starting prompt prefill..."
            } else {
                "Model loaded into RAM in ${loadElapsedMs / 1000.0}s (${selectedFile.name}). Starting prompt prefill..."
            }
        )

        val genId = generationCounter.incrementAndGet()
        val callerJob = currentCoroutineContext().job
        val cancelHandle = callerJob.invokeOnCompletion { cause ->
            if (cause != null) {
                runCatching { nativeCancelGeneration(contextPtr, genId) }
            }
        }

        try {
            currentCoroutineContext().ensureActive()

            val callback = NativeProgressCallback { tokens, text ->
                if (callerJob.isActive) {
                    onProgress?.invoke(tokens, text)
                }
            }

            val generatedCode = nativeGenerate(
                contextPtr = contextPtr,
                generationId = genId,
                clearCache = clearCache,
                prompt = prompt,
                systemInstruction = systemInstruction,
                maxTokens = effectiveMaxTokens,
                temperature = temperature,
                gbnfGrammar = effectiveGrammar,
                grammarRoot = if (effectiveGrammar != null) grammarRoot else null,
                callback = callback
            )

            currentCoroutineContext().ensureActive()

            if (!generatedCode.isNullOrBlank()) {
                Result.success(generatedCode.trim())
            } else {
                Result.failure(
                    IllegalStateException("Native GGUF inference produced empty code.")
                )
            }
        } catch (ce: CancellationException) {
            runCatching { nativeCancelGeneration(contextPtr, genId) }
            throw ce
        } catch (e: Exception) {
            Log.e(TAG, "Native GGUF inference error", e)
            unloadRequestedDuringGeneration = true
            Result.failure(e)
        } finally {
            cancelHandle.dispose()
            synchronized(sessionLock) {
                isGenerating.set(false)
                if (unloadRequestedDuringGeneration || !effectiveConfig.keepWarmSession) {
                    val reason = if (unloadRequestedDuringGeneration) "deferred" else "keepWarmSession=OFF"
                    unloadRequestedDuringGeneration = false
                    Log.i(TAG, "Unloading GGUF model after generation ($reason)")
                    unloadModelLocked()
                }
            }
        }
    }
}
