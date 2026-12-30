package ox.fzer0x.snakeloader

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonSyntaxException
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

data class RpcRequest(
    val method: String,
    val params: List<Any> = emptyList()
)

data class RpcResponse(
    val result: Any? = null,
    val error: String? = null
)

data class HookInfo(
    val name: String,
    val active: Boolean,
    val target: String = ""
)

data class MemoryDumpInfo(
    val address: String,
    val size: Int,
    val data: String = ""
)

class RpcBridge(private val context: Context) {
    companion object {
        private const val TAG = "RpcBridge"
        private const val DEFAULT_RPC_PORT = 27043
        private const val TIMEOUT_MS = 5000L
    }

    private val settingsManager by lazy { SettingsManager(context) }
    private val stealthManager by lazy { StealthConfigManager(context, settingsManager) }
    private val clientMutex = Mutex()

    private fun getEffectivePort(): Int {
        val port = stealthManager.getActiveRpcPort()
        return if (port > 0) port else DEFAULT_RPC_PORT
    }

    private fun getEffectiveSocketName(): String = stealthManager.getActiveRpcSocketName()

    @Volatile
    var activeTransportLabel: String = "DISCONNECTED"
        private set

    private var rpcServer: Process? = null
    @Volatile
    private var rpcClient: FridaRpcClient? = null
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    suspend fun startRpcServer(maxTotalTimeoutMs: Long = 8000L): Boolean = withContext(Dispatchers.IO) {
        val result = withTimeoutOrNull(maxTotalTimeoutMs) {
            val port = getEffectivePort()
            val useUnix = stealthManager.isUnixAbstractRpcEnabled()
            val socketName = getEffectiveSocketName()
            Log.d(
                TAG,
                "Starting RPC bridge connection sequence (UnixAbstract=${if (useUnix) "@$socketName" else "OFF"}, TCP=127.0.0.1:$port, Timeout=${maxTotalTimeoutMs}ms)"
            )
            var retries = 0
            var lastError: Exception? = null

            while (isActive) {
                // 1. Prefer Linux Unix Abstract Domain Socket (zero TCP port conflicts)
                if (useUnix) {
                    try {
                        val unixClient = FridaRpcClient.forUnixAbstract(socketName)
                        val testResult = unixClient.call("testConnection")
                        if (testResult != null) {
                            Log.d(TAG, "RPC connected via Unix Abstract Socket @$socketName")
                            clientMutex.withLock {
                                rpcClient?.close()
                                rpcClient = unixClient
                            }
                            activeTransportLabel = "UNIX (@$socketName)"
                            return@withTimeoutOrNull true
                        } else {
                            unixClient.close()
                        }
                    } catch (e: Exception) {
                        lastError = e
                    }
                }

                // 2. Fallback to loopback TCP JSON-RPC
                try {
                    val client = FridaRpcClient("127.0.0.1", port)
                    Log.d(TAG, "RPC TCP connection attempt ${retries + 1}...")
                    val testResult = client.call("testConnection")

                    if (testResult != null) {
                        Log.d(TAG, "RPC Connected and verified via TCP 127.0.0.1:$port!")
                        clientMutex.withLock {
                            rpcClient?.close()
                            rpcClient = client
                        }
                        activeTransportLabel = "TCP (127.0.0.1:$port)"
                        return@withTimeoutOrNull true
                    } else {
                        Log.w(TAG, "RPC connected but script hasn't exported testConnection yet (attempt ${retries + 1})")
                        client.close()
                    }
                } catch (e: Exception) {
                    lastError = e
                    if (retries % 3 == 0) {
                        Log.d(TAG, "RPC connection status: ${e.message} (retrying...)")
                    }
                }

                retries++
                val waitTime = when {
                    retries <= 3 -> 250L
                    retries <= 8 -> 500L
                    else -> 1000L
                }
                delay(waitTime)
            }
            Log.e(TAG, "RPC connection retry loop ended. Last error: ${lastError?.message}")
            activeTransportLabel = "DISCONNECTED"
            false
        }
        result ?: false
    }

