package ox.fzer0x.snakeloader.decompiler

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import ox.fzer0x.snakeloader.DynamicUiManager
import ox.fzer0x.snakeloader.StalkerManager
import ox.fzer0x.snakeloader.utils.JsonMessageProcessor

class RuntimeUnpackRegistryTest {

    @Before
    fun setUp() {
        RuntimeUnpackRegistry.clearAll()
    }

    @After
    fun tearDown() {
        RuntimeUnpackRegistry.clearAll()
    }

    @Test
    fun `JsonMessageProcessor ingests jni_register_native and deduplicates`() {
        val ui = DynamicUiManager()
        val stalker = StalkerManager()

        val line = """{"type":"jni_register_native","packageName":"com.example.game","className":"Lcom/example/game/AntiCheat;","methodName":"verifySignature","signature":"([B)Z","moduleName":"libguard.so","rvaHex":"0x1a2b4","fnPtrHex":"0x7a0001a2b4","symbolName":""}"""

        assertTrue(JsonMessageProcessor.processLine(line, ui, stalker))
        // Second identical message should still be consumed without duplicating registry entries
        assertTrue(JsonMessageProcessor.processLine(line, ui, stalker))

        val mappings = RuntimeUnpackRegistry.getJniMappingsForPackage("com.example.game")
        assertEquals(1, mappings.size)
        assertEquals("com.example.game.AntiCheat", mappings[0].normalizedClassName)
        assertEquals("AntiCheat", mappings[0].shortClassName)
        assertEquals("jni: libguard.so+0x1a2b4", mappings[0].formatXrefTag())

        val byClass = RuntimeUnpackRegistry.getJniMappingsForClass("com.example.game", "com.example.game.AntiCheat")
        assertEquals(1, byClass.size)

        val byMod = RuntimeUnpackRegistry.getJniMappingsForModule("com.example.game", "/data/app/base.apk!lib/arm64-v8a/libguard.so")
        assertEquals(1, byMod.size)
    }

    @Test
    fun `JsonMessageProcessor ingests dex_unpacked and merges localPath`() {
        val ui = DynamicUiManager()
        val stalker = StalkerManager()

        val line = """{"type":"dex_unpacked","packageName":"com.example.packed","fileName":"unpacked_1_524288_deadbeef.dex","filePath":"/data/data/com.example.packed/cache/reshift_unpacked/unpacked_1_524288_deadbeef.dex","sizeBytes":524288,"magic":"dex 039","source":"InMemoryDexClassLoader","classCount":412,"baseAddress":"0x7b20000000"}"""

        assertTrue(JsonMessageProcessor.processLine(line, ui, stalker))

        val dexList = RuntimeUnpackRegistry.getUnpackedDexForPackage("com.example.packed")
        assertEquals(1, dexList.size)
        assertEquals("512.0 KB", dexList[0].formattedSize)
        assertEquals(412, dexList[0].classCount)
        assertEquals("InMemoryDexClassLoader", dexList[0].source)

        // Updating with pulled localPath merges instead of duplicating
        val inserted = RuntimeUnpackRegistry.recordUnpackedDex(
            dexList[0].copy(localPath = "/data/user/0/ox.fzer0x.snakeloader/files/unpacked_dex/com.example.packed/unpacked_1_524288_deadbeef.dex")
        )
        assertFalse(inserted)
        val merged = RuntimeUnpackRegistry.getUnpackedDexForPackage("com.example.packed")
        assertEquals(1, merged.size)
        assertTrue(merged[0].localPath?.endsWith("unpacked_1_524288_deadbeef.dex") == true)
    }
}
