package ox.fzer0x.snakeloader.patcher

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class ManifestPatchOptions(
    val ensureInternetPermission: Boolean = false,
    val forceDebuggable: Boolean = false,
    val forceExtractNativeLibs: Boolean = false,
    val injectProviderClassName: String? = null,
    val injectProviderAuthority: String? = null
) {
    val hasProviderInjection: Boolean
        get() = !injectProviderClassName.isNullOrBlank() && !injectProviderAuthority.isNullOrBlank()

    val hasAnyPatch: Boolean
        get() = ensureInternetPermission || forceDebuggable || forceExtractNativeLibs || hasProviderInjection
}

data class ManifestInspectionInfo(
    val hasInternetPermission: Boolean,
    val isDebuggable: Boolean?,
    val extractNativeLibs: Boolean?,
    val minSdkVersion: Int?,
    val targetSdkVersion: Int?
)

data class ManifestPatchResult(
    val patchedBytes: ByteArray,
    val addedInternetPermission: Boolean,
    val setDebuggable: Boolean,
    val setExtractNativeLibs: Boolean,
    val injectedProvider: Boolean = false
) {
    val wasModified: Boolean
        get() = addedInternetPermission || setDebuggable || setExtractNativeLibs || injectedProvider
}

/**
 * Pure-Kotlin Android Binary XML (`AndroidManifest.xml` / AXML) inspector & patcher.
 *
 * Parses `RES_XML_TYPE` (`0x0003`), `RES_STRING_POOL_TYPE` (`0x0001`), `RES_XML_RESOURCE_MAP_TYPE` (`0x0180`),
 * and XML element chunks, preserving UTF-8/UTF-16 string pools, styles, resource-ID-to-string-index alignment,
 * and ascending resource-ID attribute ordering required by Android's `ResXMLParser`.
 */
object AxmlManifestPatcher {

    private const val RES_STRING_POOL_TYPE = 0x0001
    private const val RES_XML_TYPE = 0x0003
    private const val RES_XML_START_NAMESPACE_TYPE = 0x0100
    private const val RES_XML_END_NAMESPACE_TYPE = 0x0101
    private const val RES_XML_START_ELEMENT_TYPE = 0x0102
    private const val RES_XML_END_ELEMENT_TYPE = 0x0103
    private const val RES_XML_CDATA_TYPE = 0x0104
    private const val RES_XML_RESOURCE_MAP_TYPE = 0x0180

    private const val UTF8_FLAG = 1 shl 8

    private const val TYPE_STRING = 0x03
    private const val TYPE_INT_DEC = 0x10
    private const val TYPE_INT_HEX = 0x11
    private const val TYPE_INT_BOOLEAN = 0x12

    private const val ANDROID_NS_URI = "http://schemas.android.com/apk/res/android"
    private const val PERMISSION_INTERNET = "android.permission.INTERNET"

    // Official Android framework resource IDs (android.R.attr.*)
    private const val ATTR_NAME_RES_ID = 0x01010003
    private const val ATTR_DEBUGGABLE_RES_ID = 0x0101000F
    private const val ATTR_EXPORTED_RES_ID = 0x01010010
    private const val ATTR_AUTHORITIES_RES_ID = 0x01010018
    private const val ATTR_MIN_SDK_RES_ID = 0x0101020C
    private const val ATTR_TARGET_SDK_RES_ID = 0x01010270
    private const val ATTR_EXTRACT_NATIVE_LIBS_RES_ID = 0x010104EA

    private data class AxmlAttr(
        var nsIdx: Int,
        var nameIdx: Int,
        var rawValueIdx: Int,
        var valueType: Int,
        var valueData: Int
    )

    private sealed class XmlNodeChunk(val type: Int, val lineNumber: Int, var commentIdx: Int) {
        class StartNamespace(
            lineNumber: Int,
            commentIdx: Int,
            var prefixIdx: Int,
            var uriIdx: Int
        ) : XmlNodeChunk(RES_XML_START_NAMESPACE_TYPE, lineNumber, commentIdx)

        class EndNamespace(
            lineNumber: Int,
            commentIdx: Int,
            var prefixIdx: Int,
            var uriIdx: Int
        ) : XmlNodeChunk(RES_XML_END_NAMESPACE_TYPE, lineNumber, commentIdx)

        class StartElement(
            lineNumber: Int,
            commentIdx: Int,
            var nsIdx: Int,
            var nameIdx: Int,
            var idIndex: Int,
            var classIndex: Int,
            var styleIndex: Int,
            val attributes: MutableList<AxmlAttr>
        ) : XmlNodeChunk(RES_XML_START_ELEMENT_TYPE, lineNumber, commentIdx)

