package ox.fzer0x.snakeloader.spoofer

import com.google.gson.annotations.SerializedName
import java.util.UUID

/**
 * Data model representing a comprehensive hardware fingerprint profile used by the ReShift Spoofer engine.
 */
data class DeviceProfile(
    @SerializedName("profileId") val profileId: String = UUID.randomUUID().toString(),
    @SerializedName("name") val name: String = "Custom Profile",
    @SerializedName("brand") val brand: String = "google",
    @SerializedName("manufacturer") val manufacturer: String = "Google",
    @SerializedName("model") val model: String = "Pixel 8 Pro",
    @SerializedName("product") val product: String = "husky",
    @SerializedName("device") val device: String = "husky",
    @SerializedName("board") val board: String = "husky",
    @SerializedName("hardware") val hardware: String = "zuma",
    @SerializedName("fingerprint") val fingerprint: String = "google/husky/husky:14/UD1A.230803.041/10822088:user/release-keys",
    @SerializedName("serial") val serial: String = "8B1X100001",
    @SerializedName("androidId") val androidId: String = "a1b2c3d4e5f60708",
    @SerializedName("gsfId") val gsfId: String = "3a1b2c3d4e5f6789",
    @SerializedName("advertisingId") val advertisingId: String = "38400000-8cf0-11bd-b23e-10b96e40000d",
    @SerializedName("imei") val imei: String = "354123456789012",
    @SerializedName("macAddress") val macAddress: String = "02:00:00:00:00:00",
    @SerializedName("releaseVersion") val releaseVersion: String = "14",
    @SerializedName("sdkInt") val sdkInt: Int = 34,
    @SerializedName("securityPatch") val securityPatch: String = "2024-05-05",
    @SerializedName("glVendor") val glVendor: String = "ARM",
    @SerializedName("glRenderer") val glRenderer: String = "Mali-G715",
    @SerializedName("drmDeviceId") val drmDeviceId: String = "0123456789abcdef",
    @SerializedName("isGlobal") val isGlobal: Boolean = false,
    @SerializedName("targetPackages") val targetPackages: List<String> = emptyList(),
    @SerializedName("enableNativeHooks") val enableNativeHooks: Boolean? = true,
    @SerializedName("spoofNativeGpu") val spoofNativeGpu: Boolean? = true,
    @SerializedName("hideProcAndRoot") val hideProcAndRoot: Boolean? = true,
    @SerializedName("spoofVerifiedBoot") val spoofVerifiedBoot: Boolean? = true,
    @SerializedName("spoofWidevineId") val spoofWidevineId: Boolean? = true,
    @SerializedName("widevineSecurityLevel") val widevineSecurityLevel: String? = "L1",
    @SerializedName("widevineSystemId") val widevineSystemId: String? = null,
    @SerializedName("simOperator") val simOperator: String? = "310260",
    @SerializedName("simOperatorName") val simOperatorName: String? = "T-Mobile",
    @SerializedName("simCountryIso") val simCountryIso: String? = "us",
    @SerializedName("simSerialNumber") val simSerialNumber: String? = null,
    @SerializedName("phoneNumber") val phoneNumber: String? = null
) {
    val isNativeGpuSpoofEnabled: Boolean get() = spoofNativeGpu != false
    val isProcAndRootHidingEnabled: Boolean get() = hideProcAndRoot != false
    val isVerifiedBootSpoofEnabled: Boolean get() = spoofVerifiedBoot != false
    val isNativeHooksEnabled: Boolean
        get() = enableNativeHooks != false &&
            (isNativeGpuSpoofEnabled || isProcAndRootHidingEnabled || isVerifiedBootSpoofEnabled)
    val isWidevineSpoofEnabled: Boolean get() = spoofWidevineId != false

    val resolvedWidevineSecurityLevel: String
        get() = widevineSecurityLevel?.uppercase()?.takeIf { it == "L1" || it == "L3" } ?: "L1"

    val resolvedWidevineSystemId: String?
        get() = widevineSystemId?.trim()?.takeIf { it.isNotEmpty() }

    val resolvedSimOperator: String
        get() = simOperator?.filter { it.isDigit() }?.takeIf { it.length in 5..6 } ?: "310260"

    val resolvedSimOperatorName: String
        get() = simOperatorName?.takeIf { it.isNotBlank() } ?: "T-Mobile"

    val resolvedSimCountryIso: String
        get() = simCountryIso?.lowercase()?.takeIf { it.length == 2 } ?: "us"

    val resolvedImsi: String
        get() {
            val op = resolvedSimOperator
            val msinLen = (15 - op.length).coerceAtLeast(9)
            val imeiDigits = imei.filter { it.isDigit() }
            return op + imeiDigits.takeLast(msinLen).padStart(msinLen, '0')
        }

    val resolvedSimSerialNumber: String
        get() = simSerialNumber?.takeIf { it.isNotBlank() } ?: run {
            val cc = if (resolvedSimCountryIso == "de") "49" else "01"
            val imeiDigits = imei.filter { it.isDigit() }.padEnd(14, '0')
            "89$cc" + resolvedSimOperator.take(4).padEnd(4, '0') + imeiDigits.take(12)
        }

    val resolvedPhoneNumber: String
        get() = phoneNumber?.takeIf { it.isNotBlank() } ?: run {
            val digits = imei.filter { it.isDigit() }.takeLast(7).padStart(7, '0')
            if (resolvedSimCountryIso == "de") "+49170$digits" else "+1555$digits"
        }
}
