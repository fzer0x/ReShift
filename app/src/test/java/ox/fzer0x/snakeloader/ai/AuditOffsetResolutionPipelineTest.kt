package ox.fzer0x.snakeloader.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ox.fzer0x.snakeloader.decompiler.ElfBinaryAnalyzer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AuditOffsetResolutionPipelineTest {

    /**
     * Synthesizes a minimal valid ELF64 ARM64 binary with a non-zero PT_LOAD R-X vaddr delta (+0x4000),
     * matching Android 16KB-page-aligned `libUE4.so` (e.g. com.Grand.Napal).
     *
     * Layout:
     * - PT_LOAD #0 (R--): file 0x0000..0x2000 -> vaddr 0x0000..0x2000 (delta 0x0)
     *     - UTF-8 string "ReceiveDrawHUD" at vaddr 0x1234
     *     - UTF-16LE string "DrawHUD" at vaddr 0x1400
     * - PT_LOAD #1 (R-X): file 0x2000..0x4000 -> vaddr 0x6000..0x8000 (delta +0x4000!)
     *     - Func A at vaddr 0x6100 (file 0x2100):
     *         STP x29, x30, [sp, #-0x20]!
     *         ADRP x0, page(0x1000)       // pc=0x6104 -> page delta = 0x1000 - 0x6000 = -5 pages
     *         ADD x0, x0, #0x234          // points to "ReceiveDrawHUD" @ 0x1234
     *         BL 0x6200                   // calls Func B @ 0x6200
     *         RET
     *     - Func B at vaddr 0x6200 (file 0x2200):
     *         SUB sp, sp, #0x40
     *         ADRP x1, page(0x1000)       // pc=0x6204 -> page delta = -5 pages
     *         ADD x1, x1, #0x400          // points to UTF-16LE "DrawHUD" @ 0x1400
     *         RET
     */
    private fun createSyntheticElf64(): File {
        val file = File.createTempFile("synthetic_libUE4_", ".so")
        file.deleteOnExit()
        val buf = ByteArray(0x4000)
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)

        // ELF64 header
        buf[0] = 0x7F; buf[1] = 'E'.code.toByte(); buf[2] = 'L'.code.toByte(); buf[3] = 'F'.code.toByte()
        buf[4] = 2 // ELFCLASS64
        buf[5] = 1 // ELFDATA2LSB
        bb.putLong(32, 0x40L)  // e_phoff
        bb.putShort(54, 56)    // e_phentsize
        bb.putShort(56, 2)     // e_phnum

        // PT_LOAD #0: R-- file 0x0..0x2000, vaddr 0x0..0x2000
        writePhdr64(bb, 0x40, flags = 4, offset = 0x0L, vaddr = 0x0L, filesz = 0x2000L, memsz = 0x2000L)
        // PT_LOAD #1: R-X file 0x2000..0x4000, vaddr 0x6000..0x8000 (delta = +0x4000)
        writePhdr64(bb, 0x40 + 56, flags = 5, offset = 0x2000L, vaddr = 0x6000L, filesz = 0x2000L, memsz = 0x2000L)

        // Strings in R-- segment
        val utf8 = "ReceiveDrawHUD\u0000".toByteArray(Charsets.UTF_8)
        System.arraycopy(utf8, 0, buf, 0x1234, utf8.size)

        val utf16 = "DrawHUD\u0000".toByteArray(Charsets.UTF_16LE)
        System.arraycopy(utf16, 0, buf, 0x1400, utf16.size)

        // Func A at file 0x2100 (vaddr 0x6100)
        bb.putInt(0x2100, 0xA9BE7BFD.toInt()) // STP x29, x30, [sp, #-0x20]!
        bb.putInt(0x2104, encodeAdrp(rd = 0, pc = 0x6104L, targetPage = 0x1000L))
        bb.putInt(0x2108, encodeAddImm12(rd = 0, rn = 0, imm12 = 0x234))
        bb.putInt(0x210C, encodeBl(pc = 0x610CL, target = 0x6200L))
        bb.putInt(0x2110, 0xD65F03C0.toInt()) // RET

        // Func B at file 0x2200 (vaddr 0x6200)
        bb.putInt(0x2200, 0xD10103FF.toInt()) // SUB sp, sp, #0x40
        bb.putInt(0x2204, encodeAdrp(rd = 1, pc = 0x6204L, targetPage = 0x1000L))
        bb.putInt(0x2208, encodeAddImm12(rd = 1, rn = 1, imm12 = 0x400))
        bb.putInt(0x220C, 0xD65F03C0.toInt()) // RET

        file.writeBytes(buf)
        return file
    }

    private fun writePhdr64(
        bb: ByteBuffer,
        off: Int,
        flags: Int,
        offset: Long,
        vaddr: Long,
        filesz: Long,
        memsz: Long
    ) {
        bb.putInt(off, 1) // PT_LOAD
        bb.putInt(off + 4, flags)
        bb.putLong(off + 8, offset)
        bb.putLong(off + 16, vaddr)
        bb.putLong(off + 24, vaddr)
        bb.putLong(off + 32, filesz)
        bb.putLong(off + 40, memsz)
        bb.putLong(off + 48, 0x1000L)
    }

    private fun encodeAdrp(rd: Int, pc: Long, targetPage: Long): Int {
        val pageDelta = ((targetPage - (pc and -4096L)) shr 12).toInt()
        val immlo = pageDelta and 0x3
        val immhi = (pageDelta ushr 2) and 0x7FFFF
        return (0x90000000.toInt()) or (immlo shl 29) or (immhi shl 5) or (rd and 0x1F)
    }

    private fun encodeAddImm12(rd: Int, rn: Int, imm12: Int): Int {
        return (0x91000000.toInt()) or ((imm12 and 0xFFF) shl 10) or ((rn and 0x1F) shl 5) or (rd and 0x1F)
    }

    private fun encodeBl(pc: Long, target: Long): Int {
        val imm26 = (((target - pc) shr 2).toInt()) and 0x03FFFFFF
        return (0x94000000.toInt()) or imm26
    }

    @Test
    fun elfSegmentMapAndArm64XrefsHandleNonZeroVaddrDelta() {
        val elf = createSyntheticElf64()
        val segMap = ElfBinaryAnalyzer.parseSegmentMap(elf)

        assertTrue(segMap.isElf)
        assertTrue(segMap.is64Bit)
        assertEquals(0x2100L, segMap.vaddrToFileOffset(0x6100L))
        assertEquals(0x6100L, segMap.fileOffsetToVaddr(0x2100L))

        // StaticAobScanner.scanFile must return true RVA 0x6100 (NOT file offset 0x2100!)
        val aobHits = StaticAobScanner.scanFile(elf, "FD 7B BE A9", maxResults = 3)
        assertEquals(1, aobHits.size)
        assertEquals(0x6100L, aobHits.first().offset)

        // UTF-8 ADRP+ADD XREF -> Func A @ 0x6100
        val utf8Xrefs = ElfBinaryAnalyzer.findCodeXrefsToString(elf, "ReceiveDrawHUD", maxResults = 5, segmentMap = segMap)
        assertEquals(1, utf8Xrefs.size)
        assertEquals(0x6100L, utf8Xrefs.first().functionStartRva)
        assertEquals("UTF-8", utf8Xrefs.first().encoding)

        // UTF-16LE ADRP+ADD XREF -> Func B @ 0x6200
        val utf16Xrefs = ElfBinaryAnalyzer.findCodeXrefsToString(elf, "DrawHUD", maxResults = 5, segmentMap = segMap)
        assertTrue(utf16Xrefs.any { it.functionStartRva == 0x6200L && it.encoding == "UTF-16LE" })

        // BL Call XREF to 0x6200 -> Caller Func A @ 0x6100
        val callXrefs = ElfBinaryAnalyzer.findCodeXrefsToRva(elf, 0x6200L, maxResults = 5, segmentMap = segMap)
        assertEquals(1, callXrefs.size)
        assertEquals(0x6100L, callXrefs.first().callerFunctionRva)
        assertEquals("BL", callXrefs.first().instruction)
    }

    @Test
    fun deterministicPatcherUpdatesRvaAndStampsAobWithoutRewritingScript() {
        val original = """
            const CONFIG = {
                moduleName: "libUE4.so",
                offsets: {
                    HUD: {
                        DrawHUD: 0x0A389D58,
                        Project: 0x07B10020
                    }
                }
            };
        """.trimIndent()

        val llmOutput = """
            <think>Checked DisassembleAt and ADRP+ADD XREFs.</think>
            ```resolution
            {
              "resolutions": [
                {
                  "line": 5,
                  "symbol": "HUD.DrawHUD",
                  "oldRva": "0x0A389D58",
                  "newRva": "0x07B0E100",
                  "aob": "FD 7B BE A9 FD 03 00 91",
                  "confidence": "HIGH",
                  "evidence": "Verified via ADRP+ADD XREF to ReceiveDrawHUD"
                }
              ]
            }
            ```
        """.trimIndent()

        val parsed = AuditOffsetResolutionPipeline.parseResolutionOutput(llmOutput)
        assertEquals(1, parsed.size)
        assertEquals("0x07B0E100", parsed.first().newRva)

        val verified = parsed.map { it.copy(binaryVerified = true) }
        val patched = AuditOffsetResolutionPipeline.applyResolutionsToScript(original, verified)

        assertTrue(patched.contains("DrawHUD: 0x07B0E100, // @aob: FD 7B BE A9 FD 03 00 91"))
        assertTrue(patched.contains("Project: 0x07B10020"))
        assertFalse(patched.contains("0x0A389D58"))
    }

    @Test
    fun offsetResolutionGbnfGrammarsAreSyntacticallyValid() {
        val res1 = AgentGbnfGrammars.validateGbnfSyntax(AgentGbnfGrammars.OFFSET_RESOLUTION_OR_TOOL_GRAMMAR)
        assertTrue("OFFSET_RESOLUTION_OR_TOOL_GRAMMAR invalid: ${res1.errors}", res1.isValid)

        val res2 = AgentGbnfGrammars.validateGbnfSyntax(AgentGbnfGrammars.OFFSET_RESOLUTION_ONLY_GRAMMAR)
        assertTrue("OFFSET_RESOLUTION_ONLY_GRAMMAR invalid: ${res2.errors}", res2.isValid)

        val parsedAnchor = AgentToolParser.extractToolCalls(
            """```tool_call
            {"tool":"ScanAroundAnchor","module":"libUE4.so","centerRva":"0x7B0E100","windowBytes":16384}
            ```"""
        )
        assertEquals(1, parsedAnchor.size)
        assertNotNull(parsedAnchor.first() as? AgentTool.ScanAroundAnchor)
    }

    @Test
    fun antiHallucinationFirewallRejectsFabricatedAndDuplicateRvas() {
        val elf = createSyntheticElf64()
        val observed = AuditOffsetResolutionPipeline.extractObservedRvas("FUNC 0x6100 | FUNC 0x6200")

        val hallucinated = listOf(
            ResolvedOffsetEntry(line = 33, symbol = "HUD.DrawHUD", oldRva = "0x0A389D58", newRva = "0x07A1B2C0", aob = null, confidence = "HIGH", evidence = "guessed"),
            ResolvedOffsetEntry(line = 296, symbol = "luaRunString", oldRva = "0x7084F58", newRva = "0x6100", aob = null, confidence = "HIGH", evidence = "duplicate1"),
            ResolvedOffsetEntry(line = 315, symbol = "cefEvt", oldRva = "0x7D848B8", newRva = "0x6100", aob = null, confidence = "HIGH", evidence = "duplicate2"),
            ResolvedOffsetEntry(line = 40, symbol = "ValidFunc", oldRva = "0x9999999", newRva = "0x6200", aob = null, confidence = "HIGH", evidence = "real")
        )

        val verified = AuditOffsetResolutionPipeline.verifyResolutionsAgainstBinary(hallucinated, elf, observed)
        assertFalse(verified[0].binaryVerified)
        assertTrue(verified[0].verificationNote.contains("hallucination", ignoreCase = true))
        assertFalse(verified[1].binaryVerified)
        assertTrue(verified[1].verificationNote.contains("multiple different offsets", ignoreCase = true))
        assertFalse(verified[2].binaryVerified)
        assertTrue(verified[3].binaryVerified)
        assertEquals("0x6200", verified[3].newRva)
    }

    @Test
    fun eliteAutonomousSolverResolvesSpatialDeltaAndContextMethodsDeterministically() {
        val script = """
            function runLuaCode(ctx, codeStr) {
                const luaRunStringAddr = libUE4.base.add(0x7084F58);
                const codeFStr = allocFString(codeStr);
                const pathFStr = allocFString("test.lua");
                console.log("[LuaRunString] running");
            }
            function sendCefEvent(evtName, evtData) {
                if (!instances.cefWidget) return false;
                const addr = libUE4.base.add(0x7D848B8);
                const nameFStr = allocFString(evtName);
                const dataFStr = allocFString(evtData);
                console.log("[CEF] sent");
            }
        """.trimIndent()

        val classes = listOf(
            ox.fzer0x.snakeloader.ui.viewmodels.Il2CppClassData(
                name = "LuaBlueprintFunctionLibrary",
                namespace = "",
                fullName = "LuaBlueprintFunctionLibrary.BlueprintFunctionLibrary.Object",
                methods = listOf(
                    ox.fzer0x.snakeloader.ui.viewmodels.Il2CppMethodData(
                        name = "LuaRunString",
                        returnType = "LuaValue",
                        offset = "0x36FC518",
                        pointer = "0x36FC518",
                        params = listOf("Object* WorldContextObject", "TSubclassOf<LuaState> State", "FString CodeString", "FString CodePath")
                    )
                )
            ),
            ox.fzer0x.snakeloader.ui.viewmodels.Il2CppClassData(
                name = "CEFWidget",
                namespace = "",
                fullName = "CEFWidget.UserWidget.Widget.Visual.Object",
                methods = listOf(
                    ox.fzer0x.snakeloader.ui.viewmodels.Il2CppMethodData(
                        name = "BindUI",
                        returnType = "void",
                        offset = "0x4001118",
                        pointer = "0x4001118",
                        params = emptyList()
                    ),
                    ox.fzer0x.snakeloader.ui.viewmodels.Il2CppMethodData(
                        name = "allEventsTrigger",
                        returnType = "void",
                        offset = "0x4001008",
                        pointer = "0x4001008",
                        params = listOf("FString Name", "FString Data")
                    )
                )
            )
        )

        val request = AuditResolutionRequest(
            scriptId = "test",
            scriptName = "TestScript",
            targetPackage = "com.example.game",
            targetModule = "libUE4.so",
            baseScriptContent = script,
            brokenFindings = listOf(
                ox.fzer0x.snakeloader.data.ScriptAuditFinding(
                    severity = ox.fzer0x.snakeloader.data.ScriptAuditSeverity.BROKEN,
                    kind = "Method RVA",
                    lineNumber = 2,
                    codeSnippet = "const luaRunStringAddr = libUE4.base.add(0x7084F58);",
                    symbolName = "luaRunStringAddr",
                    oldHex = "0x7084F58",
                    detail = "Not in dump"
                ),
                ox.fzer0x.snakeloader.data.ScriptAuditFinding(
                    severity = ox.fzer0x.snakeloader.data.ScriptAuditSeverity.BROKEN,
                    kind = "Method RVA",
                    lineNumber = 9,
                    codeSnippet = "const addr = libUE4.base.add(0x7D848B8);",
                    symbolName = "Unknown RVA (0x7D848B8)",
                    oldHex = "0x7D848B8",
                    detail = "Not in dump"
                )
            ),
            anchorShifts = listOf(
                AnchorShiftHint(lineNumber = 1, symbolName = "LuaCreateTable", oldRva = 0x708BBACL, newRva = 0x370316CL, delta = -0x3988A40L),
                AnchorShiftHint(lineNumber = 1, symbolName = "MainLuaState.sendConsoleCommand", oldRva = 0x7DB04D4L, newRva = 0x4023CBCL, delta = -0x3D8C818L)
            ),
            medianShiftDelta = -0x3D8C818L
        )

        val outcome = EliteAutonomousOffsetSolver.solveDeterministically(request, classes, soFile = null) {}
        assertEquals(2, outcome.autoResolved.size)
        assertTrue(outcome.remainingFindings.isEmpty())
        assertEquals("0x36FC518", outcome.autoResolved.first { it.line == 2 }.newRva)
        assertEquals("0x4001008", outcome.autoResolved.first { it.line == 9 }.newRva)
    }

    @Test
    fun arm64AobWildcardingSurvivesPageAndBranchRelayout() {
        fun buildFuncBytes(adrpTargetPage: Long, addPageOff: Int, cbzRelIns: Int, blTarget: Long): ByteArray {
            val bytes = ByteArray(6 * 4)
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val pcBase = 0x100000L
            bb.putInt(0, 0xA9BE7BFD.toInt()) // STP x29, x30, [sp, #-0x20]!
            bb.putInt(4, encodeAdrp(rd = 0, pc = pcBase + 4, targetPage = adrpTargetPage))
            bb.putInt(8, encodeAddImm12(rd = 0, rn = 0, imm12 = addPageOff))
            bb.putInt(12, 0xB4000000.toInt() or ((cbzRelIns and 0x7FFFF) shl 5)) // CBZ x0, +cbzRelIns
            bb.putInt(16, encodeBl(pc = pcBase + 16, target = blTarget))
            bb.putInt(20, 0xD65F03C0.toInt()) // RET
            return bytes
        }

        // Version 1: forward ADRP + small positive BL
        val v1 = buildFuncBytes(adrpTargetPage = 0x123000L, addPageOff = 0x234, cbzRelIns = 4, blTarget = 0x100200L)
        // Version 2: negative ADRP (changes immlo & immhi across b0..b3), different ADD imm12, different CBZ disp,
        // and negative BL across 16MB boundary (changes b3 from 0x94 to 0x97!)
        val v2 = buildFuncBytes(adrpTargetPage = 0x050000L, addPageOff = 0x7BC, cbzRelIns = 19, blTarget = 0x080000L)

        val patternFromV1 = StaticAobScanner.generateArm64AobSignature(v1, instructionCount = 6)
        assertTrue("Generated AOB should not be blank", patternFromV1.isNotBlank())

        val matchesInV2 = StaticAobScanner.scan(v2, patternFromV1, maxResults = 2)
        assertEquals("AOB from v1 must still match relocated v2 bytes", 1, matchesInV2.size)
        assertEquals(0L, matchesInV2.first().offset)
    }

    @Test
    fun adaptiveUniqueArm64AobExpandsPastIdenticalPrologues() {
        val file = File.createTempFile("synthetic_adaptive_aob_", ".so")
        file.deleteOnExit()
        val buf = ByteArray(0x4000)
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)

        buf[0] = 0x7F; buf[1] = 'E'.code.toByte(); buf[2] = 'L'.code.toByte(); buf[3] = 'F'.code.toByte()
        buf[4] = 2; buf[5] = 1
        bb.putLong(32, 0x40L)
        bb.putShort(54, 56)
        bb.putShort(56, 2)
        writePhdr64(bb, 0x40, flags = 4, offset = 0x0L, vaddr = 0x0L, filesz = 0x2000L, memsz = 0x2000L)
        writePhdr64(bb, 0x40 + 56, flags = 5, offset = 0x2000L, vaddr = 0x6000L, filesz = 0x2000L, memsz = 0x2000L)

        // Identical 6-instruction ARM64 prologue shared by BOTH Func 1 (@0x6100) and Func 2 (@0x6200)
        val sharedPrologue = intArrayOf(
            0xD10103FF.toInt(), // SUB sp, sp, #0x40
            0xA9017BFD.toInt(), // STP x29, x30, [sp, #0x10]
            0xA9024FF4.toInt(), // STP x20, x19, [sp, #0x20]
            0xA90357F6.toInt(), // STP x22, x21, [sp, #0x30]
            0x910043FD.toInt(), // ADD x29, sp, #0x10
            0xAA0003F3.toInt()  // MOV x19, x0
        )
        for (i in sharedPrologue.indices) {
            bb.putInt(0x2100 + i * 4, sharedPrologue[i])
            bb.putInt(0x2200 + i * 4, sharedPrologue[i])
        }
        // Unique body starting at instruction 7
        bb.putInt(0x2100 + 24, 0xF9413A68.toInt()) // LDR x8, [x19, #0x270]
        bb.putInt(0x2100 + 28, 0xD65F03C0.toInt()) // RET

        bb.putInt(0x2200 + 24, 0xF9415A68.toInt()) // LDR x8, [x19, #0x2B0]
        bb.putInt(0x2200 + 28, 0xD65F03C0.toInt()) // RET

        file.writeBytes(buf)
        val segMap = ElfBinaryAnalyzer.parseSegmentMap(file)

        // Verify fixed 6-instruction AOB is ambiguous (2 hits)
        val fixed6 = StaticAobScanner.readArm64PrologueAob(file, 0x6100L, instructionCount = 6, segmentMap = segMap)!!
        assertEquals(2, ElfBinaryAnalyzer.scanAobRvas(file, fixed6, maxResults = 5, executableOnly = true, segmentMap = segMap).size)

        // Adaptive generator must expand past 6 instructions and yield a UNIQUE signature for 0x6100
        val adaptive = ElfBinaryAnalyzer.generateAdaptiveUniqueArm64Aob(file, 0x6100L, segMap)
        assertNotNull(adaptive)
        assertTrue("Adaptive AOB must be unique", adaptive!!.isUnique)
        assertEquals(1, adaptive.hitCount)
        assertTrue("Adaptive AOB must expand beyond 6 instructions (got ${adaptive.instructionCount})", adaptive.instructionCount > 6)

        val scanHits = ElfBinaryAnalyzer.scanAobRvas(file, adaptive.pattern, maxResults = 3, executableOnly = true, segmentMap = segMap)
        assertEquals(1, scanHits.size)
        assertEquals(0x6100L, scanHits.first().rva)
    }

    @Test
    fun firewallVerifiesFieldOffsetsAndLeafFunctions() {
        val elf = createSyntheticElf64()
        // Append a Clang-O3 leaf function right after Func B's RET (at file 0x2210 -> vaddr 0x6210):
        // no stack frame prologue, starts directly with LDR x0, [x0, #0x10]; RET
        val bytes = elf.readBytes()
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(0x2210, 0xF9400800.toInt()) // LDR x0, [x0, #0x10]
        bb.putInt(0x2214, 0xD65F03C0.toInt()) // RET
        elf.writeBytes(bytes)

        val segMap = ElfBinaryAnalyzer.parseSegmentMap(elf)
        assertTrue(
            "Leaf function immediately following RET must be recognized as a valid ARM64 entry",
            ElfBinaryAnalyzer.isPlausibleArm64FunctionEntry(elf, 0x6210L, segMap)
        )

        val entries = listOf(
            // 1. Valid broken Field Offset (<= 0x1000) confirmed by reflection dump
            ResolvedOffsetEntry(
                line = 1,
                symbol = "AHUD.Canvas",
                oldRva = "0x270",
                newRva = "0x288",
                aob = null,
                confidence = "HIGH",
                evidence = "QueryDb confirmed AHUD.Canvas at 0x288",
                kind = "Field Offset"
            ),
            // 2. Conflicting Field Offset (DB says 0x288, LLM claims 0x290 -> must be rejected)
            ResolvedOffsetEntry(
                line = 2,
                symbol = "AHUD.Canvas",
                oldRva = "0x270",
                newRva = "0x290",
                aob = null,
                confidence = "MEDIUM",
                evidence = "guessed",
                kind = "Field Offset"
            ),
            // 3. Valid Clang-O3 leaf function at 0x6210
            ResolvedOffsetEntry(
                line = 3,
                symbol = "AHUD.GetCanvasFast",
                oldRva = "0x6010",
                newRva = "0x6210",
                aob = null,
                confidence = "HIGH",
                evidence = "DisassembleAt 0x6210",
                kind = "Method RVA"
            )
        )

        val verified = AuditOffsetResolutionPipeline.verifyResolutionsAgainstBinary(
            entries = entries,
            soFile = elf,
            observedEvidenceRvas = setOf(0x288L, 0x290L, 0x6210L),
            segmentMap = segMap,
            knownFieldOffsets = mapOf("AHUD.Canvas" to 0x288L)
        )

        assertTrue("Valid field offset must pass firewall", verified[0].binaryVerified)
        assertEquals("0x288", verified[0].newRva)
        assertEquals(null, verified[0].aob)

        assertFalse("Conflicting field offset must be rejected", verified[1].binaryVerified)
        assertEquals(null, verified[1].newRva)

        assertTrue("Leaf function entry must pass firewall", verified[2].binaryVerified)
        assertEquals("0x6210", verified[2].newRva)

        val script = """
            const canvas = hud.add(0x270).readPointer();
            const bad = hud.add(0x270).readPointer();
            const fastFn = base.add(0x6010);
        """.trimIndent()
        val patched = AuditOffsetResolutionPipeline.applyResolutionsToScript(script, verified, requireBinaryVerification = true)
        val patchedLines = patched.lines()
        assertTrue("Field offset line should be patched to 0x288", patchedLines[0].contains("0x288"))
        assertFalse("Field offset line must NOT be stamped with @aob", patchedLines[0].contains("@aob"))
        assertTrue("Leaf function line should be patched to 0x6210", patchedLines[2].contains("0x6210"))
    }

    @Test
    fun splitApkExtractorPrefersArm64AndReusesCache() {
        val tempDir = File.createTempFile("split_apk_test_", "").apply {
            delete()
            mkdirs()
            deleteOnExit()
        }
        val splitApk = File(tempDir, "split_config.arm64_v8a.apk").apply { deleteOnExit() }
        val arm32Bytes = byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 1, 1, 0, 0)
        val arm64Bytes = byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 2, 1, 0, 0, 0x11, 0x22)

        java.util.zip.ZipOutputStream(splitApk.outputStream()).use { zos ->
            zos.putNextEntry(java.util.zip.ZipEntry("lib/armeabi-v7a/libUE4.so"))
            zos.write(arm32Bytes)
            zos.closeEntry()

            zos.putNextEntry(java.util.zip.ZipEntry("lib/arm64-v8a/libUE4.so"))
            zos.write(arm64Bytes)
            zos.closeEntry()
        }

        val cacheRoot = File(tempDir, "cache")
        val extracted1 = ox.fzer0x.snakeloader.decompiler.NativeBinaryContextCache.extractFromApksIfNeeded(
            cacheRoot = cacheRoot,
            packageName = "com.example.splitgame",
            moduleName = "libUE4.so",
            versionStamp = 42L,
            apkPaths = listOf(splitApk.absolutePath)
        )
        assertNotNull("Must extract libUE4.so from split APK", extracted1)
        assertTrue("Must prefer arm64-v8a over armeabi-v7a", extracted1!!.readBytes().contentEquals(arm64Bytes))

        val modTime1 = extracted1.lastModified()
        val extracted2 = ox.fzer0x.snakeloader.decompiler.NativeBinaryContextCache.extractFromApksIfNeeded(
            cacheRoot = cacheRoot,
            packageName = "com.example.splitgame",
            moduleName = "libUE4.so",
            versionStamp = 42L,
            apkPaths = listOf(splitApk.absolutePath)
        )
        assertEquals(extracted1.absolutePath, extracted2?.absolutePath)
        assertEquals("Second call should reuse cached extraction without rewriting", modTime1, extracted2?.lastModified())
    }

    @Test
    fun baselineSnapshotAuditSupportsAobTagsElfExportsAndUe4ThunkUnwrap() {
        val baseClasses = listOf(
            ox.fzer0x.snakeloader.ui.viewmodels.Il2CppClassData(
                name = "HUD",
                namespace = "",
                fullName = "HUD.Actor.Object",
                methods = listOf(
                    ox.fzer0x.snakeloader.ui.viewmodels.Il2CppMethodData(
                        name = "Project",
                        returnType = "FVector",
                        offset = "0x104520",
                        pointer = "0x104520"
                    )
                )
            )
        )
        val targetClasses = listOf(
            ox.fzer0x.snakeloader.ui.viewmodels.Il2CppClassData(
                name = "HUD",
                namespace = "",
                fullName = "HUD.Actor.Object",
                methods = listOf(
                    ox.fzer0x.snakeloader.ui.viewmodels.Il2CppMethodData(
                        name = "Project",
                        returnType = "FVector",
                        offset = "0x204520", // UE4 execProject thunk
                        pointer = "0x204520"
                    )
                )
            )
        )
        val script = """
            const Project = base.add(0x104520);
            const DrawHUD = base.add(0x302180); // @aob: FD 7B BE A9 ?? ?? ?? ?? ?? ?? ?? ??
            const LuaRun = base.add(0x408910); // LuaRunString
        """.trimIndent()

        val report = ox.fzer0x.snakeloader.data.Il2CppSnapshotDiffEngine.auditScriptAgainstSnapshots(
            scriptId = "s1",
            scriptName = "HudScript",
            scriptContent = script,
            baselineClasses = baseClasses,
            targetClasses = targetClasses,
            baselineLabel = "v1.0",
            targetLabel = "v1.1",
            elfSymbols = listOf(
                ox.fzer0x.snakeloader.data.ElfSymbolCandidate("_Z12LuaRunStringv", "LuaRunString()", 0x458910L)
            ),
            elfScanSummary = "ELF scanned: 1 symbol",
            aobResolver = { pattern -> if (pattern.startsWith("FD 7B")) listOf(0x352180L) else emptyList() },
            prologueAobGenerator = { rva -> if (rva == 0x458910L) "FF 03 01 D1 FD 7B 01 A9" else null },
            nativeThunkUnwrapper = { rva -> if (rva == 0x204520L) 0x204888L else null }
        )

        assertEquals(0, report.brokenCount)
        assertEquals(3, report.shiftedCount)
        assertNotNull(report.rebasedScriptContent)
        val rebased = report.rebasedScriptContent!!
        assertTrue("UE4 execProject must unwrap to 0x204888", rebased.contains("0x204888"))
        assertTrue("@aob tag must auto-rebase DrawHUD to 0x352180", rebased.contains("0x352180"))
        assertTrue("ELF export must auto-rebase LuaRunString to 0x458910", rebased.contains("0x458910"))
        assertTrue("ELF export should be stamped with @aob", rebased.contains("@aob: FF 03 01 D1 FD 7B 01 A9"))
    }

    @Test
    fun extractHookFieldOffsetsAndArm64LoadStoreMatchFloatsIntsAndPointers() {
        val scriptLines = """
            Interceptor.attach(base.add(DrawHUD), {
                onEnter(args) {
                    const actor = args[0];
                    const canvas = actor.add(0x270).readPointer();
                    const health = actor.add(0x148).readFloat();
                    actor.add(0x64).writeU32(999);
                    const other = canvas.add(0x90).readInt();
                }
            });
        """.trimIndent().lines()

        val offsets = EliteAutonomousOffsetSolver.extractHookFieldOffsets(scriptLines, "DrawHUD")
        assertTrue("Must extract pointer offset 0x270", 0x270 in offsets)
        assertTrue("Must extract float offset 0x148", 0x148 in offsets)
        assertTrue("Must extract u32 write offset 0x64", 0x64 in offsets)
        assertFalse("Must ignore field 0x90 on secondary object 'canvas'", 0x90 in offsets)

        // Verify ARM64 instruction decoding for 64-bit LDR, 32-bit FP LDR (S0), and 32-bit STR (W1)
        val elf = createSyntheticElf64()
        val bytes = elf.readBytes()
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        // Put at file 0x2300 (vaddr 0x6300)
        bb.putInt(0x2300, 0xD10103FF.toInt()) // SUB sp, sp, #0x40
        bb.putInt(0x2304, 0xF9413808.toInt()) // LDR x8, [x0, #0x270]  (imm12 = 0x270/8 = 0x4E)
        bb.putInt(0x2308, 0xBD414800.toInt()) // LDR s0, [x0, #0x148]  (imm12 = 0x148/4 = 0x52)
        bb.putInt(0x230C, 0xB9006401.toInt()) // STR w1, [x0, #0x64]   (imm12 = 0x64/4 = 0x19)
        bb.putInt(0x2310, 0xD65F03C0.toInt()) // RET
        elf.writeBytes(bytes)

        val segMap = ElfBinaryAnalyzer.parseSegmentMap(elf)
        assertEquals(1, ElfBinaryAnalyzer.fieldAccessInstructionIndex(elf, 0x6300L, 0x270, segmentMap = segMap))
        assertEquals(2, ElfBinaryAnalyzer.fieldAccessInstructionIndex(elf, 0x6300L, 0x148, segmentMap = segMap))
        assertEquals(3, ElfBinaryAnalyzer.fieldAccessInstructionIndex(elf, 0x6300L, 0x64, segmentMap = segMap))
    }

    @Test
    fun compareCandidatesParserGbnfAndStructuralSummary() {
        val gbnfCheck = AgentGbnfGrammars.validateGbnfSyntax(AgentGbnfGrammars.OFFSET_RESOLUTION_OR_TOOL_GRAMMAR)
        assertTrue("GBNF grammar must remain valid: ${gbnfCheck.errors}", gbnfCheck.isValid)

        val llmToolOutput = """
            ```tool_call
            {"tool":"CompareCandidates","module":"libUE4.so","rvas":["0x6100","0x6200"],"maxInstructions":64}
            ```
        """.trimIndent()
        val parsed = AgentToolParser.extractToolCalls(llmToolOutput)
        assertEquals(1, parsed.size)
        val cmp = parsed.first() as AgentTool.CompareCandidates
        assertEquals("libUE4.so", cmp.module)
        assertEquals(listOf("0x6100", "0x6200"), cmp.rvas)
        assertEquals(64, cmp.maxInstructions)

        val elf = createSyntheticElf64()
        val segMap = ElfBinaryAnalyzer.parseSegmentMap(elf)
        val summary = ElfBinaryAnalyzer.summarizeArm64Function(elf, 0x6100L, 64, segMap)
        assertNotNull(summary)
        assertEquals("PROLOGUE", summary!!.entryKind)
        assertEquals(20, summary.sizeBytes)
        assertEquals(0x20, summary.stackFrameBytes)
        assertTrue("Func A calls Func B at 0x6200", 0x6200L in summary.callees)
    }

    @Test
    fun reactFollowUpPromptCompactsOlderToolOutputsAndPreservesRvas() {
        val longBody = "Disassembly line padding... ".repeat(80)
        val executions = (1..5).map { i ->
            AgentToolExecution(
                toolName = "DisassembleAt",
                argumentsSummary = "module=libUE4.so, rva=0x6${i}00",
                success = true,
                output = "Header for candidate 0x6${i}00 calling 0x7${i}00\n$longBody",
                durationMs = 15L
            )
        }

        val compactPrompt = AuditOffsetResolutionPipeline.buildToolFollowUpPrompt(
            originalPrompt = "BASE_PROMPT",
            toolExecutions = executions,
            round = 5,
            maxRounds = 8,
            compactForOnDevice = true
        )

        assertTrue("Should include compacted prior summary section", compactPrompt.contains("PRIOR TOOL SUMMARY (compacted 4 earlier call(s))"))
        assertTrue("Compacted summary must preserve observed RVA 0x6100", compactPrompt.contains("0x6100"))
        assertTrue("Latest tool (#5) must still appear in full section", compactPrompt.contains("### TOOL #5:"))
        assertTrue("Compacted prompt must be drastically smaller than raw 5x2000 output", compactPrompt.length < 3500)
    }

    @Test
    fun ue4VtableResolverUnwrapsVirtualBlrExecThunkViaItaniumRtti() {
        val file = File.createTempFile("synthetic_ue4_vtable_", ".so")
        file.deleteOnExit()
        val buf = ByteArray(0x4000)
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)

        buf[0] = 0x7F; buf[1] = 'E'.code.toByte(); buf[2] = 'L'.code.toByte(); buf[3] = 'F'.code.toByte()
        buf[4] = 2; buf[5] = 1
        bb.putLong(32, 0x40L)
        bb.putShort(54, 56)
        bb.putShort(56, 2)
        // PT_LOAD #0: R-- file 0x0..0x2000 -> vaddr 0x0..0x2000
        writePhdr64(bb, 0x40, flags = 4, offset = 0x0L, vaddr = 0x0L, filesz = 0x2000L, memsz = 0x2000L)
        // PT_LOAD #1: R-X file 0x2000..0x4000 -> vaddr 0x16000..0x18000 (delta +0x14000)
        writePhdr64(bb, 0x40 + 56, flags = 5, offset = 0x2000L, vaddr = 0x16000L, filesz = 0x2000L, memsz = 0x2000L)

        // Itanium RTTI name "4AHUD\0" at vaddr 0x1100
        val rttiName = "4AHUD\u0000".toByteArray(Charsets.US_ASCII)
        System.arraycopy(rttiName, 0, buf, 0x1100, rttiName.size)

        // _ZTI4AHUD (std::type_info) at vaddr 0x1200: +0x00 = dummy class_type_info vptr, +0x08 = 0x1100
        bb.putLong(0x1200, 0x1050L)
        bb.putLong(0x1208, 0x1100L)

        // _ZTV4AHUD primary vtable header at vaddr 0x1300:
        // +0x00 = offset_to_top (0)
        // +0x08 = typeinfo_ptr (0x1200)
        // +0x10 = slot[0] (vtableBase = 0x1310) -> 0x16100
        // +0x18 = slot[1] (+0x08)               -> 0x16200
        // +0x20 = slot[2] (+0x10)               -> 0x16300 (AHUD::DrawHUD)
        bb.putLong(0x1300, 0L)
        bb.putLong(0x1308, 0x1200L)
        bb.putLong(0x1310, 0x16100L)
        bb.putLong(0x1318, 0x16200L)
        bb.putLong(0x1320, 0x16300L)

        // Executable functions in PT_LOAD #1 (fileOff = vaddr - 0x14000)
        // 0x16100 (file 0x2100): slot[0]
        bb.putInt(0x2100, 0xA9BF7BFD.toInt()) // STP x29, x30, [sp, #-0x10]!
        bb.putInt(0x2104, 0xD65F03C0.toInt()) // RET

        // 0x16200 (file 0x2200): slot[1]
        bb.putInt(0x2200, 0xD10083FF.toInt()) // SUB sp, sp, #0x20
        bb.putInt(0x2204, 0xD65F03C0.toInt()) // RET

        // 0x16300 (file 0x2300): slot[2] = AHUD::DrawHUD
        bb.putInt(0x2300, 0xD10103FF.toInt()) // SUB sp, sp, #0x40
        bb.putInt(0x2304, 0xF9413808.toInt()) // LDR x8, [x0, #0x270]
        bb.putInt(0x2308, 0xD65F03C0.toInt()) // RET

        // 0x16500 (file 0x2500): AHUD::execDrawHUD (virtual BLR dispatch thunk)
        bb.putInt(0x2500, 0xA9BE7BFD.toInt()) // STP x29, x30, [sp, #-0x20]!
        bb.putInt(0x2504, 0xF9400008.toInt()) // LDR x8, [x0, #0]      (load vptr)
        bb.putInt(0x2508, 0xF9400908.toInt()) // LDR x8, [x8, #0x10]   (load vtable slot +0x10)
        bb.putInt(0x250C, 0xD63F0100.toInt()) // BLR x8
        bb.putInt(0x2510, 0xD65F03C0.toInt()) // RET

        file.writeBytes(buf)
        val segMap = ElfBinaryAnalyzer.parseSegmentMap(file)

        assertEquals(0x10, ElfBinaryAnalyzer.extractVirtualDispatchOffset(file, 0x16500L, segMap))
        assertEquals(0x1310L, ElfBinaryAnalyzer.findItaniumVtableBase(file, "HUD", segMap))

        val resolved = ElfBinaryAnalyzer.resolveVirtualCallFromExecThunk(
            file = file,
            execRva = 0x16500L,
            classHints = listOf("HUD"),
            segmentMap = segMap
        )
        assertNotNull("Virtual BLR exec* thunk must resolve via Itanium RTTI vtable", resolved)
        assertEquals(0x16300L, resolved!!.targetFunctionRva)
        assertEquals(0x10, resolved.slotOffset)
    }

    @Test
    fun miniBinDiffRelocatesStrippedFunctionAcrossBinaryUpdate() {
        fun buildVersionBinary(targetFuncVaddr: Long, mutatePrologue: Boolean): File {
            val file = File.createTempFile("synthetic_bindiff_", ".so")
            file.deleteOnExit()
            val buf = ByteArray(0x4000)
            val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)

            buf[0] = 0x7F; buf[1] = 'E'.code.toByte(); buf[2] = 'L'.code.toByte(); buf[3] = 'F'.code.toByte()
            buf[4] = 2; buf[5] = 1
            bb.putLong(32, 0x40L)
            bb.putShort(54, 56)
            bb.putShort(56, 2)
            writePhdr64(bb, 0x40, flags = 4, offset = 0x0L, vaddr = 0x0L, filesz = 0x2000L, memsz = 0x2000L)
            writePhdr64(bb, 0x40 + 56, flags = 5, offset = 0x2000L, vaddr = 0x16000L, filesz = 0x2000L, memsz = 0x2000L)

            // Shared ASCII string in .rodata at vaddr 0x1200
            val s = "HUD_CROSSHAIR_DRAW\u0000".toByteArray(Charsets.US_ASCII)
            System.arraycopy(s, 0, buf, 0x1200, s.size)

            // Distractor function at 0x16100 (different stack, fields, no string)
            bb.putInt(0x2100, 0xD10403FF.toInt()) // SUB sp, sp, #0x100
            bb.putInt(0x2104, 0xF9404808.toInt()) // LDR x8, [x0, #0x90]
            bb.putInt(0x2108, 0xD65F03C0.toInt()) // RET

            // Target stripped function at targetFuncVaddr
            val fOff = (targetFuncVaddr - 0x14000L).toInt()
            // Mutate stack frame slightly in v2 (0x40 -> 0x50) so exact prologue AOB differs,
            // proving Mini-BinDiff succeeds structurally even when raw prologue bytes changed!
            bb.putInt(fOff + 0, if (mutatePrologue) 0xD10143FF.toInt() else 0xD10103FF.toInt())
            bb.putInt(fOff + 4, 0xF9413808.toInt()) // LDR x8, [x0, #0x270]
            bb.putInt(fOff + 8, 0xBD414800.toInt()) // LDR s0, [x0, #0x148]
            bb.putInt(fOff + 12, encodeAdrp(rd = 1, pc = targetFuncVaddr + 12, targetPage = 0x1000L))
            bb.putInt(fOff + 16, encodeAddImm12(rd = 1, rn = 1, imm12 = 0x200))
            bb.putInt(fOff + 20, 0xB4000048.toInt()) // CBZ x8, +8
            bb.putInt(fOff + 24, encodeBl(pc = targetFuncVaddr + 24, target = 0x16100L))
            bb.putInt(fOff + 28, 0xD65F03C0.toInt()) // RET

            file.writeBytes(buf)
            return file
        }

        val v1Binary = buildVersionBinary(targetFuncVaddr = 0x16200L, mutatePrologue = false)
        val v2Binary = buildVersionBinary(targetFuncVaddr = 0x16480L, mutatePrologue = true)

        // Step 1: Capture baseline fingerprint from v1
        val baselineFp = ox.fzer0x.snakeloader.decompiler.FunctionFingerprintEngine.extractFingerprint(
            file = v1Binary,
            rva = 0x16200L,
            symbolName = "DrawCrosshair",
            moduleName = "libUE4.so"
        )
        assertNotNull(baselineFp)
        assertTrue(baselineFp!!.referencedStrings.contains("HUD_CROSSHAIR_DRAW"))
        assertTrue(0x270 in baselineFp.fieldOffsets)
        assertTrue(0x148 in baselineFp.fieldOffsets)

        // Step 2: Run EliteAutonomousOffsetSolver on v2 with ZERO reflection DB & ZERO ELF exports
        val request = AuditResolutionRequest(
            scriptId = "bindiff_test",
            scriptName = "CrosshairScript",
            targetPackage = "com.example.game",
            targetModule = "libUE4.so",
            baseScriptContent = "const DrawCrosshair = base.add(0x16200);",
            brokenFindings = listOf(
                ox.fzer0x.snakeloader.data.ScriptAuditFinding(
                    severity = ox.fzer0x.snakeloader.data.ScriptAuditSeverity.BROKEN,
                    kind = "Method RVA",
                    lineNumber = 1,
                    codeSnippet = "const DrawCrosshair = base.add(0x16200);",
                    symbolName = "DrawCrosshair",
                    oldHex = "0x16200",
                    detail = "Stripped C++ function"
                )
            ),
            anchorShifts = listOf(
                AnchorShiftHint(lineNumber = 1, symbolName = "AnchorFn", oldRva = 0x16000L, newRva = 0x16200L, delta = 0x200L)
            ),
            medianShiftDelta = 0x200L
        )

        val outcome = EliteAutonomousOffsetSolver.solveDeterministically(
            request = request,
            allClasses = emptyList(),
            soFile = v2Binary,
            baselineFingerprints = listOf(baselineFp)
        ) {}

        assertEquals("Mini-BinDiff must deterministically auto-resolve the stripped function", 1, outcome.autoResolved.size)
        assertTrue(outcome.remainingFindings.isEmpty())
        assertEquals("0x16480", outcome.autoResolved.first().newRva)
        assertTrue(outcome.autoResolved.first().binaryVerified)
        assertTrue(outcome.autoResolved.first().evidence.contains("Mini-BinDiff"))
    }
}
