package ox.fzer0x.snakeloader.data

import org.junit.Assert.*
import org.junit.Test
import ox.fzer0x.snakeloader.ui.viewmodels.Il2CppClassData
import ox.fzer0x.snakeloader.ui.viewmodels.Il2CppFieldData
import ox.fzer0x.snakeloader.ui.viewmodels.Il2CppMethodData

class Il2CppSnapshotDiffEngineTest {

    private val baseline = listOf(
        Il2CppClassData(
            name = "PlayerController",
            namespace = "Game",
            fullName = "Game.PlayerController",
            assembly = "Assembly-CSharp.dll",
            size = 0x120,
            methods = listOf(
                Il2CppMethodData("get_Health", "float", 0, emptyList(), "0x1A2B30", "0x0"),
                Il2CppMethodData("AddCoins", "void", 1, listOf("int"), "0x1A2C00", "0x0"),
                Il2CppMethodData("LegacyCheatCheck", "bool", 0, emptyList(), "0x1A2D10", "0x0")
            ),
            fields = listOf(
                Il2CppFieldData("coins", "int", "0x48"),
                Il2CppFieldData("maxHp", "float", "0x50")
            )
        ),
        Il2CppClassData(
            name = "ObsoleteManager",
            namespace = "Game",
            fullName = "Game.ObsoleteManager",
            assembly = "Assembly-CSharp.dll",
            size = 0x40
        )
    )

    private val target = listOf(
        Il2CppClassData(
            name = "PlayerController",
            namespace = "Game",
            fullName = "Game.PlayerController",
            assembly = "Assembly-CSharp.dll",
            size = 0x130,
            methods = listOf(
                Il2CppMethodData("get_Health", "float", 0, emptyList(), "0x1A2F80", "0x0"),
                Il2CppMethodData("AddCoins", "void", 2, listOf("int", "bool"), "0x1A3050", "0x0"),
                Il2CppMethodData("IsVip", "bool", 0, emptyList(), "0x1A3100", "0x0")
            ),
            fields = listOf(
                Il2CppFieldData("coins", "long", "0x50"),
                Il2CppFieldData("maxHp", "float", "0x58")
            )
        ),
        Il2CppClassData(
            name = "NewSeasonPass",
            namespace = "Game",
            fullName = "Game.NewSeasonPass",
            assembly = "Assembly-CSharp.dll",
            size = 0x80
        )
    )

    @Test
    fun computeDiff_tracksRvaFieldSizeAndSignatureChanges() {
        val report = Il2CppSnapshotDiffEngine.computeDiff(
            baselineClasses = baseline,
            targetClasses = target,
            baselineLabel = "v1.0",
            targetLabel = "v1.1"
        )

        assertEquals(1, report.addedClassesCount)
        assertEquals(1, report.removedClassesCount)
        assertEquals(1, report.modifiedClassesCount)
        assertEquals(2, report.shiftedMethodsCount)
        assertEquals(2, report.shiftedFieldsCount)

        val playerEntry = report.entries.first { it.fullName == "Game.PlayerController" }
        assertEquals(0x120, playerEntry.oldSize)
        assertEquals(0x130, playerEntry.newSize)

        val healthShift = playerEntry.shiftedMethods.first { it.methodName == "get_Health" }
        assertEquals("0x1a2b30", healthShift.oldOffsetHex)
        assertEquals("0x1a2f80", healthShift.newOffsetHex)
        assertEquals(0x450L, healthShift.deltaBytes)
        assertFalse(healthShift.signatureChanged)

        // AddCoins changed paramCount (1 -> 2), matched via unique name fallback instead of false remove+add
        val coinsMethodShift = playerEntry.shiftedMethods.first { it.methodName == "AddCoins" }
        assertTrue(coinsMethodShift.signatureChanged)

        // coins field changed type (int -> long) AND offset (0x48 -> 0x50)
        val coinsFieldShift = playerEntry.shiftedFields.first { it.fieldName == "coins" }
        assertEquals("int", coinsFieldShift.oldFieldType)
        assertEquals("long", coinsFieldShift.fieldType)
        assertEquals("0x48", coinsFieldShift.oldOffsetHex)
        assertEquals("0x50", coinsFieldShift.newOffsetHex)
    }

    @Test
    fun computeDiff_filtersByHexOffsetAndKind() {
        val byHex = Il2CppSnapshotDiffEngine.computeDiff(
            baselineClasses = baseline,
            targetClasses = target,
            baselineLabel = "v1.0",
            targetLabel = "v1.1",
            searchFilter = "0x1A2F80",
            kindFilter = DiffEntryFilter.SHIFTED_ONLY
        )
        assertEquals(1, byHex.entries.size)
        assertEquals("Game.PlayerController", byHex.entries.first().fullName)

        val removedOnly = Il2CppSnapshotDiffEngine.computeDiff(
            baselineClasses = baseline,
            targetClasses = target,
            baselineLabel = "v1.0",
            targetLabel = "v1.1",
            kindFilter = DiffEntryFilter.REMOVED
        )
        assertEquals(1, removedOnly.entries.size)
        assertEquals("Game.ObsoleteManager", removedOnly.entries.first().fullName)
    }