        class EndElement(
            lineNumber: Int,
            commentIdx: Int,
            var nsIdx: Int,
            var nameIdx: Int
        ) : XmlNodeChunk(RES_XML_END_ELEMENT_TYPE, lineNumber, commentIdx)

        class Cdata(
            lineNumber: Int,
            commentIdx: Int,
            var dataIdx: Int,
            var valueType: Int,
            var valueData: Int
        ) : XmlNodeChunk(RES_XML_CDATA_TYPE, lineNumber, commentIdx)

        class RawChunk(
            type: Int,
            val rawBytes: ByteArray
        ) : XmlNodeChunk(type, 0, -1)
    }

    private data class ParsedAxml(
        val strings: MutableList<String>,
        val stringPoolFlags: Int,
        val styleCount: Int,
        val rawStyleOffsets: IntArray,
        val rawStyleData: ByteArray,
        val resourceIds: MutableList<Int>,
        val nodes: MutableList<XmlNodeChunk>
    ) {
        fun stringAt(idx: Int): String? = if (idx in strings.indices) strings[idx] else null

        fun resourceIdFor(stringIdx: Int): Int? =
            if (stringIdx in resourceIds.indices) resourceIds[stringIdx] else null

        fun findAndroidNamespaceUriIdx(): Int {
            for (n in nodes) {
                if (n is XmlNodeChunk.StartNamespace && stringAt(n.uriIdx) == ANDROID_NS_URI) {
                    return n.uriIdx
                }
            }
            return strings.indexOf(ANDROID_NS_URI)
        }

        /**
         * Finds or inserts a plain string (without resource ID) at the end of the string pool.
         */
        fun getOrAppendString(value: String): Int {
            val existing = strings.indexOf(value)
            if (existing >= 0) return existing
            strings.add(value)
            return strings.lastIndex
        }

        /**
         * Finds an existing string pool index mapped to [resId], or inserts [attrName] at
         * `insertIdx = resourceIds.size` (shifting all string pool references >= insertIdx by +1)
         * so that `resourceIds[idx] == resId` holds as required by Android's binary XML parser.
         */
        fun getOrInsertResourceAttrString(attrName: String, resId: Int): Int {
            val existingByResId = resourceIds.indexOf(resId)
            if (existingByResId >= 0) return existingByResId

            val insertIdx = resourceIds.size
            strings.add(insertIdx, attrName)
            resourceIds.add(resId)
            shiftStringIndicesFrom(insertIdx)
            return insertIdx
        }

        private fun shiftStringIndicesFrom(threshold: Int) {
            fun bump(idx: Int): Int = if (idx >= threshold) idx + 1 else idx
            for (node in nodes) {
                node.commentIdx = bump(node.commentIdx)
                when (node) {
                    is XmlNodeChunk.StartNamespace -> {
                        node.prefixIdx = bump(node.prefixIdx)
                        node.uriIdx = bump(node.uriIdx)
                    }
                    is XmlNodeChunk.EndNamespace -> {
                        node.prefixIdx = bump(node.prefixIdx)
                        node.uriIdx = bump(node.uriIdx)
                    }
                    is XmlNodeChunk.StartElement -> {
                        node.nsIdx = bump(node.nsIdx)
                        node.nameIdx = bump(node.nameIdx)
                        for (attr in node.attributes) {
                            attr.nsIdx = bump(attr.nsIdx)
                            attr.nameIdx = bump(attr.nameIdx)
                            attr.rawValueIdx = bump(attr.rawValueIdx)
                            if (attr.valueType == TYPE_STRING) {
                                attr.valueData = bump(attr.valueData)
                            }
                        }
                    }
                    is XmlNodeChunk.EndElement -> {
                        node.nsIdx = bump(node.nsIdx)
                        node.nameIdx = bump(node.nameIdx)
                    }
                    is XmlNodeChunk.Cdata -> {
                        node.dataIdx = bump(node.dataIdx)
                        if (node.valueType == TYPE_STRING) {
                            node.valueData = bump(node.valueData)
                        }
                    }
                    is XmlNodeChunk.RawChunk -> Unit
                }
            }
        }
    }

