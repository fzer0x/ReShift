package ox.fzer0x.snakeloader.patcher

import com.android.apksig.ApkSigner
import com.android.apksig.ApkVerifier
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class CustomKeystoreConfig(
    val keystoreFile: File,
    val storePassword: String,
    val keyAlias: String = "",
    val keyPassword: String = ""
)

/**
 * APK Signing options following Android's APK Signature Scheme v2/v3 specification
 * (https://source.android.com/docs/security/features/apksigning/v2).
 */
data class ApkSigningOptions(
    val v1Enabled: Boolean = false,
    val v2Enabled: Boolean = true,
    val v3Enabled: Boolean = true,
    val minSdkVersion: Int = 24,
    val customKeystore: CustomKeystoreConfig? = null
)

/**
 * Low-level parsed structure of the APK Signing Block located immediately before the ZIP Central Directory.
 */
data class ApkSigningBlockInfo(
    val blockOffset: Long,
    val blockSize: Long,
    val centralDirOffset: Long,
    val eocdOffset: Long,
    val blockIds: List<Int>
) {
    val hasV2Block: Boolean get() = ApkSignerHelper.APK_SIG_SCHEME_V2_BLOCK_ID in blockIds
    val hasV3Block: Boolean get() = ApkSignerHelper.APK_SIG_SCHEME_V3_BLOCK_ID in blockIds

    fun describeBlockIds(): List<String> = blockIds.map { id ->
        val hex = "0x${Integer.toHexString(id).uppercase(Locale.US)}"
        when (id) {
            ApkSignerHelper.APK_SIG_SCHEME_V2_BLOCK_ID -> "v2 ($hex)"
            ApkSignerHelper.APK_SIG_SCHEME_V3_BLOCK_ID -> "v3 ($hex)"
            ApkSignerHelper.APK_SIG_SCHEME_V31_BLOCK_ID -> "v3.1 ($hex)"
            else -> hex
        }
    }
}

/**
 * Full cryptographic & structural verification report for an APK (v1, v2, v3 + APK Signing Block).
 */
data class ApkSignatureReport(
    val isVerified: Boolean,
    val v1Verified: Boolean,
    val v2Verified: Boolean,
    val v3Verified: Boolean,
    val signingBlockInfo: ApkSigningBlockInfo?,
    val signerSubjectDn: String?,
    val certSha256Fingerprint: String?,
    val errors: List<String>,
    val warnings: List<String>
) {
    fun formatSchemeSummary(): String {
        val parts = mutableListOf<String>()
        if (v1Verified) parts.add("v1")
        if (v2Verified) parts.add("v2")
        if (v3Verified) parts.add("v3")
        return if (parts.isEmpty()) "Unsigned / Invalid" else parts.joinToString(" + ")
    }
}

/**
 * Self-contained APK v1 + v2 + v3 signer & verifier implementing Android's APK Signature Scheme v2
 * specification (APK Signing Block `APK Sig Block 42`, block ID `0x7109871a`, 1 MB chunk-tree digests,
 * rollback protection) using Google's official `apksig` library and a locally persisted RSA-2048
 * PKCS12 keystore (pure-Kotlin ASN.1/DER X.509v3 certificate generation, zero BouncyCastle dependency).
 */
object ApkSignerHelper {

    private const val KEY_ALIAS = "reshift_patcher"
    private const val KEY_PASSWORD = "reshift_patcher_key"

    /** 16-byte magic at the end of the APK Signing Block (Android v2 spec). */
    val APK_SIG_BLOCK_MAGIC: ByteArray = "APK Sig Block 42".toByteArray(Charsets.US_ASCII)
    const val APK_SIG_SCHEME_V2_BLOCK_ID: Int = 0x7109871A
    const val APK_SIG_SCHEME_V3_BLOCK_ID: Int = -0x0FAC9740 // 0xF05368C0
    const val APK_SIG_SCHEME_V31_BLOCK_ID: Int = 0x1B93AD61
    private const val ZIP_EOCD_SIG: Int = 0x06054B50

    data class SigningMaterial(
        val privateKey: PrivateKey,
        val certificate: X509Certificate,
        val certificateChain: List<X509Certificate> = listOf(certificate),
        val resolvedAlias: String = KEY_ALIAS
    )

