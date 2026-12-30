package ox.fzer0x.snakeloader.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ox.fzer0x.snakeloader.data.TargetArchitecture

class AgentToolParserAndAobTest {

    @Test
    fun extractToolCalls_parsesAllFourNewReverseEngineeringToolsInBatchArray() {
        val llmOutput = """
            Let's inspect the binary first before generating hooks.
            ```tool_call
            [
              {"tool": "DisassembleAt", "module": "libil2cpp.so", "rva": "0x1A2B3C", "count": 32},
              {"tool": "FindXrefs", "symbolOrString": "GetCoins", "module": "libil2cpp.so", "maxResults": 15},
              {"tool": "RunAobScan", "pattern": "FD 7B ?? A9 FD 03 00 91", "module": "libil2cpp.so"},
              {"tool": "ApplyAndVerifyPatch", "module": "libil2cpp.so", "rva": "0x1A2B3C", "patchBytesHex": "200080D2C0035FD6", "name": "ForceTrue", "targetArch": "ARM64"}
            ]
            ```
        """.trimIndent()

        val tools = AgentToolParser.extractToolCalls(llmOutput)
        assertEquals(4, tools.size)

        val disasm = tools[0] as AgentTool.DisassembleAt
        assertEquals("libil2cpp.so", disasm.module)
        assertEquals("0x1A2B3C", disasm.rva)
        assertEquals(32, disasm.count)

        val xrefs = tools[1] as AgentTool.FindXrefs
        assertEquals("GetCoins", xrefs.symbolOrString)
        assertEquals("libil2cpp.so", xrefs.module)
        assertEquals(15, xrefs.maxResults)

        val aob = tools[2] as AgentTool.RunAobScan
        assertEquals("FD 7B ?? A9 FD 03 00 91", aob.pattern)
        assertEquals("libil2cpp.so", aob.module)

        val patch = tools[3] as AgentTool.ApplyAndVerifyPatch
        assertEquals("libil2cpp.so", patch.module)
        assertEquals("0x1A2B3C", patch.rva)
        assertEquals("200080D2C0035FD6", patch.patchBytesHex)
        assertEquals("ForceTrue", patch.name)
        assertEquals(TargetArchitecture.ARM64, patch.targetArch)
    }

    @Test
    fun extractToolCalls_parsesLegacyToolsAndNestedArgsObject() {
        val llmOutput = """
            ```json
            {"tool": "QueryDb", "args": {"keywords": ["Currency", "Wallet"], "offsets": ["0x4400"], "limit": 10}}
            ```
        """.trimIndent()

        val tools = AgentToolParser.extractToolCalls(llmOutput)
        assertEquals(1, tools.size)
        val q = tools[0] as AgentTool.QueryDb
        assertEquals(listOf("Currency", "Wallet"), q.keywords)
        assertEquals(listOf("0x4400"), q.offsets)
        assertEquals(10, q.limit)
    }

    @Test
    fun extractToolCalls_ignoresNormalJavascriptCodeBlocks() {
        val jsResponse = """
            ```javascript
            const TAG = "TEST";
            console.log("[AGENT_STATUS] SUCCESS");
            ```
        """.trimIndent()

        val tools = AgentToolParser.extractToolCalls(jsResponse)
        assertTrue(tools.isEmpty())
    }

    @Test
    fun staticAobScanner_matchesWildcardPatternsAccurately() {
        val binary = byteArrayOf(
            0x00, 0x11,
            0xFD.toByte(), 0x7B, 0xC1.toByte(), 0xA9.toByte(),
            0xFD.toByte(), 0x03, 0x00, 0x91.toByte(),
            0x55, 0x66,
            0xFD.toByte(), 0x7B, 0xBF.toByte(), 0xA9.toByte(),
            0xFD.toByte(), 0x03, 0x00, 0x91.toByte()
        )

        val matches = StaticAobScanner.scan(binary, "FD 7B ?? A9 FD 03 ?? 91")
        assertEquals(2, matches.size)
        assertEquals(2L, matches[0].offset)
        assertEquals("FD 7B C1 A9 FD 03 00 91", matches[0].matchedBytesHex)
        assertEquals(12L, matches[1].offset)
        assertEquals("FD 7B BF A9 FD 03 00 91", matches[1].matchedBytesHex)
    }

    @Test
    fun generateArm64AobSignature_wildcardsPcRelativeBranchButPreservesFixedPrologue() {
        // 1) STP x29, x30, [sp, #-32]! -> FD 7B C1 A9 (fixed)
        // 2) BL #0x1234                 -> 0D 04 00 94 (PC-relative imm26 spans b0..b2 + b3[1:0] -> ?? ?? ?? ??)
        // 3) RET                        -> C0 03 5F D6 (fixed)
        val prologue = byteArrayOf(
            0xFD.toByte(), 0x7B, 0xC1.toByte(), 0xA9.toByte(),
            0x0D, 0x04, 0x00, 0x94.toByte(),
            0xC0.toByte(), 0x03, 0x5F, 0xD6.toByte()
        )

        val signature = StaticAobScanner.generateArm64AobSignature(prologue, instructionCount = 3)
        assertEquals("FD 7B C1 A9 ?? ?? ?? ?? C0 03 5F D6", signature)
    }
}