    /**
     * Inspects a binary `AndroidManifest.xml` without modifying it. Returns `null` if [axmlBytes]
     * is not a valid Android binary XML document.
     */
    fun inspectManifest(axmlBytes: ByteArray): ManifestInspectionInfo? {
        val parsed = runCatching { parseAxml(axmlBytes) }.getOrNull() ?: return null
        var hasInternet = false
        var isDebuggable: Boolean? = null
        var extractNativeLibs: Boolean? = null
        var minSdk: Int? = null
        var targetSdk: Int? = null

        for (node in parsed.nodes) {
            if (node !is XmlNodeChunk.StartElement) continue
            when (parsed.stringAt(node.nameIdx)) {
                "uses-permission", "uses-permission-sdk-23" -> {
                    for (attr in node.attributes) {
                        val isName = parsed.resourceIdFor(attr.nameIdx) == ATTR_NAME_RES_ID ||
                            parsed.stringAt(attr.nameIdx) == "name"
                        if (isName) {
                            val permValue = parsed.stringAt(attr.rawValueIdx)
                                ?: if (attr.valueType == TYPE_STRING) parsed.stringAt(attr.valueData) else null
                            if (permValue == PERMISSION_INTERNET) {
                                hasInternet = true
                            }
                        }
                    }
                }
                "application" -> {
                    for (attr in node.attributes) {
                        val resId = parsed.resourceIdFor(attr.nameIdx)
                        val attrName = parsed.stringAt(attr.nameIdx)
                        if (resId == ATTR_DEBUGGABLE_RES_ID || attrName == "debuggable") {
                            if (attr.valueType == TYPE_INT_BOOLEAN) {
                                isDebuggable = attr.valueData != 0
                            }
                        } else if (resId == ATTR_EXTRACT_NATIVE_LIBS_RES_ID || attrName == "extractNativeLibs") {
                            if (attr.valueType == TYPE_INT_BOOLEAN) {
                                extractNativeLibs = attr.valueData != 0
                            }
                        }
                    }
                }
                "uses-sdk" -> {
                    for (attr in node.attributes) {
                        val resId = parsed.resourceIdFor(attr.nameIdx)
                        val attrName = parsed.stringAt(attr.nameIdx)
                        if (attr.valueType == TYPE_INT_DEC || attr.valueType == TYPE_INT_HEX) {
                            if (resId == ATTR_MIN_SDK_RES_ID || attrName == "minSdkVersion") {
                                minSdk = attr.valueData
                            } else if (resId == ATTR_TARGET_SDK_RES_ID || attrName == "targetSdkVersion") {
                                targetSdk = attr.valueData
                            }
                        }
                    }
                }
            }
        }

        return ManifestInspectionInfo(
            hasInternetPermission = hasInternet,
            isDebuggable = isDebuggable,
            extractNativeLibs = extractNativeLibs,
            minSdkVersion = minSdk,
            targetSdkVersion = targetSdk
        )
    }