    @Test
    fun auditScriptAgainstSnapshots_detectsShiftedAndBrokenAndAutoRebases() {
        val moduleJs = """
            // Sample Frida module for Game.PlayerController
            const cls = "Game.PlayerController";
            const base = Module.findBaseAddress("libil2cpp.so");
            Interceptor.attach(base.add(0x1A2B30), {
                onLeave(retval) {
                    const coinsPtr = this.instance.add(0x48);
                }
            });
            Interceptor.attach(base.add(0x1A2D10), {});
        """.trimIndent()

        val audit = Il2CppSnapshotDiffEngine.auditScriptAgainstSnapshots(
            scriptId = "mod-1",
            scriptName = "PlayerMod.js",
            scriptContent = moduleJs,
            baselineClasses = baseline,
            targetClasses = target,
            baselineLabel = "v1.0",
            targetLabel = "v1.1"
        )

        assertEquals(ScriptAuditVerdict.BROKEN, audit.verdict)
        assertEquals(1, audit.brokenCount) // 0x1A2D10 (LegacyCheatCheck) removed
        assertEquals(2, audit.shiftedCount) // 0x1A2B30 (get_Health) + 0x48 (coins)
        assertEquals(2, audit.autoRebaseableCount)
        assertNotNull(audit.rebasedScriptContent)
        assertTrue(audit.rebasedScriptContent!!.contains("base.add(0x1A2F80)"))
        assertTrue(audit.rebasedScriptContent.contains("this.instance.add(0x50)"))
    }

    @Test
    fun auditScriptAgainstCurrentDump_detectsShiftedAndBrokenWithoutBaselineSnapshot() {
        val oldModuleJs = """
            const cls = "Game.PlayerController";
            const base = Module.findBaseAddress("libil2cpp.so");
            // get_Health hook (old RVA from previous game version)
            Interceptor.attach(base.add(0x1A2B30), {
                onEnter() {
                    const coinsPtr = this.instance.add(0x48); // coins field
                }
            });
            // Old unknown RVA without comment -> must be flagged BROKEN
            Interceptor.attach(base.add(0x1A2D10), {});
            // Missing hook symbol -> must be flagged BROKEN
            const m = cls.method("LegacyCheatCheck");
        """.trimIndent()

        val audit = Il2CppSnapshotDiffEngine.auditScriptAgainstCurrentDump(
            scriptId = "old-mod",
            scriptName = "OldPlayerMod.js",
            scriptContent = oldModuleJs,
            currentClasses = target,
            currentLabel = "Current Dump (2 classes)"
        )

        assertEquals(ScriptAuditVerdict.BROKEN, audit.verdict)
        assertEquals(2, audit.brokenCount) // 0x1A2D10 + LegacyCheatCheck
        assertEquals(2, audit.shiftedCount) // get_Health (0x1A2B30->0x1A2F80) + coins (0x48->0x50)
        assertEquals(2, audit.autoRebaseableCount)
        assertNotNull(audit.rebasedScriptContent)
        assertTrue(audit.rebasedScriptContent!!.contains("base.add(0x1A2F80)"))
        assertTrue(audit.rebasedScriptContent.contains("this.instance.add(0x50)"))
    }

