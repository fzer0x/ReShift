package ox.fzer0x.snakeloader.spoofer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ox.fzer0x.snakeloader.xposed.FingerprintSpooferHook

class HardwareSpooferUnitTest {

    @Test
    fun parseFingerprint_extractsBuildIdIncrementalTypeAndTags() {
        val pixel = FingerprintSpooferHook.parseFingerprint(DeviceSpooferPresets.PIXEL_8_PRO.fingerprint)
        assertEquals("UD1A.230803.041", pixel.buildId)
        assertEquals("10822088", pixel.incremental)
        assertEquals("user", pixel.buildType)
        assertEquals("release-keys", pixel.buildTags)

        val galaxy = FingerprintSpooferHook.parseFingerprint(DeviceSpooferPresets.GALAXY_S24_ULTRA.fingerprint)
        assertEquals("UP1A.231005.007", galaxy.buildId)
        assertEquals("S928BXXU1AXB5", galaxy.incremental)
        assertEquals("user", galaxy.buildType)
        assertEquals("release-keys", galaxy.buildTags)
    }

    @Test
    fun getSpoofedSysPropValue_matchesProductBuildAndVerifiedBootWithoutOvermatching() {
        val profile = DeviceSpooferPresets.GALAXY_S24_ULTRA

        // Product & Build properties
        assertEquals("SM-S928B", FingerprintSpooferHook.getSpoofedSysPropValue("ro.product.model", profile))
        assertEquals("SM-S928B", FingerprintSpooferHook.getSpoofedSysPropValue("ro.system.product.model", profile))
        assertEquals("samsung", FingerprintSpooferHook.getSpoofedSysPropValue("ro.product.vendor.brand", profile))
        assertEquals("e3q", FingerprintSpooferHook.getSpoofedSysPropValue("ro.product.odm.device", profile))
        assertEquals("UP1A.231005.007", FingerprintSpooferHook.getSpoofedSysPropValue("ro.build.id", profile))
        assertEquals("UP1A.231005.007", FingerprintSpooferHook.getSpoofedSysPropValue("ro.build.display.id", profile))
        assertEquals("S928BXXU1AXB5", FingerprintSpooferHook.getSpoofedSysPropValue("ro.build.version.incremental", profile))
        assertEquals("34", FingerprintSpooferHook.getSpoofedSysPropValue("ro.build.version.sdk", profile))
        assertEquals("Qualcomm", FingerprintSpooferHook.getSpoofedSysPropValue("ro.soc.manufacturer", profile))

        // Verified boot properties when enabled
        assertEquals("green", FingerprintSpooferHook.getSpoofedSysPropValue("ro.boot.verifiedbootstate", profile))
        assertEquals("1", FingerprintSpooferHook.getSpoofedSysPropValue("ro.boot.flash.locked", profile))
        assertEquals("0", FingerprintSpooferHook.getSpoofedSysPropValue("ro.debuggable", profile))
        assertEquals("release-keys", FingerprintSpooferHook.getSpoofedSysPropValue("ro.build.tags", profile))

        // Verified boot properties disabled -> must not spoof
        val noVbProfile = profile.copy(spoofVerifiedBoot = false)
        assertNull(FingerprintSpooferHook.getSpoofedSysPropValue("ro.boot.verifiedbootstate", noVbProfile))
        assertNull(FingerprintSpooferHook.getSpoofedSysPropValue("ro.debuggable", noVbProfile))

        // Unrelated system properties must NOT be overmatched
        assertNull(FingerprintSpooferHook.getSpoofedSysPropValue("sys.usb.device", profile))
        assertNull(FingerprintSpooferHook.getSpoofedSysPropValue("persist.bluetooth.device", profile))
        assertNull(FingerprintSpooferHook.getSpoofedSysPropValue("gsm.sim.model", profile))
        assertNull(FingerprintSpooferHook.getSpoofedSysPropValue("vendor.audio.device", profile))
    }

    @Test
    fun shouldSkipTarget_excludesSystemZygoteWebviewAndSelf() {
        assertTrue(FingerprintSpooferHook.shouldSkipTarget("android", "system_server"))
        assertTrue(FingerprintSpooferHook.shouldSkipTarget("com.android.systemui", "com.android.systemui"))
        assertTrue(FingerprintSpooferHook.shouldSkipTarget("ox.fzer0x.snakeloader", "ox.fzer0x.snakeloader"))
        assertTrue(FingerprintSpooferHook.shouldSkipTarget("com.example.app", "zygote64"))
        assertTrue(FingerprintSpooferHook.shouldSkipTarget("", ""))
        assertFalse(FingerprintSpooferHook.shouldSkipTarget("com.example.game", "com.example.game"))
    }

