package ox.fzer0x.snakeloader

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf

data class StalkerHit(
    val address: String,
    val name: String,
    val hits: Int,
    val percentage: Float = 0f
)

data class StalkerNode(
    val name: String,
    val address: String,
    val depth: Int,
    val children: MutableList<StalkerNode> = mutableListOf()
)

class StalkerManager {
    companion object {
        private const val MAX_HOT_PATHS = 20
        private const val MAX_CALL_TREE_NODES = 150
        private const val MAX_DISPLAY_DEPTH = 12
    }

    private val lock = Any()
    private val _hitCounts = mutableMapOf<String, Int>()
    private val _symbolCache = mutableMapOf<String, String>()
    private val _rootNodes = mutableListOf<StalkerNode>()
    private val _activeStack = ArrayDeque<StalkerNode>()

    val hotPaths = mutableStateListOf<StalkerHit>()
    val callTree = mutableStateListOf<StalkerNode>()
    var isActive = mutableStateOf(false)

    private fun runOnMain(block: () -> Unit) {
        val mainLooper = runCatching { Looper.getMainLooper() }.getOrNull()
        if (mainLooper == null || Looper.myLooper() == mainLooper) {
            block()
        } else {
            Handler(mainLooper).post(block)
        }
    }

    fun addHits(hits: Map<String, Int>, tree: List<Map<String, Any>>? = null) {
        val hotPathSnapshot: List<StalkerHit>
        val callTreeSnapshot: List<StalkerNode>?

        synchronized(lock) {
            hits.forEach { (addr, count) ->
                val current = _hitCounts[addr] ?: 0
                _hitCounts[addr] = current + count
            }

            callTreeSnapshot = tree?.let { segments ->
                updateCallTreeLocked(segments)
                flattenCallTreeLocked()
            }
            hotPathSnapshot = computeHotPathsLocked()
        }

        runOnMain {
            hotPaths.clear()
            hotPaths.addAll(hotPathSnapshot)
            if (callTreeSnapshot != null) {
                callTree.clear()
                callTree.addAll(callTreeSnapshot)
            }
        }
    }

    private fun updateCallTreeLocked(segments: List<Map<String, Any>>) {
        segments.forEach { segment ->
            when (segment["type"]) {
                "enter" -> {
                    val rawDepth = (segment["depth"] as? Number)?.toInt() ?: _activeStack.size
                    val clampedDepth = rawDepth.coerceIn(0, MAX_DISPLAY_DEPTH)
                    val addr = segment["addr"] as? String ?: ""
                    val name = segment["name"] as? String ?: _symbolCache[addr] ?: "Unknown"

                    if (addr.isNotEmpty() && name != "Unknown") {
                        _symbolCache.putIfAbsent(addr, name)
                    }

                    // Align stack with reported depth when possible
                    while (_activeStack.size > clampedDepth && _activeStack.isNotEmpty()) {
                        _activeStack.removeLast()
                    }

                    val node = StalkerNode(
                        name = name,
                        address = addr,
                        depth = _activeStack.size.coerceAtMost(MAX_DISPLAY_DEPTH)
                    )

                    if (_activeStack.isEmpty()) {
                        _rootNodes.add(node)
                    } else {
                        _activeStack.last().children.add(node)
                    }
                    _activeStack.addLast(node)

                    // Prevent unbounded root growth
                    while (_rootNodes.size > MAX_CALL_TREE_NODES) {
                        val removed = _rootNodes.removeAt(0)
                        if (_activeStack.firstOrNull() === removed) {
                            _activeStack.clear()
                        }
                    }
                }
                "exit" -> {
                    if (_activeStack.isNotEmpty()) {
                        _activeStack.removeLast()
                    }
                }
            }
        }
    }

    private fun flattenCallTreeLocked(): List<StalkerNode> {
        val result = ArrayList<StalkerNode>(MAX_CALL_TREE_NODES)
        fun visit(node: StalkerNode) {
            result.add(node)
            for (child in node.children) {
                visit(child)
            }
        }
        for (root in _rootNodes) {
            visit(root)
        }
        return if (result.size > MAX_CALL_TREE_NODES) {
            result.subList(result.size - MAX_CALL_TREE_NODES, result.size).toList()
        } else {
            result
        }
    }

    fun updateSymbol(address: String, name: String) {
        val hotPathSnapshot: List<StalkerHit>
        synchronized(lock) {
            _symbolCache[address] = name
            hotPathSnapshot = computeHotPathsLocked()
        }
        runOnMain {
            hotPaths.clear()
            hotPaths.addAll(hotPathSnapshot)
        }
    }

    private fun computeHotPathsLocked(): List<StalkerHit> {
        val totalHits = _hitCounts.values.sum().toFloat()
        if (totalHits <= 0f) return emptyList()

        return _hitCounts.toList()
            .sortedByDescending { it.second }
            .take(MAX_HOT_PATHS)
            .map { (addr, count) ->
                StalkerHit(
                    address = addr,
                    name = _symbolCache[addr] ?: addr,
                    hits = count,
                    percentage = count / totalHits
                )
            }
    }

    fun reset() {
        synchronized(lock) {
            _hitCounts.clear()
            _symbolCache.clear()
            _rootNodes.clear()
            _activeStack.clear()
        }
        runOnMain {
            hotPaths.clear()
            callTree.clear()
            isActive.value = false
        }
    }
}
