package ox.fzer0x.snakeloader.ai

import com.google.gson.annotations.SerializedName

enum class LlmPowerProfile(
    val displayName: String,
    val shortLabel: String,
    val description: String
) {
    AUTO_RECOMMENDED(
        displayName = "Auto (Device Optimal)",
        shortLabel = "Auto",
        description = "Hardware-calibrated configuration tailored to your exact SoC, RAM & thermal envelope"
    ),
    ECO_BATTERY(
        displayName = "Eco / Battery Saver",
        shortLabel = "Eco",
        description = "Minimal heat & power draw with conservative threads, Q4_0 KV cache & aggressive thermal guard"
    ),
    BALANCED(
        displayName = "Balanced",
        shortLabel = "Balanced",
        description = "Optimal speed-to-thermals ratio for sustained multi-turn autonomous agent sessions"
    ),
    PERFORMANCE(
        displayName = "Performance",
        shortLabel = "Perf",
        description = "High prefill throughput & larger context window using performance core clusters"
    ),
    ULTRA_MAX(
        displayName = "Ultra / Flagship",
        shortLabel = "Ultra",
        description = "Maximum context, batch size & thread saturation for high-RAM / actively cooled devices"
    ),
    CUSTOM(
        displayName = "Custom",
        shortLabel = "Custom",
        description = "User-tuned CPU, RAM, KV-cache, GPU & thermal parameters"
    )
}

enum class KvCacheQuantType(
    val nativeCode: Int,
    val label: String,
    val bytesPerElement: Float,
    val description: String
) {
    F16(0, "FP16", 2.0f, "Full precision KV-cache (highest RAM usage, zero quantization loss)"),
    Q8_0(1, "Q8_0", 1.06f, "8-bit quantized KV-cache (~50% less RAM & bandwidth, near-lossless)"),
    Q4_0(2, "Q4_0", 0.56f, "4-bit quantized KV-cache (~72% less RAM, best for 4-6 GB devices)")
}

enum class CpuAffinityMode(
    val nativeCode: Int,
    val label: String,
    val description: String
) {
    AUTO_BIG_LITTLE(0, "Auto big.LITTLE", "Smart split: bandwidth-optimal decode, high-throughput prefill"),
    PERFORMANCE_ONLY(1, "Perf Cores", "Prioritize Prime/Big cores for lowest latency per token"),
    ALL_CORES(2, "All Cores", "Spread prefill across all cores (higher peak heat)"),
    EFFICIENCY_ONLY(3, "Efficiency", "Conservative thread cap to minimize thermal throttling & battery drain")
}

enum class ThermalGuardPolicy(
    val label: String,
    val description: String
) {
    OFF("Off", "No automatic thermal throttling (use with active cooling only)"),
    BALANCED("Balanced", "Step down threads & batch size at Severe thermal status"),
    AGGRESSIVE("Aggressive", "Step down early at Moderate thermal status to keep device cool")
}

enum class DeviceRamTier(
    val label: String,
    val recommendedModelSummary: String
) {
    LOW_END_4GB("Entry / Low RAM (<= 4 GB)", "1.5B Q4_K_M (~1.1 GB)"),
    MID_RANGE_6GB("Mid-Range (6 GB)", "1.5B–3B Q4_K_M (~1.1–1.9 GB)"),
    UPPER_MID_8GB("Upper-Mid (8 GB)", "3B–4B Q4_K_M (~1.9–2.5 GB)"),
    HIGH_END_12GB("High-End (12 GB)", "4B–7B Q4_K_M (~2.5–4.6 GB)"),
    FLAGSHIP_16GB_PLUS("Flagship / Gaming (16+ GB)", "7B–8B Q4_K_M (~4.6–4.9 GB)")
}

