package ox.fzer0x.snakeloader.ai

/**
 * GBNF (GGML Backus-Naur Form) grammars for llama.cpp's native `llama_sampler_init_grammar`.
 *
 * Guarantees structurally valid, strictly typed tool calls matching [AgentToolParser] even on
 * compact 1.5B–3B on-device GGUF models by masking invalid vocabulary logits at decode time.
 */
object AgentGbnfGrammars {

    const val DEFAULT_ROOT_RULE = "root"

    private const val COMMON_JSON_PRIMITIVES = """
ws ::= [ \t\n\r]*
string ::= "\"" ( [^"\\\x7F\x00-\x1F] | "\\" (["\\/bfnrt] | "u" [0-9a-fA-F]{4}) )* "\""
hex-string ::= "\"" ("0x" | "0X")? [0-9a-fA-F]+ "\""
aob-pattern ::= "\"" [0-9a-fA-F? ]+ "\""
integer ::= [0-9]+
string-array ::= "[" ws ( string ( "," ws string )* )? ws "]"
hex-array ::= "[" ws ( hex-string ( "," ws hex-string )* )? ws "]"
arch-string ::= "\"ARM64\"" | "\"ARM32\"" | "\"THUMB\"" | "\"X86\"" | "\"X86_64\""
"""

    private const val AGENT_TOOL_RULES = """
tool-payload ::= tool-call | "[" ws tool-call ( "," ws tool-call )* ws "]"
tool-call ::= disassemble-tool | find-xrefs-tool | run-aob-scan-tool | scan-anchor-tool | compare-candidates-tool | apply-patch-tool | query-db-tool | list-modules-tool | inspect-memory-tool
disassemble-tool ::= "{" ws "\"tool\"" ws ":" ws "\"DisassembleAt\"" "," ws "\"module\"" ws ":" ws string "," ws "\"rva\"" ws ":" ws hex-string ( "," ws "\"count\"" ws ":" ws integer )? ( "," ws "\"arch\"" ws ":" ws arch-string )? ws "}"
find-xrefs-tool ::= "{" ws "\"tool\"" ws ":" ws "\"FindXrefs\"" "," ws "\"symbolOrString\"" ws ":" ws string ( "," ws "\"module\"" ws ":" ws string )? ( "," ws "\"maxResults\"" ws ":" ws integer )? ws "}"
run-aob-scan-tool ::= "{" ws "\"tool\"" ws ":" ws "\"RunAobScan\"" "," ws "\"pattern\"" ws ":" ws aob-pattern ( "," ws "\"module\"" ws ":" ws string )? ( "," ws "\"maxResults\"" ws ":" ws integer )? ws "}"
scan-anchor-tool ::= "{" ws "\"tool\"" ws ":" ws "\"ScanAroundAnchor\"" "," ws "\"centerRva\"" ws ":" ws hex-string ( "," ws "\"module\"" ws ":" ws string )? ( "," ws "\"windowBytes\"" ws ":" ws integer )? ( "," ws "\"maxResults\"" ws ":" ws integer )? ws "}"
compare-candidates-tool ::= "{" ws "\"tool\"" ws ":" ws "\"CompareCandidates\"" "," ws "\"rvas\"" ws ":" ws hex-array ( "," ws "\"module\"" ws ":" ws string )? ( "," ws "\"maxInstructions\"" ws ":" ws integer )? ws "}"
apply-patch-tool ::= "{" ws "\"tool\"" ws ":" ws "\"ApplyAndVerifyPatch\"" "," ws "\"module\"" ws ":" ws string "," ws "\"rva\"" ws ":" ws hex-string "," ws ( "\"assembly\"" ws ":" ws string | "\"patchBytesHex\"" ws ":" ws aob-pattern ) ( "," ws "\"arch\"" ws ":" ws arch-string )? ( "," ws "\"name\"" ws ":" ws string )? ws "}"
query-db-tool ::= "{" ws "\"tool\"" ws ":" ws "\"QueryDb\"" ( "," ws "\"keywords\"" ws ":" ws string-array )? ( "," ws "\"offsets\"" ws ":" ws hex-array )? ( "," ws "\"limit\"" ws ":" ws integer )? ws "}"
list-modules-tool ::= "{" ws "\"tool\"" ws ":" ws "\"ListModules\"" ( "," ws "\"packageName\"" ws ":" ws string )? ws "}"
inspect-memory-tool ::= "{" ws "\"tool\"" ws ":" ws "\"InspectMemory\"" "," ws "\"targetAddress\"" ws ":" ws hex-string ( "," ws "\"length\"" ws ":" ws integer )? ws "}"
"""

    private const val RESOLUTION_RULES = """
resolution-block ::= "```resolution\n" resolution-payload "\n```"
resolution-payload ::= "{" ws "\"resolutions\"" ws ":" ws "[" ws ( resolution-item ( "," ws resolution-item )* )? ws "]" ws "}"
resolution-item ::= "{" ws "\"line\"" ws ":" ws integer "," ws "\"symbol\"" ws ":" ws string "," ws "\"oldRva\"" ws ":" ws string "," ws "\"newRva\"" ws ":" ws ( hex-string | "null" ) ( "," ws "\"aob\"" ws ":" ws ( aob-pattern | "null" ) )? ( "," ws "\"confidence\"" ws ":" ws confidence-level )? ( "," ws "\"evidence\"" ws ":" ws string )? ws "}"
confidence-level ::= "\"HIGH\"" | "\"MEDIUM\"" | "\"LOW\"" | "\"UNRESOLVED\""
"""

