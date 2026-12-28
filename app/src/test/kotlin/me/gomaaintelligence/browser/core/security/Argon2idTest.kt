package me.gomaaintelligence.browser.core.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Vectors generated with the reference libargon2 (argon2id_hash_raw) via
 * scripts/argon2-vectors.py — the pure-Kotlin implementation must match
 * byte for byte, or PIN records would not verify across implementations.
 */
class Argon2idTest {

    private fun hex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }

    @Test
    fun matchesLibargon2DefaultProfile() {
        val out = Argon2id.hash(
            "password".toByteArray(Charsets.UTF_8),
            "somesalt12345678".toByteArray(Charsets.UTF_8),
            Argon2id.Params(memoryKiB = 32768, iterations = 3, parallelism = 1)
        )
        assertEquals(
            "6a5ba67a85aee62c55d0ff43cbe67f454a78a98715074bf708f4571b08e79ab8",
            hex(out)
        )
    }

    @Test
    fun matchesLibargon2PinProfile() {
        val out = Argon2id.hash(
            "2580".toByteArray(Charsets.UTF_8),
            ByteArray(16) { it.toByte() },
            Argon2id.Params(memoryKiB = 32768, iterations = 3, parallelism = 1)
        )
        assertEquals(
            "be453a92e5683aa67b0426b08ee8af60f60089c533a67563866abd1bca959b74",
            hex(out)
        )
    }

    @Test
    fun matchesLibargon2ParallelLanes() {
        val out = Argon2id.hash(
            ByteArray(32) { 1 },
            ByteArray(16) { 2 },
            Argon2id.Params(memoryKiB = 32, iterations = 3, parallelism = 4)
        )
        assertEquals(
            "03aab965c12001c9d7d0d2de33192c0494b684bb148196d73c1df1acaf6d0c2e",
            hex(out)
        )
    }

    @Test
    fun matchesLibargon2ArabicPasswordOwaspFloor() {
        val out = Argon2id.hash(
            "كلمة-سر-طويلة".toByteArray(Charsets.UTF_8),
            ByteArray(16) { 0xFF.toByte() },
            Argon2id.Params(memoryKiB = 19456, iterations = 2, parallelism = 1)
        )
        assertEquals(
            "25d1ccf057db90939bb6f26480e31d72d17c62c885433cd59bd7e59883bb8f92",
            hex(out)
        )
    }

    @Test
    fun matchesLibargon2ShortOutput() {
        val out = Argon2id.hash(
            "password".toByteArray(Charsets.UTF_8),
            "somesalt12345678".toByteArray(Charsets.UTF_8),
            Argon2id.Params(memoryKiB = 64, iterations = 1, parallelism = 2, hashLength = 16)
        )
        assertEquals("ecbff8357e56858c28b49eec160b1e37", hex(out))
    }

    @Test
    fun differentSaltOrPasswordChangesHash() {
        val params = Argon2id.Params(memoryKiB = 1024, iterations = 1, parallelism = 1)
        val a = Argon2id.hash("1234".toByteArray(), ByteArray(16) { 1 }, params)
        val b = Argon2id.hash("1234".toByteArray(), ByteArray(16) { 2 }, params)
        val c = Argon2id.hash("1235".toByteArray(), ByteArray(16) { 1 }, params)
        assertFalse(a.contentEquals(b))
        assertFalse(a.contentEquals(c))
    }

    @Test
    fun blake2b512KnownVector() {
        // RFC 7693 Appendix A: BLAKE2b-512("abc").
        val out = Blake2b.hash(64, "abc".toByteArray(Charsets.UTF_8))
        assertEquals(
            "ba80a53f981c4d0d6a2797b69f12f6e94c212f14685ac4b74b12bb6fdbffa2d1" +
                "7d87c5392aab792dc252d5de4533cc9518d38aa8dbf1925ab92386edd4009923",
            hex(out)
        )
    }
}
