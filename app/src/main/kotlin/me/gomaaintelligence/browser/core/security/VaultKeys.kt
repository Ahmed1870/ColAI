package me.gomaaintelligence.browser.core.security

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Log
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Android KeyStore keys behind the vault.
 *
 * Two separate keys, two separate jobs:
 * 1. Wrap key (AES-256-GCM, no user auth): encrypts Argon2id PIN verifiers
 *    so an extracted preferences file cannot be brute-forced offline. The
 *    key never leaves KeyStore (TEE/StrongBox where available).
 * 2. Biometric key (AES-256-GCM, user-authentication required per use,
 *    BIOMETRIC_STRONG): encrypts a random vault token. Unlocking requires
 *    a BiometricPrompt CryptoObject cipher — the biometric is bound to the
 *    cryptography, not just to showing/hiding UI. Enrolling a new biometric
 *    invalidates the key, forcing PIN fallback and re-enrolment.
 */
object VaultKeys {

    private const val TAG = "VaultKeys"
    private const val WRAP_ALIAS = "monzoma_vault_wrap_v1"
    private const val BIOMETRIC_ALIAS = "monzoma_vault_biometric_v1"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"

    // -- Verifier wrap ------------------------------------------------------

    /**
     * AES-256-GCM wrap of Argon2id verifiers under a KeyStore key (no user
     * auth: PIN verification itself must work without biometrics). An
     * extracted preferences file holds only ciphertext, so the short PIN
     * cannot be brute-forced offline. Null if KeyStore is unusable; records
     * then fall back to raw Argon2id — still hashed, never plaintext.
     */
    fun verifierWrapper(): PinVault.VerifierWrapper? {
        return try {
            val key = getOrCreateWrapKey()
            object : PinVault.VerifierWrapper {
                override fun wrap(hash: ByteArray): ByteArray {
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(Cipher.ENCRYPT_MODE, key)
                    val iv = cipher.iv
                    return byteArrayOf(iv.size.toByte()) + iv + cipher.doFinal(hash)
                }

                override fun unwrap(stored: ByteArray): ByteArray? {
                    return try {
                        val ivLength = stored[0].toInt()
                        val iv = stored.copyOfRange(1, 1 + ivLength)
                        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
                        cipher.doFinal(stored.copyOfRange(1 + ivLength, stored.size))
                    } catch (e: Exception) {
                        Log.e(TAG, "Verifier unwrap failed", e)
                        null
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "KeyStore wrap unavailable; PIN records use raw Argon2id", e)
            null
        }
    }

    private fun getOrCreateWrapKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getEntry(WRAP_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let {
            return it.secretKey
        }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                WRAP_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    // -- Biometric-bound token ----------------------------------------------

    /** Result of preparing a biometric unlock. */
    sealed interface BiometricPrepare {
        /** Cipher ready to hand to BiometricPrompt as a CryptoObject. */
        class Ready(val cipher: Cipher) : BiometricPrepare

        /** Key was invalidated (new biometric enrolled); PIN fallback + re-enrol. */
        data object KeyInvalidated : BiometricPrepare

        /** No enrolled token / key yet. */
        data object NotEnrolled : BiometricPrepare

        /** Unexpected failure; [reason] is for logs, UI shows PIN fallback. */
        data class Failed(val reason: String) : BiometricPrepare
    }

    /**
     * Enrol: create the biometric key and encrypt [token].
     * Returns iv+ciphertext to persist, or null on failure. Encryption does
     * not need user auth; every decryption does.
     */
    fun enrolBiometricToken(token: ByteArray): ByteArray? {
        return try {
            deleteBiometricKey()
            val key = createBiometricKey()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(token)
            // Layout: 1 byte iv length || iv || ciphertext
            byteArrayOf(iv.size.toByte()) + iv + ciphertext
        } catch (e: Exception) {
            Log.e(TAG, "Biometric enrolment failed", e)
            null
        }
    }

    /**
     * Prepare a decryption cipher for BiometricPrompt. The returned cipher
     * only works after a successful strong-biometric authentication.
     */
    fun prepareBiometricUnlock(stored: ByteArray?): BiometricPrepare {
        if (stored == null || stored.isEmpty()) return BiometricPrepare.NotEnrolled
        return try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val key = (keyStore.getEntry(BIOMETRIC_ALIAS, null) as? KeyStore.SecretKeyEntry)
                ?.secretKey ?: return BiometricPrepare.NotEnrolled
            val ivLength = stored[0].toInt()
            if (ivLength <= 0 || stored.size <= 1 + ivLength) {
                return BiometricPrepare.Failed("corrupt stored token")
            }
            val iv = stored.copyOfRange(1, 1 + ivLength)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            BiometricPrepare.Ready(cipher)
        } catch (_: KeyPermanentlyInvalidatedException) {
            BiometricPrepare.KeyInvalidated
        } catch (e: Exception) {
            Log.e(TAG, "Biometric prepare failed", e)
            BiometricPrepare.Failed(e.javaClass.simpleName)
        }
    }

    /**
     * Complete unlock with the authenticated [cipher] from the prompt result.
     * Returns the decrypted token, or null if it does not match [expected].
     */
    fun completeBiometricUnlock(
        cipher: Cipher,
        stored: ByteArray,
        expected: ByteArray
    ): Boolean {
        return try {
            val ivLength = stored[0].toInt()
            val ciphertext = stored.copyOfRange(1 + ivLength, stored.size)
            val token = cipher.doFinal(ciphertext)
            val matches = java.security.MessageDigest.isEqual(token, expected)
            token.fill(0)
            matches
        } catch (e: Exception) {
            Log.e(TAG, "Biometric unlock completion failed", e)
            false
        }
    }

    fun deleteBiometricKey() {
        try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(BIOMETRIC_ALIAS)) {
                keyStore.deleteEntry(BIOMETRIC_ALIAS)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Deleting biometric key failed", e)
        }
    }

    private fun createBiometricKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val builder = KeyGenParameterSpec.Builder(
            BIOMETRIC_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Per-use strong biometric only; no PIN/pattern fallback at key level.
            builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        } else {
            @Suppress("DEPRECATION")
            builder.setUserAuthenticationValidityDurationSeconds(-1)
        }
        generator.init(builder.build())
        return generator.generateKey()
    }
}
