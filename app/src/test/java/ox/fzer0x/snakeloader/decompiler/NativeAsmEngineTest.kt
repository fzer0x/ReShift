package ox.fzer0x.snakeloader.decompiler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ox.fzer0x.snakeloader.ai.AgentTool
import ox.fzer0x.snakeloader.ai.AgentToolParser
import ox.fzer0x.snakeloader.data.PatchArchitectureValidator
import ox.fzer0x.snakeloader.data.TargetArchitecture

class NativeAsmEngineTest {

    @Test
    fun `normalizeAssemblyInput strips comments and joins lines`() {
        val raw = """
            // Return true
            mov w0, #1 // set return reg
            # full-line comment
            /* multi-line
               block comment */
            ret
        """.trimIndent()

        val normalized = NativeAsmEngine.normalizeAssemblyInput(raw)
        assertEquals("mov w0, #1; ret", normalized)
    }

    @Test
    fun `assemble ARM64 mov w0 #1 and ret encodes expected little-endian bytes`() {
        val result = NativeAsmEngine.assemble("mov w0, #1\nret", baseAddress = 0x1000L, arch = AsmArch.ARM64)
        assertTrue("Expected assembly success, got: ${result.error}", result.success)
        assertEquals("20008052C0035FD6", result.hexBytes)
        assertEquals("20 00 80 52 C0 03 5F D6", result.spacedHex)
        assertEquals(2, result.statementCount)
    }

    @Test
    fun `assemble Thumb-2 movs r0 #1 and bx lr encodes expected bytes`() {
        val result = NativeAsmEngine.assemble("movs r0, #1; bx lr", arch = AsmArch.THUMB)
        assertTrue(result.success)
        assertEquals("01207047", result.hexBytes)
    }

    @Test
    fun `empty assembly input fails gracefully`() {
        val result = NativeAsmEngine.assemble("   // only comment\n", arch = AsmArch.ARM64)
        assertFalse(result.success)
        assertTrue(!result.error.isNullOrBlank())
    }

    @Test
    fun `AsmArch resolves ELF architectures including Thumb odd address`() {
        assertEquals(AsmArch.ARM64, AsmArch.fromElfArchitecture("ARM64", is64Bit = true, address = 0x1000L))
        assertEquals(AsmArch.ARM32, AsmArch.fromElfArchitecture("ARM32", is64Bit = false, address = 0x1000L))
        assertEquals(AsmArch.THUMB, AsmArch.fromElfArchitecture("ARM32", is64Bit = false, address = 0x1001L))
        assertEquals(AsmArch.X86_64, AsmArch.fromElfArchitecture("x86_64", is64Bit = true, address = 0x1000L))
        assertEquals(AsmArch.X86, AsmArch.fromElfArchitecture("x86", is64Bit = false, address = 0x1000L))
    }

    @Test
    fun `PatchArchitectureValidator handles Thumb and x86 correctly`() {
        assertTrue(PatchArchitectureValidator.validateArchitecture(TargetArchitecture.ARM64, "arm64-v8a"))
        assertTrue(PatchArchitectureValidator.validateArchitecture(TargetArchitecture.THUMB, "armeabi-v7a"))
        assertFalse(PatchArchitectureValidator.validateArchitecture(TargetArchitecture.THUMB, "arm64-v8a"))
        assertTrue(PatchArchitectureValidator.validateArchitecture(TargetArchitecture.X86, "x86"))
        assertFalse(PatchArchitectureValidator.validateArchitecture(TargetArchitecture.X86, "x86_64"))
        assertTrue(PatchArchitectureValidator.validateArchitecture(TargetArchitecture.X86_64, "x86_64"))
    }

    @Test
    fun `AgentToolCallParser parses inline assembly ApplyAndVerifyPatch and multi-arch DisassembleAt`() {
        val llmOutput = """
            ```tool_call
            [
              {"tool": "DisassembleAt", "module": "libgame.so", "rva": "0x2000", "count": 16, "arch": "THUMB"},
              {"tool": "ApplyAndVerifyPatch", "module": "libgame.so", "rva": "0x2000", "assembly": "movs r0, #1; bx lr", "arch": "THUMB", "name": "ForceTrue"}
            ]
            ```
        """.trimIndent()

        val tools = AgentToolParser.extractToolCalls(llmOutput)
        assertEquals(2, tools.size)

        val disasm = tools[0] as AgentTool.DisassembleAt
        assertEquals("THUMB", disasm.arch)
        assertEquals(16, disasm.count)

        val patch = tools[1] as AgentTool.ApplyAndVerifyPatch
        assertEquals("movs r0, #1; bx lr", patch.assembly)
        assertEquals(TargetArchitecture.THUMB, patch.targetArch)
        assertEquals("ForceTrue", patch.name)
    }
}
