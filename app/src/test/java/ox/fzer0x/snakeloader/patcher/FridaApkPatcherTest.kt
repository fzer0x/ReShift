package ox.fzer0x.snakeloader.patcher

import com.android.apksig.ApkVerifier
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class FridaApkPatcherTest {

    /**
     * Builds a minimal valid ELF64 ARM64 `.so` with 1 PT_LOAD + 1 PT_DYNAMIC segment.
     * - [includePadding]: when true, leaves trailing null bytes after `.dynstr` and a spare DT_NULL
     *   slot so Strategy A (IN_PLACE) triggers; when false, packs `.dynstr` and `PT_DYNAMIC` tightly
     *   so Strategy B (SEGMENT_APPEND) triggers.
     * - [includeSectionHeaders]: when true, appends `.shstrtab` + 4 section headers (SHT_NULL,
     *   .dynstr, .dynamic, .shstrtab) after PT_LOAD just like a real NDK/UE4 binary.
     * - [bssSize]: simulates `p_memsz > p_filesz` (.bss) so tests verify trailing non-loaded data
     *   does not corrupt zero-initialized `.bss` memory when Strategy B extends `PT_LOAD`.
     */
    private fun buildSyntheticElf64So(
        includePadding: Boolean,
        includeSectionHeaders: Boolean = true,
        bssSize: Int = 0
    ): ByteArray {
        val dynstrContent = "\u0000libc.so\u0000liblog.so\u0000".toByteArray(Charsets.US_ASCII)
        val dynstrOff = 0x200
        val dynOff = if (includePadding) 0x300 else (dynstrOff + dynstrContent.size)
        val dynEntryCount = if (includePadding) 6 else 4 // 2 DT_NEEDED + DT_STRTAB + DT_STRSZ (+ DT_NULL + spare)
        val dynSize = (if (includePadding) dynEntryCount else 5) * 16
        val loadFileSize = dynOff + dynSize + (if (includePadding) 0x100 else 0)
        val loadMemSize = loadFileSize + bssSize

        val shstrtabBytes = "\u0000.dynstr\u0000.dynamic\u0000.shstrtab\u0000".toByteArray(Charsets.US_ASCII)
        val shstrtabOff = (loadFileSize + 7) and 7.inv()
        val shdrOff = ((shstrtabOff + shstrtabBytes.size) + 7) and 7.inv()
        val shnum = 4 // SHT_NULL, .dynstr, .dynamic, .shstrtab
        val totalSize = if (includeSectionHeaders) shdrOff + shnum * 64 else loadFileSize

        val buf = ByteArray(totalSize)
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)

        // ELF64 header (AArch64 = 183)
        buf[0] = 0x7F; buf[1] = 'E'.code.toByte(); buf[2] = 'L'.code.toByte(); buf[3] = 'F'.code.toByte()
        buf[4] = 2 // ELFCLASS64
        buf[5] = 1 // ELFDATA2LSB
        buf[6] = 1 // EV_CURRENT
        bb.putShort(16, 3)     // ET_DYN
        bb.putShort(18, 183)   // EM_AARCH64
        bb.putLong(32, 0x40L)  // e_phoff
        bb.putShort(54, 56)    // e_phentsize
        bb.putShort(56, 2)     // e_phnum

        // PT_LOAD #0: R-X covering loaded region (+ optional .bss in memsz)
        writePhdr64(bb, 0x40, type = 1, flags = 5, offset = 0L, vaddr = 0L, filesz = loadFileSize.toLong(), memsz = loadMemSize.toLong())
        // PT_DYNAMIC
        writePhdr64(bb, 0x40 + 56, type = 2, flags = 6, offset = dynOff.toLong(), vaddr = dynOff.toLong(), filesz = dynSize.toLong(), memsz = dynSize.toLong())

        // Write .dynstr
        System.arraycopy(dynstrContent, 0, buf, dynstrOff, dynstrContent.size)

        // Write .dynamic entries
        var p = dynOff
        bb.putLong(p, 1L); bb.putLong(p + 8, 1L); p += 16            // DT_NEEDED "libc.so"
        bb.putLong(p, 1L); bb.putLong(p + 8, 9L); p += 16            // DT_NEEDED "liblog.so"
        bb.putLong(p, 5L); bb.putLong(p + 8, dynstrOff.toLong()); p += 16 // DT_STRTAB
        bb.putLong(p, 10L); bb.putLong(p + 8, dynstrContent.size.toLong()); p += 16 // DT_STRSZ
        bb.putLong(p, 0L); bb.putLong(p + 8, 0L)                     // DT_NULL

        if (includeSectionHeaders) {
            System.arraycopy(shstrtabBytes, 0, buf, shstrtabOff, shstrtabBytes.size)
            // Section 0: SHT_NULL
            // Section 1: .dynstr (name = 1, SHT_STRTAB = 3, SHF_ALLOC = 2)
            writeShdr64(bb, shdrOff + 64, name = 1, type = 3, flags = 2L, addr = dynstrOff.toLong(), offset = dynstrOff.toLong(), size = dynstrContent.size.toLong())
            // Section 2: .dynamic (name = 9, SHT_DYNAMIC = 6, SHF_ALLOC = 2)
            writeShdr64(bb, shdrOff + 128, name = 9, type = 6, flags = 2L, addr = dynOff.toLong(), offset = dynOff.toLong(), size = dynSize.toLong())
            // Section 3: .shstrtab (name = 18, SHT_STRTAB = 3, flags = 0)
            writeShdr64(bb, shdrOff + 192, name = 18, type = 3, flags = 0L, addr = 0L, offset = shstrtabOff.toLong(), size = shstrtabBytes.size.toLong())

            bb.putLong(40, shdrOff.toLong()) // e_shoff
            bb.putShort(58, 64)              // e_shentsize
            bb.putShort(60, shnum.toShort()) // e_shnum
            bb.putShort(62, 3)               // e_shstrndx -> .shstrtab
        }

        return buf
    }

    private fun writePhdr64(
        bb: ByteBuffer,
        off: Int,
        type: Int,
        flags: Int,
        offset: Long,
        vaddr: Long,
        filesz: Long,
        memsz: Long
    ) {
        bb.putInt(off, type)
        bb.putInt(off + 4, flags)
        bb.putLong(off + 8, offset)
        bb.putLong(off + 16, vaddr)
        bb.putLong(off + 24, vaddr)
        bb.putLong(off + 32, filesz)
        bb.putLong(off + 40, memsz)
        bb.putLong(off + 48, 0x1000L)
    }

    private fun writeShdr64(
        bb: ByteBuffer,
        off: Int,
        name: Int,
        type: Int,
        flags: Long,
        addr: Long,
        offset: Long,
        size: Long
    ) {
        bb.putInt(off, name)
        bb.putInt(off + 4, type)
        bb.putLong(off + 8, flags)
        bb.putLong(off + 16, addr)
        bb.putLong(off + 24, offset)
        bb.putLong(off + 32, size)
        bb.putInt(off + 40, 0)
        bb.putInt(off + 44, 0)
        bb.putLong(off + 48, 1L)
        bb.putLong(off + 56, 0L)
    }

    @Test
    fun elfDtNeededPatcherInjectsInPlaceAndIsIdempotent() {
        val original = buildSyntheticElf64So(includePadding = true, includeSectionHeaders = true)
        assertEquals(listOf("libc.so", "liblog.so"), ElfDtNeededPatcher.readNeededLibraries(original))
        assertTrue(ElfDtNeededPatcher.hasValidSectionHeaders(original))

        val res = ElfDtNeededPatcher.injectNeededLibrary(original, "libfrida-gadget.so")
        assertEquals(ElfDtNeededPatcher.PatchStrategy.IN_PLACE, res.strategy)
        assertEquals(original.size, res.patchedBytes.size)
        assertTrue(
            "In-place patched ELF must retain valid section headers",
            ElfDtNeededPatcher.hasValidSectionHeaders(res.patchedBytes)
        )
        assertEquals(
            listOf("libc.so", "liblog.so", "libfrida-gadget.so"),
            ElfDtNeededPatcher.readNeededLibraries(res.patchedBytes)
        )

        // Second injection must be a no-op
        val res2 = ElfDtNeededPatcher.injectNeededLibrary(res.patchedBytes, "libfrida-gadget.so")
        assertEquals(ElfDtNeededPatcher.PatchStrategy.ALREADY_PRESENT, res2.strategy)
        assertTrue(ElfDtNeededPatcher.hasValidSectionHeaders(res2.patchedBytes))
    }

    @Test
    fun elfDtNeededPatcherFallsBackToSegmentAppendPreservesSectionHeadersAndZeroesBss() {
        val bssSize = 0x200
        val original = buildSyntheticElf64So(
            includePadding = false,
            includeSectionHeaders = true,
            bssSize = bssSize
        )
        assertEquals(listOf("libc.so", "liblog.so"), ElfDtNeededPatcher.readNeededLibraries(original))
        assertTrue(ElfDtNeededPatcher.hasValidSectionHeaders(original))

        val origBb = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN)
        val origLoadFilesz = origBb.getLong(0x40 + 32).toInt()
        // Sanity check: original file has non-zero section header / .shstrtab bytes right after origLoadFilesz
        assertTrue(
            "Original ELF should have non-zero trailing metadata past PT_LOAD.p_filesz",
            (origLoadFilesz until original.size).any { original[it] != 0.toByte() }
        )

        val res = ElfDtNeededPatcher.injectNeededLibrary(original, "libfrida-gadget.so")
        assertEquals(ElfDtNeededPatcher.PatchStrategy.SEGMENT_APPEND, res.strategy)
        assertTrue("Appended ELF should grow in size", res.patchedBytes.size > original.size)
        assertTrue(
            "SEGMENT_APPEND must preserve valid section headers (fixes Android 16 Bionic e_shstrndx crash)",
            ElfDtNeededPatcher.hasValidSectionHeaders(res.patchedBytes)
        )

        // Verify .bss range [origLoadFilesz, origLoadFilesz + bssSize) is strictly zeroed
        for (off in origLoadFilesz until (origLoadFilesz + bssSize)) {
            assertEquals(
                "BSS byte at offset 0x${Integer.toHexString(off)} must be 0x00",
                0.toByte(),
                res.patchedBytes[off]
            )
        }

        // Verify e_shnum and e_shstrndx were preserved (4 sections, shstrndx = 3)
        val patchedBb = ByteBuffer.wrap(res.patchedBytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(4, patchedBb.getShort(60).toInt() and 0xFFFF)
        assertEquals(3, patchedBb.getShort(62).toInt() and 0xFFFF)

        val needed = ElfDtNeededPatcher.readNeededLibraries(res.patchedBytes)
        assertTrue("Must contain injected libfrida-gadget.so", "libfrida-gadget.so" in needed)
        assertTrue("Must preserve libc.so", "libc.so" in needed)
        assertTrue("Must preserve liblog.so", "liblog.so" in needed)
    }

    @Test
    fun elfDtNeededPatcherRepairsStrippedSectionHeadersForAndroid16Bionic() {
        val strippedTight = buildSyntheticElf64So(includePadding = false, includeSectionHeaders = false)
        assertFalse("Input ELF has stripped section headers", ElfDtNeededPatcher.hasValidSectionHeaders(strippedTight))

        val resAppend = ElfDtNeededPatcher.injectNeededLibrary(strippedTight, "libfrida-gadget.so")
        assertEquals(ElfDtNeededPatcher.PatchStrategy.SEGMENT_APPEND, resAppend.strategy)
        assertTrue(
            "Patched stripped ELF must have synthesized valid section headers (e_shnum=2, e_shstrndx=1)",
            ElfDtNeededPatcher.hasValidSectionHeaders(resAppend.patchedBytes)
        )
        val bbAppend = ByteBuffer.wrap(resAppend.patchedBytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(2, bbAppend.getShort(60).toInt() and 0xFFFF)
        assertEquals(1, bbAppend.getShort(62).toInt() and 0xFFFF)
        assertTrue("libfrida-gadget.so" in ElfDtNeededPatcher.readNeededLibraries(resAppend.patchedBytes))

        val strippedPadded = buildSyntheticElf64So(includePadding = true, includeSectionHeaders = false)
        assertFalse(ElfDtNeededPatcher.hasValidSectionHeaders(strippedPadded))
        val resInPlace = ElfDtNeededPatcher.injectNeededLibrary(strippedPadded, "libfrida-gadget.so")
        assertEquals(ElfDtNeededPatcher.PatchStrategy.IN_PLACE, resInPlace.strategy)
        assertTrue(
            "IN_PLACE on stripped ELF must also repair section headers",
            ElfDtNeededPatcher.hasValidSectionHeaders(resInPlace.patchedBytes)
        )
    }

    @Test
    fun apkPatcherEndToEndInjectsGadgetConfig4KbAlignedAndPassesApkVerifier() {
        val workDir = File.createTempFile("apk_patcher_test_", "").apply {
            delete()
            mkdirs()
            deleteOnExit()
        }
        val inputApk = File(workDir, "sample_app.apk").apply { deleteOnExit() }
        val outputApk = File(workDir, "sample_app_patched.apk").apply { deleteOnExit() }
        val keystoreFile = File(workDir, "test_patcher.p12").apply { deleteOnExit() }
        val fakeGadget = File(workDir, "frida-gadget-arm64.so").apply {
            deleteOnExit()
            writeBytes(buildSyntheticElf64So(includePadding = true))
        }

        // Create synthetic input APK with an old signature + arm64 libil2cpp.so
        ZipOutputStream(FileOutputStream(inputApk)).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write(byteArrayOf(0x03, 0x00, 0x08, 0x00, 0x10, 0x00, 0x00, 0x00))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("classes.dex"))
            zos.write("dex\n035\u0000".toByteArray(Charsets.US_ASCII))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("resources.arsc"))
            zos.write(ByteArray(128) { 0x42 })
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("META-INF/CERT.RSA"))
            zos.write("OLD_SIGNATURE".toByteArray())
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("lib/arm64-v8a/libil2cpp.so"))
            zos.write(buildSyntheticElf64So(includePadding = true))
            zos.closeEntry()
        }

        // 1. Inspect APK
        val inspection = FridaApkPatcherEngine.inspectApk(inputApk)
        assertEquals(listOf("arm64-v8a"), inspection.abis)
        assertEquals("libil2cpp.so", inspection.recommendedTargetLib)
        assertFalse(inspection.alreadyHasFridaGadget)
        assertTrue(FridaApkPatcherEngine.matchesElfAbi(fakeGadget, "arm64-v8a"))

        // 2. Patch & Sign APK in SCRIPT mode with custom stealth gadget name
        val config = ApkPatchConfig(
            inputApk = inputApk,
            outputApk = outputApk,
            targetAbis = setOf("arm64-v8a"),
            targetSoName = "libil2cpp.so",
            gadgetLibName = "libaudio_core.so",
            mode = GadgetInteractionMode.SCRIPT,
            embeddedScriptContent = "console.log('ReShift Standalone Hook Active');",
            signingOptions = ApkSigningOptions(v1Enabled = true, v2Enabled = true, v3Enabled = true)
        )
        val outcome = FridaApkPatcherEngine.patchApk(
            config = config,
            gadgetFilesByAbi = mapOf("arm64-v8a" to fakeGadget),
            keystoreFile = keystoreFile
        )

        assertTrue(outputApk.exists() && outputApk.length() > 0L)
        assertEquals(listOf("arm64-v8a"), outcome.patchedAbis)
        assertEquals("libaudio_core.config.so", outcome.configEntryName)

        // 3. Verify patched APK contents
        ZipFile(outputApk).use { zip ->
            assertEquals("Old META-INF/CERT.RSA must be stripped", null, zip.getEntry("META-INF/CERT.RSA"))

            val patchedTargetEntry = zip.getEntry("lib/arm64-v8a/libil2cpp.so")!!
            assertEquals(ZipEntry.STORED, patchedTargetEntry.method)
            val patchedElfBytes = zip.getInputStream(patchedTargetEntry).use { it.readBytes() }
            assertTrue(
                "libil2cpp.so must have DT_NEEDED for libaudio_core.so",
                "libaudio_core.so" in ElfDtNeededPatcher.readNeededLibraries(patchedElfBytes)
            )

            val gadgetEntry = zip.getEntry("lib/arm64-v8a/libaudio_core.so")!!
            assertEquals(ZipEntry.STORED, gadgetEntry.method)

            val cfgEntry = zip.getEntry("lib/arm64-v8a/libaudio_core.config.so")!!
            val cfgText = zip.getInputStream(cfgEntry).use { it.readBytes().toString(Charsets.UTF_8) }
            assertTrue(cfgText.contains("\"type\": \"script\"") || cfgText.contains("\"type\":\"script\""))
            assertTrue(cfgText.contains("libfrida-script.so"))

            val scriptEntry = zip.getEntry("lib/arm64-v8a/libfrida-script.so")!!
            val scriptText = zip.getInputStream(scriptEntry).use { it.readBytes().toString(Charsets.UTF_8) }
            assertTrue(scriptText.contains("ReShift Standalone Hook Active"))
        }

        // 4. Verify cryptographic APK signature (v2 + v3) + APK Signing Block 42 + v1 rollback protection!
        val sigReport = outcome.signatureReport!!
        assertTrue("Post-sign report must be verified", sigReport.isVerified)
        assertTrue("v2 (0x7109871A) must be verified", sigReport.v2Verified)
        assertTrue("v3 must be verified", sigReport.v3Verified)
        // Verify v1 rollback protection header (`X-Android-APK-Signed: 2, 3`) is written in META-INF/*.SF
        ZipFile(outputApk).use { zip ->
            val sfEntry = zip.entries().asSequence().firstOrNull { it.name.startsWith("META-INF/") && it.name.endsWith(".SF") }
            assertTrue("v1 .SF file should be present when v1Enabled=true", sfEntry != null)
            val sfText = zip.getInputStream(sfEntry!!).use { it.readBytes().toString(Charsets.UTF_8) }
            assertTrue("v1 .SF must contain X-Android-APK-Signed rollback protection header", sfText.contains("X-Android-APK-Signed:"))
        }
        val blockInfo = sigReport.signingBlockInfo!!
        assertTrue("APK Signing Block must contain v2 block ID 0x7109871A", blockInfo.hasV2Block)
        assertTrue("APK Signing Block must contain v3 block ID 0xF05368C0", blockInfo.hasV3Block)
        assertTrue(blockInfo.blockOffset < blockInfo.centralDirOffset)
        assertTrue(blockInfo.centralDirOffset < blockInfo.eocdOffset)
        assertEquals(95, sigReport.certSha256Fingerprint?.length) // 32 bytes formatted XX:XX:...

        val verification = ApkVerifier.Builder(outputApk)
            .setMinCheckedPlatformVersion(24)
            .setMaxCheckedPlatformVersion(35)
            .build()
            .verify()
        assertTrue("Patched APK must pass ApkVerifier (errors=${verification.errors})", verification.isVerified)
        assertTrue("Patched APK must be v2-signed for Android 11+", verification.isVerifiedUsingV2Scheme)
    }

    @Test
    fun apkSignatureSchemeV2DetectsSingleByteTamperingAndSupportsV2Only() {
        val workDir = File.createTempFile("apk_v2_tamper_test_", "").apply {
            delete()
            mkdirs()
            deleteOnExit()
        }
        val inputApk = File(workDir, "raw.apk").apply { deleteOnExit() }
        val signedApk = File(workDir, "signed_v2_only.apk").apply { deleteOnExit() }
        val keystoreFile = File(workDir, "v2_only.p12").apply { deleteOnExit() }
        val fakeGadget = File(workDir, "gadget.so").apply {
            deleteOnExit()
            writeBytes(buildSyntheticElf64So(includePadding = true))
        }

        ZipOutputStream(FileOutputStream(inputApk)).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write(byteArrayOf(0x03, 0x00, 0x08, 0x00, 0x10, 0x00, 0x00, 0x00))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("classes.dex"))
            zos.write("dex\n035\u0000PAYLOAD_DATA_FOR_V2_CHUNK_DIGEST".toByteArray(Charsets.US_ASCII))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("lib/arm64-v8a/libil2cpp.so"))
            zos.write(buildSyntheticElf64So(includePadding = true))
            zos.closeEntry()
        }

        val outcome = FridaApkPatcherEngine.patchApk(
            config = ApkPatchConfig(
                inputApk = inputApk,
                outputApk = signedApk,
                targetAbis = setOf("arm64-v8a"),
                targetSoName = "libil2cpp.so",
                signingOptions = ApkSigningOptions(v1Enabled = false, v2Enabled = true, v3Enabled = false)
            ),
            gadgetFilesByAbi = mapOf("arm64-v8a" to fakeGadget),
            keystoreFile = keystoreFile
        )

        val report = outcome.signatureReport!!
        assertTrue(report.isVerified)
        assertFalse("v1 must be disabled in v2-only mode", report.v1Verified)
        assertTrue("v2 must be verified", report.v2Verified)
        assertFalse("v3 must be disabled in v2-only mode", report.v3Verified)
        assertTrue(report.signingBlockInfo!!.hasV2Block)
        assertFalse(report.signingBlockInfo!!.hasV3Block)

        // Tamper 1 single byte in Section 1 (ZIP entry payload before the APK Signing Block)
        val tamperedBytes = signedApk.readBytes()
        val tamperPos = (report.signingBlockInfo!!.blockOffset / 2).toInt().coerceAtLeast(40)
        tamperedBytes[tamperPos] = (tamperedBytes[tamperPos].toInt() xor 0xFF).toByte()
        val tamperedApk = File(workDir, "tampered_v2.apk").apply {
            deleteOnExit()
            writeBytes(tamperedBytes)
        }

        val tamperedReport = ApkSignerHelper.verifyApkSignature(tamperedApk, minCheckedSdk = 24, maxCheckedSdk = 35)
        assertFalse("1-byte modification must break APK Signature Scheme v2 verification", tamperedReport.isVerified)
        assertFalse("v2 must reject tampered APK", tamperedReport.v2Verified)
    }

    @Test
    fun pureJvmXzDecompressionRoundTripsElfWithoutShell() {
        val workDir = File.createTempFile("xz_roundtrip_test_", "").apply {
            delete()
            mkdirs()
            deleteOnExit()
        }
        val originalElf = buildSyntheticElf64So(includePadding = true)
        val xzFile = File(workDir, "frida-gadget.so.xz").apply { deleteOnExit() }
        val outFile = File(workDir, "frida-gadget.so").apply { deleteOnExit() }

        FileOutputStream(xzFile).use { fos ->
            XZOutputStream(fos, LZMA2Options(1)).use { xzos ->
                xzos.write(originalElf)
            }
        }
        assertTrue(xzFile.exists() && xzFile.length() > 0L)

        FridaApkPatcherEngine.decompressXzFile(xzFile, outFile)

        assertTrue(outFile.exists())
        assertArrayEquals("Decompressed bytes must match original ELF exactly", originalElf, outFile.readBytes())
        assertTrue("Decompressed ELF must match arm64-v8a", FridaApkPatcherEngine.matchesElfAbi(outFile, "arm64-v8a"))
    }

    @Test
    fun splitApkBundleExtractsPatchesAndCoSignsAllSplitsWithMatchingCert() {
        val workDir = File.createTempFile("split_bundle_test_", "").apply {
            delete()
            mkdirs()
            deleteOnExit()
        }
        val rawBaseApk = File(workDir, "src_base.apk").apply { deleteOnExit() }
        val rawArm64Split = File(workDir, "src_split_arm64.apk").apply { deleteOnExit() }
        val rawLangSplit = File(workDir, "src_split_de.apk").apply { deleteOnExit() }
        val inputBundle = File(workDir, "game.apks").apply { deleteOnExit() }

        // 1. Create base.apk (no native libs)
        ZipOutputStream(FileOutputStream(rawBaseApk)).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write(byteArrayOf(0x03, 0x00, 0x08, 0x00, 0x10, 0x00, 0x00, 0x00))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("classes.dex"))
            zos.write("dex\n035\u0000BASE_DEX_PAYLOAD".toByteArray(Charsets.US_ASCII))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("resources.arsc"))
            zos.write(ByteArray(256) { 0x42 })
            zos.closeEntry()
        }

        // 2. Create split_config.arm64_v8a.apk (contains libil2cpp.so)
        ZipOutputStream(FileOutputStream(rawArm64Split)).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write(byteArrayOf(0x03, 0x00, 0x08, 0x00, 0x10, 0x00, 0x00, 0x00))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("lib/arm64-v8a/libil2cpp.so"))
            zos.write(buildSyntheticElf64So(includePadding = false))
            zos.closeEntry()
        }

        // 3. Create split_config.de.apk (companion language split)
        ZipOutputStream(FileOutputStream(rawLangSplit)).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write(byteArrayOf(0x03, 0x00, 0x08, 0x00, 0x10, 0x00, 0x00, 0x00))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("resources.arsc"))
            zos.write(ByteArray(128) { 0x24 })
            zos.closeEntry()
        }

        // 4. Pack into .apks bundle
        ZipOutputStream(FileOutputStream(inputBundle)).use { zos ->
            for ((entryName, file) in listOf(
                "base.apk" to rawBaseApk,
                "split_config.arm64_v8a.apk" to rawArm64Split,
                "split_config.de.apk" to rawLangSplit
            )) {
                zos.putNextEntry(ZipEntry(entryName))
                zos.write(file.readBytes())
                zos.closeEntry()
            }
        }

        // 5. Extract & inspect bundle
        val extractDir = File(workDir, "extracted").apply { deleteOnExit() }
        val extracted = FridaApkPatcherEngine.extractBundleApks(inputBundle, extractDir)
        assertTrue("Must detect .apks as a split bundle", extracted.isBundleArchive)
        assertEquals("base.apk", extracted.baseApk.name)
        assertEquals(2, extracted.splitApks.size)

        val inspection = FridaApkPatcherEngine.inspectApkSet(extracted.baseApk, extracted.splitApks)
        assertTrue(inspection.isSplitBundle)
        assertEquals(listOf("arm64-v8a"), inspection.abis)
        assertEquals("libil2cpp.so", inspection.recommendedTargetLib)
        assertEquals("split_config.arm64_v8a.apk", inspection.nativeLibSourceApkByAbi["arm64-v8a"]?.name)

        // 6. Patch entire bundle (patches arm64 split + co-signs base.apk & split_config.de.apk)
        val fakeGadget = File(workDir, "gadget.so").apply {
            deleteOnExit()
            writeBytes(buildSyntheticElf64So(includePadding = true))
        }
        val keystoreFile = File(workDir, "bundle_test.p12").apply { deleteOnExit() }
        val outSplitDir = File(workDir, "out_splits").apply { deleteOnExit() }
        val outBundleArchive = File(workDir, "game_patched.apks").apply { deleteOnExit() }

        val outcome = FridaApkPatcherEngine.patchApkBundle(
            baseApk = extracted.baseApk,
            splitApks = extracted.splitApks,
            outputDir = outSplitDir,
            bundleOutputArchive = outBundleArchive,
            config = ApkPatchConfig(
                inputApk = extracted.baseApk,
                outputApk = outBundleArchive,
                targetAbis = setOf("arm64-v8a"),
                targetSoName = "libil2cpp.so"
            ),
            gadgetFilesByAbi = mapOf("arm64-v8a" to fakeGadget),
            keystoreFile = keystoreFile
        )

        assertTrue(outcome.isSplitBundle)
        assertEquals(3, outcome.installApkFiles.size)
        assertEquals(2, outcome.resignedSplitCount)
        assertEquals(listOf("arm64-v8a"), outcome.patchedAbis)
        assertTrue(outBundleArchive.exists() && outBundleArchive.length() > 0L)

        // 7. Verify ALL 3 APKs pass ApkVerifier AND share the EXACT same certificate SHA-256
        val fingerprints = HashSet<String>()
        for (apk in outcome.installApkFiles) {
            val report = ApkSignerHelper.verifyApkSignature(apk, minCheckedSdk = 24, maxCheckedSdk = 35)
            assertTrue("${apk.name} must verify cleanly (errors=${report.errors})", report.isVerified)
            assertTrue("${apk.name} must have v2 signature", report.v2Verified)
            assertNotNull("${apk.name} must have cert fingerprint", report.certSha256Fingerprint)
            fingerprints.add(report.certSha256Fingerprint!!)
        }
        assertEquals("All split APKs must be co-signed with the exact same certificate", 1, fingerprints.size)

        // 8. Verify patched arm64 split contains DT_NEEDED + gadget + config
        val patchedArm64 = outcome.installApkFiles.first { it.name == "split_config.arm64_v8a.apk" }
        ZipFile(patchedArm64).use { zip ->
            val patchedElf = zip.getInputStream(zip.getEntry("lib/arm64-v8a/libil2cpp.so")).use { it.readBytes() }
            val needed = ElfDtNeededPatcher.readNeededLibraries(patchedElf)
            assertTrue("DT_NEEDED must contain libfrida-gadget.so", "libfrida-gadget.so" in needed)
            assertNotNull(zip.getEntry("lib/arm64-v8a/libfrida-gadget.so"))
            assertNotNull(zip.getEntry("lib/arm64-v8a/libfrida-gadget.config.so"))
        }

        // 9. Verify shareable .apks bundle contains all 3 signed APKs
        ZipFile(outBundleArchive).use { zip ->
            val names = zip.entries().toList().map { it.name }.toSet()
            assertEquals(setOf("base.apk", "split_config.arm64_v8a.apk", "split_config.de.apk"), names)
        }
    }

    @Test
    fun axmlManifestPatcherAddsInternetDebuggableAndExtractNativeLibs() {
        val rawAxml = buildSyntheticBinaryManifestXml(minSdk = 26, extractNativeLibs = false)

        val before = AxmlManifestPatcher.inspectManifest(rawAxml)
        assertNotNull("Must parse synthetic binary AXML", before)
        assertFalse(before!!.hasInternetPermission)
        assertEquals(null, before.isDebuggable)
        assertEquals(false, before.extractNativeLibs)
        assertEquals(26, before.minSdkVersion)

        val patched = AxmlManifestPatcher.patchManifest(
            rawAxml,
            ManifestPatchOptions(
                ensureInternetPermission = true,
                forceDebuggable = true,
                forceExtractNativeLibs = true
            )
        )
        assertTrue(patched.wasModified)
        assertTrue(patched.addedInternetPermission)
        assertTrue(patched.setDebuggable)
        assertTrue(patched.setExtractNativeLibs)

        val after = AxmlManifestPatcher.inspectManifest(patched.patchedBytes)
        assertNotNull("Patched AXML must re-parse cleanly", after)
        assertTrue("INTERNET permission must be injected", after!!.hasInternetPermission)
        assertEquals(true, after.isDebuggable)
        assertEquals(true, after.extractNativeLibs)
        assertEquals("Existing minSdkVersion must survive string pool index shift", 26, after.minSdkVersion)
    }

    @Test
    fun elfSonamePatcherUpdatesSonameInPlaceO1Ram() {
        val workDir = File.createTempFile("elf_soname_test_", "").apply {
            delete()
            mkdirs()
            deleteOnExit()
        }
        val inElf = File(workDir, "frida-gadget.so").apply {
            deleteOnExit()
            writeBytes(buildSyntheticElf64WithSoname("frida-gadget.so"))
        }
        val outElf = File(workDir, "libvkhelper.so").apply { deleteOnExit() }

        assertEquals("frida-gadget.so", ElfDtNeededPatcher.readSoname(inElf))
        val updated = ElfDtNeededPatcher.patchSonameFileInPlace(inElf, outElf, "libvkhelper.so")
        assertTrue("In-place DT_SONAME patch must succeed when new name fits", updated)
        assertEquals("libvkhelper.so", ElfDtNeededPatcher.readSoname(outElf))
        assertEquals(listOf("libc.so"), ElfDtNeededPatcher.readNeededLibraries(outElf.readBytes()))
    }

    @Test
    fun extendedGadgetConfigAndMultiScriptBundler() {
        val dummyFile = File("dummy.apk")

        val connectJson = FridaApkPatcherEngine.buildGadgetConfigJson(
            ApkPatchConfig(
                inputApk = dummyFile,
                outputApk = dummyFile,
                targetAbis = setOf("arm64-v8a"),
                targetSoName = "libil2cpp.so",
                mode = GadgetInteractionMode.CONNECT,
                listenAddress = "192.168.1.42",
                listenPort = 27050,
                runtime = GadgetRuntime.QJS
            )
        )
        assertTrue(connectJson.contains("\"type\": \"connect\""))
        assertTrue(connectJson.contains("\"address\": \"192.168.1.42\""))
        assertTrue(connectJson.contains("\"port\": 27050"))
        assertTrue(connectJson.contains("\"runtime\": \"qjs\""))

        val dirJson = FridaApkPatcherEngine.buildGadgetConfigJson(
            ApkPatchConfig(
                inputApk = dummyFile,
                outputApk = dummyFile,
                targetAbis = setOf("arm64-v8a"),
                targetSoName = "libil2cpp.so",
                mode = GadgetInteractionMode.SCRIPT_DIRECTORY,
                scriptDirectoryPath = "/data/local/tmp/my_hooks",
                runtime = GadgetRuntime.V8
            )
        )
        assertTrue(dirJson.contains("\"type\": \"script-directory\""))
        assertTrue(dirJson.contains("/data/local/tmp/my_hooks"))
        assertTrue(dirJson.contains("\"runtime\": \"v8\""))

        val bundled = FridaApkPatcherEngine.bundleScripts(
            listOf("scriptA.js" to "console.log('A');", "scriptB.js" to "console.log('B');")
        )
        assertTrue(bundled.contains("scriptA.js"))
        assertTrue(bundled.contains("scriptB.js"))
        assertTrue(bundled.contains("try {"))
    }

    @Test
    fun githubAssetMatcherResolvesStealthBuildsAndGzipRoundTrips() {
        val releaseJson = com.google.gson.JsonParser.parseString(
            """
            {
              "tag_name": "16.5.9",
              "assets": [
                {"name": "florida-server-16.5.9-android-arm64.gz", "browser_download_url": "https://example.com/server-arm64.gz"},
                {"name": "florida-gadget-16.5.9-android-arm64.so.gz", "browser_download_url": "https://example.com/gadget-arm64.so.gz"},
                {"name": "florida-gadget-16.5.9-android-arm.so.gz", "browser_download_url": "https://example.com/gadget-arm.so.gz"},
                {"name": "florida-gadget-16.5.9-android-x86_64.so.xz", "browser_download_url": "https://example.com/gadget-x86_64.so.xz"},
                {"name": "florida-gadget-16.5.9-android-x86.so.xz", "browser_download_url": "https://example.com/gadget-x86.so.xz"}
              ]
            }
            """.trimIndent()
        ).asJsonObject

        assertEquals(
            "florida-gadget-16.5.9-android-arm64.so.gz",
            FridaApkPatcherEngine.findMatchingGadgetAsset(releaseJson, "arm64-v8a")?.first
        )
        assertEquals(
            "florida-gadget-16.5.9-android-arm.so.gz",
            FridaApkPatcherEngine.findMatchingGadgetAsset(releaseJson, "armeabi-v7a")?.first
        )
        assertEquals(
            "florida-gadget-16.5.9-android-x86_64.so.xz",
            FridaApkPatcherEngine.findMatchingGadgetAsset(releaseJson, "x86_64")?.first
        )
        assertEquals(
            "florida-gadget-16.5.9-android-x86.so.xz",
            FridaApkPatcherEngine.findMatchingGadgetAsset(releaseJson, "x86")?.first
        )

        // Verify empty CI releases (Florida / StrongR) and drafts are skipped automatically
        val releasesList = listOf(
            com.google.gson.JsonParser.parseString(
                """{"tag_name":"17.32.3","draft":false,"assets":[]}"""
            ).asJsonObject,
            com.google.gson.JsonParser.parseString(
                """{"tag_name":"17.32.2","draft":true,"assets":[{"name":"hluda-gadget-17.32.2-android-arm64.so.gz","browser_download_url":"https://example.com/draft.so.gz"}]}"""
            ).asJsonObject,
            com.google.gson.JsonParser.parseString(
                """{"tag_name":"16.5.6","draft":false,"assets":[
                    {"name":"hluda-gadget-16.5.6-linux-arm64.so.gz","browser_download_url":"https://example.com/linux.so.gz"},
                    {"name":"hluda-gadget-16.5.6-android-arm64.so.gz","browser_download_url":"https://example.com/android-arm64.so.gz"}
                ]}"""
            ).asJsonObject
        )
        val skipped = FridaApkPatcherEngine.findFirstMatchingReleaseAsset(releasesList, "arm64-v8a")
        assertNotNull(skipped)
        assertEquals("16.5.6", skipped!!.second.tag)
        assertEquals("hluda-gadget-16.5.6-android-arm64.so.gz", skipped.second.fileName)

        // Verify direct fallback URLs for stealth presets
        val floridaFallback = GadgetSourcePreset.FLORIDA.buildDirectFallbackAsset("arm64-v8a")
        assertNotNull(floridaFallback)
        assertEquals("17.9.1", floridaFallback!!.first)
        assertEquals("florida-gadget-17.9.1-android-arm64.so.gz", floridaFallback.second)
        assertTrue(floridaFallback.third.startsWith("https://github.com/Ylarod/Florida/releases/download/17.9.1/"))

        val strongrFallback = GadgetSourcePreset.STRONGR.buildDirectFallbackAsset("armeabi-v7a")
        assertNotNull(strongrFallback)
        assertEquals("16.5.6", strongrFallback!!.first)
        assertEquals("hluda-gadget-16.5.6-android-arm.so.gz", strongrFallback.second)

        val undetectedFallback = GadgetSourcePreset.UNDETECTED.buildDirectFallbackAsset("arm64-v8a")
        assertNotNull(undetectedFallback)
        assertEquals("undetected-frida-gadget-17.32.3-android-arm64.so.xz", undetectedFallback!!.second)
        assertTrue(undetectedFallback.third.contains("zer0def/undetected-frida"))

        // Verify GZIP decompression round-trip
        val workDir = File.createTempFile("gzip_roundtrip_test_", "").apply {
            delete()
            mkdirs()
            deleteOnExit()
        }
        val origElf = buildSyntheticElf64So(includePadding = true)
        val gzFile = File(workDir, "florida-gadget.so.gz").apply { deleteOnExit() }
        val outFile = File(workDir, "florida-gadget.so").apply { deleteOnExit() }
        java.util.zip.GZIPOutputStream(FileOutputStream(gzFile)).use { it.write(origElf) }
        FridaApkPatcherEngine.decompressGzipFile(gzFile, outFile)
        assertArrayEquals(origElf, outFile.readBytes())

        // Verify stealth pair generator produces distinct, <= 15-byte DT_SONAME-safe names
        val existing = listOf("libil2cpp.so", "libunity.so", "libvkhelper.so")
        val pair = FridaApkPatcherEngine.generateStealthLibPair(existing)
        assertTrue(pair.gadgetLibName.startsWith("lib") && pair.gadgetLibName.endsWith(".so"))
        assertTrue(pair.scriptLibName.startsWith("lib") && pair.scriptLibName.endsWith(".so"))
        assertTrue("Gadget name must fit in-place inside frida-gadget.so (15 bytes)", pair.gadgetLibName.length <= 15)
        assertFalse(pair.gadgetLibName in existing)
        assertFalse(pair.scriptLibName in existing)
        assertFalse(pair.gadgetLibName == pair.scriptLibName)
    }

    @Test
    fun elfDtNeededPrependPlacesGadgetFirstInBothStrategies() {
        val paddedElf = buildSyntheticElf64So(includePadding = true)
        val inPlaceRes = ElfDtNeededPatcher.injectNeededLibrary(paddedElf, "libfrida-gadget.so", prepend = true)
        assertEquals(ElfDtNeededPatcher.PatchStrategy.IN_PLACE, inPlaceRes.strategy)
        val inPlaceNeeded = ElfDtNeededPatcher.readNeededLibraries(inPlaceRes.patchedBytes)
        assertEquals("Prepend IN_PLACE must place gadget at index 0", "libfrida-gadget.so", inPlaceNeeded.first())
        assertTrue("libc.so" in inPlaceNeeded && "liblog.so" in inPlaceNeeded)

        val tightElf = buildSyntheticElf64So(includePadding = false)
        val appendRes = ElfDtNeededPatcher.injectNeededLibrary(tightElf, "libfrida-gadget.so", prepend = true)
        assertEquals(ElfDtNeededPatcher.PatchStrategy.SEGMENT_APPEND, appendRes.strategy)
        val appendNeeded = ElfDtNeededPatcher.readNeededLibraries(appendRes.patchedBytes)
        assertEquals("Prepend SEGMENT_APPEND must place gadget at index 0", "libfrida-gadget.so", appendNeeded.first())
        assertTrue("libc.so" in appendNeeded && "liblog.so" in appendNeeded)
    }

    @Test
    fun customKeystoreImportValidatesAndSignsApk() {
        val workDir = File.createTempFile("custom_ks_test_", "").apply {
            delete()
            mkdirs()
            deleteOnExit()
        }
        val defaultKs = File(workDir, "default_src.p12").apply { deleteOnExit() }
        val customKsFile = File(workDir, "my_dev_release.p12").apply { deleteOnExit() }

        // Create a real custom PKCS12 keystore with custom password & alias
        val mat = ApkSignerHelper.getOrCreateSigningMaterial(defaultKs)
        val customPass = "SuperSecretDevPass123!"
        val customAlias = "my_dev_key"
        val ks = java.security.KeyStore.getInstance("PKCS12")
        ks.load(null, customPass.toCharArray())
        ks.setKeyEntry(customAlias, mat.privateKey, customPass.toCharArray(), arrayOf(mat.certificate))
        FileOutputStream(customKsFile).use { ks.store(it, customPass.toCharArray()) }

        val cfg = CustomKeystoreConfig(
            keystoreFile = customKsFile,
            storePassword = customPass,
            keyAlias = "", // Test auto-alias discovery
            keyPassword = ""
        )
        val validation = ApkSignerHelper.validateCustomKeystore(cfg)
        assertTrue("Custom keystore must validate: ${validation.exceptionOrNull()}", validation.isSuccess)
        assertTrue(validation.getOrThrow().contains(customAlias))

        // Sign synthetic APK using custom keystore
        val inputApk = File(workDir, "in.apk").apply { deleteOnExit() }
        val outputApk = File(workDir, "out_custom_signed.apk").apply { deleteOnExit() }
        val fakeGadget = File(workDir, "gadget.so").apply {
            deleteOnExit()
            writeBytes(buildSyntheticElf64So(includePadding = true))
        }
        ZipOutputStream(FileOutputStream(inputApk)).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write(buildSyntheticBinaryManifestXml(minSdk = 24, extractNativeLibs = false))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("lib/arm64-v8a/libil2cpp.so"))
            zos.write(buildSyntheticElf64So(includePadding = true))
            zos.closeEntry()
        }

        val outcome = FridaApkPatcherEngine.patchApk(
            config = ApkPatchConfig(
                inputApk = inputApk,
                outputApk = outputApk,
                targetAbis = setOf("arm64-v8a"),
                targetSoName = "libil2cpp.so",
                signingOptions = ApkSigningOptions(customKeystore = cfg)
            ),
            gadgetFilesByAbi = mapOf("arm64-v8a" to fakeGadget),
            keystoreFile = defaultKs
        )
        assertTrue(outcome.signatureReport!!.isVerified)
        assertTrue(outcome.signatureReport!!.v2Verified)
    }

    @Test
    fun pureDexApkPatchesWithGadgetInitProviderAndValidDexChecksums() {
        val workDir = File.createTempFile("pure_dex_patch_test_", "").apply {
            delete()
            mkdirs()
            deleteOnExit()
        }
        val pureJavaApk = File(workDir, "pure_java.apk").apply { deleteOnExit() }
        val patchedApk = File(workDir, "pure_java_patched.apk").apply { deleteOnExit() }
        val keystoreFile = File(workDir, "dex_test.p12").apply { deleteOnExit() }
        val fakeGadget = File(workDir, "gadget.so").apply {
            deleteOnExit()
            writeBytes(buildSyntheticElf64So(includePadding = true))
        }

        // Pure Java/Kotlin APK: NO lib/ folder at all!
        ZipOutputStream(FileOutputStream(pureJavaApk)).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write(buildSyntheticBinaryManifestXml(minSdk = 26, extractNativeLibs = false))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("classes.dex"))
            zos.write("dex\n035\u0000SYNTHETIC_APP_DEX".toByteArray(Charsets.US_ASCII))
            zos.closeEntry()
        }

        val inspection = FridaApkPatcherEngine.inspectApk(pureJavaApk)
        assertTrue("Pure DEX APK has no native ABIs", inspection.abis.isEmpty())

        val outcome = FridaApkPatcherEngine.patchApk(
            config = ApkPatchConfig(
                inputApk = pureJavaApk,
                outputApk = patchedApk,
                targetAbis = setOf("arm64-v8a"),
                targetSoName = "",
                gadgetLibName = "libfrida-gadget.so",
                injectionMethod = GadgetInjectionMethod.DEX_CONTENT_PROVIDER,
                packageNameForProvider = "com.example.pureapp"
            ),
            gadgetFilesByAbi = mapOf("arm64-v8a" to fakeGadget),
            keystoreFile = keystoreFile
        )

        assertEquals(GadgetInjectionMethod.DEX_CONTENT_PROVIDER, outcome.injectionMethod)
        assertEquals("classes2.dex", outcome.injectedDexEntryName)
        assertTrue("Manifest must be patched with GadgetInitProvider", outcome.manifestPatched)
        assertTrue(outcome.signatureReport!!.isVerified)
        assertTrue(outcome.signatureReport!!.v2Verified)

        // Verify classes2.dex binary header, SHA-1, Adler32, and embedded gadget
        ZipFile(patchedApk).use { zip ->
            val dexEntry = zip.getEntry("classes2.dex")
            assertNotNull("classes2.dex must be present", dexEntry)
            val dex = zip.getInputStream(dexEntry).use { it.readBytes() }
            assertEquals("dex\n035\u0000", String(dex, 0, 8, Charsets.US_ASCII))

            val bb = ByteBuffer.wrap(dex).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(dex.size, bb.getInt(32)) // file_size
            assertEquals(0x70, bb.getInt(36))     // header_size
            assertEquals(0x12345678, bb.getInt(40)) // endian_tag

            // Verify SHA-1 @ 12..32
            val expectedSha1 = java.security.MessageDigest.getInstance("SHA-1").apply {
                update(dex, 32, dex.size - 32)
            }.digest()
            assertArrayEquals("DEX SHA-1 must match", expectedSha1, dex.copyOfRange(12, 32))

            // Verify Adler32 @ 8..12
            val expectedAdler = java.util.zip.Adler32().apply {
                update(dex, 12, dex.size - 12)
            }.value.toInt()
            assertEquals("DEX Adler32 must match", expectedAdler, bb.getInt(8))

            val dexText = String(dex, Charsets.ISO_8859_1)
            assertTrue(dexText.contains("Lox/reshift/gadget/GadgetInitProvider;"))
            assertTrue(dexText.contains("frida-gadget"))

            // Verify gadget + config were embedded for arm64-v8a
            assertNotNull(zip.getEntry("lib/arm64-v8a/libfrida-gadget.so"))
            assertNotNull(zip.getEntry("lib/arm64-v8a/libfrida-gadget.config.so"))

            // Verify patched AndroidManifest.xml re-parses cleanly
            val patchedManifest = zip.getInputStream(zip.getEntry("AndroidManifest.xml")).use { it.readBytes() }
            assertNotNull(AxmlManifestPatcher.inspectManifest(patchedManifest))
        }
    }

    @Test
    fun xapkBundleExtractsPatchesAndRepackagesWithManifestAndObb() {
        val workDir = File.createTempFile("xapk_obb_test_", "").apply {
            delete()
            mkdirs()
            deleteOnExit()
        }
        val baseApk = File(workDir, "raw_base.apk").apply { deleteOnExit() }
        ZipOutputStream(FileOutputStream(baseApk)).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write(buildSyntheticBinaryManifestXml(minSdk = 24, extractNativeLibs = false))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("classes.dex"))
            zos.write("dex\n035\u0000BASE".toByteArray(Charsets.US_ASCII))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("lib/arm64-v8a/libil2cpp.so"))
            zos.write(buildSyntheticElf64So(includePadding = true))
            zos.closeEntry()
        }

        val xapkManifestJson = """
            {
              "xapk_version": 2,
              "package_name": "com.naturalmotion.customstreetracer2",
              "name": "CSR Racing 2",
              "version_code": "6925202",
              "version_name": "5.3.0",
              "split_apks": [
                {"file": "com.naturalmotion.customstreetracer2.apk", "id": "base"}
              ]
            }
        """.trimIndent()

        val xapkFile = File(workDir, "csr2.xapk").apply { deleteOnExit() }
        val obbPayload = ByteArray(1024) { 0x5A }
        ZipOutputStream(FileOutputStream(xapkFile)).use { zos ->
            zos.putNextEntry(ZipEntry("manifest.json"))
            zos.write(xapkManifestJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("com.naturalmotion.customstreetracer2.apk"))
            zos.write(baseApk.readBytes())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("Android/obb/com.naturalmotion.customstreetracer2/main.6925202.com.naturalmotion.customstreetracer2.obb"))
            zos.write(obbPayload)
            zos.closeEntry()
        }

        val extractDir = File(workDir, "extracted").apply { deleteOnExit() }
        val extracted = FridaApkPatcherEngine.extractBundleApks(xapkFile, extractDir)

        assertTrue(extracted.isBundleArchive)
        assertTrue(extracted.isXapk)
        assertEquals("com.naturalmotion.customstreetracer2", extracted.xapkManifest?.packageName)
        assertEquals("CSR Racing 2", extracted.xapkManifest?.appName)
        assertEquals("6925202", extracted.xapkManifest?.versionCode)
        assertEquals("com.naturalmotion.customstreetracer2.apk", extracted.baseApk.name)
        assertEquals(1, extracted.obbFiles.size)
        assertArrayEquals(obbPayload, extracted.obbFiles.first().readBytes())

        // Patch & repackage back into a full patched .xapk
        val fakeGadget = File(workDir, "gadget.so").apply {
            deleteOnExit()
            writeBytes(buildSyntheticElf64So(includePadding = true))
        }
        val keystoreFile = File(workDir, "xapk_test.p12").apply { deleteOnExit() }
        val outSplitsDir = File(workDir, "out_xapk_splits").apply { deleteOnExit() }
        val outXapk = File(workDir, "csr2_frida_patched.xapk").apply { deleteOnExit() }

        val outcome = FridaApkPatcherEngine.patchApkBundle(
            baseApk = extracted.baseApk,
            splitApks = extracted.splitApks,
            outputDir = outSplitsDir,
            bundleOutputArchive = outXapk,
            config = ApkPatchConfig(
                inputApk = extracted.baseApk,
                outputApk = outXapk,
                targetAbis = setOf("arm64-v8a"),
                targetSoName = "libil2cpp.so"
            ),
            gadgetFilesByAbi = mapOf("arm64-v8a" to fakeGadget),
            keystoreFile = keystoreFile,
            obbFiles = extracted.obbFiles,
            packageName = extracted.xapkManifest?.packageName,
            appLabel = extracted.xapkManifest?.appName,
            xapkManifest = extracted.xapkManifest,
            outputAsXapk = true
        )

        assertTrue(outcome.isXapkBundle)
        assertEquals(1, outcome.packagedObbCount)
        assertEquals(1, outcome.installApkFiles.size)
        assertTrue(outcome.signatureReport!!.isVerified)
        assertTrue(outXapk.exists() && outXapk.length() > 0L)

        ZipFile(outXapk).use { zip ->
            assertNotNull("Patched .xapk must include manifest.json", zip.getEntry("manifest.json"))
            assertNotNull("Patched .xapk must include signed APK", zip.getEntry("com.naturalmotion.customstreetracer2.apk"))
            val obbEntry = zip.getEntry("Android/obb/com.naturalmotion.customstreetracer2/main.6925202.com.naturalmotion.customstreetracer2.obb")
            assertNotNull("Patched .xapk must preserve OBB expansion", obbEntry)
            assertArrayEquals(obbPayload, zip.getInputStream(obbEntry).use { it.readBytes() })
        }
    }

    private fun buildSyntheticElf64WithSoname(soname: String): ByteArray {
        val dynstrContent = "\u0000libc.so\u0000$soname\u0000".toByteArray(Charsets.US_ASCII)
        val sonameOff = 1 + "libc.so".length + 1
        val dynstrOff = 0x200
        val dynOff = 0x300
        val dynSize = 6 * 16
        val totalSize = dynOff + dynSize + 0x100

        val buf = ByteArray(totalSize)
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        buf[0] = 0x7F; buf[1] = 'E'.code.toByte(); buf[2] = 'L'.code.toByte(); buf[3] = 'F'.code.toByte()
        buf[4] = 2; buf[5] = 1; buf[6] = 1
        bb.putShort(16, 3); bb.putShort(18, 183)
        bb.putLong(32, 0x40L); bb.putShort(54, 56); bb.putShort(56, 2)
        writePhdr64(bb, 0x40, type = 1, flags = 5, offset = 0L, vaddr = 0L, filesz = totalSize.toLong(), memsz = totalSize.toLong())
        writePhdr64(bb, 0x40 + 56, type = 2, flags = 6, offset = dynOff.toLong(), vaddr = dynOff.toLong(), filesz = dynSize.toLong(), memsz = dynSize.toLong())

        System.arraycopy(dynstrContent, 0, buf, dynstrOff, dynstrContent.size)
        var p = dynOff
        bb.putLong(p, 1L); bb.putLong(p + 8, 1L); p += 16 // DT_NEEDED libc.so
        bb.putLong(p, 14L); bb.putLong(p + 8, sonameOff.toLong()); p += 16 // DT_SONAME
        bb.putLong(p, 5L); bb.putLong(p + 8, dynstrOff.toLong()); p += 16 // DT_STRTAB
        bb.putLong(p, 10L); bb.putLong(p + 8, dynstrContent.size.toLong()); p += 16 // DT_STRSZ
        bb.putLong(p, 0L); bb.putLong(p + 8, 0L) // DT_NULL
        return buf
    }

    private fun buildSyntheticBinaryManifestXml(minSdk: Int, extractNativeLibs: Boolean): ByteArray {
        // String pool indices:
        // 0: "minSdkVersion" (resId 0x0101020C)
        // 1: "extractNativeLibs" (resId 0x010104EA)
        // 2: "android"
        // 3: "http://schemas.android.com/apk/res/android"
        // 4: "manifest"
        // 5: "uses-sdk"
        // 6: "application"
        val strings = listOf(
            "minSdkVersion",
            "extractNativeLibs",
            "android",
            "http://schemas.android.com/apk/res/android",
            "manifest",
            "uses-sdk",
            "application"
        )
        val resIds = listOf(0x0101020C, 0x010104EA)

        val strData = java.io.ByteArrayOutputStream()
        val strOffsets = IntArray(strings.size)
        for (i in strings.indices) {
            strOffsets[i] = strData.size()
            val utf8 = strings[i].toByteArray(Charsets.UTF_8)
            strData.write(strings[i].length)
            strData.write(utf8.size)
            strData.write(utf8)
            strData.write(0)
        }
        while (strData.size() % 4 != 0) strData.write(0)
        val strBytes = strData.toByteArray()

        val body = java.io.ByteArrayOutputStream()

        // 1. String pool chunk (UTF-8 flag = 0x100)
        val spHeader = 28
        val spStringsStart = spHeader + strings.size * 4
        val spSize = spStringsStart + strBytes.size
        ByteBuffer.allocate(spSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0001); putShort(spHeader.toShort()); putInt(spSize)
            putInt(strings.size); putInt(0); putInt(0x0100); putInt(spStringsStart); putInt(0)
            for (o in strOffsets) putInt(o)
            put(strBytes)
            body.write(array())
        }

        // 2. Resource map chunk
        val rmSize = 8 + resIds.size * 4
        ByteBuffer.allocate(rmSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0180); putShort(8); putInt(rmSize)
            for (id in resIds) putInt(id)
            body.write(array())
        }

        // 3. StartNamespace (android -> http://schemas.android.com/apk/res/android)
        ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0100); putShort(16); putInt(24); putInt(1); putInt(-1); putInt(2); putInt(3)
            body.write(array())
        }

        fun writeStartEl(nameIdx: Int, attrs: List<IntArray>) {
            val sz = 16 + 20 + attrs.size * 20
            ByteBuffer.allocate(sz).order(ByteOrder.LITTLE_ENDIAN).apply {
                putShort(0x0102); putShort(16); putInt(sz); putInt(1); putInt(-1)
                putInt(-1); putInt(nameIdx); putShort(20); putShort(20)
                putShort(attrs.size.toShort()); putShort(0); putShort(0); putShort(0)
                for (a in attrs) {
                    putInt(a[0]); putInt(a[1]); putInt(a[2])
                    putShort(8); put(0); put(a[3].toByte()); putInt(a[4])
                }
                body.write(array())
            }
        }
        fun writeEndEl(nameIdx: Int) {
            ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).apply {
                putShort(0x0103); putShort(16); putInt(24); putInt(1); putInt(-1); putInt(-1); putInt(nameIdx)
                body.write(array())
            }
        }

        // <manifest>
        writeStartEl(4, emptyList())
        // <uses-sdk android:minSdkVersion="26" />
        writeStartEl(5, listOf(intArrayOf(3, 0, -1, 0x10, minSdk)))
        writeEndEl(5)
        // <application android:extractNativeLibs="false" />
        writeStartEl(6, listOf(intArrayOf(3, 1, -1, 0x12, if (extractNativeLibs) -1 else 0)))
        writeEndEl(6)
        // </manifest>
        writeEndEl(4)

        // EndNamespace
        ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0101); putShort(16); putInt(24); putInt(1); putInt(-1); putInt(2); putInt(3)
            body.write(array())
        }

        val bodyBytes = body.toByteArray()
        val total = 8 + bodyBytes.size
        return ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0003); putShort(8); putInt(total); put(bodyBytes)
        }.array()
    }
}