    suspend fun callRpc(method: String, params: List<Any> = emptyList()): RpcResponse {
        return withContext(Dispatchers.IO) {
            try {
                val client = clientMutex.withLock { rpcClient }
                    ?: return@withContext RpcResponse(error = "RPC client not initialized")

                val result = withTimeoutOrNull(TIMEOUT_MS) {
                    client.call(method, params)
                }

                if (result == null) {
                    return@withContext RpcResponse(error = "RPC call timeout or failure after ${TIMEOUT_MS}ms for method: $method")
                }

                RpcResponse(result = result)
            } catch (e: Exception) {
                Log.e(TAG, "RPC call failed for $method", e)
                RpcResponse(error = e.message ?: "Unknown error during RPC call")
            }
        }
    }

    suspend fun startAobScan(moduleName: String?, patternHex: String, minFixedBytes: Int = 2, maxResults: Int = 100): RpcResponse {
        val params = mutableListOf<Any>()
        if (moduleName != null) params.add(moduleName) else params.add("")
        params.add(patternHex)
        params.add(minFixedBytes)
        params.add(maxResults)
        return callRpc("start_aob_scan", params)
    }

    suspend fun cancelAobScan(scanId: String): RpcResponse {
        return callRpc("cancel_aob_scan", listOf(scanId))
    }

    suspend fun getAobScanStatus(scanId: String): RpcResponse {
        return callRpc("get_aob_scan_status", listOf(scanId))
    }

