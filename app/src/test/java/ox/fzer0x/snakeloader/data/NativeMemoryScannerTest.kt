package ox.fzer0x.snakeloader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeMemoryScannerTest {

    @Test
    fun `parseScanResponse parses valid JSON scan output`() {
        val raw = """
            {"ok":true,"totalCount":2,"scannedBytes":10485760,"regionCount":14,"truncated":false,"results":[{"addr":"0x7b4a100040","value":"999","prev":"100","region":"[anon:scudo:primary]"},{"addr":"0x7b4a200080","value":"999","prev":"999","region":"[heap]"}]}
        """.trimIndent()

        val resp = NativeMemoryScanner.parseScanResponse(raw, ScanValueType.I32)
        assertTrue(resp.ok)
        assertEquals(2L, resp.totalCount)
        assertEquals(14, resp.regionCount)
        assertEquals(2, resp.hits.size)
        assertEquals("0x7b4a100040", resp.hits[0].addressHex)
        assertEquals("999", resp.hits[0].value)
        assertEquals("100", resp.hits[0].previousValue)
        assertEquals("[anon:scudo:primary]", resp.hits[0].region)
    }

    @Test
    fun `parseScanResponse surfaces scanner error`() {
        val raw = """{"ok":false,"error":"No readable/writable regions found for PID"}"""
        val resp = NativeMemoryScanner.parseScanResponse(raw, ScanValueType.F32)
        assertFalse(resp.ok)
        assertEquals("No readable/writable regions found for PID", resp.error)
    }

    @Test
    fun `parsePointerScanResponse parses multi-level chains and formats Frida snippet`() {
        val raw = """{"ok":true,"indexedPointers":142050,"chainCount":1,"chains":[{"module":"libil2cpp.so","baseRva":"0x4a12c0","offsets":["0x18","0x40"]}]}"""

        val resp = NativeMemoryScanner.parsePointerScanResponse(raw)
        assertTrue(resp.ok)
        assertEquals(142050L, resp.indexedPointers)
        assertEquals(1, resp.chains.size)

        val chain = resp.chains[0]
        assertEquals("libil2cpp.so + 0x4a12c0 -> +0x18 -> +0x40", chain.formatChain())

        val snippet = chain.toFridaSnippet(ScanValueType.F32)
        assertTrue(snippet.contains("Process.getModuleByName(\"libil2cpp.so\")"))
        assertTrue(snippet.contains("ptr(\"0x4a12c0\")"))
        assertTrue(snippet.contains("ptr(\"0x18\")"))
        assertTrue(snippet.contains("ptr(\"0x40\")"))
        assertTrue(snippet.contains("readFloat()"))
    }
}