    /**
     * Applies [options] (`INTERNET` permission, `android:debuggable="true"`, `android:extractNativeLibs="true"`)
     * directly to binary `AndroidManifest.xml` bytes.
     */
    fun patchManifest(axmlBytes: ByteArray, options: ManifestPatchOptions): ManifestPatchResult {
        if (!options.hasAnyPatch) {
            return ManifestPatchResult(
                patchedBytes = axmlBytes,
                addedInternetPermission = false,
                setDebuggable = false,
                setExtractNativeLibs = false
            )
        }

        val parsed = parseAxml(axmlBytes)
        val info = inspectManifest(axmlBytes)
            ?: throw IllegalArgumentException("Invalid binary AndroidManifest.xml")

        var addedInternet = false
        var setDebuggable = false
        var setExtractNativeLibs = false

        val androidNsIdx = parsed.findAndroidNamespaceUriIdx().let { idx ->
            if (idx >= 0) idx else parsed.getOrAppendString(ANDROID_NS_URI)
        }

        // 1. Patch <application> boolean attributes
        val appElement = parsed.nodes.firstOrNull {
            it is XmlNodeChunk.StartElement && parsed.stringAt(it.nameIdx) == "application"
        } as? XmlNodeChunk.StartElement

        if (appElement != null) {
            if (options.forceDebuggable && info.isDebuggable != true) {
                val attrNameIdx = parsed.getOrInsertResourceAttrString("debuggable", ATTR_DEBUGGABLE_RES_ID)
                val updated = upsertBooleanAttribute(
                    parsed = parsed,
                    element = appElement,
                    nsIdx = androidNsIdx,
                    attrNameIdx = attrNameIdx,
                    resId = ATTR_DEBUGGABLE_RES_ID,
                    value = true
                )
                if (updated) setDebuggable = true
            }

            if (options.forceExtractNativeLibs && info.extractNativeLibs != true) {
                val attrNameIdx = parsed.getOrInsertResourceAttrString("extractNativeLibs", ATTR_EXTRACT_NATIVE_LIBS_RES_ID)
                val updated = upsertBooleanAttribute(
                    parsed = parsed,
                    element = appElement,
                    nsIdx = androidNsIdx,
                    attrNameIdx = attrNameIdx,
                    resId = ATTR_EXTRACT_NATIVE_LIBS_RES_ID,
                    value = true
                )
                if (updated) setExtractNativeLibs = true
            }
        }

        // 2. Inject <uses-permission android:name="android.permission.INTERNET" /> inside <manifest>
        if (options.ensureInternetPermission && !info.hasInternetPermission) {
            val manifestStartIdx = parsed.nodes.indexOfFirst {
                it is XmlNodeChunk.StartElement && parsed.stringAt(it.nameIdx) == "manifest"
            }
            if (manifestStartIdx >= 0) {
                val nameAttrIdx = parsed.getOrInsertResourceAttrString("name", ATTR_NAME_RES_ID)
                val usesPermTagIdx = parsed.getOrAppendString("uses-permission")
                val internetStrIdx = parsed.getOrAppendString(PERMISSION_INTERNET)
                val nsIdx = parsed.findAndroidNamespaceUriIdx().let { idx ->
                    if (idx >= 0) idx else parsed.getOrAppendString(ANDROID_NS_URI)
                }

                val permStart = XmlNodeChunk.StartElement(
                    lineNumber = 1,
                    commentIdx = -1,
                    nsIdx = -1,
                    nameIdx = usesPermTagIdx,
                    idIndex = 0,
                    classIndex = 0,
                    styleIndex = 0,
                    attributes = mutableListOf(
                        AxmlAttr(
                            nsIdx = nsIdx,
                            nameIdx = nameAttrIdx,
                            rawValueIdx = internetStrIdx,
                            valueType = TYPE_STRING,
                            valueData = internetStrIdx
                        )
                    )
                )
                val permEnd = XmlNodeChunk.EndElement(
                    lineNumber = 1,
                    commentIdx = -1,
                    nsIdx = -1,
                    nameIdx = usesPermTagIdx
                )

                // Insert right after <manifest ...>
                parsed.nodes.add(manifestStartIdx + 1, permStart)
                parsed.nodes.add(manifestStartIdx + 2, permEnd)
                addedInternet = true
            }
        }

        // 3. Inject <provider android:name="..." android:exported="false" android:authorities="..." /> inside <application>
        var injectedProvider = false
        if (options.hasProviderInjection) {
            val providerClass = options.injectProviderClassName!!.trim()
            val providerAuth = options.injectProviderAuthority!!.trim()
            val alreadyPresent = parsed.nodes.any { node ->
                node is XmlNodeChunk.StartElement &&
                    parsed.stringAt(node.nameIdx) == "provider" &&
                    node.attributes.any { attr ->
                        (parsed.resourceIdFor(attr.nameIdx) == ATTR_NAME_RES_ID || parsed.stringAt(attr.nameIdx) == "name") &&
                            (parsed.stringAt(attr.rawValueIdx) == providerClass ||
                                (attr.valueType == TYPE_STRING && parsed.stringAt(attr.valueData) == providerClass))
                    }
            }
            val appStartIdx = parsed.nodes.indexOfFirst {
                it is XmlNodeChunk.StartElement && parsed.stringAt(it.nameIdx) == "application"
            }
            if (!alreadyPresent && appStartIdx >= 0) {
                val nameAttrIdx = parsed.getOrInsertResourceAttrString("name", ATTR_NAME_RES_ID)
                val exportedAttrIdx = parsed.getOrInsertResourceAttrString("exported", ATTR_EXPORTED_RES_ID)
                val authoritiesAttrIdx = parsed.getOrInsertResourceAttrString("authorities", ATTR_AUTHORITIES_RES_ID)
                val providerTagIdx = parsed.getOrAppendString("provider")
                val classStrIdx = parsed.getOrAppendString(providerClass)
                val authStrIdx = parsed.getOrAppendString(providerAuth)
                val nsIdx = parsed.findAndroidNamespaceUriIdx().let { idx ->
                    if (idx >= 0) idx else parsed.getOrAppendString(ANDROID_NS_URI)
                }

                // Attributes sorted by ascending resource ID: name (0x01010003) < exported (0x01010010) < authorities (0x01010018)
                val provStart = XmlNodeChunk.StartElement(
                    lineNumber = 1,
                    commentIdx = -1,
                    nsIdx = -1,
                    nameIdx = providerTagIdx,
                    idIndex = 0,
                    classIndex = 0,
                    styleIndex = 0,
                    attributes = mutableListOf(
                        AxmlAttr(nsIdx, nameAttrIdx, classStrIdx, TYPE_STRING, classStrIdx),
                        AxmlAttr(nsIdx, exportedAttrIdx, -1, TYPE_INT_BOOLEAN, 0),
                        AxmlAttr(nsIdx, authoritiesAttrIdx, authStrIdx, TYPE_STRING, authStrIdx)
                    )
                )
                val provEnd = XmlNodeChunk.EndElement(
                    lineNumber = 1,
                    commentIdx = -1,
                    nsIdx = -1,
                    nameIdx = providerTagIdx
                )

                parsed.nodes.add(appStartIdx + 1, provStart)
                parsed.nodes.add(appStartIdx + 2, provEnd)
                injectedProvider = true
            }
        }

        if (!addedInternet && !setDebuggable && !setExtractNativeLibs && !injectedProvider) {
            return ManifestPatchResult(
                patchedBytes = axmlBytes,
                addedInternetPermission = false,
                setDebuggable = false,
                setExtractNativeLibs = false,
                injectedProvider = false
            )
        }

        val rebuilt = serializeAxml(parsed)
        return ManifestPatchResult(
            patchedBytes = rebuilt,
            addedInternetPermission = addedInternet,
            setDebuggable = setDebuggable,
            setExtractNativeLibs = setExtractNativeLibs,
            injectedProvider = injectedProvider
        )
    }