    @Test
    fun auditScriptAgainstCurrentDump_doesNotBleedNeighborOffsetsOrOverwriteFieldWithMethodRva() {
        val ue4Dump = listOf(
            Il2CppClassData(
                name = "AHUD",
                namespace = "Engine",
                fullName = "Engine.AHUD",
                assembly = "libUE4.so",
                methods = listOf(
                    Il2CppMethodData("DrawHUD", "void", 0, emptyList(), "0x6443EA0", "0x0"),
                    Il2CppMethodData("Project", "FVector", 1, listOf("FVector"), "0x6444100", "0x0"),
                    Il2CppMethodData("DrawLine", "void", 4, emptyList(), "0x6444500", "0x0")
                )
            ),
            Il2CppClassData(
                name = "APlayerController",
                namespace = "Engine",
                fullName = "Engine.APlayerController",
                assembly = "libUE4.so",
                fields = listOf(
                    Il2CppFieldData("CheatManager", "UCheatManager*", "0x490")
                )
            ),
            Il2CppClassData(
                name = "UCheatManager",
                namespace = "Engine",
                fullName = "Engine.UCheatManager",
                assembly = "libUE4.so",
                methods = listOf(
                    Il2CppMethodData("ToggleDebugCamera", "void", 0, emptyList(), "0x63E7564", "0x0")
                )
            )
        )

        val ue4Script = """
            const CONFIG = {
                HUD: {
                    DrawHUD: 0x0A389D58,
                    Project: 0x0A38B6DC,
                    DrawLine: 0x0A38BD10
                }
            };
            const cheatMgr = pc.add(CONFIG.PlayerController.CheatManager || 0x478).readPointer();
            const toggleCam = libUE4.base.add(CONFIG.CheatManager.ToggleDebugCamera || 0xAA1E0A0);
        """.trimIndent()

        val audit = Il2CppSnapshotDiffEngine.auditScriptAgainstCurrentDump(
            scriptId = "ue4-mod",
            scriptName = "RP_GRAND.js",
            scriptContent = ue4Script,
            currentClasses = ue4Dump
        )

        val rebased = audit.rebasedScriptContent!!
        // Each HUD entry MUST get its own distinct RVA (no bleeding from DrawHUD!)
        assertTrue(rebased.contains("DrawHUD: 0x6443EA0"))
        assertTrue(rebased.contains("Project: 0x6444100"))
        assertTrue(rebased.contains("DrawLine: 0x6444500"))
        // Field offset 0x478 MUST be rebased to field offset 0x490 (NEVER to Method RVA 0x63E7564!)
        assertTrue(rebased.contains("PlayerController.CheatManager || 0x490"))
        assertTrue(rebased.contains("CheatManager.ToggleDebugCamera || 0x63E7564"))
    }

    @Test
    fun auditScriptAgainstCurrentDump_resolvesNativeCppVirtualFunctionsViaElfSymbols() {
        val ue4DumpWithoutDrawHud = listOf(
            Il2CppClassData(
                name = "AHUD",
                namespace = "Engine",
                fullName = "Engine.AHUD",
                assembly = "libUE4.so",
                methods = listOf(
                    Il2CppMethodData("Project", "FVector", 1, listOf("FVector"), "0x6443EA0", "0x0")
                )
            )
        )
        val elfSymbols = listOf(
            ElfSymbolCandidate(
                mangledName = "_ZN4AHUD7DrawHUDEv",
                demangledName = "AHUD::DrawHUD",
                rva = 0x6441234L
            )
        )
        val script = """
            const CONFIG = {
                HUD: {
                    DrawHUD: 0x0A389D58,
                    Project: 0x0A38B6DC
                }
            };
        """.trimIndent()

        val audit = Il2CppSnapshotDiffEngine.auditScriptAgainstCurrentDump(
            scriptId = "ue4-elf",
            scriptName = "RP_GRAND.js",
            scriptContent = script,
            currentClasses = ue4DumpWithoutDrawHud,
            elfSymbols = elfSymbols
        )

        assertEquals(0, audit.brokenCount)
        assertEquals(2, audit.autoRebaseableCount)
        val rebased = audit.rebasedScriptContent!!
        assertTrue(rebased.contains("DrawHUD: 0x6441234"))
        assertTrue(rebased.contains("Project: 0x6443EA0"))
    }

    @Test
    fun auditScriptAgainstCurrentDump_rebasesStrippedOffsetViaAobTagAndStampsNewPrologueAobs() {
        val scriptWithAob = """
            const CONFIG = {
                HUD: {
                    DrawHUD: 0x0A389D58, // @aob: FD 7B BF A9 FD 03 00 91 ?? ?? ?? ??
                    Project: 0x0A38B6DC
                }
            };
        """.trimIndent()
        val dump = listOf(
            Il2CppClassData(
                name = "AHUD",
                namespace = "Engine",
                fullName = "Engine.AHUD",
                assembly = "libUE4.so",
                methods = listOf(
                    Il2CppMethodData("Project", "FVector", 1, listOf("FVector"), "0x6443EA0", "0x0")
                )
            )
        )

        val audit = Il2CppSnapshotDiffEngine.auditScriptAgainstCurrentDump(
            scriptId = "aob-mod",
            scriptName = "RP_GRAND.js",
            scriptContent = scriptWithAob,
            currentClasses = dump,
            aobResolver = { pat -> if (pat.startsWith("FD 7B BF A9")) listOf(0x6441110L) else emptyList() },
            prologueAobGenerator = { rva -> if (rva == 0x6443EA0L) "F8 5F BC A9 ?? ?? ?? ??" else null }
        )

        assertEquals(0, audit.brokenCount)
        assertEquals(2, audit.autoRebaseableCount)
        assertEquals(1, audit.aobStampedCount)
        val rebased = audit.rebasedScriptContent!!
        assertTrue(rebased.contains("DrawHUD: 0x6441110"))
        assertTrue(rebased.contains("Project: 0x6443EA0 // @aob: F8 5F BC A9 ?? ?? ?? ??"))
    }
}
