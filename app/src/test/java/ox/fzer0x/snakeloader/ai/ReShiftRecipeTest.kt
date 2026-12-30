package ox.fzer0x.snakeloader.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReShiftRecipeTest {

    @Test
    fun serializeAndDeserialize_preservesAllFieldsAndVerifiesSha256Integrity() {
        val recipe = ReShiftRecipe(
            name = "Unlimited_Coins_v2",
            description = "Hooks CurrencyManager.GetCoins and patches native check",
            tags = listOf("autonomous-agent", "il2cpp", "aob-resilient"),
            target = RecipeTargetMetadata(
                packageName = "com.example.game",
                appVersionName = "2.4.1",
                appVersionCode = 20401L,
                architecture = "arm64-v8a",
                engineType = "IL2CPP",
                primaryModule = "libil2cpp.so",
                targetClass = "Game.CurrencyManager",
                targetMethod = "GetCoins",
                targetOffsetHex = "0x1A2B3C"
            ),
            aobSignatures = listOf(
                RecipeAobSignature(
                    moduleName = "libil2cpp.so",
                    patternHex = "FD 7B C1 A9 ?? ?? ?? 94 C0 03 5F D6",
                    rvaOffsetHex = "0x1A2B3C",
                    matchedBytesHex = "FD 7B C1 A9 0D 04 00 94 C0 03 5F D6",
                    label = "GetCoins prologue"
                )
            ),
            patches = listOf(
                RecipeMemoryPatch(
                    name = "ForceCoinsReturn",
                    moduleName = "libil2cpp.so",
                    rvaOffsetHex = "0x1A2B3C",
                    aobPatternHex = "FD 7B C1 A9 ?? ?? ?? 94 C0 03 5F D6",
                    originalBytesHex = "FD7BC1A90D040094",
                    patchBytesHex = "200080D2C0035FD6",
                    targetArch = "ARM64",
                    verified = true
                )
            ),
            fridaScript = "console.log('[AGENT_STATUS] SUCCESS');",
            toolAuditTrail = listOf(
                RecipeToolCallRecord(
                    toolName = "DisassembleAt",
                    argumentsSummary = "module=libil2cpp.so, rva=0x1A2B3C, count=24",
                    success = true,
                    resultPreview = "0x1a2b3c: STP x29, x30, [sp, #-32]!",
                    durationMs = 42L
                )
            ),
            agentMetadata = RecipeAgentMetadata(
                goal = "Unlimited Coins",
                provider = "GEMINI",
                iterationsUsed = 2,
                executionMode = "SPAWN",
                injectionDelaySeconds = 5,
                validatedByUser = true
            )
        )

        val serialized = ReShiftRecipe.serialize(recipe)
        val deserializedResult = ReShiftRecipe.deserialize(serialized)

        assertTrue(deserializedResult.isSuccess)
        val parsed = deserializedResult.getOrThrow()
        assertEquals(ReShiftRecipe.CURRENT_SCHEMA_VERSION, parsed.schemaVersion)
        assertEquals("Unlimited_Coins_v2", parsed.name)
        assertEquals("com.example.game", parsed.target.packageName)
        assertEquals(1, parsed.aobSignatures.size)
        assertEquals(1, parsed.patches.size)
        assertEquals(1, parsed.toolAuditTrail.size)
        assertTrue(parsed.checksumSha256.length == 64)
        assertTrue("Expected valid SHA-256 checksum", parsed.verifyIntegrity())
    }

    @Test
    fun verifyIntegrity_detectsTamperedScript() {
        val recipe = ReShiftRecipe(
            name = "IntegrityTest",
            target = RecipeTargetMetadata(packageName = "com.example.tamper"),
            fridaScript = "console.log('original');"
        )
        val signedJson = ReShiftRecipe.serialize(recipe)
        val tamperedJson = signedJson.replace("original", "malicious_change")

        val parsed = ReShiftRecipe.deserialize(tamperedJson).getOrThrow()
        assertFalse("Tampered recipe must fail SHA-256 integrity check", parsed.verifyIntegrity())
    }

    @Test
    fun deserialize_rejectsUnsupportedSchemaVersion() {
        val invalidJson = """
            {
              "schemaVersion": 99,
              "name": "FutureRecipe",
              "target": {"packageName": "com.example.future"}
            }
        """.trimIndent()

        val result = ReShiftRecipe.deserialize(invalidJson)
        assertTrue(result.isFailure)
    }
}
