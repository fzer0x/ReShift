package ox.fzer0x.snakeloader.ai

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import java.io.File
import kotlin.math.max
import kotlin.math.min

data class DeviceHardwareProfile(
    val deviceModel: String,
    val socName: String,
    val primaryAbi: String,
    val totalCores: Int,
    val primeCores: Int,
    val performanceCores: Int,
    val efficiencyCores: Int,
    val maxCpuFreqMhz: Int,
    val hasArmDotProd: Boolean,
    val hasArmFp16: Boolean,
    val hasArmI8mm: Boolean,
    val totalRamMb: Long,
    val availableRamMb: Long,
    val isLowRamDevice: Boolean,
    val ramTier: DeviceRamTier,
    val vulkanSupportedByDevice: Boolean,
    val vulkanVersionLabel: String,
    val nativeGpuOffloadSupported: Boolean,
    val batteryLevelPct: Int,
    val isCharging: Boolean,
    val batteryTempCelsius: Float,
    val thermalStatusCode: Int,
    val thermalStatusLabel: String
) {
    val topologySummary: String
        get() = when {
            primeCores > 0 && performanceCores > 0 && efficiencyCores > 0 ->
                "${primeCores}P+${performanceCores}M+${efficiencyCores}E ($totalCores Cores)"
            performanceCores > 0 && efficiencyCores > 0 ->
                "${performanceCores}Big+${efficiencyCores}Little ($totalCores Cores)"
            else -> "$totalCores Cores (Symmetric)"
        }

    val simdSummary: String
        get() = buildList {
            if (primaryAbi.contains("arm64")) add("NEON")
            if (hasArmFp16) add("FP16")
            if (hasArmDotProd) add("DotProd")
            if (hasArmI8mm) add("I8MM")
            if (isEmpty()) add(primaryAbi)
        }.joinToString(" + ")

    val ramUsageFraction: Float
        get() = if (totalRamMb > 0L) {
            ((totalRamMb - availableRamMb).toFloat() / totalRamMb.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
}

data class AutoConfigRecommendation(
    val config: LlmPowerConfig,
    val hardwareProfile: DeviceHardwareProfile,
    val deviceTierBadge: String,
    val recommendedModelTier: String,
    val estimatedTotalFootprintMb: Int,
    val rationale: List<String>
)

object DeviceHardwareProfiler {

    fun probe(context: Context, nativeGpuOffloadSupported: Boolean): DeviceHardwareProfile {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)

        val totalRamMb = (memInfo.totalMem / (1024L * 1024L)).coerceAtLeast(1024L)
        val availRamMb = (memInfo.availMem / (1024L * 1024L)).coerceAtLeast(256L)
        val isLowRamDevice = am?.isLowRamDevice ?: (totalRamMb <= 4096L)

        val ramTier = when {
            totalRamMb <= 4500L -> DeviceRamTier.LOW_END_4GB
            totalRamMb <= 6700L -> DeviceRamTier.MID_RANGE_6GB
            totalRamMb <= 9200L -> DeviceRamTier.UPPER_MID_8GB
            totalRamMb <= 13500L -> DeviceRamTier.HIGH_END_12GB
            else -> DeviceRamTier.FLAGSHIP_16GB_PLUS
        }

        val totalCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val (primeCores, perfCores, effCores, maxFreqMhz) = probeCpuClusters(totalCores)
        val (hasDotProd, hasFp16, hasI8mm, cpuInfoHw) = probeCpuFeatures()

        val socName = buildSocName(cpuInfoHw)
        val primaryAbi = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"

        val (vulkanSupported, vulkanVerLabel) = probeVulkan(context)
        val (batteryPct, isCharging, batteryTempC) = probeBattery(context)
        val (thermalCode, thermalLabel) = probeThermal(context)

        val deviceModel = buildString {
            val mfg = Build.MANUFACTURER.orEmpty().trim()
            val mdl = Build.MODEL.orEmpty().trim()
            if (mdl.startsWith(mfg, ignoreCase = true)) {
                append(mdl)
            } else {
                append(mfg).append(' ').append(mdl)
            }
        }.trim().ifBlank { "Android Device" }

        return DeviceHardwareProfile(
            deviceModel = deviceModel,
            socName = socName,
            primaryAbi = primaryAbi,
            totalCores = totalCores,
            primeCores = primeCores,
            performanceCores = perfCores,
            efficiencyCores = effCores,
            maxCpuFreqMhz = maxFreqMhz,
            hasArmDotProd = hasDotProd,
            hasArmFp16 = hasFp16,
            hasArmI8mm = hasI8mm,
            totalRamMb = totalRamMb,
            availableRamMb = availRamMb,
            isLowRamDevice = isLowRamDevice,
            ramTier = ramTier,
            vulkanSupportedByDevice = vulkanSupported,
            vulkanVersionLabel = vulkanVerLabel,
            nativeGpuOffloadSupported = nativeGpuOffloadSupported,
            batteryLevelPct = batteryPct,
            isCharging = isCharging,
            batteryTempCelsius = batteryTempC,
            thermalStatusCode = thermalCode,
            thermalStatusLabel = thermalLabel
        )
    }

    /**
     * Generates a hardware-calibrated recommended LlmPowerConfig for the detected device,
     * along with transparent rationale explaining every choice.
     */
    fun buildRecommendedConfig(
        context: Context,
        nativeGpuOffloadSupported: Boolean,
        targetProfile: LlmPowerProfile = LlmPowerProfile.AUTO_RECOMMENDED
    ): AutoConfigRecommendation {
        val hw = probe(context, nativeGpuOffloadSupported)
        return buildRecommendedConfig(hw, targetProfile)
    }

    fun buildRecommendedConfig(
        hw: DeviceHardwareProfile,
        targetProfile: LlmPowerProfile = LlmPowerProfile.AUTO_RECOMMENDED
    ): AutoConfigRecommendation {
        val effectiveMode = if (targetProfile == LlmPowerProfile.CUSTOM) {
            LlmPowerProfile.AUTO_RECOMMENDED
        } else {
            targetProfile
        }

        val bigCores = (hw.primeCores + hw.performanceCores).let {
            if (it > 0) it else max(1, hw.totalCores / 2)
        }

        // Base hardware-calibrated values for this specific device
        val baseDecodeThreads = when {
            hw.totalCores <= 4 -> min(hw.totalCores, 2)
            bigCores >= 4 -> 4
            bigCores >= 2 -> min(4, max(bigCores, 3))
            else -> min(4, max(2, hw.totalCores / 2))
        }

        val basePrefillThreads = when {
            hw.totalCores >= 8 -> (hw.totalCores - 2).coerceIn(baseDecodeThreads, 6)
            hw.totalCores >= 6 -> (hw.totalCores - 1).coerceIn(baseDecodeThreads, 5)
            else -> hw.totalCores.coerceAtLeast(baseDecodeThreads)
        }

        val baseContext = when (hw.ramTier) {
            DeviceRamTier.LOW_END_4GB -> if (hw.availableRamMb < 1600L) 2048 else 3072
            DeviceRamTier.MID_RANGE_6GB -> 4096
            DeviceRamTier.UPPER_MID_8GB -> if (hw.availableRamMb >= 3600L) 6144 else 4096
            DeviceRamTier.HIGH_END_12GB -> 8192
            DeviceRamTier.FLAGSHIP_16GB_PLUS -> 8192
        }

        val baseKvQuant = when (hw.ramTier) {
            DeviceRamTier.LOW_END_4GB -> KvCacheQuantType.Q4_0
            DeviceRamTier.MID_RANGE_6GB -> KvCacheQuantType.Q8_0
            DeviceRamTier.UPPER_MID_8GB -> KvCacheQuantType.Q8_0
            DeviceRamTier.HIGH_END_12GB -> KvCacheQuantType.Q8_0
            DeviceRamTier.FLAGSHIP_16GB_PLUS -> KvCacheQuantType.Q8_0
        }

        val baseBatch = when {
            hw.ramTier == DeviceRamTier.LOW_END_4GB -> 128
            hw.ramTier == DeviceRamTier.MID_RANGE_6GB -> 256
            hw.hasArmDotProd && hw.ramTier >= DeviceRamTier.HIGH_END_12GB -> 512
            else -> 256
        }

        val gpuAvailable = hw.nativeGpuOffloadSupported && hw.vulkanSupportedByDevice

        // Apply profile scaling on top of hardware-calibrated base
        val rawConfig = when (effectiveMode) {
            LlmPowerProfile.ECO_BATTERY -> LlmPowerConfig(
                profile = LlmPowerProfile.ECO_BATTERY,
                decodeThreads = max(2, min(baseDecodeThreads, 3)),
                prefillThreads = max(2, min(basePrefillThreads, 4)),
                cpuAffinityMode = CpuAffinityMode.EFFICIENCY_ONLY,
                batchSize = min(baseBatch, 128),
                ubatchSize = min(baseBatch, 128),
                maxOutputTokens = 1024,
                contextSize = min(baseContext, 4096),
                kvCacheType = KvCacheQuantType.Q4_0,
                useMmap = true,
                useMlock = false,
                autoUnloadOnBackground = true,
                lowRamSafetyGuard = true,
                keepWarmSession = false,
                useGpuOffload = false,
                gpuLayers = 0,
                flashAttention = true,
                thermalGuardPolicy = ThermalGuardPolicy.AGGRESSIVE,
                throttleOnLowBattery = true,
                lowBatteryThresholdPct = 30
            )

            LlmPowerProfile.BALANCED -> LlmPowerConfig(
                profile = LlmPowerProfile.BALANCED,
                decodeThreads = baseDecodeThreads,
                prefillThreads = basePrefillThreads,
                cpuAffinityMode = CpuAffinityMode.AUTO_BIG_LITTLE,
                batchSize = min(baseBatch, 256),
                ubatchSize = min(baseBatch, 256),
                maxOutputTokens = 2048,
                contextSize = baseContext,
                kvCacheType = baseKvQuant,
                useMmap = true,
                useMlock = false,
                autoUnloadOnBackground = true,
                lowRamSafetyGuard = true,
                keepWarmSession = hw.ramTier >= DeviceRamTier.UPPER_MID_8GB,
                useGpuOffload = gpuAvailable,
                gpuLayers = if (gpuAvailable) 99 else 0,
                flashAttention = true,
                thermalGuardPolicy = ThermalGuardPolicy.BALANCED,
                throttleOnLowBattery = true,
                lowBatteryThresholdPct = 20
            )

            LlmPowerProfile.PERFORMANCE -> LlmPowerConfig(
                profile = LlmPowerProfile.PERFORMANCE,
                decodeThreads = min(hw.totalCores, max(baseDecodeThreads, min(bigCores, 6))),
                prefillThreads = min(hw.totalCores, max(basePrefillThreads, hw.totalCores - 1)),
                cpuAffinityMode = CpuAffinityMode.PERFORMANCE_ONLY,
                batchSize = if (hw.ramTier >= DeviceRamTier.UPPER_MID_8GB) 512 else 256,
                ubatchSize = 256,
                maxOutputTokens = 3072,
                contextSize = when (hw.ramTier) {
                    DeviceRamTier.LOW_END_4GB -> 3072
                    DeviceRamTier.MID_RANGE_6GB -> 4096
                    DeviceRamTier.UPPER_MID_8GB -> 6144
                    DeviceRamTier.HIGH_END_12GB -> 8192
                    DeviceRamTier.FLAGSHIP_16GB_PLUS -> 12288
                },
                kvCacheType = KvCacheQuantType.Q8_0,
                useMmap = true,
                useMlock = hw.ramTier >= DeviceRamTier.HIGH_END_12GB && hw.availableRamMb >= 6000L,
                autoUnloadOnBackground = hw.ramTier < DeviceRamTier.FLAGSHIP_16GB_PLUS,
                lowRamSafetyGuard = true,
                keepWarmSession = true,
                useGpuOffload = gpuAvailable,
                gpuLayers = if (gpuAvailable) 99 else 0,
                flashAttention = true,
                thermalGuardPolicy = ThermalGuardPolicy.BALANCED,
                throttleOnLowBattery = true,
                lowBatteryThresholdPct = 15
            )

            LlmPowerProfile.ULTRA_MAX -> LlmPowerConfig(
                profile = LlmPowerProfile.ULTRA_MAX,
                decodeThreads = min(hw.totalCores, max(4, bigCores)),
                prefillThreads = hw.totalCores,
                cpuAffinityMode = CpuAffinityMode.ALL_CORES,
                batchSize = if (hw.ramTier >= DeviceRamTier.HIGH_END_12GB) 1024 else 512,
                ubatchSize = if (hw.ramTier >= DeviceRamTier.HIGH_END_12GB) 512 else 256,
                maxOutputTokens = 4096,
                contextSize = when (hw.ramTier) {
                    DeviceRamTier.LOW_END_4GB -> 4096
                    DeviceRamTier.MID_RANGE_6GB -> 6144
                    DeviceRamTier.UPPER_MID_8GB -> 8192
                    DeviceRamTier.HIGH_END_12GB -> 12288
                    DeviceRamTier.FLAGSHIP_16GB_PLUS -> 16384
                },
                kvCacheType = if (hw.ramTier == DeviceRamTier.FLAGSHIP_16GB_PLUS) KvCacheQuantType.F16 else KvCacheQuantType.Q8_0,
                useMmap = true,
                useMlock = hw.ramTier >= DeviceRamTier.HIGH_END_12GB && hw.availableRamMb >= 7000L,
                autoUnloadOnBackground = hw.ramTier < DeviceRamTier.FLAGSHIP_16GB_PLUS,
                lowRamSafetyGuard = hw.ramTier <= DeviceRamTier.UPPER_MID_8GB,
                keepWarmSession = true,
                useGpuOffload = gpuAvailable,
                gpuLayers = if (gpuAvailable) 99 else 0,
                flashAttention = true,
                thermalGuardPolicy = ThermalGuardPolicy.OFF,
                throttleOnLowBattery = false,
                lowBatteryThresholdPct = 10
            )

            else -> LlmPowerConfig(
                profile = LlmPowerProfile.AUTO_RECOMMENDED,
                decodeThreads = baseDecodeThreads,
                prefillThreads = basePrefillThreads,
                cpuAffinityMode = CpuAffinityMode.AUTO_BIG_LITTLE,
                batchSize = baseBatch,
                ubatchSize = min(baseBatch, 256),
                maxOutputTokens = if (hw.ramTier == DeviceRamTier.LOW_END_4GB) 1536 else 2048,
                contextSize = baseContext,
                kvCacheType = baseKvQuant,
                useMmap = true,
                useMlock = false,
                autoUnloadOnBackground = hw.ramTier < DeviceRamTier.FLAGSHIP_16GB_PLUS,
                lowRamSafetyGuard = true,
                keepWarmSession = hw.ramTier >= DeviceRamTier.MID_RANGE_6GB,
                useGpuOffload = gpuAvailable,
                gpuLayers = if (gpuAvailable) 99 else 0,
                flashAttention = true,
                thermalGuardPolicy = if (hw.ramTier == DeviceRamTier.LOW_END_4GB) ThermalGuardPolicy.AGGRESSIVE else ThermalGuardPolicy.BALANCED,
                throttleOnLowBattery = true,
                lowBatteryThresholdPct = 20
            )
        }.sanitized(hw.totalCores, hw.nativeGpuOffloadSupported)

        val rationale = buildList {
            add("CPU: ${hw.topologySummary} (${hw.simdSummary}) -> ${rawConfig.decodeThreads} decode / ${rawConfig.prefillThreads} prefill threads to saturate LPDDR bandwidth without barrier stalls.")
            add("RAM: ${hw.totalRamMb} MB total (${hw.availableRamMb} MB free, ${hw.ramTier.label}) -> n_ctx=${rawConfig.contextSize}, KV=${rawConfig.kvCacheType.label}, mmap=${if (rawConfig.useMmap) "ON" else "OFF"}.")
            if (hw.nativeGpuOffloadSupported) {
                add("GPU: Native GPU offload active (${hw.vulkanVersionLabel}) -> ${rawConfig.gpuLayers} layers offloaded.")
            } else {
                add("GPU: Native llama.cpp build uses ARM NEON+DotProd+Llamafile CPU kernels (Vulkan offload not compiled in; CPU mode auto-selected).")
            }
            add("Thermal: ${hw.thermalStatusLabel} (${"%.1f".format(hw.batteryTempCelsius)}°C, ${hw.batteryLevelPct}% bat) -> ${rawConfig.thermalGuardPolicy.label} thermal guard.")
        }

        val estimatedModelBaseMb = when (hw.ramTier) {
            DeviceRamTier.LOW_END_4GB -> 1150
            DeviceRamTier.MID_RANGE_6GB -> 1950
            DeviceRamTier.UPPER_MID_8GB -> 2550
            DeviceRamTier.HIGH_END_12GB -> 3600
            DeviceRamTier.FLAGSHIP_16GB_PLUS -> 4800
        }

        return AutoConfigRecommendation(
            config = rawConfig,
            hardwareProfile = hw,
            deviceTierBadge = "${hw.ramTier.label} • ${hw.topologySummary}",
            recommendedModelTier = hw.ramTier.recommendedModelSummary,
            estimatedTotalFootprintMb = estimatedModelBaseMb + rawConfig.estimatedKvAndScratchMb(),
            rationale = rationale
        )
    }

    /**
     * Evaluates current thermal & battery state and returns a runtime-throttled copy of [config]
     * if the device is overheating or low on battery (unplugged).
     */
    fun applyRuntimeThermalAndBatteryGuard(
        context: Context,
        config: LlmPowerConfig,
        nativeGpuOffloadSupported: Boolean
    ): Pair<LlmPowerConfig, String?> {
        val hw = probe(context, nativeGpuOffloadSupported)
        var effective = config
        val reasons = mutableListOf<String>()

        val shouldThrottleThermal = when (config.thermalGuardPolicy) {
            ThermalGuardPolicy.OFF -> false
            ThermalGuardPolicy.BALANCED -> hw.thermalStatusCode >= PowerManager.THERMAL_STATUS_SEVERE || hw.batteryTempCelsius >= 44.0f
            ThermalGuardPolicy.AGGRESSIVE -> hw.thermalStatusCode >= PowerManager.THERMAL_STATUS_MODERATE || hw.batteryTempCelsius >= 40.5f
        }

        if (shouldThrottleThermal) {
            val cappedDecode = min(effective.decodeThreads, 2)
            val cappedPrefill = min(effective.prefillThreads, 3)
            val cappedBatch = min(effective.batchSize, 128)
            effective = effective.copy(
                decodeThreads = cappedDecode,
                prefillThreads = cappedPrefill,
                batchSize = cappedBatch,
                ubatchSize = min(effective.ubatchSize, cappedBatch),
                maxOutputTokens = min(effective.maxOutputTokens, 1536)
            )
            reasons.add("Thermal Guard (${hw.thermalStatusLabel}, ${"%.1f".format(hw.batteryTempCelsius)}°C)")
        }

        val shouldThrottleBattery = config.throttleOnLowBattery &&
            !hw.isCharging &&
            hw.batteryLevelPct in 1..config.lowBatteryThresholdPct

        if (shouldThrottleBattery) {
            effective = effective.copy(
                decodeThreads = min(effective.decodeThreads, 2),
                prefillThreads = min(effective.prefillThreads, 4),
                maxOutputTokens = min(effective.maxOutputTokens, 1536)
            )
            reasons.add("Low Battery Guard (${hw.batteryLevelPct}%)")
        }

        if (config.lowRamSafetyGuard && hw.availableRamMb < 1400L && effective.contextSize > 2048) {
            effective = effective.copy(
                contextSize = 2048,
                kvCacheType = KvCacheQuantType.Q4_0,
                batchSize = min(effective.batchSize, 128),
                ubatchSize = min(effective.ubatchSize, 128)
            )
            reasons.add("Low-RAM Safety Guard (${hw.availableRamMb} MB free -> n_ctx=2048, Q4_0 KV)")
        }

        val note = if (reasons.isNotEmpty()) reasons.joinToString(" + ") else null
        return effective.sanitized(hw.totalCores, nativeGpuOffloadSupported) to note
    }

    private data class CpuClusterResult(
        val prime: Int,
        val perf: Int,
        val eff: Int,
        val maxMhz: Int
    )

    private fun probeCpuClusters(totalCores: Int): CpuClusterResult {
        val freqsKhz = mutableListOf<Long>()
        for (cpu in 0 until totalCores) {
            val file = File("/sys/devices/system/cpu/cpu$cpu/cpufreq/cpuinfo_max_freq")
            val freq = runCatching {
                if (file.canRead()) file.readText().trim().toLongOrNull() else null
            }.getOrNull()
            if (freq != null && freq > 0L) {
                freqsKhz.add(freq)
            }
        }

        if (freqsKhz.size < 2) {
            val maxMhz = ((freqsKhz.maxOrNull() ?: 0L) / 1000L).toInt()
            return CpuClusterResult(0, 0, 0, maxMhz)
        }

        val distinctSorted = freqsKhz.distinct().sorted()
        val maxMhz = (distinctSorted.last() / 1000L).toInt()

        return when {
            distinctSorted.size >= 3 -> {
                val primeThreshold = distinctSorted.last()
                val effThreshold = distinctSorted.first()
                val prime = freqsKhz.count { it == primeThreshold }
                val eff = freqsKhz.count { it == effThreshold }
                val perf = freqsKhz.size - prime - eff
                CpuClusterResult(prime, perf, eff, maxMhz)
            }
            distinctSorted.size == 2 -> {
                val perfThreshold = distinctSorted.last()
                val perf = freqsKhz.count { it == perfThreshold }
                val eff = freqsKhz.size - perf
                CpuClusterResult(0, perf, eff, maxMhz)
            }
            else -> CpuClusterResult(0, 0, 0, maxMhz)
        }
    }

    private data class CpuFeatureResult(
        val hasDotProd: Boolean,
        val hasFp16: Boolean,
        val hasI8mm: Boolean,
        val hardwareLine: String
    )

    private fun probeCpuFeatures(): CpuFeatureResult {
        val text = runCatching {
            val f = File("/proc/cpuinfo")
            if (f.canRead()) f.readText() else ""
        }.getOrDefault("")

        val lower = text.lowercase()
        val hasDotProd = lower.contains("asimddp") || lower.contains("dotprod")
        val hasFp16 = lower.contains("fphp") || lower.contains("asimdhp") || lower.contains("fp16")
        val hasI8mm = lower.contains("i8mm")

        val hwLine = text.lineSequence()
            .firstOrNull { it.startsWith("Hardware", ignoreCase = true) }
            ?.substringAfter(':')
            ?.trim()
            .orEmpty()

        return CpuFeatureResult(hasDotProd, hasFp16, hasI8mm, hwLine)
    }

    private fun buildSocName(cpuInfoHw: String): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val socModel = Build.SOC_MODEL.takeIf { it.isNotBlank() && !it.equals("unknown", ignoreCase = true) }
            val socMfg = Build.SOC_MANUFACTURER.takeIf { it.isNotBlank() && !it.equals("unknown", ignoreCase = true) }
            if (socModel != null) {
                return if (socMfg != null && !socModel.startsWith(socMfg, ignoreCase = true)) {
                    "$socMfg $socModel"
                } else {
                    socModel
                }
            }
        }
        return cpuInfoHw.ifBlank { Build.HARDWARE.ifBlank { Build.BOARD } }
    }

    private fun probeVulkan(context: Context): Pair<Boolean, String> {
        val pm = context.packageManager
        val hasVulkan = pm.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL)
        if (!hasVulkan) return false to "Unavailable"

        val features = runCatching { pm.systemAvailableFeatures }.getOrNull().orEmpty()
        val verFeature = features.firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_VERSION }
        val versionCode = verFeature?.version ?: 0
        val major = (versionCode shr 22) and 0x3FF
        val minor = (versionCode shr 12) and 0x3FF
        val label = if (major > 0) "Vulkan $major.$minor" else "Vulkan Supported"
        return true to label
    }

    private fun probeBattery(context: Context): Triple<Int, Boolean, Float> {
        val intent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull() ?: return Triple(100, false, 30.0f)

        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val pct = if (level >= 0) ((level * 100) / scale).coerceIn(0, 100) else 100
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 300)
        val tempC = tempTenths / 10.0f
        return Triple(pct, charging, tempC)
    }

    private fun probeThermal(context: Context): Pair<Int, String> {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return 0 to "Nominal"
        val status = runCatching { pm.currentThermalStatus }.getOrDefault(PowerManager.THERMAL_STATUS_NONE)
        val label = when (status) {
            PowerManager.THERMAL_STATUS_NONE -> "Cool (Nominal)"
            PowerManager.THERMAL_STATUS_LIGHT -> "Warm (Light)"
            PowerManager.THERMAL_STATUS_MODERATE -> "Moderate"
            PowerManager.THERMAL_STATUS_SEVERE -> "Hot (Severe)"
            PowerManager.THERMAL_STATUS_CRITICAL -> "Critical"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "Emergency"
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "Shutdown"
            else -> "Nominal"
        }
        return status to label
    }
}