    suspend fun listHooks(): List<HookInfo> {
        return try {
            Log.d(TAG, "Attempting to list hooks...")
            val response = callRpc("listRegisteredHooks")
            Log.d(TAG, "listRegisteredHooks response: $response")
            
            val hooks = response.result as? List<*> ?: emptyList<Any>()
            Log.d(TAG, "Found ${hooks.size} hook names: $hooks")
            
            hooks.mapNotNull { hookName ->
                val hookResponse = callRpc("getHookStatus", listOf(hookName as Any))
                Log.d(TAG, "getHookStatus for $hookName: $hookResponse")
                (hookResponse.result as? Map<*, *>)?.let {
                    HookInfo(
                        name = it["name"] as? String ?: hookName.toString(),
                        active = it["active"] as? Boolean ?: false
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to list hooks", e)
            emptyList()
        }
    }

    suspend fun toggleHook(hookName: String): Boolean {
        return try {
            val response = callRpc("toggleHook", listOf(hookName))
            response.result as? Boolean ?: false
        } catch (e: Exception) {
            Log.e(TAG, "Failed to toggle hook", e)
            false
        }
    }

    suspend fun dumpMemory(address: String, size: Int): ByteArray? {
        return try {
            val response = callRpc("getMemoryDump", listOf(address, size))
            response.result as? ByteArray
        } catch (e: Exception) {
            Log.e(TAG, "Memory dump failed", e)
            null
        }
    }

    suspend fun getRpcDiagnostics(): Map<String, Any>? {
        return try {
            val response = callRpc("get_rpc_diagnostics")
            response.result as? Map<String, Any>
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get diagnostics", e)
            null
        }
    }

    suspend fun listActiveTraces(): Map<String, Any>? {
        return try {
            val response = callRpc("list_active_traces")
            response.result as? Map<String, Any>
        } catch (e: Exception) {
            Log.e(TAG, "Failed to list traces", e)
            null
        }
    }

    suspend fun getModuleInfo(moduleName: String? = null): Map<String, Any>? {
        return try {
            val params = if (moduleName != null) listOf(moduleName) else emptyList()
            val response = callRpc("get_module_info", params)
            response.result as? Map<String, Any>
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get module info", e)
            null
        }
    }

    suspend fun listModules(): List<Map<String, Any>> {
        return try {
            val response = callRpc("list_modules")
            (response.result as? List<*>)?.filterIsInstance<Map<String, Any>>() ?: emptyList()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to list modules", e)
            emptyList()
        }
    }

    suspend fun getDumperStatus(): Map<String, Any>? {
        return try {
            val response = callRpc("get_dumper_status")
            response.result as? Map<String, Any>
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get dumper status", e)
            null
        }
    }
    suspend fun analyzeClass(className: String): Map<String, Any>? {
        val response = callRpc("analyze_class", listOf(className))
        return response.result as? Map<String, Any>
    }

    suspend fun findClasses(pattern: String): List<Map<String, Any>> {
        val response = callRpc("find_classes_matching", listOf(pattern))
        return (response.result as? List<*>)?.filterIsInstance<Map<String, Any>>() ?: emptyList()
    }

    suspend fun traceAddress(address: String, name: String? = null, argCount: Int = 0, captureStack: Boolean = false): Boolean {
        val response = callRpc("trace_address", listOf(address, name ?: address, argCount, captureStack))
        return response.result as? Boolean ?: false
    }

    suspend fun traceSymbol(symbol: String, argCount: Int = 0, captureStack: Boolean = false): Boolean {
        val response = callRpc("trace_symbol", listOf(symbol, argCount, captureStack))
        return response.result as? Boolean ?: false
    }

    suspend fun untrace(target: String): Boolean {
        val response = callRpc("untrace", listOf(target))
        return response.result as? Boolean ?: false
    }

    suspend fun startStalker(moduleName: String? = null): Boolean {
        val params = if (moduleName != null) listOf(moduleName) else emptyList()
        val response = callRpc("startStalker", params)
        return response.result as? Boolean ?: false
    }

    suspend fun stopStalker(): Boolean {
        val response = callRpc("stopStalker")
        return response.result as? Boolean ?: false
    }

    suspend fun sendUiEvent(controlId: String, value: Any): Boolean {
        val response = callRpc("onUiEvent", listOf(controlId, value))
        return response.result as? Boolean ?: false
    }

    suspend fun findPattern(moduleName: String, pattern: String): List<Map<String, Any>> {
        val response = callRpc("scanMemory", listOf(pattern, moduleName))
        return (response.result as? List<*>)?.filterIsInstance<Map<String, Any>>() ?: emptyList()
    }

    suspend fun writeMemory(address: String, hexValue: String): Boolean {
        val response = callRpc("writeMemory", listOf(address, hexValue))
        return response.result as? Boolean ?: false
    }

    suspend fun getRelativeOffset(address: String, moduleName: String? = null): Map<String, Any>? {
        val params = if (moduleName != null) listOf(address, moduleName) else listOf(address)
        val response = callRpc("get_relative_offset", params)
        return response.result as? Map<String, Any>
    }

    fun cleanup() {
        scope.cancel()
        rpcClient?.close()
    }
}

class FridaRpcClient(
    private val host: String = "127.0.0.1",
    private val port: Int = 27043,
    private val unixAbstractSocketName: String? = null
) {
    companion object {
        private const val TAG = "FridaRpcClient"
        private const val READ_TIMEOUT_MS = 5000
        private const val CONNECT_TIMEOUT_MS = 1000

        fun forUnixAbstract(socketName: String): FridaRpcClient =
            FridaRpcClient(host = "", port = 0, unixAbstractSocketName = socketName)
    }

    private val ioLock = ReentrantLock()
    private val gson = Gson()
    private var tcpSocket: Socket? = null
    private var localSocket: LocalSocket? = null
    private var reader: BufferedReader? = null
    private var writer: BufferedWriter? = null
    private var nextId = 1
    private var connected = false

    val isUnixTransport: Boolean
        get() = !unixAbstractSocketName.isNullOrBlank()

    init {
        ioLock.withLock {
            connectLocked()
        }
    }

    private fun connectLocked() {
        resetConnectionLocked()
        try {
            if (!unixAbstractSocketName.isNullOrBlank()) {
                val ls = LocalSocket()
                ls.connect(LocalSocketAddress(unixAbstractSocketName, LocalSocketAddress.Namespace.ABSTRACT))
                ls.soTimeout = READ_TIMEOUT_MS
                localSocket = ls
                reader = BufferedReader(InputStreamReader(ls.inputStream, Charsets.UTF_8))
                writer = BufferedWriter(OutputStreamWriter(ls.outputStream, Charsets.UTF_8))
                connected = true
                Log.d(TAG, "Connected via Unix Abstract Socket @$unixAbstractSocketName")
            } else {
                val newSocket = Socket().apply {
                    soTimeout = READ_TIMEOUT_MS
                    tcpNoDelay = true
                    connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                }
                tcpSocket = newSocket
                reader = BufferedReader(InputStreamReader(newSocket.getInputStream(), Charsets.UTF_8))
                writer = BufferedWriter(OutputStreamWriter(newSocket.getOutputStream(), Charsets.UTF_8))
                connected = true
                Log.d(TAG, "Connected to $host:$port")
            }
        } catch (e: Exception) {
            resetConnectionLocked()
            val target = unixAbstractSocketName?.let { "@$it" } ?: "$host:$port"
            Log.d(TAG, "Connection failed to $target: ${e.message}")
            throw e
        }
    }

    private fun resetConnectionLocked() {
        connected = false
        try {
            reader?.close()
        } catch (_: Exception) { }
        try {
            writer?.close()
        } catch (_: Exception) { }
        try {
            tcpSocket?.close()
        } catch (_: Exception) { }
        try {
            localSocket?.close()
        } catch (_: Exception) { }
        reader = null
        writer = null
        tcpSocket = null
        localSocket = null
    }

    private fun isSocketClosedLocked(): Boolean {
        return if (isUnixTransport) {
            localSocket == null || localSocket?.isConnected != true
        } else {
            tcpSocket == null || tcpSocket?.isClosed == true
        }
    }

    fun call(method: String, params: List<Any> = emptyList()): Any? = ioLock.withLock {
        try {
            if (!connected || isSocketClosedLocked() || reader == null || writer == null) {
                connectLocked()
            }

            val id = nextId++
            val request = buildJsonRpcRequest(id, method, params)

            val currentWriter = writer ?: throw IllegalStateException("Writer not initialized")
            val currentReader = reader ?: throw IllegalStateException("Reader not initialized")

            currentWriter.write(request)
            currentWriter.newLine()
            currentWriter.flush()

            // NDJSON framing: read complete newline-delimited JSON response regardless of payload size or TCP chunking
            var responseLine: String?
            do {
                responseLine = currentReader.readLine()
                if (responseLine == null) {
                    throw SocketException("Connection closed by RPC server")
                }
            } while (responseLine.isBlank())

            parseJsonRpcResponse(responseLine, expectedId = id)
        } catch (e: SocketTimeoutException) {
            Log.e(TAG, "RPC call timeout for $method", e)
            resetConnectionLocked()
            null
        } catch (e: SocketException) {
            Log.e(TAG, "Socket error during RPC call for $method", e)
            resetConnectionLocked()
            null
        } catch (e: Exception) {
            Log.e(TAG, "RPC call failed for $method", e)
            resetConnectionLocked()
            null
        }
    }

    private fun buildJsonRpcRequest(id: Int, method: String, params: List<Any>): String {
        val payload = mapOf(
            "jsonrpc" to "2.0",
            "id" to id,
            "method" to method,
            "params" to params
        )
        return gson.toJson(payload)
    }

    private fun parseJsonRpcResponse(response: String?, expectedId: Int): Any? {
        return try {
            if (response.isNullOrBlank()) {
                Log.w(TAG, "Empty response from RPC server")
                return null
            }

            val map = gson.fromJson(response, Map::class.java)
            val responseId = (map?.get("id") as? Number)?.toInt()
            if (responseId != null && responseId != expectedId) {
                Log.w(TAG, "RPC response ID mismatch: expected=$expectedId, got=$responseId")
            }

            when {
                map != null && map.containsKey("result") -> {
                    Log.d(TAG, "RPC Success: result type = ${map["result"]?.javaClass?.simpleName}")
                    map["result"]
                }
                map != null && map.containsKey("error") -> {
                    val error = map["error"] as? Map<*, *>
                    val errorMsg = error?.get("message") as? String ?: "Unknown RPC error"
                    val errorCode = error?.get("code") as? Number
                    Log.e(TAG, "RPC Error [$errorCode]: $errorMsg")
                    null
                }
                else -> {
                    Log.w(TAG, "Unexpected RPC response format: $response")
                    null
                }
            }
        } catch (e: JsonSyntaxException) {
            Log.e(TAG, "Failed to parse RPC response as JSON: $response", e)
            null
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse RPC response", e)
            null
        }
    }

    fun close() = ioLock.withLock {
        resetConnectionLocked()
        Log.d(TAG, "Socket closed")
    }
}

class RpcManager(private val context: Context) {
    companion object {
        private const val TAG = "RpcManager"
    }

    private val rpcBridge = RpcBridge(context)
    private val scope = CoroutineScope(Dispatchers.Main + Job())

    suspend fun startRpc(): Boolean {
        return rpcBridge.startRpcServer()
    }

    fun listHooksAsync(callback: (List<HookInfo>) -> Unit) {
        scope.launch {
            val hooks = rpcBridge.listHooks()
            callback(hooks)
        }
    }

    fun toggleHookAsync(hookName: String, callback: (Boolean) -> Unit) {
        scope.launch {
            val result = rpcBridge.toggleHook(hookName)
            callback(result)
        }
    }

    fun dumpMemoryAsync(address: String, size: Int, callback: (ByteArray?) -> Unit) {
        scope.launch {
            val data = rpcBridge.dumpMemory(address, size)
            callback(data)
        }
    }

    fun getDiagnosticsAsync(callback: (Map<String, Any>?) -> Unit) {
        scope.launch {
            val result = rpcBridge.getRpcDiagnostics()
            callback(result)
        }
    }

    fun listTracesAsync(callback: (Map<String, Any>?) -> Unit) {
        scope.launch {
            val result = rpcBridge.listActiveTraces()
            callback(result)
        }
    }

    fun getModuleInfoAsync(moduleName: String? = null, callback: (Map<String, Any>?) -> Unit) {
        scope.launch {
            val result = rpcBridge.getModuleInfo(moduleName)
            callback(result)
        }
    }

    fun listModulesAsync(callback: (List<Map<String, Any>>) -> Unit) {
        scope.launch {
            val result = rpcBridge.listModules()
            callback(result)
        }
    }

    fun getDumperStatusAsync(callback: (Map<String, Any>?) -> Unit) {
        scope.launch {
            val result = rpcBridge.getDumperStatus()
            callback(result)
        }
    }

    fun analyzeClassAsync(className: String, callback: (Map<String, Any>?) -> Unit) {
        scope.launch {
            val result = rpcBridge.analyzeClass(className)
            callback(result)
        }
    }

    fun findClassesAsync(pattern: String, callback: (List<Map<String, Any>>) -> Unit) {
        scope.launch {
            val result = rpcBridge.findClasses(pattern)
            callback(result)
        }
    }

    fun traceAddressAsync(address: String, name: String? = null, argCount: Int = 0, captureStack: Boolean = false, callback: (Boolean) -> Unit) {
        scope.launch {
            val result = rpcBridge.traceAddress(address, name, argCount, captureStack)
            callback(result)
        }
    }

    fun findPatternAsync(moduleName: String, pattern: String, callback: (List<Map<String, Any>>) -> Unit) {
        scope.launch {
            val result = rpcBridge.findPattern(moduleName, pattern)
            callback(result)
        }
    }

    fun writeMemoryAsync(address: String, hexValue: String, callback: (Boolean) -> Unit = {}) {
        scope.launch {
            val result = rpcBridge.writeMemory(address, hexValue)
            callback(result)
        }
    }

    fun startStalkerAsync(moduleName: String? = null, callback: (Boolean) -> Unit = {}) {
        scope.launch {
            val result = rpcBridge.startStalker(moduleName)
            callback(result)
        }
    }

    fun stopStalkerAsync(callback: (Boolean) -> Unit = {}) {
        scope.launch {
            val result = rpcBridge.stopStalker()
            callback(result)
        }
    }

    fun sendUiEventAsync(controlId: String, value: Any, callback: (Boolean) -> Unit = {}) {
        scope.launch {
            val result = rpcBridge.sendUiEvent(controlId, value)
            callback(result)
        }
    }

    fun cleanup() {
        scope.cancel()
        rpcBridge.cleanup()
    }
}
