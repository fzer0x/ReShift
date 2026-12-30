package ox.fzer0x.snakeloader.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ox.fzer0x.snakeloader.ai.ReShiftRecipe
import ox.fzer0x.snakeloader.ai.ReShiftRecipeRebaser
import ox.fzer0x.snakeloader.ai.RebaseMatch
import ox.fzer0x.snakeloader.ai.RecipeAobSignature
import ox.fzer0x.snakeloader.ai.RecipeMemoryPatch
import ox.fzer0x.snakeloader.ai.RecipeTargetMetadata
import ox.fzer0x.snakeloader.ui.viewmodels.Il2CppClassData
import ox.fzer0x.snakeloader.ui.viewmodels.Il2CppFieldData
import ox.fzer0x.snakeloader.ui.viewmodels.Il2CppMethodData

class Il2CppDiffAndRebaseTest {

    @Test
    fun `computeDiff detects added, removed, and shifted method and field offsets`() {
        val baseline = listOf(
            Il2CppClassData(
                name = "PlayerStats",
                namespace = "Game.Core",
                fullName = "Game.Core.PlayerStats",
                assembly = "Assembly-CSharp.dll",
                size = 0x40,
                methods = listOf(
                    Il2CppMethodData(name = "GetHealth", returnType = "int", offset = "0x100000"),
                    Il2CppMethodData(name = "LegacyCheck", returnType = "bool", offset = "0x100100")
                ),
                fields = listOf(
                    Il2CppFieldData(name = "hp", type = "int", offset = "0x18")
                )
            ),
            Il2CppClassData(
                name = "OldHelper",
                namespace = "Game",
                fullName = "Game.OldHelper",
                assembly = "Assembly-CSharp.dll"
            )
        )

        val target = listOf(
            Il2CppClassData(
                name = "PlayerStats",
                namespace = "Game.Core",
                fullName = "Game.Core.PlayerStats",
                assembly = "Assembly-CSharp.dll",
                size = 0x48,
                methods = listOf(
                    Il2CppMethodData(name = "GetHealth", returnType = "int", offset = "0x100520"),
                    Il2CppMethodData(name = "SetShield", returnType = "void", offset = "0x100600")
                ),
                fields = listOf(
                    Il2CppFieldData(name = "hp", type = "int", offset = "0x20")
                )
            ),
            Il2CppClassData(
                name = "NewInventory",
                namespace = "Game",
                fullName = "Game.NewInventory",
                assembly = "Assembly-CSharp.dll"
            )
        )

        val report = Il2CppSnapshotDiffEngine.computeDiff(
            baselineClasses = baseline,
            targetClasses = target,
            baselineLabel = "v1.0",
            targetLabel = "v1.1"
        )

        assertEquals(1, report.addedClassesCount)
        assertEquals(1, report.removedClassesCount)
        assertEquals(1, report.modifiedClassesCount)
        assertEquals(1, report.shiftedMethodsCount)
        assertEquals(1, report.shiftedFieldsCount)

        val modified = report.entries.first { it.fullName == "Game.Core.PlayerStats" }
        assertEquals(DiffChangeKind.MODIFIED, modified.changeKind)
        assertEquals("0x100000", modified.shiftedMethods[0].oldOffsetHex)
        assertEquals("0x100520", modified.shiftedMethods[0].newOffsetHex)
        assertEquals("+0x520", modified.shiftedMethods[0].formatDelta())
        assertEquals("+0x8", modified.shiftedFields[0].formatDelta())
        assertTrue(report.formatMarkdownSummary().contains("GetHealth"))
    }

    @Test
    fun `ReShiftRecipeRebaser updates AOBs, patches, target offset, script hex literals, and checksum`() = runBlocking {
        val original = ReShiftRecipe(
            name = "GodMode",
            target = RecipeTargetMetadata(
                packageName = "com.example.game",
                appVersionName = "1.0.0",
                appVersionCode = 100L,
                targetClass = "Game.Player",
                targetMethod = "TakeDamage",
                targetOffsetHex = "0x1a2b00"
            ),
            aobSignatures = listOf(
                RecipeAobSignature(
                    moduleName = "libil2cpp.so",
                    patternHex = "FD 7B ?? A9 FD 03 00 91",
                    rvaOffsetHex = "0x1a2b00",
                    label = "TakeDamage"
                )
            ),
            patches = listOf(
                RecipeMemoryPatch(
                    name = "NoDamage",
                    moduleName = "libil2cpp.so",
                    rvaOffsetHex = "0x1a2b00",
                    aobPatternHex = "FD 7B ?? A9 FD 03 00 91",
                    patchBytesHex = "C0035FD6"
                )
            ),
            fridaScript = """
                const target = mod.base.add(ptr("0x1a2b00"));
                Interceptor.attach(target, { onEnter() {} });
            """.trimIndent()
        ).withComputedChecksum()

        val report = ReShiftRecipeRebaser.rebase(
            recipe = original,
            newAppVersionName = "1.1.0",
            newAppVersionCode = 110L,
            aobResolver = { _, _ -> RebaseMatch("0x1b4c20", "AOB_STATIC_ELF") }
        )

        assertTrue(report.rebasedByAob >= 2)
        assertEquals(1, report.scriptOffsetsRewritten)
        assertEquals("0x1b4c20", report.rebasedRecipe.target.targetOffsetHex)
        assertEquals("1.1.0", report.rebasedRecipe.target.appVersionName)
        assertEquals("0x1b4c20", report.rebasedRecipe.patches[0].rvaOffsetHex)
        assertTrue(report.rebasedRecipe.fridaScript.contains("0x1b4c20"))
        assertTrue(report.rebasedRecipe.verifyIntegrity())
    }
}
