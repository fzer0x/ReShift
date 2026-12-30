package ox.fzer0x.snakeloader.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ox.fzer0x.snakeloader.data.TargetArchitecture

class AgentGbnfGrammarsTest {

    @Test
    fun allBuiltInGrammarsHaveValidGbnfSyntaxAndRootRule() {
        val grammars = listOf(
            "TOOL_CALL_OR_SCRIPT_GRAMMAR" to AgentGbnfGrammars.TOOL_CALL_OR_SCRIPT_GRAMMAR,
            "STRICT_TOOL_CALL_ONLY_GRAMMAR" to AgentGbnfGrammars.STRICT_TOOL_CALL_ONLY_GRAMMAR,
            "FRIDA_SCRIPT_ONLY_GRAMMAR" to AgentGbnfGrammars.FRIDA_SCRIPT_ONLY_GRAMMAR
        )

        for ((name, grammar) in grammars) {
            val res = AgentGbnfGrammars.validateGbnfSyntax(grammar)
            assertTrue("$name failed validation: ${res.errors}", res.isValid)
            assertTrue("$name missing root rule", AgentGbnfGrammars.DEFAULT_ROOT_RULE in res.definedRules)
        }
    }

    @Test
    fun toolCallGrammarCoversAllSevenAgentTools() {
        val expectedTools = listOf(
            "DisassembleAt",
            "FindXrefs",
            "RunAobScan",
            "ApplyAndVerifyPatch",
            "QueryDb",
            "ListModules",
            "InspectMemory"
        )
        for (toolName in expectedTools) {
            assertTrue(
                "TOOL_CALL_OR_SCRIPT_GRAMMAR missing tool '$toolName'",
                AgentGbnfGrammars.TOOL_CALL_OR_SCRIPT_GRAMMAR.contains("\\\"$toolName\\\"")
            )
            assertTrue(
                "STRICT_TOOL_CALL_ONLY_GRAMMAR missing tool '$toolName'",
                AgentGbnfGrammars.STRICT_TOOL_CALL_ONLY_GRAMMAR.contains("\\\"$toolName\\\"")
            )
        }
    }

    @Test
    fun validatorRejectsMalformedGrammars() {
        val missingRoot = AgentGbnfGrammars.validateGbnfSyntax("other ::= \"abc\"")
        assertFalse(missingRoot.isValid)
        assertTrue(missingRoot.errors.any { it.contains("root") })

        val unclosedQuote = AgentGbnfGrammars.validateGbnfSyntax("root ::= \"unclosed")
        assertFalse(unclosedQuote.isValid)
        assertTrue(unclosedQuote.errors.any { it.contains("Unclosed string") })

        val unbalancedParen = AgentGbnfGrammars.validateGbnfSyntax("root ::= ( \"a\" | \"b\"")
        assertFalse(unbalancedParen.isValid)
        assertTrue(unbalancedParen.errors.any { it.contains("Unbalanced parentheses") })
    }

    @Test
    fun grammarConformantToolCallOutputsParseCleanlyWithAgentToolParser() {
        val sampleMultiToolResponse = """
```tool_call
[
  {"tool": "DisassembleAt", "module": "libil2cpp.so", "rva": "0x1A2B3C", "count": 16, "arch": "ARM64"},
  {"tool": "FindXrefs", "symbolOrString": "GetCoins", "module": "libil2cpp.so", "maxResults": 10},
  {"tool": "RunAobScan", "pattern": "FD 7B ?? A9 FD 03 00 91", "module": "libil2cpp.so"},
  {"tool": "ApplyAndVerifyPatch", "module": "libil2cpp.so", "rva": "0x1A2B3C", "assembly": "mov w0, #1; ret", "arch": "ARM64", "name": "ForceTrue"},
  {"tool": "QueryDb", "keywords": ["Coins", "Wallet"], "offsets": ["0x1A2B3C"], "limit": 15},
  {"tool": "ListModules", "packageName": "com.example.game"},
  {"tool": "InspectMemory", "targetAddress": "0x7b12340000", "length": 64}
]
```
        """.trimIndent()

        val tools = AgentToolParser.extractToolCalls(sampleMultiToolResponse)
        assertEquals(7, tools.size)

        val disasm = tools[0] as AgentTool.DisassembleAt
        assertEquals("libil2cpp.so", disasm.module)
        assertEquals("0x1A2B3C", disasm.rva)
        assertEquals(16, disasm.count)
        assertEquals("ARM64", disasm.arch)

        val patch = tools[3] as AgentTool.ApplyAndVerifyPatch
        assertEquals("mov w0, #1; ret", patch.assembly)
        assertEquals(TargetArchitecture.ARM64, patch.targetArch)
        assertEquals("ForceTrue", patch.name)

        val mem = tools[6] as AgentTool.InspectMemory
        assertEquals("0x7b12340000", mem.targetAddress)
        assertEquals(64, mem.length)
    }
}
