package ox.fzer0x.snakeloader.utils

import com.google.gson.Gson
import ox.fzer0x.snakeloader.DynamicUiManager
import ox.fzer0x.snakeloader.StalkerManager
import ox.fzer0x.snakeloader.decompiler.JniNativeMapping
import ox.fzer0x.snakeloader.decompiler.RuntimeUnpackRegistry
import ox.fzer0x.snakeloader.decompiler.UnpackedDexArtifact

object JsonMessageProcessor {
    private const val TAG = "JsonMessageProcessor"
    private val gson = Gson()

    fun processLine(line: String, dynamicUiManager: DynamicUiManager, stalkerManager: StalkerManager): Boolean {
        if (!line.contains("{") || !line.contains("\"type\":")) return false

        try {
            val startIdx = line.indexOf("{")
            val endIdx = line.lastIndexOf("}")
            if (startIdx == -1 || endIdx == -1 || endIdx < startIdx) return false

            val jsonStr = line.substring(startIdx, endIdx + 1)
            val map = gson.fromJson(jsonStr, Map::class.java) ?: return false

            val type = map["type"] as? String ?: return false

            return when (type) {
                "ui_config" -> {
                    val controls = map["controls"] as? List<Map<String, Any>>
                    if (controls != null) {
                        dynamicUiManager.updateConfig(controls)
                        true
                    } else false
                }
                "stalker_hits" -> {
                    val hits = map["hits"] as? Map<*, *>
                    val tree = map["tree"] as? List<Map<String, Any>>
                    if (hits != null) {
                        val hitMap = mutableMapOf<String, Int>()
                        hits.forEach { (k, v) ->
                            if (k is String && v is Number) {
                                hitMap[k] = v.toInt()
                            }
                        }
                        stalkerManager.addHits(hitMap, tree)
                        true
                    } else false
                }
                "stalker_symbol" -> {
                    val addr = map["address"] as? String
                    val name = map["name"] as? String
                    if (addr != null && name != null) {
                        stalkerManager.updateSymbol(addr, name)
                        true
                    } else false
                }
                "jni_register_native" -> {
                    val pkg = map["packageName"] as? String ?: ""
                    val className = map["className"] as? String ?: return false
                    val methodName = map["methodName"] as? String ?: return false
                    val signature = map["signature"] as? String ?: "()V"
                    val moduleName = map["moduleName"] as? String ?: "unknown.so"
                    val rvaHex = map["rvaHex"] as? String ?: "0x0"
                    val fnPtrHex = map["fnPtrHex"] as? String ?: ""
                    val symbolName = map["symbolName"] as? String ?: ""
                    val ts = (map["timestamp"] as? Number)?.toLong() ?: System.currentTimeMillis()
                    RuntimeUnpackRegistry.recordJniMapping(
                        JniNativeMapping(
                            packageName = pkg,
                            className = className,
                            methodName = methodName,
                            signature = signature,
                            moduleName = moduleName,
                            rvaHex = rvaHex,
                            fnPtrHex = fnPtrHex,
                            symbolName = symbolName,
                            timestamp = ts
                        )
                    )
                    true
                }
                "dex_unpacked" -> {
                    val pkg = map["packageName"] as? String ?: ""
                    val fileName = map["fileName"] as? String ?: return false
                    val filePath = map["filePath"] as? String ?: return false
                    val sizeBytes = (map["sizeBytes"] as? Number)?.toLong() ?: 0L
                    val magic = map["magic"] as? String ?: "dex"
                    val source = map["source"] as? String ?: "Runtime"
                    val classCount = (map["classCount"] as? Number)?.toInt() ?: 0
                    val baseAddress = map["baseAddress"] as? String ?: ""
                    val ts = (map["timestamp"] as? Number)?.toLong() ?: System.currentTimeMillis()
                    RuntimeUnpackRegistry.recordUnpackedDex(
                        UnpackedDexArtifact(
                            packageName = pkg,
                            fileName = fileName,
                            remotePath = filePath,
                            sizeBytes = sizeBytes,
                            magic = magic,
                            source = source,
                            classCount = classCount,
                            baseAddress = baseAddress,
                            timestamp = ts
                        )
                    )
                    true
                }
                else -> false
            }
        } catch (e: Exception) {
            return false
        }
    }
}
