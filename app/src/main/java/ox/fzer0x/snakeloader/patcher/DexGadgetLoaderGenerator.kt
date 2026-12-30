package ox.fzer0x.snakeloader.patcher

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.Adler32

/**
 * Pure-Kotlin minimal Dalvik DEX v035 generator that emits a self-contained `ContentProvider`
 * (`ox.reshift.gadget.GadgetInitProvider`) calling `System.loadLibrary("<libBaseName>")` inside
 * `onCreate()` — which Android executes before `Application.onCreate()`.
 *
 * Used as an automatic fallback for pure Java/Kotlin APKs that contain no native `.so` libraries.
 */
object DexGadgetLoaderGenerator {

    const val PROVIDER_CLASS_NAME = "ox.reshift.gadget.GadgetInitProvider"
    private const val PROVIDER_DESCRIPTOR = "Lox/reshift/gadget/GadgetInitProvider;"

    private const val TYPE_HEADER_ITEM = 0x0000
    private const val TYPE_STRING_ID_ITEM = 0x0001
    private const val TYPE_TYPE_ID_ITEM = 0x0002
    private const val TYPE_PROTO_ID_ITEM = 0x0003
    private const val TYPE_METHOD_ID_ITEM = 0x0005
    private const val TYPE_CLASS_DEF_ITEM = 0x0006
    private const val TYPE_MAP_LIST = 0x1000
    private const val TYPE_TYPE_LIST = 0x1001
    private const val TYPE_CLASS_DATA_ITEM = 0x2000
    private const val TYPE_CODE_ITEM = 0x2001
    private const val TYPE_STRING_DATA_ITEM = 0x2002

    private const val ACC_PUBLIC = 0x0001
    private const val ACC_CONSTRUCTOR = 0x10000

    private data class ProtoSpec(
        val shorty: String,
        val returnType: String,
        val params: List<String>
    )

    private data class MethodSpec(
        val ownerType: String,
        val name: String,
        val proto: ProtoSpec
    )

    private data class CodeDef(
        val methodSpec: MethodSpec,
        val accessFlags: Int,
        val registersSize: Int,
        val insSize: Int,
        val outsSize: Int,
        val instructions: ShortArray
    )

    /**
     * Converts a shared library filename (e.g. `"libfrida-gadget.so"`) into the base name expected
     * by `System.loadLibrary(...)` (e.g. `"frida-gadget"`).
     */
    fun toLoadLibraryName(soFileName: String): String {
        val clean = FridaApkPatcherEngine.sanitizeSoName(soFileName)
        return clean.removePrefix("lib").removeSuffix(".so")
    }

