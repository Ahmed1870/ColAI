package me.gomaaintelligence.browser.core.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import javax.crypto.AEADBadTagException

class BackupManagerTest {

    @Test
    fun testAes256GcmRoundTripEncryptionAndDecryption() {
        val originalPlaintext = "{\"version\":3,\"app\":\"Monzoma\",\"sessions\":[{\"id\":\"s1\"}]}"
        val password = "StrongMasterPassword123!"

        val encryptedEnvelope = BackupManager.encryptString(originalPlaintext, password)
        assertTrue(encryptedEnvelope.isNotEmpty())
        assertNotEquals(originalPlaintext, encryptedEnvelope)

        val decryptedString = BackupManager.decryptString(encryptedEnvelope, password)
        assertEquals(originalPlaintext, decryptedString)
    }

    @Test
    fun testDecryptionFailsWithWrongPassword() {
        val originalPlaintext = "{\"secret\":\"session_tokens\"}"
        val correctPassword = "CorrectPassword456"
        val wrongPassword = "WrongPassword789"

        val encryptedEnvelope = BackupManager.encryptString(originalPlaintext, correctPassword)

        try {
            BackupManager.decryptString(encryptedEnvelope, wrongPassword)
            fail("Expected decryption with wrong password to throw an Exception")
        } catch (e: Exception) {
            // Tampered tag or incorrect password triggers authentication tag verification failure
            assertTrue(e is AEADBadTagException || e is java.security.GeneralSecurityException || e.message?.contains("tag", ignoreCase = true) == true)
        }
    }

    @Test
    fun testCorruptedPayloadFailsDecryption() {
        val originalPlaintext = "ValidPayload"
        val password = "Password"

        val encryptedEnvelope = BackupManager.encryptString(originalPlaintext, password)
        // Corrupt the ciphertext body inside the JSON envelope (handle both compact and spaced JSON)
        val corruptedEnvelope = encryptedEnvelope
            .replace("\"ciphertext\":\"", "\"ciphertext\":\"AAAA")
            .replace("\"ciphertext\": \"", "\"ciphertext\": \"AAAA\"")

        try {
            BackupManager.decryptString(corruptedEnvelope, password)
            fail("Expected corrupted payload to fail decryption")
        } catch (_: Exception) {
            // Successfully detected tampering/corruption
        }
    }

    @Test
    fun testEnvelopeIsArgon2idV2AndPasswordTrimmedOnly() {
        val plaintext = "{\"test\":\"user_session_state\"}"
        val envelope = BackupManager.encryptString(plaintext, "StrongPassword123")
        assertTrue(envelope.contains("monzoma-backup-v2"))
        assertTrue(envelope.contains("\"kdf\":\"argon2id\""))
        assertFalse(envelope.contains("StrongPassword123"))
        // Accidental outer whitespace from the keyboard is trimmed...
        assertEquals(
            plaintext,
            BackupManager.decryptString(envelope, "  StrongPassword123  ")
        )
        // ...but a genuinely different password still fails.
        try {
            BackupManager.decryptString(envelope, "StrongPassword124")
            fail("Expected wrong password to fail")
        } catch (_: Exception) {
            // GCM tag verification failure, as required.
        }
    }

    @Test
    fun testLegacyV1Pbkdf2EnvelopeStillDecrypts() {
        // Build a v1 envelope exactly as pre-vault builds did.
        val plaintext = "{\"version\":2,\"sessions\":[]}"
        val password = "LegacyPassword123"
        val salt = ByteArray(16) { it.toByte() }
        val iv = ByteArray(12) { (it + 1).toByte() }
        val spec = javax.crypto.spec.PBEKeySpec(
            password.toCharArray(), salt, 100_000, 256
        )
        val key = javax.crypto.SecretKeyFactory
            .getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            javax.crypto.Cipher.ENCRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(key, "AES"),
            javax.crypto.spec.GCMParameterSpec(128, iv)
        )
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val encoder = java.util.Base64.getEncoder()
        val envelope = org.json.JSONObject().apply {
            put("format", "colai-backup-v1")
            put("salt", encoder.encodeToString(salt))
            put("iv", encoder.encodeToString(iv))
            put("ciphertext", encoder.encodeToString(ciphertext))
        }.toString()
        assertEquals(plaintext, BackupManager.decryptString(envelope, password))
    }

    @Test
    fun testLogicalRestorePayloadRoundTrip() {
        // The payload shape restoreBackup consumes: identities with route and
        // photo, security records (never plaintext), imported exits.
        val payload = org.json.JSONObject().apply {
            put("version", 3)
            put("timestamp", 123456789L)
            put("sessions", org.json.JSONArray().put(org.json.JSONObject().apply {
                put("id", "s1")
                put("accountName", "Claude حساب 1")
                put("routeKind", "TOR")
                put("routeCountry", "DE")
                put("avatarPhotoPath", "s1.jpg")
            }))
            put("security", org.json.JSONObject().apply {
                put("app_lock_record", "\$argon2id\$v=19\$m=19456,t=2,p=1\$c2FsdA\$aGFzaA")
                put("imported_exits", org.json.JSONArray())
            })
        }.toString()
        val envelope = BackupManager.encryptString(payload, "BackupPassword123!")
        val restored = org.json.JSONObject(
            BackupManager.decryptString(envelope, "BackupPassword123!")
        )
        assertEquals(3, restored.getInt("version"))
        val session = restored.getJSONArray("sessions").getJSONObject(0)
        assertEquals("DE", session.getString("routeCountry"))
        assertEquals("s1.jpg", session.getString("avatarPhotoPath"))
        val record = restored.getJSONObject("security").getString("app_lock_record")
        assertTrue(PinVault.isVaultRecord(record))
        assertFalse(payload.contains("2580"))
    }

    @Test
    fun testSpecialCharacterPasswordsRoundTrip() {
        val originalPlaintext = "{\"test\":\"complex_passwords\"}"
        val complexPassword = "Ujwal@2065#$!%&*_-=+~`"

        val encrypted = BackupManager.encryptString(originalPlaintext, complexPassword)
        val decrypted = BackupManager.decryptString(encrypted, complexPassword)
        assertEquals(originalPlaintext, decrypted)
    }
}