data class LlmPowerConfig(
    @SerializedName("profile") val profile: LlmPowerProfile = LlmPowerProfile.AUTO_RECOMMENDED,

    // CPU & Compute
    @SerializedName("decodeThreads") val decodeThreads: Int = 4,
    @SerializedName("prefillThreads") val prefillThreads: Int = 6,
    @SerializedName("cpuAffinityMode") val cpuAffinityMode: CpuAffinityMode = CpuAffinityMode.AUTO_BIG_LITTLE,
    @SerializedName("batchSize") val batchSize: Int = 256,
    @SerializedName("ubatchSize") val ubatchSize: Int = 256,
    @SerializedName("maxOutputTokens") val maxOutputTokens: Int = 2048,

    // RAM & Context
    @SerializedName("contextSize") val contextSize: Int = 4096,
    @SerializedName("kvCacheType") val kvCacheType: KvCacheQuantType = KvCacheQuantType.Q8_0,
    @SerializedName("useMmap") val useMmap: Boolean = true,
    @SerializedName("useMlock") val useMlock: Boolean = false,
    @SerializedName("autoUnloadOnBackground") val autoUnloadOnBackground: Boolean = true,
    @SerializedName("lowRamSafetyGuard") val lowRamSafetyGuard: Boolean = true,
    @SerializedName("keepWarmSession") val keepWarmSession: Boolean = true,

    // GPU & Acceleration
    @SerializedName("useGpuOffload") val useGpuOffload: Boolean = false,
    @SerializedName("gpuLayers") val gpuLayers: Int = 0,
    @SerializedName("flashAttention") val flashAttention: Boolean = true,

    // Thermal & Battery Guard
    @SerializedName("thermalGuardPolicy") val thermalGuardPolicy: ThermalGuardPolicy = ThermalGuardPolicy.BALANCED,
    @SerializedName("throttleOnLowBattery") val throttleOnLowBattery: Boolean = true,
    @SerializedName("lowBatteryThresholdPct") val lowBatteryThresholdPct: Int = 20
) {
    /**
     * Signature of all parameters that require recreating the native llama_model / llama_context session.
     */
    fun nativeSessionSignature(): String {
        val effectiveGpuLayers = if (useGpuOffload) gpuLayers.coerceIn(0, 99) else 0
        return buildString {
            append("ctx=").append(contextSize)
            append("|dt=").append(decodeThreads)
            append("|pt=").append(prefillThreads)
            append("|b=").append(batchSize)
            append("|ub=").append(ubatchSize.coerceAtMost(batchSize))
            append("|kv=").append(kvCacheType.nativeCode)
            append("|fa=").append(if (flashAttention) 1 else 0)
            append("|mmap=").append(if (useMmap) 1 else 0)
            append("|mlock=").append(if (useMlock) 1 else 0)
            append("|gpu=").append(effectiveGpuLayers)
        }
    }

    /**
     * Estimates approximate KV-cache + compute scratchpad RAM overhead in MB for a typical 3B-4B model.
     */
    fun estimatedKvAndScratchMb(): Int {
        // Approximate KV cache for ~36 layers, GQA 4-8 KV heads, head_dim=128
        val kvPer1kTokensFp16Mb = 36f
        val kvMb = (contextSize / 1024f) * kvPer1kTokensFp16Mb * (kvCacheType.bytesPerElement / 2.0f)
        val batchScratchMb = (batchSize / 256f) * 48f
        return (kvMb + batchScratchMb).toInt().coerceAtLeast(32)
    }

    fun sanitized(maxCpuCores: Int, nativeGpuSupported: Boolean): LlmPowerConfig {
        val safeCores = maxCpuCores.coerceAtLeast(1)
        val safeDecode = decodeThreads.coerceIn(1, safeCores)
        val safePrefill = prefillThreads.coerceIn(safeDecode, safeCores)
        val safeBatch = batchSize.coerceIn(64, 1024)
        val safeUbatch = ubatchSize.coerceIn(64, safeBatch)
        val safeCtx = contextSize.coerceIn(1024, 16384)
        val safeMaxTok = maxOutputTokens.coerceIn(256, 4096)
        val safeGpuEnabled = useGpuOffload && nativeGpuSupported
        val safeGpuLayers = if (safeGpuEnabled) gpuLayers.coerceIn(1, 99) else 0
        // Q4_0 KV cache in llama.cpp requires Flash Attention for optimal/safe V-cache handling
        val safeFlashAttn = if (kvCacheType == KvCacheQuantType.Q4_0) true else flashAttention

        return copy(
            decodeThreads = safeDecode,
            prefillThreads = safePrefill,
            batchSize = safeBatch,
            ubatchSize = safeUbatch,
            contextSize = safeCtx,
            maxOutputTokens = safeMaxTok,
            useGpuOffload = safeGpuEnabled,
            gpuLayers = safeGpuLayers,
            flashAttention = safeFlashAttn,
            lowBatteryThresholdPct = lowBatteryThresholdPct.coerceIn(5, 50)
        )
    }

    companion object {
        val CONTEXT_PRESETS = listOf(1024, 2048, 4096, 6144, 8192, 12288, 16384)
        val BATCH_PRESETS = listOf(64, 128, 256, 512, 1024)
    }
}