    @Test
    fun getProfileFromConfig_respectsEngineFlagMappingsAndDisabledOverrides() {
        val config = SpooferConfigData(
            profiles = DeviceSpooferPresets.ALL_PRESETS,
            packageMappings = mapOf(
                "com.example.mapped" to DeviceSpooferPresets.XIAOMI_14_PRO.profileId,
                "com.example.disabled" to "DISABLED"
            ),
            globalProfileId = DeviceSpooferPresets.GALAXY_S24_ULTRA.profileId,
            isEngineEnabled = true
        )

        assertEquals(
            DeviceSpooferPresets.XIAOMI_14_PRO.profileId,
            FingerprintSpooferHook.getProfileFromConfig(config, "com.example.mapped")?.profileId
        )
        assertNull(FingerprintSpooferHook.getProfileFromConfig(config, "com.example.disabled"))
        assertEquals(
            DeviceSpooferPresets.GALAXY_S24_ULTRA.profileId,
            FingerprintSpooferHook.getProfileFromConfig(config, "com.example.other")?.profileId
        )
        assertNull(FingerprintSpooferHook.getProfileFromConfig(config.copy(isEngineEnabled = false), "com.example.mapped"))
    }

    @Test
    fun generateRandomProfile_producesValidLuhnImeiIccidUnicastMacAndWidevineDrmId() {
        repeat(20) {
            val randomized = DeviceSpooferPresets.generateRandomProfile(DeviceSpooferPresets.PIXEL_8_PRO)

            // 15-digit Luhn-valid IMEI
            assertEquals(15, randomized.imei.length)
            assertTrue("IMEI must be Luhn-valid: ${randomized.imei}", isLuhnValid(randomized.imei))

            // 20-digit Luhn-valid ICCID
            val iccid = randomized.resolvedSimSerialNumber
            assertEquals(20, iccid.length)
            assertTrue("ICCID must be Luhn-valid: $iccid", isLuhnValid(iccid))

            // 15-digit IMSI starting with MCC+MNC
            val imsi = randomized.resolvedImsi
            assertEquals(15, imsi.length)
            assertTrue(imsi.startsWith(randomized.resolvedSimOperator))

            // Valid unicast locally-administered MAC (bit 0 = 0, bit 1 = 1)
            val octets = randomized.macAddress.split(":")
            assertEquals(6, octets.size)
            val firstOctet = octets[0].toInt(16)
            assertEquals("MAC must be unicast (bit 0 == 0)", 0, firstOctet and 0x01)
            assertEquals("MAC must be locally administered (bit 1 == 1)", 0x02, firstOctet and 0x02)

            // 64 hex chars (32 raw bytes) Widevine DRM ID
            assertEquals(64, randomized.drmDeviceId.length)
            assertTrue(randomized.drmDeviceId.all { it in '0'..'9' || it in 'a'..'f' })

            assertNotNull(randomized.simOperatorName)
            assertEquals(2, randomized.resolvedSimCountryIso.length)
        }
    }

    @Test
    fun widevineId_generationAndByteDerivationProduce32Bytes() {
        val id1 = DeviceSpooferPresets.generateRandomWidevineId()
        val id2 = DeviceSpooferPresets.generateRandomWidevineId()
        assertEquals(64, id1.length)
        assertTrue(id1.all { it in '0'..'9' || it in 'a'..'f' })
        assertFalse("Generated Widevine IDs should differ", id1 == id2)

        // Exact 64-hex string decodes directly to 32 raw bytes
        val hexBytes = FingerprintSpooferHook.deriveWidevineDeviceIdBytes(id1)
        assertEquals(32, hexBytes.size)
        assertEquals(id1.substring(0, 2).toInt(16).toByte(), hexBytes[0])
        assertEquals(id1.substring(62, 64).toInt(16).toByte(), hexBytes[31])

        // Arbitrary non-64-hex custom string deterministically hashes to 32 bytes (SHA-256)
        val customBytes1 = FingerprintSpooferHook.deriveWidevineDeviceIdBytes("custom-widevine-seed")
        val customBytes2 = FingerprintSpooferHook.deriveWidevineDeviceIdBytes("custom-widevine-seed")
        assertEquals(32, customBytes1.size)
        assertTrue(customBytes1.contentEquals(customBytes2))
    }

    @Test
    fun nativeHooksToggle_disablesNativeLoadingInJavaOnlyMode() {
        val defaultProfile = DeviceSpooferPresets.PIXEL_8_PRO
        assertTrue(defaultProfile.isNativeHooksEnabled)

        val javaOnlyProfile = defaultProfile.copy(enableNativeHooks = false)
        assertFalse(javaOnlyProfile.isNativeHooksEnabled)

        val allSubTogglesOff = defaultProfile.copy(
            enableNativeHooks = true,
            spoofNativeGpu = false,
            hideProcAndRoot = false,
            spoofVerifiedBoot = false
        )
        assertFalse(allSubTogglesOff.isNativeHooksEnabled)
    }

    private fun isLuhnValid(number: String): Boolean {
        if (number.isEmpty() || !number.all { it.isDigit() }) return false
        var sum = 0
        var doubleIt = false
        for (i in number.indices.reversed()) {
            var digit = number[i] - '0'
            if (doubleIt) {
                digit *= 2
                if (digit > 9) digit -= 9
            }
            sum += digit
            doubleIt = !doubleIt
        }
        return sum % 10 == 0
    }
}