    /**
     * Loads a user-supplied `.p12`, `.pfx`, `.jks`, or `.bks` keystore, auto-detecting keystore
     * type and private-key alias when `keyAlias` is blank.
     */
    fun loadCustomSigningMaterial(config: CustomKeystoreConfig): SigningMaterial {
        require(config.keystoreFile.exists() && config.keystoreFile.isFile) {
            "Custom keystore file does not exist: ${config.keystoreFile.absolutePath}"
        }
        val storePass = config.storePassword.toCharArray()
        val keyPass = (config.keyPassword.ifEmpty { config.storePassword }).toCharArray()
        val ext = config.keystoreFile.extension.lowercase(Locale.US)
        val typesToTry = when (ext) {
            "p12", "pfx" -> listOf("PKCS12", "JKS", "BKS")
            "bks" -> listOf("BKS", "PKCS12", "JKS")
            else -> listOf("JKS", "PKCS12", "BKS")
        }

        var loadedKs: KeyStore? = null
        var lastErr: Throwable? = null
        for (ksType in typesToTry) {
            val res = runCatching {
                val ks = KeyStore.getInstance(ksType)
                FileInputStream(config.keystoreFile).use { ks.load(it, storePass) }
                ks
            }
            if (res.isSuccess) {
                loadedKs = res.getOrThrow()
                break
            } else {
                lastErr = res.exceptionOrNull()
            }
        }
        val ks = loadedKs ?: throw IllegalArgumentException(
            "Could not open keystore '${config.keystoreFile.name}' (check password/format): ${lastErr?.message}"
        )

        val alias = config.keyAlias.trim().takeIf { it.isNotBlank() }
            ?: ks.aliases().toList().firstOrNull { ks.isKeyEntry(it) }
            ?: throw IllegalArgumentException("No private key entry found in keystore '${config.keystoreFile.name}'.")

        val key = ks.getKey(alias, keyPass) as? PrivateKey
            ?: throw IllegalArgumentException("Private key not found for alias '$alias' (check key password).")
        val chain = ks.getCertificateChain(alias)
            ?.mapNotNull { it as? X509Certificate }
            ?.takeIf { it.isNotEmpty() }
            ?: listOfNotNull(ks.getCertificate(alias) as? X509Certificate)
        require(chain.isNotEmpty()) { "No X.509 certificate found for alias '$alias'." }

        return SigningMaterial(
            privateKey = key,
            certificate = chain.first(),
            certificateChain = chain,
            resolvedAlias = alias
        )
    }

    /**
     * Validates a custom keystore and returns a human-readable summary (`alias • subject • SHA-256`).
     */
    fun validateCustomKeystore(config: CustomKeystoreConfig): Result<String> = runCatching {
        val mat = loadCustomSigningMaterial(config)
        val digest = MessageDigest.getInstance("SHA-256").digest(mat.certificate.encoded)
        val fp = digest.joinToString(":") { "%02X".format(Locale.US, it) }
        "Alias '${mat.resolvedAlias}' • ${mat.certificate.subjectX500Principal.name} • SHA-256 ${fp.take(23)}..."
    }

    /**
     * Loads the persistent PKCS12 keystore from [keystoreFile], generating a fresh RSA-2048
     * self-signed X.509v3 certificate on first run.
     */
    fun getOrCreateSigningMaterial(keystoreFile: File): SigningMaterial {
        val passwordChars = KEY_PASSWORD.toCharArray()
        if (keystoreFile.exists() && keystoreFile.length() > 0L) {
            runCatching {
                val ks = KeyStore.getInstance("PKCS12")
                FileInputStream(keystoreFile).use { ks.load(it, passwordChars) }
                val key = ks.getKey(KEY_ALIAS, passwordChars) as? PrivateKey
                val cert = ks.getCertificate(KEY_ALIAS) as? X509Certificate
                if (key != null && cert != null) {
                    return SigningMaterial(key, cert)
                }
            }
        }

        val generated = generateSelfSignedRsaMaterial()
        keystoreFile.parentFile?.mkdirs()
        runCatching {
            val ks = KeyStore.getInstance("PKCS12")
            ks.load(null, passwordChars)
            ks.setKeyEntry(KEY_ALIAS, generated.privateKey, passwordChars, arrayOf(generated.certificate))
            FileOutputStream(keystoreFile).use { ks.store(it, passwordChars) }
        }
        return generated
    }

