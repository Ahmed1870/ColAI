package me.gomaaintelligence.browser.core.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PinVaultTest {

    /** Fast params for tests; production default is the OWASP floor. */
    private val fast = Argon2id.Params(memoryKiB = 1024, iterations = 1, parallelism = 1)

    /** Reversible fake wrap (XOR) standing in for the KeyStore AES wrap. */
    private val fakeWrapper = object : PinVault.VerifierWrapper {
        override fun wrap(hash: ByteArray): ByteArray =
            byteArrayOf(9) + hash.map { (it.toInt() xor 0x5A).toByte() }.toByteArray()

        override fun unwrap(stored: ByteArray): ByteArray? {
            if (stored.isEmpty() || stored[0] != 9.toByte()) return null
            return stored.copyOfRange(1, stored.size)
                .map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
        }
    }

    @Test
    fun recordVerifiesAndNeverContainsPlaintext() {
        val record = PinVault.createRecord("2580", params = fast)
        assertTrue(PinVault.isVaultRecord(record))
        assertFalse(record.contains("2580"))
        assertTrue(PinVault.verify("2580", record))
        assertFalse(PinVault.verify("2581", record))
        assertFalse(PinVault.verify("", record))
    }

    @Test
    fun wrappedRecordNeedsWrapperAndExportsRawForBackup() {
        val record = PinVault.createRecord("2580", wrapper = fakeWrapper, params = fast)
        assertTrue(record.contains(",w=1"))
        assertTrue(PinVault.verify("2580", record, fakeWrapper))
        // Without the device wrapper the record must not verify (fail closed).
        assertFalse(PinVault.verify("2580", record, wrapper = null))

        val raw = PinVault.exportRawRecord(record, fakeWrapper)
        assertNotNull(raw)
        assertFalse(raw!!.contains(",w=1"))
        assertTrue(PinVault.verify("2580", raw))

        // Receiving device re-wraps with its own wrapper.
        val rewrapped = PinVault.importRawRecord(raw, fakeWrapper)
        assertNotNull(rewrapped)
        assertTrue(PinVault.verify("2580", rewrapped, fakeWrapper))
    }

    @Test
    fun legacyPlaintextMigratesOnSuccessOnly() {
        val wrong = PinVault.verifyAndMigrate("9999", "2580")
        assertEquals(PinVault.VerifyOutcome.Wrong, wrong)

        val ok = PinVault.verifyAndMigrate("2580", "2580")
        assertTrue(ok is PinVault.VerifyOutcome.Ok)
        val migrated = (ok as PinVault.VerifyOutcome.Ok).migratedRecord
        assertNotNull(migrated)
        assertTrue(PinVault.isVaultRecord(migrated))
        assertTrue(PinVault.verify("2580", migrated))

        assertEquals(
            PinVault.VerifyOutcome.NoLock,
            PinVault.verifyAndMigrate("2580", null)
        )
    }

    @Test
    fun malformedRecordsFailClosed() {
        assertFalse(PinVault.verify("2580", "\$argon2id\$v=19\$garbage"))
        assertFalse(PinVault.verify("2580", "\$argon2id\$v=19\$m=1,t=1,p=1\$AA\$AA"))
        assertFalse(PinVault.verify("2580", ""))
        assertFalse(PinVault.verify("2580", null))
        assertNull(PinVault.exportRawRecord("not-a-record", fakeWrapper))
        assertNull(PinVault.importRawRecord("not-a-record", fakeWrapper))
    }

    @Test
    fun saltsDifferBetweenRecords() {
        val a = PinVault.createRecord("2580", params = fast)
        val b = PinVault.createRecord("2580", params = fast)
        assertFalse(a == b)
        assertTrue(PinVault.verify("2580", a))
        assertTrue(PinVault.verify("2580", b))
    }
}

class LockAttemptLimiterTest {

    @Test
    fun freeAttemptsThenDoublingLockout() {
        var state = LockAttemptLimiter.State()
        val now = 1_000_000L
        repeat(LockAttemptLimiter.FREE_ATTEMPTS - 1) {
            state = LockAttemptLimiter.onFailure(state, now)
            assertFalse(LockAttemptLimiter.isLockedOut(state, now))
        }
        state = LockAttemptLimiter.onFailure(state, now) // 5th failure
        assertTrue(LockAttemptLimiter.isLockedOut(state, now))
        assertEquals(
            LockAttemptLimiter.BASE_LOCKOUT_MS,
            LockAttemptLimiter.remainingLockoutMs(state, now)
        )
        // After waiting, next failure doubles the lockout.
        val later = now + LockAttemptLimiter.BASE_LOCKOUT_MS
        assertFalse(LockAttemptLimiter.isLockedOut(state, later))
        state = LockAttemptLimiter.onFailure(state, later)
        assertEquals(
            LockAttemptLimiter.BASE_LOCKOUT_MS * 2,
            LockAttemptLimiter.remainingLockoutMs(state, later)
        )
    }

    @Test
    fun lockoutCapsAndSuccessResets() {
        var state = LockAttemptLimiter.State()
        var now = 0L
        repeat(30) {
            state = LockAttemptLimiter.onFailure(state, now)
            now += LockAttemptLimiter.remainingLockoutMs(state, now)
        }
        assertTrue(
            LockAttemptLimiter.remainingLockoutMs(state, now - 1) <=
                LockAttemptLimiter.MAX_LOCKOUT_MS
        )
        val reset = LockAttemptLimiter.onSuccess()
        assertEquals(0, reset.failures)
        assertFalse(LockAttemptLimiter.isLockedOut(reset, now))
    }

    @Test
    fun stateRoundTripsAndMessageIsArabic() {
        val state = LockAttemptLimiter.State(failures = 7, lockoutUntilMs = 123_456L)
        assertEquals(state, LockAttemptLimiter.State.decode(state.encode()))
        assertEquals(
            LockAttemptLimiter.State(),
            LockAttemptLimiter.State.decode("garbage")
        )
        val message = LockAttemptLimiter.lockoutMessageAr(state, 0L)
        assertNotNull(message)
        assertTrue(message!!.contains("انتظر"))
        assertNull(LockAttemptLimiter.lockoutMessageAr(state, 999_999L))
    }
}
