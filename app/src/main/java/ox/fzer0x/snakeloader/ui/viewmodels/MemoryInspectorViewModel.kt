package ox.fzer0x.snakeloader.ui.viewmodels

import android.util.Log
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import ox.fzer0x.snakeloader.HookInfo
import ox.fzer0x.snakeloader.RpcBridge
import ox.fzer0x.snakeloader.data.*
import ox.fzer0x.snakeloader.decompiler.Arm64Disassembler
import ox.fzer0x.snakeloader.decompiler.AsmArch
import ox.fzer0x.snakeloader.decompiler.AssembleResult
import ox.fzer0x.snakeloader.decompiler.DisassemblyLine
import ox.fzer0x.snakeloader.decompiler.NativeAsmEngine

class MemoryInspectorViewModel(
    val rpcBridge: RpcBridge? = null,
    val fridaManager: ox.fzer0x.snakeloader.FridaManager? = null,
    val patchRepository: PatchRepository? = null,
    val transactionManager: PatchTransactionManager? = null,
    val nativeMemoryScanner: NativeMemoryScanner? = null
) : ViewModel() {
    companion object {
        private const val TAG = "MemoryInspectorViewModel"
    }

    val hooks = mutableStateOf<List<HookInfo>>(emptyList())
    val isLoading = mutableStateOf(false)
    val errorMessage = mutableStateOf<String?>(null)
    val memoryDump = mutableStateOf<Map<String, String>>(emptyMap())
    val isRpcAvailable = mutableStateOf(false)
    
    val scanResults = mutableStateOf<List<AobScanResult>>(emptyList())
    val activeScanId = mutableStateOf<String?>(null)
    val isAobScanning = mutableStateOf(false)
    val aobStatusMessage = mutableStateOf<String?>(null)

    private val detectedHooks = mutableStateOf<MutableSet<String>>(mutableSetOf())
    private var scanJob: Job? = null
    private val disassembler = Arm64Disassembler()

    val asmEngineVersion: String
        get() = NativeAsmEngine.getEngineVersions()

    val patches: StateFlow<List<MemoryPatch>> = patchRepository?.patches ?: MutableStateFlow<List<MemoryPatch>>(emptyList()).asStateFlow()

    // Native High-Speed Value Scanner & Pointer-Chain Finder State
    val runningProcesses = mutableStateOf<List<Pair<String, Int>>>(emptyList())
    val selectedTargetPid = mutableStateOf<Int?>(null)
    val selectedTargetProcessName = mutableStateOf<String?>(null)
    val valueScanHits = mutableStateOf<List<MemoryScanHit>>(emptyList())
    val valueScanTotalCount = mutableStateOf(0L)
    val valueScanStatus = mutableStateOf<String?>(null)
    val isValueScanning = mutableStateOf(false)
    val hasActiveScanSession = mutableStateOf(false)

    val pointerChains = mutableStateOf<List<PointerChainResult>>(emptyList())
    val pointerScanStatus = mutableStateOf<String?>(null)
    val isPointerScanning = mutableStateOf(false)

    val frozenEntries: StateFlow<Map<String, FrozenMemoryEntry>> =
        nativeMemoryScanner?.frozenEntries ?: MutableStateFlow<Map<String, FrozenMemoryEntry>>(emptyMap()).asStateFlow()

    fun refreshRunningProcesses() {
        viewModelScope.launch(Dispatchers.IO) {
            val procs = fridaManager?.getRunningProcesses().orEmpty()
                .filter { it.second > 0 && it.first.contains(".") }
                .sortedBy { it.first }
            withContext(Dispatchers.Main) {
                runningProcesses.value = procs
                if (selectedTargetPid.value == null) {
                    val activePkg = fridaManager?.currentPackageName?.value
                    val preferred = procs.firstOrNull { activePkg != null && it.first == activePkg } ?: procs.firstOrNull()
                    if (preferred != null) {
                        selectedTargetProcessName.value = preferred.first
                        selectedTargetPid.value = preferred.second
                    }
                }
            }
        }
    }

    fun selectScanProcess(name: String, pid: Int) {
        selectedTargetProcessName.value = name
        selectedTargetPid.value = pid
        resetValueScanSession()
    }

    fun runFirstValueScan(
        valueType: ScanValueType,
        mode: ScanMode,
        value: String,
        valueMax: String = "",
        region: ScanRegion = ScanRegion.ANON
    ) {
        val scanner = nativeMemoryScanner
        val pid = selectedTargetPid.value
        if (scanner == null || pid == null) {
            errorMessage.value = "Select a running target process first."
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) {
                isValueScanning.value = true
                errorMessage.value = null
                valueScanStatus.value = "Scanning PID $pid (${valueType.label}, ${region.label})..."
            }
            val resp = scanner.firstScan(pid, valueType, mode, value, valueMax, region)
            withContext(Dispatchers.Main) {
                isValueScanning.value = false
                if (resp.ok) {
                    val frozenKeys = frozenEntries.value.keys
                    valueScanHits.value = resp.hits.map { it.copy(isFrozen = it.addressHex.lowercase() in frozenKeys) }
                    valueScanTotalCount.value = resp.totalCount
                    hasActiveScanSession.value = true
                    val scannedMb = String.format(java.util.Locale.US, "%.1f", resp.scannedBytes / (1024.0 * 1024.0))
                    valueScanStatus.value = "Found ${resp.totalCount} hit(s) across ${resp.regionCount} regions ($scannedMb MB)"
                } else {
                    errorMessage.value = resp.error ?: "First scan failed"
                }
            }
        }
    }

    fun runRefineValueScan(
        valueType: ScanValueType,
        mode: ScanMode,
        value: String = "",
        valueMax: String = ""
    ) {
        val scanner = nativeMemoryScanner
        val pid = selectedTargetPid.value
        if (scanner == null || pid == null) {
            errorMessage.value = "Select a running target process first."
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) {
                isValueScanning.value = true
                errorMessage.value = null
                valueScanStatus.value = "Refining ${valueScanTotalCount.value} candidates (${mode.label})..."
            }
            val resp = scanner.refineScan(pid, valueType, mode, value, valueMax)
            withContext(Dispatchers.Main) {
                isValueScanning.value = false
                if (resp.ok) {
                    val frozenKeys = frozenEntries.value.keys
                    valueScanHits.value = resp.hits.map { it.copy(isFrozen = it.addressHex.lowercase() in frozenKeys) }
                    valueScanTotalCount.value = resp.totalCount
                    valueScanStatus.value = "Refined to ${resp.totalCount} hit(s)"
                } else {
                    errorMessage.value = resp.error ?: "Refine scan failed"
                }
            }
        }
    }

    fun writeScanValue(addressHex: String, valueType: ScanValueType, newValue: String) {
        val scanner = nativeMemoryScanner ?: return
        val pid = selectedTargetPid.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val res = scanner.writeValue(pid, addressHex, valueType, newValue)
            withContext(Dispatchers.Main) {
                if (res.isSuccess) {
                    val confirmed = res.getOrDefault(newValue)
                    valueScanHits.value = valueScanHits.value.map { hit ->
                        if (hit.addressHex.equals(addressHex, ignoreCase = true)) {
                            hit.copy(previousValue = hit.value, value = confirmed)
                        } else hit
                    }
                    valueScanStatus.value = "Wrote $confirmed @ $addressHex"
                } else {
                    errorMessage.value = res.exceptionOrNull()?.message ?: "Memory write failed"
                }
            }
        }
    }

    fun toggleFreezeValue(hit: MemoryScanHit) {
        val scanner = nativeMemoryScanner ?: return
        val pid = selectedTargetPid.value ?: return
        val frozen = scanner.toggleFreeze(pid, hit.addressHex, hit.valueType, hit.value)
        valueScanHits.value = valueScanHits.value.map {
            if (it.addressHex.equals(hit.addressHex, ignoreCase = true)) it.copy(isFrozen = frozen) else it
        }
    }

    fun resetValueScanSession() {
        nativeMemoryScanner?.clearSession()
        valueScanHits.value = emptyList()
        valueScanTotalCount.value = 0L
        hasActiveScanSession.value = false
        valueScanStatus.value = "Session reset"
    }

    fun runPointerScan(
        targetAddressHex: String,
        depth: Int = 2,
        maxOffsetHex: String = "0x1000",
        moduleFilter: String = ""
    ) {
        val scanner = nativeMemoryScanner
        val pid = selectedTargetPid.value
        if (scanner == null || pid == null) {
            errorMessage.value = "Select a running target process first."
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) {
                isPointerScanning.value = true
                errorMessage.value = null
                pointerScanStatus.value = "Indexing pointers & tracing chains (depth $depth)..."
            }
            val resp = scanner.pointerScan(pid, targetAddressHex, depth, maxOffsetHex, 60, moduleFilter)
            withContext(Dispatchers.Main) {
                isPointerScanning.value = false
                if (resp.ok) {
                    pointerChains.value = resp.chains
                    pointerScanStatus.value = "Found ${resp.chains.size} static chain(s) (${resp.indexedPointers} pointers indexed)"
                } else {
                    errorMessage.value = resp.error ?: "Pointer scan failed"
                }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        nativeMemoryScanner?.clearAllFreezes()
    }

    fun assembleInline(assembly: String, baseAddressHex: String = "0x0", arch: AsmArch = AsmArch.ARM64): AssembleResult {
        val baseAddr = parseAddressHex(baseAddressHex)
        return NativeAsmEngine.assemble(assembly, baseAddr, arch)
    }

    fun disassemblePreview(bytes: ByteArray, baseAddressHex: String = "0x0", arch: AsmArch = AsmArch.ARM64): List<DisassemblyLine> {
        if (bytes.isEmpty()) return emptyList()
        return disassembler.disassemble(bytes, parseAddressHex(baseAddressHex), arch, maxInstructions = 32)
    }

    private fun parseAddressHex(hex: String): Long {
        val clean = hex.trim().removePrefix("0x").removePrefix("0X")
        return clean.toLongOrNull(16) ?: 0L
    }

    init {
        checkRpcStatus()
    }

    fun refreshHooks() {
        checkRpcStatus()
    }

    fun checkRpcStatus() {
        viewModelScope.launch {
            if (fridaManager != null) {
                val status = fridaManager.getFridaStatus()
                val serverRunning = status["server_running"] as? Boolean ?: false
                isRpcAvailable.value = serverRunning
            }
        }
    }

    fun startAobScan(moduleName: String?, patternHex: String, minFixedBytes: Int = 2, maxResults: Int = 100) {
        if (rpcBridge == null) {
            errorMessage.value = "RPC Bridge not initialized"
            return
        }

        scanJob?.cancel()
        isAobScanning.value = true
        errorMessage.value = null
        aobStatusMessage.value = "Initiating AOB scan..."

        scanJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val response = rpcBridge.startAobScan(moduleName, patternHex, minFixedBytes, maxResults)
                if (response.error != null) {
                    withContext(Dispatchers.Main) {
                        errorMessage.value = "AOB Scan failed: ${response.error}"
                        isAobScanning.value = false
                    }
                    return@launch
                }

                val resultMap = response.result as? Map<*, *>
                val scanId = resultMap?.get("scanId") as? String
                val initStatus = resultMap?.get("status") as? String

                if (scanId == null || initStatus == "ERROR") {
                    withContext(Dispatchers.Main) {
                        errorMessage.value = resultMap?.get("error") as? String ?: "Failed to start AOB scan"
                        isAobScanning.value = false
                    }
                    return@launch
                }

                withContext(Dispatchers.Main) {
                    activeScanId.value = scanId
                    aobStatusMessage.value = "Scanning memory..."
                }

                // Poll scan status until complete or cancelled
                while (isActive) {
                    delay(500)
                    val statusResp = rpcBridge.getAobScanStatus(scanId)
                    val statusMap = statusResp.result as? Map<*, *> ?: break
                    val statusStr = statusMap["status"] as? String ?: "ERROR"

                    val resultsListRaw = statusMap["results"] as? List<*> ?: emptyList<Any>()
                    val parsedResults = resultsListRaw.mapNotNull { item ->
                        val map = item as? Map<*, *> ?: return@mapNotNull null
                        AobScanResult(
                            addressHex = map["addressHex"] as? String ?: "",
                            moduleName = map["moduleName"] as? String ?: "",
                            rvaOffsetHex = map["rvaOffsetHex"] as? String ?: "",
                            matchedBytesHex = map["matchedBytesHex"] as? String ?: "",
                            size = (map["size"] as? Number)?.toInt() ?: 4
                        )
                    }

                    withContext(Dispatchers.Main) {
                        scanResults.value = parsedResults
                        aobStatusMessage.value = "Scanning... Found ${parsedResults.size} match(es)"
                    }

                    if (statusStr == "COMPLETED" || statusStr == "CANCELLED" || statusStr == "ERROR") {
                        withContext(Dispatchers.Main) {
                            isAobScanning.value = false
                            activeScanId.value = null
                            aobStatusMessage.value = if (statusStr == "COMPLETED") "Scan completed. ${parsedResults.size} match(es)." else "Scan $statusStr."
                        }
                        break
                    }
                }
            } catch (e: Exception) {
                if (e !is CancellationException) {
                    withContext(Dispatchers.Main) {
                        errorMessage.value = "AOB Scan error: ${e.message}"
                        isAobScanning.value = false
                    }
                }
            }
        }
    }

    fun cancelAobScan() {
        val scanId = activeScanId.value
        scanJob?.cancel()
        scanJob = null
        isAobScanning.value = false
        aobStatusMessage.value = "Scan cancelled"

        if (scanId != null && rpcBridge != null) {
            viewModelScope.launch(Dispatchers.IO) {
                rpcBridge.cancelAobScan(scanId)
            }
        }
    }

    fun applyPatch(patch: MemoryPatch) {
        if (patchRepository == null) return
        viewModelScope.launch(Dispatchers.IO) {
            patchRepository.savePatch(patch)
            patchRepository.togglePatch(patch.id)
        }
    }

    fun togglePatch(patchId: String) {
        if (patchRepository == null) return
        viewModelScope.launch(Dispatchers.IO) {
            patchRepository.togglePatch(patchId)
        }
    }

    fun removePatch(patchId: String) {
        if (patchRepository == null) return
        viewModelScope.launch(Dispatchers.IO) {
            patchRepository.removePatch(patchId)
        }
    }

    fun convertAobResultToPatch(
        result: AobScanResult,
        packageName: String,
        patchName: String,
        preset: PatchPreset,
        customHex: String = "",
        assemblySource: String? = null,
        arch: AsmArch = AsmArch.ARM64
    ) {
        val (hexToWrite, resolvedAsm, targetArch) = when (preset) {
            PatchPreset.INLINE_ASM -> {
                val asmText = assemblySource?.trim().orEmpty()
                val assembled = assembleInline(asmText, result.rvaOffsetHex, arch)
                if (!assembled.success) {
                    errorMessage.value = assembled.error ?: "Assembly failed"
                    return
                }
                Triple(assembled.hexBytes, asmText, arch.toTargetArchitecture())
            }
            PatchPreset.CUSTOM -> {
                val cleanHex = customHex.replace(Regex("[\\s,]+"), "").uppercase()
                if (cleanHex.isBlank()) return
                Triple(cleanHex, null, arch.toTargetArchitecture())
            }
            else -> Triple(preset.hexBytes, null, preset.arch)
        }

        val resolvedPackage = fridaManager?.currentPackageName?.value?.takeIf { it.isNotBlank() } ?: packageName
        val newPatch = MemoryPatch(
            id = "patch_${System.currentTimeMillis()}_${(1000..9999).random()}",
            name = patchName.ifBlank { "Patch @ ${result.rvaOffsetHex}" },
            packageName = resolvedPackage,
            moduleName = result.moduleName,
            rvaOffsetHex = result.rvaOffsetHex,
            lastRuntimeAddressHex = result.addressHex,
            originalBytesHex = result.matchedBytesHex,
            patchBytesHex = hexToWrite,
            assemblySource = resolvedAsm,
            status = PatchStatus.UNVERIFIED,
            targetArch = targetArch,
            preset = preset
        )

        errorMessage.value = null
        applyPatch(newPatch)
    }

    fun createInlineAsmPatch(
        moduleName: String,
        rvaOffsetHex: String,
        patchName: String,
        assemblySource: String,
        arch: AsmArch = AsmArch.ARM64
    ): Boolean {
        val mod = moduleName.trim()
        val rva = rvaOffsetHex.trim()
        val asm = assemblySource.trim()
        if (mod.isEmpty() || rva.isEmpty() || asm.isEmpty()) {
            errorMessage.value = "Module, RVA offset, and assembly instructions are required."
            return false
        }

        val assembled = assembleInline(asm, rva, arch)
        if (!assembled.success) {
            errorMessage.value = assembled.error ?: "Inline assembly failed"
            return false
        }

        val resolvedPackage = fridaManager?.currentPackageName?.value?.takeIf { it.isNotBlank() } ?: "target_app"
        val newPatch = MemoryPatch(
            id = "patch_${System.currentTimeMillis()}_${(1000..9999).random()}",
            name = patchName.ifBlank { "ASM @ $rva" },
            packageName = resolvedPackage,
            moduleName = mod,
            rvaOffsetHex = rva,
            patchBytesHex = assembled.hexBytes,
            assemblySource = asm,
            status = PatchStatus.UNVERIFIED,
            targetArch = arch.toTargetArchitecture(),
            preset = PatchPreset.INLINE_ASM
        )

        errorMessage.value = null
        applyPatch(newPatch)
        return true
    }

    fun addDetectedHook(hookName: String) {
        if (!detectedHooks.value.contains(hookName)) {
            detectedHooks.value.add(hookName)
        }
    }
}