    /**
     * Signs [inputApk] -> [outputApk] using APK Signature Scheme v1/v2/v3 as specified in [options].
     * Enforces v2 signing (`0x7109871a`) + v1 rollback protection header (`X-Android-APK-Signed`) when enabled.
     */
    fun signApk(
        inputApk: File,
        outputApk: File,
        keystoreFile: File,
        options: ApkSigningOptions = ApkSigningOptions()
    ) {
        require(options.v1Enabled || options.v2Enabled || options.v3Enabled) {
            "At least one APK signature scheme (v1, v2, or v3) must be enabled"
        }
        val material = options.customKeystore?.let { loadCustomSigningMaterial(it) }
            ?: getOrCreateSigningMaterial(keystoreFile)
        val signerConfig = ApkSigner.SignerConfig.Builder(
            material.resolvedAlias,
            material.privateKey,
            material.certificateChain
        ).build()

        outputApk.parentFile?.mkdirs()
        if (outputApk.exists()) outputApk.delete()

        val signer = ApkSigner.Builder(listOf(signerConfig))
            .setInputApk(inputApk)
            .setOutputApk(outputApk)
            .setMinSdkVersion(options.minSdkVersion)
            .setV1SigningEnabled(options.v1Enabled)
            .setV2SigningEnabled(options.v2Enabled)
            .setV3SigningEnabled(options.v3Enabled)
            .build()

        signer.sign()
    }

