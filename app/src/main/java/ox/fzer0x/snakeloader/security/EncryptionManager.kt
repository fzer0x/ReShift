package ox.fzer0x.snakeloader.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object EncryptionManager {
    private const val TAG = "EncryptionManager"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "reshift_encryption_key"
    private const val ENCRYPTION_ALGORITHM = KeyProperties.KEY_ALGORITHM_AES
    private const val BLOCK_MODE = KeyProperties.BLOCK_MODE_GCM
    private const val PADDING = KeyProperties.ENCRYPTION_PADDING_NONE
    private const val TRANSFORMATION = "$ENCRYPTION_ALGORITHM/$BLOCK_MODE/$PADDING"
    private const val GCM_IV_LENGTH_BYTES = 12
    private const val GCM_TAG_LENGTH_BITS = 128

    private var keyStore: KeyStore? = null
    @Volatile
    private var isInitialized = false

    @Synchronized
    fun initialize(context: Context) {
        if (isInitialized) return

        try {
            keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply {
                load(null)
            }

            if (!keyStore!!.containsAlias(KEY_ALIAS)) {
                generateKey()
                Log.d(TAG, "Encryption key generated")
            } else {
                Log.d(TAG, "Encryption key loaded from keystore")
            }

            isInitialized = true
        } catch (e: Exception) {
            isInitialized = false
            Log.e(TAG, "Failed to initialize EncryptionManager", e)
        }
    }

    private fun generateKey() {
        try {
            val keyGenerator = KeyGenerator.getInstance(
                ENCRYPTION_ALGORITHM,
                ANDROID_KEYSTORE
            )

            val keyGenSpec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(BLOCK_MODE)
                .setEncryptionPaddings(PADDING)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()

            keyGenerator.init(keyGenSpec)
            keyGenerator.generateKey()

            Log.d(TAG, "AES-256-GCM key generated successfully")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to generate encryption key", e)
            throw SecurityException("Failed to generate encryption key", e)
        }
    }

    /**
     * Encrypts [data] using AES-256-GCM backed by AndroidKeyStore.
     * Never falls back to plaintext: throws [SecurityException] if encryption is unavailable or fails.
     */
    fun encrypt(data: String): String {
        if (!isInitialized) {
            Log.e(TAG, "EncryptionManager not initialized; refusing plaintext fallback")
            throw SecurityException("EncryptionManager is not initialized")
        }

        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val secretKey = getSecretKey()
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)

            val iv = cipher.iv
            if (iv.size != GCM_IV_LENGTH_BYTES) {
                throw SecurityException("Unexpected GCM IV length: ${iv.size}")
            }
            val encryptedBytes = cipher.doFinal(data.toByteArray(Charsets.UTF_8))

            val combined = iv + encryptedBytes
            Base64.getEncoder().encodeToString(combined)
        } catch (e: SecurityException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Encryption failed; refusing plaintext fallback", e)
            throw SecurityException("Failed to encrypt data", e)
        }
    }

    /**
     * Decrypts Base64-encoded AES-256-GCM ciphertext.
     * Throws [SecurityException] if EncryptionManager is not initialized or authentication/decryption fails.
     */
    fun decrypt(encryptedData: String): String {
        if (encryptedData.isEmpty()) return ""
        if (!isInitialized) {
            Log.e(TAG, "EncryptionManager not initialized")
            throw SecurityException("EncryptionManager is not initialized")
        }

        return try {
            val combined = Base64.getDecoder().decode(encryptedData)
            if (combined.size <= GCM_IV_LENGTH_BYTES) {
                throw SecurityException("Invalid ciphertext payload length: ${combined.size}")
            }

            val iv = combined.sliceArray(0 until GCM_IV_LENGTH_BYTES)
            val encryptedBytes = combined.sliceArray(GCM_IV_LENGTH_BYTES until combined.size)

            val cipher = Cipher.getInstance(TRANSFORMATION)
            val secretKey = getSecretKey()
            val gcmSpec = GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, gcmSpec)

            val decryptedBytes = cipher.doFinal(encryptedBytes)
            String(decryptedBytes, Charsets.UTF_8)
        } catch (e: SecurityException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Decryption failed: ${e.message}")
            throw SecurityException("Failed to decrypt data", e)
        }
    }

    /**
     * Convenience wrapper that returns null instead of throwing when decryption fails
     * (e.g. legacy plaintext entry or invalidated keystore key).
     */
    fun decryptOrNull(encryptedData: String): String? {
        if (encryptedData.isEmpty()) return ""
        return try {
            decrypt(encryptedData)
        } catch (e: SecurityException) {
            Log.w(TAG, "decryptOrNull failed: ${e.message}")
            null
        }
    }

    private fun getSecretKey(): SecretKey {
        return try {
            val ks = keyStore ?: throw SecurityException("KeyStore is not loaded")
            val secretKeyEntry = ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
                ?: throw SecurityException("Secret key entry not found for alias $KEY_ALIAS")
            secretKeyEntry.secretKey
        } catch (e: SecurityException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get secret key", e)
            throw SecurityException("Failed to get secret key", e)
        }
    }

    fun isAvailable(): Boolean = isInitialized

    fun encryptBoolean(value: Boolean): String {
        return encrypt(value.toString())
    }

    fun decryptBoolean(encryptedData: String): Boolean {
        return decryptOrNull(encryptedData)?.toBooleanStrictOrNull() ?: false
    }

    fun encryptInt(value: Int): String {
        return encrypt(value.toString())
    }

    fun decryptInt(encryptedData: String): Int {
        return decryptOrNull(encryptedData)?.toIntOrNull() ?: 0
    }

    fun migrateToEncrypted(plaintext: String, isAlreadyEncrypted: Boolean = false): String {
        if (isAlreadyEncrypted) return plaintext
        return encrypt(plaintext)
    }

    @Synchronized
    fun deleteKey() {
        try {
            keyStore?.deleteEntry(KEY_ALIAS)
            isInitialized = false
            Log.d(TAG, "Encryption key deleted")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to delete encryption key", e)
        }
    }
}