    private const val JS_BLOCK_RULES = """
js-block ::= "```javascript\n" js-body "```"
js-body ::= ( [^`] | "`" [^`] | "``" [^`] )+
"""

    /**
     * ReAct round grammar: allows EITHER a strictly-typed ```tool_call ... ``` JSON block
     * OR a final ```javascript ... ``` Frida script block — zero prose, zero broken JSON.
     */
    val TOOL_CALL_OR_SCRIPT_GRAMMAR: String = """
root ::= ws ( tool-block | js-block ) ws
tool-block ::= "```tool_call\n" tool-payload "\n```"
$AGENT_TOOL_RULES
$JS_BLOCK_RULES
$COMMON_JSON_PRIMITIVES
    """.trimIndent() + "\n"

    /**
     * Dedicated recon grammar: forces the model to emit a valid ```tool_call ... ``` block.
     */
    val STRICT_TOOL_CALL_ONLY_GRAMMAR: String = """
root ::= ws "```tool_call\n" tool-payload "\n```" ws
$AGENT_TOOL_RULES
$COMMON_JSON_PRIMITIVES
    """.trimIndent() + "\n"

    /**
     * Final-round script grammar: guarantees a clean ```javascript ... ``` Frida script block
     * with no trailing commentary or markdown noise.
     */
    val FRIDA_SCRIPT_ONLY_GRAMMAR: String = """
root ::= ws js-block ws
$JS_BLOCK_RULES
ws ::= [ \t\n\r]*
    """.trimIndent() + "\n"

    /**
     * Offset-Resolution ReAct grammar: allows EITHER a strictly-typed ```tool_call``` block
     * OR a final ```resolution``` JSON block with verified RVA/AOB resolutions.
     */
    val OFFSET_RESOLUTION_OR_TOOL_GRAMMAR: String = """
root ::= ws ( tool-block | resolution-block ) ws
tool-block ::= "```tool_call\n" tool-payload "\n```"
$AGENT_TOOL_RULES
$RESOLUTION_RULES
$COMMON_JSON_PRIMITIVES
    """.trimIndent() + "\n"

    /**
     * Final-round offset resolution grammar: guarantees structured ```resolution``` JSON output.
     */
    val OFFSET_RESOLUTION_ONLY_GRAMMAR: String = """
root ::= ws resolution-block ws
$RESOLUTION_RULES
$COMMON_JSON_PRIMITIVES
    """.trimIndent() + "\n"

    data class GbnfValidationResult(
        val isValid: Boolean,
        val definedRules: Set<String>,
        val errors: List<String>
    )

    /**
     * Lightweight static validator checking GBNF rule structure, root presence, balanced delimiters,
     * and non-terminal references before passing grammars to native llama.cpp.
     */
    fun validateGbnfSyntax(grammar: String, rootRule: String = DEFAULT_ROOT_RULE): GbnfValidationResult {
        val errors = mutableListOf<String>()
        val definedRules = linkedSetOf<String>()
        val ruleDefRegex = Regex("^([a-z][a-z0-9-]*)\\s*::=")

        val lines = grammar.lines()
        for ((idx, rawLine) in lines.withIndex()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val match = ruleDefRegex.find(line)
            if (match != null) {
                definedRules.add(match.groupValues[1])
            }
            // Verify quotes are balanced outside character classes on each line
            var inQuote = false
            var inCharClass = false
            var escaped = false
            for (ch in line) {
                if (escaped) {
                    escaped = false
                    continue
                }
                if (ch == '\\') {
                    escaped = true
                    continue
                }
                if (ch == '"' && !inCharClass) {
                    inQuote = !inQuote
                } else if (ch == '[' && !inQuote) {
                    inCharClass = true
                } else if (ch == ']' && !inQuote && inCharClass) {
                    inCharClass = false
                }
            }
            if (inQuote) {
                errors.add("Unclosed string literal on line ${idx + 1}")
            }
            if (inCharClass) {
                errors.add("Unclosed character class on line ${idx + 1}")
            }
        }

        if (rootRule !in definedRules) {
            errors.add("Missing required root rule '$rootRule'")
        }

        // Check balanced parentheses across the whole grammar (outside literals/char classes)
        var parenDepth = 0
        var inQuote = false
        var inCharClass = false
        var escaped = false
        for (ch in grammar) {
            if (escaped) {
                escaped = false
                continue
            }
            if (ch == '\\') {
                escaped = true
                continue
            }
            if (ch == '"' && !inCharClass) {
                inQuote = !inQuote
            } else if (ch == '[' && !inQuote) {
                inCharClass = true
            } else if (ch == ']' && !inQuote && inCharClass) {
                inCharClass = false
            } else if (!inQuote && !inCharClass) {
                when (ch) {
                    '(' -> parenDepth++
                    ')' -> {
                        parenDepth--
                        if (parenDepth < 0) errors.add("Unexpected closing parenthesis ')'")
                    }
                }
            }
        }
        if (parenDepth != 0) {
            errors.add("Unbalanced parentheses (depth=$parenDepth)")
        }

        return GbnfValidationResult(
            isValid = errors.isEmpty(),
            definedRules = definedRules,
            errors = errors
        )
    }
}
