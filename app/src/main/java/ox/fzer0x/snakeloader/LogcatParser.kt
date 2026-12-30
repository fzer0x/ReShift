package ox.fzer0x.snakeloader

import java.util.regex.Pattern

object LogcatParser {
    private val LOG_PATTERN = Pattern.compile("""^(\d{2}-\d{2}\s\d{2}:\d{2}:\d{2}\.\d{3})\s+(\d+)\s+(\d+)\s+([VDIWEF])\s+(.*?):\s+(.*)$""")
    private val MODERN_PATTERN = Pattern.compile("""^(\d{4}-\d{2}-\d{2}\s\d{2}:\d{2}:\d{2}\.\d{3})\s+(\d+-\d+)\s+(.*?)\s+(.*?)\s+([VDIWEF])\s+(.*)$""")
    private val SIMPLE_PATTERN = Pattern.compile("""^([VDIWEF])/(.*?)\(\s*\d+\):\s+(.*)$""")
    private val BASIC_PATTERN = Pattern.compile("""^([VDIWEF])/(.*?):\s+(.*)$""")

    private val SCRIPT_NAME_REGEX = Regex("""\[Snakeloader\]\s*\[(.*?)\]""")
    private val SNAKELOADER_PREFIX_REGEX = Regex("""^\[Snakeloader\]\s*(\[.*?\])?\s*""")
    private val ZYGISK_PKG_REGEX = Regex("""\[Zygisk\]\s*\[(.*?)\]""")
    private val ZYGISK_PREFIX_REGEX = Regex("""^(\[ReShift\]\s*)?\[Zygisk\]\s*(\[.*?\])?\s*""")

    // Strictly ReShift / Frida / our Zygisk loader tags — never generic tags like "Zygisk" or "Unity"
    // that match unrelated modules (e.g. VectorZygiskBridge, zygiskd, HmaZygisk, LSPosed).
    private val SCRIPT_TAGS = listOf(
        "Snakeloader", "ReShift", "ReShiftZygisk", "Frida", "frida-gadget", "ShaderCache"
    )

    data class ParsedLog(
        val timestamp: String,
        val tag: String,
        val priority: String,
        val message: String,
        val scriptName: String? = null,
        val isScriptRelated: Boolean = false,
        val isZygiskRelated: Boolean = false,
        val shouldForwardToScriptLogs: Boolean = false
    )

    fun parse(line: String): ParsedLog {
        val modernMatcher = MODERN_PATTERN.matcher(line)
        if (modernMatcher.matches()) {
            val timestamp = modernMatcher.group(1) ?: ""
            val tag = modernMatcher.group(3)?.trim() ?: "Unknown"
            val priority = modernMatcher.group(5) ?: "I"
            val message = modernMatcher.group(6)?.trim() ?: ""
            return createParsedLog(timestamp, tag, priority, message)
        }

        val matcher = LOG_PATTERN.matcher(line)
        if (matcher.matches()) {
            val timestamp = matcher.group(1) ?: ""
            val priority = matcher.group(4) ?: "I"
            val tag = matcher.group(5)?.trim() ?: "Unknown"
            val message = matcher.group(6) ?: ""
            return createParsedLog(timestamp, tag, priority, message)
        }

        val simpleMatcher = SIMPLE_PATTERN.matcher(line)
        if (simpleMatcher.matches()) {
            val priority = simpleMatcher.group(1) ?: "I"
            val tag = simpleMatcher.group(2)?.trim() ?: "Unknown"
            val message = simpleMatcher.group(3) ?: ""
            return createParsedLog("", tag, priority, message)
        }

        val basicMatcher = BASIC_PATTERN.matcher(line)
        if (basicMatcher.matches()) {
            val priority = basicMatcher.group(1) ?: "I"
            val tag = basicMatcher.group(2)?.trim() ?: "Unknown"
            val message = basicMatcher.group(3) ?: ""
            return createParsedLog("", tag, priority, message)
        }

        val isZygisk = line.contains("[Zygisk][", ignoreCase = true) ||
            line.contains("ReShiftZygisk", ignoreCase = true) ||
            line.contains("ShaderCache", ignoreCase = true)
        val isRelated = isZygisk ||
            line.contains("[Snakeloader]", ignoreCase = true) ||
            line.contains("[ReShift]", ignoreCase = true) ||
            line.contains("frida-gadget", ignoreCase = true)
        return ParsedLog(
            timestamp = "",
            tag = if (isZygisk) "Zygisk" else if (isRelated) "Related" else "System",
            priority = "I",
            message = line,
            isScriptRelated = isRelated,
            isZygiskRelated = isZygisk,
            shouldForwardToScriptLogs = isZygisk
        )
    }

    private fun createParsedLog(
        timestamp: String,
        tag: String,
        priority: String,
        message: String
    ): ParsedLog {
        // Match ONLY our own Zygisk native loader (ShaderCache), our Gadget console bridge
        // (ReShiftZygisk), or explicit [Zygisk][<pkg>] markers — NEVER foreign Zygisk modules
        // like VectorZygiskBridge, zygiskd, HmaZygisk, etc.
        val isZygisk = tag.equals("ShaderCache", ignoreCase = true) ||
            tag.equals("ReShiftZygisk", ignoreCase = true) ||
            message.contains("[Zygisk][", ignoreCase = true)

        val isFridaGadgetTag = tag.equals("Frida", ignoreCase = true) ||
            tag.equals("frida-gadget", ignoreCase = true)

        val containsMarker = isZygisk ||
            isFridaGadgetTag ||
            message.contains("[Snakeloader]", ignoreCase = true) ||
            message.contains("[ReShift]", ignoreCase = true) ||
            SCRIPT_TAGS.any { tag.equals(it, ignoreCase = true) }

        var scriptName: String? = null
        var cleanMessage = message

        if (isZygisk) {
            val zygiskMatch = ZYGISK_PKG_REGEX.find(message)
            scriptName = zygiskMatch?.groupValues?.get(1)
            if (message.contains("[Zygisk]", ignoreCase = true)) {
                cleanMessage = ZYGISK_PREFIX_REGEX.replaceFirst(message, "")
            }
        } else if (containsMarker) {
            val scriptMatch = SCRIPT_NAME_REGEX.find(message)
            scriptName = scriptMatch?.groupValues?.get(1)
            cleanMessage = SNAKELOADER_PREFIX_REGEX.replaceFirst(message, "")
        }

        val isInternalAppTag = tag.equals("LogcatReader", ignoreCase = true) ||
            tag.equals("ZygiskManager", ignoreCase = true)

        val forwardToScripts = !isInternalAppTag && (
            isZygisk || isFridaGadgetTag
            )

        val displayTag = when {
            tag.equals("ShaderCache", ignoreCase = true) ||
                tag.equals("ReShiftZygisk", ignoreCase = true) -> "Zygisk"
            else -> tag
        }

        return ParsedLog(
            timestamp = timestamp,
            tag = displayTag,
            priority = priority,
            message = cleanMessage,
            scriptName = scriptName,
            isScriptRelated = containsMarker,
            isZygiskRelated = isZygisk,
            shouldForwardToScriptLogs = forwardToScripts
        )
    }
}