    private fun upsertBooleanAttribute(
        parsed: ParsedAxml,
        element: XmlNodeChunk.StartElement,
        nsIdx: Int,
        attrNameIdx: Int,
        resId: Int,
        value: Boolean
    ): Boolean {
        val boolData = if (value) -1 else 0 // Android Res_value TYPE_INT_BOOLEAN uses 0xFFFFFFFF for true
        val existing = element.attributes.firstOrNull {
            parsed.resourceIdFor(it.nameIdx) == resId || it.nameIdx == attrNameIdx
        }
        if (existing != null) {
            existing.rawValueIdx = -1
            existing.valueType = TYPE_INT_BOOLEAN
            existing.valueData = boolData
            return true
        }

        // Insert in ascending resource-ID order (Android ResXMLParser requirement)
        var insertAt = element.attributes.size
        for (i in element.attributes.indices) {
            val curResId = parsed.resourceIdFor(element.attributes[i].nameIdx) ?: Int.MAX_VALUE
            if (resId < curResId) {
                insertAt = i
                break
            }
        }

        element.attributes.add(
            insertAt,
            AxmlAttr(
                nsIdx = nsIdx,
                nameIdx = attrNameIdx,
                rawValueIdx = -1,
                valueType = TYPE_INT_BOOLEAN,
                valueData = boolData
            )
        )
        // Adjust 1-based idIndex/classIndex/styleIndex if shifted by insertion
        val inserted1Based = insertAt + 1
        if (element.idIndex >= inserted1Based) element.idIndex++
        if (element.classIndex >= inserted1Based) element.classIndex++
        if (element.styleIndex >= inserted1Based) element.styleIndex++
        return true
    }