    /**
     * Generates a valid, ART-verifiable DEX v035 byte array defining [PROVIDER_CLASS_NAME] which
     * loads [gadgetSoFileName] via `System.loadLibrary(...)` in `ContentProvider.onCreate()`.
     */
    fun generateProviderDex(gadgetSoFileName: String): ByteArray {
        val libBaseName = toLoadLibraryName(gadgetSoFileName)

        // 1. Define prototypes
        val pVoid = ProtoSpec("V", "V", emptyList())
        val pBool = ProtoSpec("Z", "Z", emptyList())
        val pStrVoid = ProtoSpec("VL", "V", listOf("Ljava/lang/String;"))
        val pGetType = ProtoSpec("LL", "Ljava/lang/String;", listOf("Landroid/net/Uri;"))
        val pInsert = ProtoSpec("LLL", "Landroid/net/Uri;", listOf("Landroid/net/Uri;", "Landroid/content/ContentValues;"))
        val pDelete = ProtoSpec("ILLL", "I", listOf("Landroid/net/Uri;", "Ljava/lang/String;", "[Ljava/lang/String;"))
        val pUpdate = ProtoSpec("ILLLL", "I", listOf("Landroid/net/Uri;", "Landroid/content/ContentValues;", "Ljava/lang/String;", "[Ljava/lang/String;"))
        val pQuery = ProtoSpec(
            "LLLLLL",
            "Landroid/database/Cursor;",
            listOf("Landroid/net/Uri;", "[Ljava/lang/String;", "Ljava/lang/String;", "[Ljava/lang/String;", "Ljava/lang/String;")
        )

        val superInit = MethodSpec("Landroid/content/ContentProvider;", "<init>", pVoid)
        val sysLoadLib = MethodSpec("Ljava/lang/System;", "loadLibrary", pStrVoid)

        val mInit = MethodSpec(PROVIDER_DESCRIPTOR, "<init>", pVoid)
        val mOnCreate = MethodSpec(PROVIDER_DESCRIPTOR, "onCreate", pBool)
        val mGetType = MethodSpec(PROVIDER_DESCRIPTOR, "getType", pGetType)
        val mInsert = MethodSpec(PROVIDER_DESCRIPTOR, "insert", pInsert)
        val mDelete = MethodSpec(PROVIDER_DESCRIPTOR, "delete", pDelete)
        val mUpdate = MethodSpec(PROVIDER_DESCRIPTOR, "update", pUpdate)
        val mQuery = MethodSpec(PROVIDER_DESCRIPTOR, "query", pQuery)

        val allMethods = listOf(superInit, sysLoadLib, mInit, mOnCreate, mGetType, mInsert, mDelete, mUpdate, mQuery)
        val allProtos = listOf(pVoid, pBool, pStrVoid, pGetType, pInsert, pDelete, pUpdate, pQuery)

        // 2. Collect & sort all strings (ascending UTF-16 code unit order)
        val stringSet = LinkedHashSet<String>()
        stringSet.add(libBaseName)
        for (p in allProtos) {
            stringSet.add(p.shorty)
            stringSet.add(p.returnType)
            stringSet.addAll(p.params)
        }
        for (m in allMethods) {
            stringSet.add(m.ownerType)
            stringSet.add(m.name)
        }
        val strings = stringSet.sorted()
        val strIdx = strings.withIndex().associate { it.value to it.index }

        // 3. Collect & sort all types (by descriptor string index)
        val typeSet = LinkedHashSet<String>()
        for (p in allProtos) {
            typeSet.add(p.returnType)
            typeSet.addAll(p.params)
        }
        for (m in allMethods) {
            typeSet.add(m.ownerType)
        }
        val types = typeSet.sortedBy { strIdx.getValue(it) }
        val typeIdx = types.withIndex().associate { it.value to it.index }

        // 4. Sort prototypes by (returnTypeIdx, paramTypeIndices)
        val protos = allProtos.sortedWith { a, b ->
            val rCmp = typeIdx.getValue(a.returnType).compareTo(typeIdx.getValue(b.returnType))
            if (rCmp != 0) return@sortedWith rCmp
            val minLen = minOf(a.params.size, b.params.size)
            for (i in 0 until minLen) {
                val pCmp = typeIdx.getValue(a.params[i]).compareTo(typeIdx.getValue(b.params[i]))
                if (pCmp != 0) return@sortedWith pCmp
            }
            a.params.size.compareTo(b.params.size)
        }
        val protoIdx = protos.withIndex().associate { it.value to it.index }

        // 5. Sort method_ids by (classIdx, nameIdx, protoIdx)
        val methods = allMethods.sortedWith(
            compareBy(
                { typeIdx.getValue(it.ownerType) },
                { strIdx.getValue(it.name) },
                { protoIdx.getValue(it.proto) }
            )
        )
        val methodIdx = methods.withIndex().associate { it.value to it.index }

        // 6. Build Dalvik bytecode for each defined method
        val superInitIdx = methodIdx.getValue(superInit).toShort()
        val loadLibIdx = methodIdx.getValue(sysLoadLib).toShort()
        val libNameStrIdx = strIdx.getValue(libBaseName).toShort()

        val directCodeDefs = listOf(
            // <init>()V: invoke-direct {p0}, ContentProvider.<init>()V; return-void
            CodeDef(
                methodSpec = mInit,
                accessFlags = ACC_PUBLIC or ACC_CONSTRUCTOR,
                registersSize = 1,
                insSize = 1,
                outsSize = 1,
                instructions = shortArrayOf(0x7010.toShort(), superInitIdx, 0x0000, 0x000E)
            )
        )

        val virtualCodeDefs = listOf(
            // onCreate()Z: const-string v0, libBaseName; invoke-static {v0}, System.loadLibrary; const/4 v0, 1; return v0
            CodeDef(
                methodSpec = mOnCreate,
                accessFlags = ACC_PUBLIC,
                registersSize = 2,
                insSize = 1,
                outsSize = 1,
                instructions = shortArrayOf(
                    0x001A, libNameStrIdx,
                    0x7110.toShort(), loadLibIdx, 0x0000,
                    0x1012,
                    0x000F
                )
            ),
            // getType(Uri): return null
            CodeDef(mGetType, ACC_PUBLIC, registersSize = 3, insSize = 2, outsSize = 0, instructions = shortArrayOf(0x0012, 0x0011)),
            // insert(Uri, ContentValues): return null
            CodeDef(mInsert, ACC_PUBLIC, registersSize = 4, insSize = 3, outsSize = 0, instructions = shortArrayOf(0x0012, 0x0011)),
            // delete(Uri, String, String[]): return 0
            CodeDef(mDelete, ACC_PUBLIC, registersSize = 5, insSize = 4, outsSize = 0, instructions = shortArrayOf(0x0012, 0x000F)),
            // update(Uri, ContentValues, String, String[]): return 0
            CodeDef(mUpdate, ACC_PUBLIC, registersSize = 6, insSize = 5, outsSize = 0, instructions = shortArrayOf(0x0012, 0x000F)),
            // query(Uri, String[], String, String[], String): return null
            CodeDef(mQuery, ACC_PUBLIC, registersSize = 7, insSize = 6, outsSize = 0, instructions = shortArrayOf(0x0012, 0x0011))
        ).sortedBy { methodIdx.getValue(it.methodSpec) }

        val allCodeDefs = directCodeDefs + virtualCodeDefs

        // 7. Compute deterministic section offsets
        val headerSize = 0x70
        val stringIdsOff = headerSize
        val typeIdsOff = stringIdsOff + strings.size * 4
        val protoIdsOff = typeIdsOff + types.size * 4
        val methodIdsOff = protoIdsOff + protos.size * 12
        val classDefsOff = methodIdsOff + methods.size * 8
        val dataStartOff = classDefsOff + 32 // 1 class_def_item (32 bytes)

        // Build data section into ByteArrayOutputStream while recording exact absolute offsets
        val dataOut = ByteArrayOutputStream()
        fun currentAbsOff(): Int = dataStartOff + dataOut.size()
        fun align4() {
            while (currentAbsOff() % 4 != 0) dataOut.write(0)
        }

        // 7a. TypeLists for protos that have parameters
        align4()
        val typeListSectionOff = currentAbsOff()
        val protoParamListOff = HashMap<ProtoSpec, Int>()
        var typeListCount = 0
        for (p in protos) {
            if (p.params.isNotEmpty()) {
                align4()
                protoParamListOff[p] = currentAbsOff()
                writeIntLE(dataOut, p.params.size)
                for (paramType in p.params) {
                    writeShortLE(dataOut, typeIdx.getValue(paramType))
                }
                typeListCount++
            }
        }

        // 7b. Code items (4-byte aligned each)
        align4()
        val codeSectionOff = currentAbsOff()
        val codeOffByMethod = HashMap<MethodSpec, Int>()
        for (cd in allCodeDefs) {
            align4()
            codeOffByMethod[cd.methodSpec] = currentAbsOff()
            writeShortLE(dataOut, cd.registersSize)
            writeShortLE(dataOut, cd.insSize)
            writeShortLE(dataOut, cd.outsSize)
            writeShortLE(dataOut, 0) // tries_size
            writeIntLE(dataOut, 0)   // debug_info_off
            writeIntLE(dataOut, cd.instructions.size)
            for (ins in cd.instructions) {
                writeShortLE(dataOut, ins.toInt() and 0xFFFF)
            }
        }

        // 7c. String data items (MUTF-8)
        val stringDataSectionOff = currentAbsOff()
        val stringDataOffsets = IntArray(strings.size)
        for (i in strings.indices) {
            stringDataOffsets[i] = currentAbsOff()
            val s = strings[i]
            val utf8 = s.toByteArray(Charsets.UTF_8)
            writeUleb128(dataOut, s.length)
            dataOut.write(utf8)
            dataOut.write(0)
        }

        // 7d. Class data item (ULEB128 encoded)
        val classDataOff = currentAbsOff()
        writeUleb128(dataOut, 0) // static_fields_size
        writeUleb128(dataOut, 0) // instance_fields_size
        writeUleb128(dataOut, directCodeDefs.size)
        writeUleb128(dataOut, virtualCodeDefs.size)

        var prevDirectIdx = 0
        for (cd in directCodeDefs) {
            val idx = methodIdx.getValue(cd.methodSpec)
            writeUleb128(dataOut, idx - prevDirectIdx)
            writeUleb128(dataOut, cd.accessFlags)
            writeUleb128(dataOut, codeOffByMethod.getValue(cd.methodSpec))
            prevDirectIdx = idx
        }
        var prevVirtualIdx = 0
        for (cd in virtualCodeDefs) {
            val idx = methodIdx.getValue(cd.methodSpec)
            writeUleb128(dataOut, idx - prevVirtualIdx)
            writeUleb128(dataOut, cd.accessFlags)
            writeUleb128(dataOut, codeOffByMethod.getValue(cd.methodSpec))
            prevVirtualIdx = idx
        }

        // 7e. Map list (4-byte aligned, ascending offset order)
        align4()
        val mapOff = currentAbsOff()
        val mapItems = buildList {
            add(Triple(TYPE_HEADER_ITEM, 1, 0))
            add(Triple(TYPE_STRING_ID_ITEM, strings.size, stringIdsOff))
            add(Triple(TYPE_TYPE_ID_ITEM, types.size, typeIdsOff))
            add(Triple(TYPE_PROTO_ID_ITEM, protos.size, protoIdsOff))
            add(Triple(TYPE_METHOD_ID_ITEM, methods.size, methodIdsOff))
            add(Triple(TYPE_CLASS_DEF_ITEM, 1, classDefsOff))
            if (typeListCount > 0) add(Triple(TYPE_TYPE_LIST, typeListCount, typeListSectionOff))
            add(Triple(TYPE_CODE_ITEM, allCodeDefs.size, codeSectionOff))
            add(Triple(TYPE_STRING_DATA_ITEM, strings.size, stringDataSectionOff))
            add(Triple(TYPE_CLASS_DATA_ITEM, 1, classDataOff))
            add(Triple(TYPE_MAP_LIST, 1, mapOff))
        }
        writeIntLE(dataOut, mapItems.size)
        for ((type, size, off) in mapItems) {
            writeShortLE(dataOut, type)
            writeShortLE(dataOut, 0)
            writeIntLE(dataOut, size)
            writeIntLE(dataOut, off)
        }

        val dataBytes = dataOut.toByteArray()
        val fileSize = dataStartOff + dataBytes.size
        val dex = ByteArray(fileSize)
        val bb = ByteBuffer.wrap(dex).order(ByteOrder.LITTLE_ENDIAN)

        // 8. Write Header (0x70 bytes)
        val magic = "dex\n035\u0000".toByteArray(Charsets.US_ASCII)
        System.arraycopy(magic, 0, dex, 0, 8)
        // checksum @ 8 (filled last), sha1 @ 12 (filled last)
        bb.putInt(32, fileSize)
        bb.putInt(36, headerSize)
        bb.putInt(40, 0x12345678) // ENDIAN_CONSTANT
        bb.putInt(44, 0)          // link_size
        bb.putInt(48, 0)          // link_off
        bb.putInt(52, mapOff)
        bb.putInt(56, strings.size)
        bb.putInt(60, stringIdsOff)
        bb.putInt(64, types.size)
        bb.putInt(68, typeIdsOff)
        bb.putInt(72, protos.size)
        bb.putInt(76, protoIdsOff)
        bb.putInt(80, 0)          // field_ids_size
        bb.putInt(84, 0)          // field_ids_off
        bb.putInt(88, methods.size)
        bb.putInt(92, methodIdsOff)
        bb.putInt(96, 1)          // class_defs_size
        bb.putInt(100, classDefsOff)
        bb.putInt(104, dataBytes.size)
        bb.putInt(108, dataStartOff)

        // 9. Write string_ids
        var pos = stringIdsOff
        for (off in stringDataOffsets) {
            bb.putInt(pos, off)
            pos += 4
        }

        // 10. Write type_ids
        pos = typeIdsOff
        for (t in types) {
            bb.putInt(pos, strIdx.getValue(t))
            pos += 4
        }

        // 11. Write proto_ids
        pos = protoIdsOff
        for (p in protos) {
            bb.putInt(pos, strIdx.getValue(p.shorty))
            bb.putInt(pos + 4, typeIdx.getValue(p.returnType))
            bb.putInt(pos + 8, protoParamListOff[p] ?: 0)
            pos += 12
        }

        // 12. Write method_ids
        pos = methodIdsOff
        for (m in methods) {
            bb.putShort(pos, typeIdx.getValue(m.ownerType).toShort())
            bb.putShort(pos + 2, protoIdx.getValue(m.proto).toShort())
            bb.putInt(pos + 4, strIdx.getValue(m.name))
            pos += 8
        }

        // 13. Write class_def_item (32 bytes)
        bb.putInt(classDefsOff, typeIdx.getValue(PROVIDER_DESCRIPTOR))
        bb.putInt(classDefsOff + 4, ACC_PUBLIC)
        bb.putInt(classDefsOff + 8, typeIdx.getValue("Landroid/content/ContentProvider;"))
        bb.putInt(classDefsOff + 12, 0)  // interfaces_off
        bb.putInt(classDefsOff + 16, -1) // source_file_idx = NO_INDEX
        bb.putInt(classDefsOff + 20, 0)  // annotations_off
        bb.putInt(classDefsOff + 24, classDataOff)
        bb.putInt(classDefsOff + 28, 0)  // static_values_off

        // 14. Copy data section
        System.arraycopy(dataBytes, 0, dex, dataStartOff, dataBytes.size)

        // 15. Compute SHA-1 over [32..fileSize) and write @ 12..32
        val sha1 = MessageDigest.getInstance("SHA-1").apply {
            update(dex, 32, fileSize - 32)
        }.digest()
        System.arraycopy(sha1, 0, dex, 12, 20)

        // 16. Compute Adler32 over [12..fileSize) and write @ 8..12
        val adler = Adler32().apply {
            update(dex, 12, fileSize - 12)
        }.value.toInt()
        bb.putInt(8, adler)

        return dex
    }

    private fun writeShortLE(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
    }

    private fun writeIntLE(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }

    private fun writeUleb128(out: ByteArrayOutputStream, value: Int) {
        var v = value
        do {
            var b = v and 0x7F
            v = v ushr 7
            if (v != 0) b = b or 0x80
            out.write(b)
        } while (v != 0)
    }
}
