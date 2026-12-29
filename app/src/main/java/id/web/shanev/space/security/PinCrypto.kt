package id.web.shanev.space.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * App-lock PIN protection.
 *
 * The PIN itself is never stored. What is stored is a salted SHA-256 hash of
 * the PIN, encrypted with an AES-256-GCM key that lives in the Android
 * Keystore and never leaves it. Verifying a PIN decrypts the stored hash and
 * compares in constant time.
 */
object PinCrypto {

    private const val KEY_ALIAS = "shanev_space_pin_key"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    /** Returns the encrypted verifier to persist, for a newly chosen PIN. */
    fun createVerifier(pin: String): String {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val hash = hash(pin, salt)
        val plaintext = salt + hash
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val ciphertext = cipher.doFinal(plaintext)
        val combined = cipher.iv + ciphertext
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    fun verify(pin: String, encryptedVerifier: String?): Boolean {
        if (encryptedVerifier.isNullOrBlank()) return false
        return runCatching {
            val combined = Base64.decode(encryptedVerifier, Base64.NO_WRAP)
            val iv = combined.copyOfRange(0, 12)
            val ciphertext = combined.copyOfRange(12, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            val plaintext = cipher.doFinal(ciphertext)
            val salt = plaintext.copyOfRange(0, 16)
            val expectedHash = plaintext.copyOfRange(16, plaintext.size)
            val actualHash = hash(pin, salt)
            MessageDigest.isEqual(expectedHash, actualHash)
        }.getOrDefault(false)
    }

    private fun hash(pin: String, salt: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(salt)
        // Stretch a little; a 4-6 digit PIN is a convenience lock, and the
        // Keystore encryption is the real protection for the stored value.
        var result = digest.digest(pin.toByteArray(Charsets.UTF_8))
        repeat(10_000) {
            result = MessageDigest.getInstance("SHA-256").digest(result + salt)
        }
        return result
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let {
            return it.secretKey
        }
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore"
        )
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }
}