    private fun parseAxml(data: ByteArray): ParsedAxml {
        require(data.size >= 8) { "AXML too small (${data.size} bytes)" }
        val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val rootType = bb.getShort(0).toInt() and 0xFFFF
        val rootHeaderSize = bb.getShort(2).toInt() and 0xFFFF
        val rootSize = bb.getInt(4)
        require(rootType == RES_XML_TYPE && rootHeaderSize == 8 && rootSize <= data.size) {
            "Not a valid Android binary XML file (type=0x${Integer.toHexString(rootType)})"
        }

        var strings = mutableListOf<String>()
        var stringPoolFlags = 0
        var styleCount = 0
        var rawStyleOffsets = IntArray(0)
        var rawStyleData = ByteArray(0)
        val resourceIds = mutableListOf<Int>()
        val nodes = mutableListOf<XmlNodeChunk>()

        var pos = rootHeaderSize
        while (pos + 8 <= rootSize) {
            val chunkType = bb.getShort(pos).toInt() and 0xFFFF
            val chunkHeaderSize = bb.getShort(pos + 2).toInt() and 0xFFFF
            val chunkSize = bb.getInt(pos + 4)
            if (chunkSize < 8 || pos + chunkSize > rootSize) break

            when (chunkType) {
                RES_STRING_POOL_TYPE -> {
                    val strCount = bb.getInt(pos + 8)
                    styleCount = bb.getInt(pos + 12)
                    stringPoolFlags = bb.getInt(pos + 16)
                    val stringsStart = bb.getInt(pos + 20)
                    val stylesStart = bb.getInt(pos + 24)
                    val isUtf8 = (stringPoolFlags and UTF8_FLAG) != 0

                    val offsetsBase = pos + chunkHeaderSize
                    val strDataBase = pos + stringsStart
                    strings = ArrayList(strCount)
                    for (i in 0 until strCount) {
                        val relOff = bb.getInt(offsetsBase + i * 4)
                        val strPos = strDataBase + relOff
                        strings.add(if (isUtf8) readUtf8PoolString(data, strPos) else readUtf16PoolString(data, strPos))
                    }

                    if (styleCount > 0 && stylesStart > 0) {
                        val styleOffsetsBase = offsetsBase + strCount * 4
                        rawStyleOffsets = IntArray(styleCount) { i -> bb.getInt(styleOffsetsBase + i * 4) }
                        val styleDataAbs = pos + stylesStart
                        val styleDataLen = (pos + chunkSize) - styleDataAbs
                        rawStyleData = if (styleDataLen > 0) {
                            data.copyOfRange(styleDataAbs, pos + chunkSize)
                        } else ByteArray(0)
                    }
                }

                RES_XML_RESOURCE_MAP_TYPE -> {
                    val count = (chunkSize - chunkHeaderSize) / 4
                    val mapBase = pos + chunkHeaderSize
                    for (i in 0 until count) {
                        resourceIds.add(bb.getInt(mapBase + i * 4))
                    }
                }

                RES_XML_START_NAMESPACE_TYPE -> {
                    val line = bb.getInt(pos + 8)
                    val comment = bb.getInt(pos + 12)
                    val prefix = bb.getInt(pos + chunkHeaderSize)
                    val uri = bb.getInt(pos + chunkHeaderSize + 4)
                    nodes.add(XmlNodeChunk.StartNamespace(line, comment, prefix, uri))
                }

                RES_XML_END_NAMESPACE_TYPE -> {
                    val line = bb.getInt(pos + 8)
                    val comment = bb.getInt(pos + 12)
                    val prefix = bb.getInt(pos + chunkHeaderSize)
                    val uri = bb.getInt(pos + chunkHeaderSize + 4)
                    nodes.add(XmlNodeChunk.EndNamespace(line, comment, prefix, uri))
                }

                RES_XML_START_ELEMENT_TYPE -> {
                    val line = bb.getInt(pos + 8)
                    val comment = bb.getInt(pos + 12)
                    val ext = pos + chunkHeaderSize
                    val ns = bb.getInt(ext)
                    val name = bb.getInt(ext + 4)
                    val attrStart = bb.getShort(ext + 8).toInt() and 0xFFFF
                    val attrSize = bb.getShort(ext + 10).toInt() and 0xFFFF
                    val attrCount = bb.getShort(ext + 12).toInt() and 0xFFFF
                    val idIndex = bb.getShort(ext + 14).toInt() and 0xFFFF
                    val classIndex = bb.getShort(ext + 16).toInt() and 0xFFFF
                    val styleIndex = bb.getShort(ext + 18).toInt() and 0xFFFF

                    val attrs = ArrayList<AxmlAttr>(attrCount)
                    val attrsBase = ext + attrStart
                    for (i in 0 until attrCount) {
                        val aPos = attrsBase + i * attrSize
                        val aNs = bb.getInt(aPos)
                        val aName = bb.getInt(aPos + 4)
                        val aRaw = bb.getInt(aPos + 8)
                        val aType = data[aPos + 15].toInt() and 0xFF
                        val aData = bb.getInt(aPos + 16)
                        attrs.add(AxmlAttr(aNs, aName, aRaw, aType, aData))
                    }
                    nodes.add(XmlNodeChunk.StartElement(line, comment, ns, name, idIndex, classIndex, styleIndex, attrs))
                }

                RES_XML_END_ELEMENT_TYPE -> {
                    val line = bb.getInt(pos + 8)
                    val comment = bb.getInt(pos + 12)
                    val ext = pos + chunkHeaderSize
                    val ns = bb.getInt(ext)
                    val name = bb.getInt(ext + 4)
                    nodes.add(XmlNodeChunk.EndElement(line, comment, ns, name))
                }

                RES_XML_CDATA_TYPE -> {
                    val line = bb.getInt(pos + 8)
                    val comment = bb.getInt(pos + 12)
                    val ext = pos + chunkHeaderSize
                    val dataIdx = bb.getInt(ext)
                    val vType = data[ext + 7].toInt() and 0xFF
                    val vData = bb.getInt(ext + 8)
                    nodes.add(XmlNodeChunk.Cdata(line, comment, dataIdx, vType, vData))
                }

                else -> {
                    nodes.add(XmlNodeChunk.RawChunk(chunkType, data.copyOfRange(pos, pos + chunkSize)))
                }
            }
            pos += chunkSize
        }

        return ParsedAxml(
            strings = strings,
            stringPoolFlags = stringPoolFlags,
            styleCount = styleCount,
            rawStyleOffsets = rawStyleOffsets,
            rawStyleData = rawStyleData,
            resourceIds = resourceIds,
            nodes = nodes
        )
    }