    /**
     * Parses the binary APK Signing Block (`"APK Sig Block 42"`) located immediately before the
     * ZIP Central Directory according to the Android APK Signature Scheme v2 specification.
     *
     * Layout:
     * - `uint64` size of block (excluding this 8-byte field)
     * - sequence of `(uint64 pairLength, uint32 id, bytes value)` pairs
     * - `uint64` size of block (must match header size)
     * - 16-byte magic `"APK Sig Block 42"`
     */
    fun inspectApkSigningBlock(apkFile: File): ApkSigningBlockInfo? {
        if (!apkFile.exists() || !apkFile.isFile || apkFile.length() < 64L) return null
        return runCatching {
            RandomAccessFile(apkFile, "r").use { raf ->
                val fileLen = raf.length()
                val tailLen = minOf(fileLen, 65535L + 22L).toInt()
                val tailStart = fileLen - tailLen
                val tail = ByteArray(tailLen)
                raf.seek(tailStart)
                raf.readFully(tail)
                val tbb = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)

                // Locate ZIP End of Central Directory (EOCD)
                var eocdRel = -1
                for (i in (tailLen - 22) downTo 0) {
                    if (tbb.getInt(i) == ZIP_EOCD_SIG) {
                        val commentLen = tbb.getShort(i + 20).toInt() and 0xFFFF
                        if (i + 22 + commentLen == tailLen) {
                            eocdRel = i
                            break
                        }
                    }
                }
                if (eocdRel < 0) return@use null

                val eocdOffset = tailStart + eocdRel
                val cdOffset = tbb.getInt(eocdRel + 16).toLong() and 0xFFFFFFFFL
                if (cdOffset < 32L || cdOffset > eocdOffset) return@use null

                // Read 24-byte footer immediately before Central Directory: [uint64 size][16-byte magic]
                val footer = ByteArray(24)
                raf.seek(cdOffset - 24L)
                raf.readFully(footer)
                for (m in APK_SIG_BLOCK_MAGIC.indices) {
                    if (footer[8 + m] != APK_SIG_BLOCK_MAGIC[m]) return@use null
                }

                val fbb = ByteBuffer.wrap(footer).order(ByteOrder.LITTLE_ENDIAN)
                val footerBlockSize = fbb.getLong(0)
                if (footerBlockSize < 24L || footerBlockSize > cdOffset - 8L) return@use null

                val totalBlockSize = footerBlockSize + 8L
                val blockOffset = cdOffset - totalBlockSize
                if (blockOffset < 0L) return@use null

                // Read entire signing block (typically a few KB) and verify mirrored header size
                if (totalBlockSize > 16L * 1024L * 1024L) return@use null
                val blockBytes = ByteArray(totalBlockSize.toInt())
                raf.seek(blockOffset)
                raf.readFully(blockBytes)
                val bbb = ByteBuffer.wrap(blockBytes).order(ByteOrder.LITTLE_ENDIAN)

                val headerBlockSize = bbb.getLong(0)
                if (headerBlockSize != footerBlockSize) return@use null

                val ids = mutableListOf<Int>()
                var pos = 8
                val pairsEnd = blockBytes.size - 24
                while (pos + 12 <= pairsEnd) {
                    val pairLen = bbb.getLong(pos)
                    pos += 8
                    if (pairLen < 4L || pos + pairLen > pairsEnd) break
                    val id = bbb.getInt(pos)
                    ids.add(id)
                    pos += pairLen.toInt()
                }

                ApkSigningBlockInfo(
                    blockOffset = blockOffset,
                    blockSize = totalBlockSize,
                    centralDirOffset = cdOffset,
                    eocdOffset = eocdOffset,
                    blockIds = ids
                )
            }
        }.getOrNull()
    }

    /**
     * Performs full cryptographic verification of [apkFile] across APK Signature Schemes v1, v2, and v3
     * (including 1 MB chunk-tree digests, EOCD/CD integrity, and v1-to-v2 rollback protection).
     */
    fun verifyApkSignature(
        apkFile: File,
        minCheckedSdk: Int = 24,
        maxCheckedSdk: Int = 35
    ): ApkSignatureReport {
        val blockInfo = inspectApkSigningBlock(apkFile)
        return runCatching {
            val result = ApkVerifier.Builder(apkFile)
                .setMinCheckedPlatformVersion(minCheckedSdk)
                .setMaxCheckedPlatformVersion(maxCheckedSdk)
                .build()
                .verify()

            val primaryCert = result.signerCertificates.firstOrNull()
            val subjectDn = primaryCert?.subjectX500Principal?.name
            val sha256 = primaryCert?.encoded?.let { der ->
                MessageDigest.getInstance("SHA-256").digest(der)
                    .joinToString(":") { b -> String.format(Locale.US, "%02X", b.toInt() and 0xFF) }
            }

            ApkSignatureReport(
                isVerified = result.isVerified,
                v1Verified = result.isVerifiedUsingV1Scheme,
                v2Verified = result.isVerifiedUsingV2Scheme,
                v3Verified = result.isVerifiedUsingV3Scheme,
                signingBlockInfo = blockInfo,
                signerSubjectDn = subjectDn,
                certSha256Fingerprint = sha256,
                errors = result.allErrors.map { it.toString() },
                warnings = result.warnings.map { it.toString() }
            )
        }.getOrElse { e ->
            ApkSignatureReport(
                isVerified = false,
                v1Verified = false,
                v2Verified = false,
                v3Verified = false,
                signingBlockInfo = blockInfo,
                signerSubjectDn = null,
                certSha256Fingerprint = null,
                errors = listOf(e.message ?: e::class.java.simpleName),
                warnings = emptyList()
            )
        }
    }

    /**
     * Generates a standard RSA-2048 SHA256withRSA self-signed X.509v3 certificate using minimal
     * ASN.1 DER encoding (works identically on Android API 29+ and JVM unit tests).
     */
    internal fun generateSelfSignedRsaMaterial(): SigningMaterial {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048, SecureRandom())
        val keyPair = kpg.generateKeyPair()

        val now = System.currentTimeMillis()
        val notBefore = Date(now - 24L * 60 * 60 * 1000)
        val notAfter = Date(now + 25L * 365 * 24 * 60 * 60 * 1000)

        // OIDs: sha256WithRSAEncryption = 1.2.840.113549.1.1.11
        val sha256WithRsaAlgId = derSequence(
            derOid(intArrayOf(1, 2, 840, 113549, 1, 1, 11)),
            derNull()
        )

        val subject = buildDn(cn = "ReShift Patcher", org = "ReShift", country = "DE")
        val serial = BigInteger(63, SecureRandom()).abs().max(BigInteger.ONE)

        val tbsCertificate = derSequence(
            derExplicitTag(0, derInteger(BigInteger.valueOf(2))), // v3 (2)
            derInteger(serial),
            sha256WithRsaAlgId,
            subject, // issuer == subject (self-signed)
            derSequence(derUtcOrGenTime(notBefore), derUtcOrGenTime(notAfter)),
            subject,
            keyPair.public.encoded // SubjectPublicKeyInfo (already DER-encoded)
        )

        val sig = Signature.getInstance("SHA256withRSA")
        sig.initSign(keyPair.private)
        sig.update(tbsCertificate)
        val signatureBytes = sig.sign()

        val fullCertDer = derSequence(
            tbsCertificate,
            sha256WithRsaAlgId,
            derBitString(signatureBytes)
        )

        val certFactory = CertificateFactory.getInstance("X.509")
        val cert = certFactory.generateCertificate(ByteArrayInputStream(fullCertDer)) as X509Certificate
        return SigningMaterial(keyPair.private, cert)
    }

    private fun buildDn(cn: String, org: String, country: String): ByteArray {
        fun rdn(oid: IntArray, value: String, printable: Boolean = false): ByteArray {
            val tag = if (printable) 0x13 else 0x0C // PrintableString vs UTF8String
            val valueDer = derWrap(tag, value.toByteArray(Charsets.UTF_8))
            return derSet(derSequence(derOid(oid), valueDer))
        }
        return derSequence(
            rdn(intArrayOf(2, 5, 4, 6), country, printable = true),
            rdn(intArrayOf(2, 5, 4, 10), org),
            rdn(intArrayOf(2, 5, 4, 3), cn)
        )
    }

    private fun derUtcOrGenTime(date: Date): ByteArray {
        val fmt = SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val genTime = fmt.format(date)
        return derWrap(0x18, genTime.toByteArray(Charsets.US_ASCII)) // GeneralizedTime
    }

    private fun derSequence(vararg items: ByteArray): ByteArray = derWrap(0x30, concat(*items))
    private fun derSet(vararg items: ByteArray): ByteArray = derWrap(0x31, concat(*items))
    private fun derExplicitTag(tagNumber: Int, content: ByteArray): ByteArray = derWrap(0xA0 or tagNumber, content)
    private fun derNull(): ByteArray = byteArrayOf(0x05, 0x00)
    private fun derInteger(value: BigInteger): ByteArray = derWrap(0x02, value.toByteArray())

    private fun derBitString(bytes: ByteArray): ByteArray {
        val content = ByteArray(bytes.size + 1)
        content[0] = 0x00 // 0 unused bits
        System.arraycopy(bytes, 0, content, 1, bytes.size)
        return derWrap(0x03, content)
    }

    private fun derOid(components: IntArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(components[0] * 40 + components[1])
        for (i in 2 until components.size) {
            var v = components[i]
            val stack = IntArray(5)
            var len = 0
            stack[len++] = v and 0x7F
            v = v ushr 7
            while (v > 0) {
                stack[len++] = (v and 0x7F) or 0x80
                v = v ushr 7
            }
            for (j in len - 1 downTo 0) out.write(stack[j])
        }
        return derWrap(0x06, out.toByteArray())
    }

    private fun derWrap(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val len = content.size
        when {
            len < 0x80 -> out.write(len)
            len <= 0xFF -> {
                out.write(0x81)
                out.write(len)
            }
            len <= 0xFFFF -> {
                out.write(0x82)
                out.write((len ushr 8) and 0xFF)
                out.write(len and 0xFF)
            }
            else -> {
                out.write(0x83)
                out.write((len ushr 16) and 0xFF)
                out.write((len ushr 8) and 0xFF)
                out.write(len and 0xFF)
            }
        }
        out.write(content)
        return out.toByteArray()
    }

    private fun concat(vararg arrays: ByteArray): ByteArray {
        val total = arrays.sumOf { it.size }
        val out = ByteArray(total)
        var pos = 0
        for (a in arrays) {
            System.arraycopy(a, 0, out, pos, a.size)
            pos += a.size
        }
        return out
    }
}