    private fun serializeAxml(parsed: ParsedAxml): ByteArray {
        val body = ByteArrayOutputStream()

        // 1. String Pool Chunk
        body.write(serializeStringPool(parsed))

        // 2. Resource Map Chunk (if present)
        if (parsed.resourceIds.isNotEmpty()) {
            val mapSize = 8 + parsed.resourceIds.size * 4
            val bb = ByteBuffer.allocate(mapSize).order(ByteOrder.LITTLE_ENDIAN)
            bb.putShort(RES_XML_RESOURCE_MAP_TYPE.toShort())
            bb.putShort(8)
            bb.putInt(mapSize)
            for (id in parsed.resourceIds) bb.putInt(id)
            body.write(bb.array())
        }

        // 3. XML Node Chunks
        for (node in parsed.nodes) {
            when (node) {
                is XmlNodeChunk.StartNamespace -> {
                    val bb = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
                    bb.putShort(RES_XML_START_NAMESPACE_TYPE.toShort())
                    bb.putShort(16)
                    bb.putInt(24)
                    bb.putInt(node.lineNumber)
                    bb.putInt(node.commentIdx)
                    bb.putInt(node.prefixIdx)
                    bb.putInt(node.uriIdx)
                    body.write(bb.array())
                }
                is XmlNodeChunk.EndNamespace -> {
                    val bb = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
                    bb.putShort(RES_XML_END_NAMESPACE_TYPE.toShort())
                    bb.putShort(16)
                    bb.putInt(24)
                    bb.putInt(node.lineNumber)
                    bb.putInt(node.commentIdx)
                    bb.putInt(node.prefixIdx)
                    bb.putInt(node.uriIdx)
                    body.write(bb.array())
                }
                is XmlNodeChunk.StartElement -> {
                    val chunkSize = 16 + 20 + node.attributes.size * 20
                    val bb = ByteBuffer.allocate(chunkSize).order(ByteOrder.LITTLE_ENDIAN)
                    bb.putShort(RES_XML_START_ELEMENT_TYPE.toShort())
                    bb.putShort(16)
                    bb.putInt(chunkSize)
                    bb.putInt(node.lineNumber)
                    bb.putInt(node.commentIdx)
                    bb.putInt(node.nsIdx)
                    bb.putInt(node.nameIdx)
                    bb.putShort(20) // attributeStart
                    bb.putShort(20) // attributeSize
                    bb.putShort(node.attributes.size.toShort())
                    bb.putShort(node.idIndex.toShort())
                    bb.putShort(node.classIndex.toShort())
                    bb.putShort(node.styleIndex.toShort())
                    for (attr in node.attributes) {
                        bb.putInt(attr.nsIdx)
                        bb.putInt(attr.nameIdx)
                        bb.putInt(attr.rawValueIdx)
                        bb.putShort(8) // Res_value.size
                        bb.put(0) // Res_value.res0
                        bb.put(attr.valueType.toByte())
                        bb.putInt(attr.valueData)
                    }
                    body.write(bb.array())
                }
                is XmlNodeChunk.EndElement -> {
                    val bb = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
                    bb.putShort(RES_XML_END_ELEMENT_TYPE.toShort())
                    bb.putShort(16)
                    bb.putInt(24)
                    bb.putInt(node.lineNumber)
                    bb.putInt(node.commentIdx)
                    bb.putInt(node.nsIdx)
                    bb.putInt(node.nameIdx)
                    body.write(bb.array())
                }
                is XmlNodeChunk.Cdata -> {
                    val bb = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
                    bb.putShort(RES_XML_CDATA_TYPE.toShort())
                    bb.putShort(16)
                    bb.putInt(28)
                    bb.putInt(node.lineNumber)
                    bb.putInt(node.commentIdx)
                    bb.putInt(node.dataIdx)
                    bb.putShort(8)
                    bb.put(0)
                    bb.put(node.valueType.toByte())
                    bb.putInt(node.valueData)
                    body.write(bb.array())
                }
                is XmlNodeChunk.RawChunk -> {
                    body.write(node.rawBytes)
                }
            }
        }

        val bodyBytes = body.toByteArray()
        val totalSize = 8 + bodyBytes.size
        val out = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        out.putShort(RES_XML_TYPE.toShort())
        out.putShort(8)
        out.putInt(totalSize)
        out.put(bodyBytes)
        return out.array()
    }

    private fun serializeStringPool(parsed: ParsedAxml): ByteArray {
        val isUtf8 = (parsed.stringPoolFlags and UTF8_FLAG) != 0
        val strOffsets = IntArray(parsed.strings.size)
        val strDataOut = ByteArrayOutputStream()

        for (i in parsed.strings.indices) {
            strOffsets[i] = strDataOut.size()
            val s = parsed.strings[i]
            if (isUtf8) {
                writeUtf8PoolString(strDataOut, s)
            } else {
                writeUtf16PoolString(strDataOut, s)
            }
        }
        // Pad string data to 4-byte boundary
        while (strDataOut.size() % 4 != 0) strDataOut.write(0)
        val strDataBytes = strDataOut.toByteArray()

        val headerSize = 28
        val offsetsSize = (parsed.strings.size + parsed.styleCount) * 4
        val stringsStart = headerSize + offsetsSize
        val hasStyles = parsed.styleCount > 0 && parsed.rawStyleData.isNotEmpty()
        val stylesStart = if (hasStyles) stringsStart + strDataBytes.size else 0
        val stylePad = if (hasStyles) ((4 - (parsed.rawStyleData.size % 4)) % 4) else 0
        val totalSize = stringsStart + strDataBytes.size + (if (hasStyles) parsed.rawStyleData.size + stylePad else 0)

        val bb = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(RES_STRING_POOL_TYPE.toShort())
        bb.putShort(headerSize.toShort())
        bb.putInt(totalSize)
        bb.putInt(parsed.strings.size)
        bb.putInt(if (hasStyles) parsed.styleCount else 0)
        // Clear SORTED_FLAG (1 << 0) since we may have appended new strings
        bb.putInt(parsed.stringPoolFlags and 1.inv())
        bb.putInt(stringsStart)
        bb.putInt(stylesStart)
        for (off in strOffsets) bb.putInt(off)
        if (hasStyles) {
            for (off in parsed.rawStyleOffsets) bb.putInt(off)
        }
        bb.put(strDataBytes)
        if (hasStyles) {
            bb.put(parsed.rawStyleData)
            repeat(stylePad) { bb.put(0) }
        }
        return bb.array()
    }

    private fun readUtf8PoolString(data: ByteArray, startPos: Int): String {
        var pos = startPos
        // Skip UTF-16 char length (1 or 2 bytes)
        val u16LenFirst = data[pos++].toInt() and 0xFF
        if ((u16LenFirst and 0x80) != 0) pos++
        // Read UTF-8 byte length (1 or 2 bytes)
        var byteLen = data[pos++].toInt() and 0xFF
        if ((byteLen and 0x80) != 0) {
            byteLen = ((byteLen and 0x7F) shl 8) or (data[pos++].toInt() and 0xFF)
        }
        return String(data, pos, byteLen, Charsets.UTF_8)
    }

    private fun readUtf16PoolString(data: ByteArray, startPos: Int): String {
        var pos = startPos
        var charLen = (data[pos].toInt() and 0xFF) or ((data[pos + 1].toInt() and 0xFF) shl 8)
        pos += 2
        if ((charLen and 0x8000) != 0) {
            val low = (data[pos].toInt() and 0xFF) or ((data[pos + 1].toInt() and 0xFF) shl 8)
            pos += 2
            charLen = ((charLen and 0x7FFF) shl 16) or low
        }
        return String(data, pos, charLen * 2, Charsets.UTF_16LE)
    }

    private fun writeUtf8PoolString(out: ByteArrayOutputStream, s: String) {
        val utf8 = s.toByteArray(Charsets.UTF_8)
        writeUtf8Length(out, s.length)
        writeUtf8Length(out, utf8.size)
        out.write(utf8)
        out.write(0)
    }

    private fun writeUtf8Length(out: ByteArrayOutputStream, len: Int) {
        if (len > 0x7F) {
            out.write(((len shr 8) and 0x7F) or 0x80)
            out.write(len and 0xFF)
        } else {
            out.write(len)
        }
    }

    private fun writeUtf16PoolString(out: ByteArrayOutputStream, s: String) {
        val len = s.length
        if (len > 0x7FFF) {
            val hi = ((len shr 16) and 0x7FFF) or 0x8000
            val lo = len and 0xFFFF
            out.write(hi and 0xFF); out.write((hi shr 8) and 0xFF)
            out.write(lo and 0xFF); out.write((lo shr 8) and 0xFF)
        } else {
            out.write(len and 0xFF); out.write((len shr 8) and 0xFF)
        }
        out.write(s.toByteArray(Charsets.UTF_16LE))
        out.write(0); out.write(0)
    }
}
