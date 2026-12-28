package me.gomaaintelligence.browser.core.security

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * PIN / recovery-key records: Argon2id hash + KeyStore wrap, never plaintext.
 *
 * Stored record (PHC-style):
 *   $argon2id$v=19$m=32768,t=3,p=1$<b64 salt>$<b64 verifier>
 * where verifier = AES-256-GCM(wrapKey, Argon2id(pin, salt)) with `w=1` in
 * the parameter list when a [VerifierWrapper] is present, else the raw
 * Argon2id output. The wrap key lives in Android KeyStore and never leaves
 * the device, so an extracted preferences file alone cannot be brute-forced
 * offline — critical because a short PIN has only ~10^6 candidates and
 * Argon2id alone cannot save it. Wrapping is reversible inside the app so
 * an encrypted backup can export the raw record for another device, where
 * it is re-wrapped with that device's key on import.
 *
 * Legacy plaintext records (pre-vault) are recognised by [isLegacyPlaintext]
 * and migrated on first successful verification; they are never written again.
 */
object PinVault {

    private const val PREFIX = "\$argon2id\$v=19\$"

    /** Device-bound wrap/unwrap of the Argon2id verifier; null on JVM tests. */
    interface VerifierWrapper {
        fun wrap(hash: ByteArray): ByteArray
        fun unwrap(stored: ByteArray): ByteArray?
    }

    fun isVaultRecord(stored: String?): Boolean =
        stored != null && stored.startsWith(PREFIX)

    /** Anything stored that is not a vault record is legacy plaintext. */
    fun isLegacyPlaintext(stored: String?): Boolean =
        !stored.isNullOrBlank() && !isVaultRecord(stored)

    /** Create a fresh record for [secret] with a random salt. */
    fun createRecord(
        secret: String,
        wrapper: VerifierWrapper? = null,
        params: Argon2id.Params = Argon2id.DEFAULT_PARAMS,
        random: SecureRandom = SecureRandom()
    ): String {
        val salt = ByteArray(params.saltLength).also { random.nextBytes(it) }
        return createRecordWithSalt(secret, salt, wrapper, params)
    }

    internal fun createRecordWithSalt(
        secret: String,
        salt: ByteArray,
        wrapper: VerifierWrapper?,
        params: Argon2id.Params
    ): String {
        val rawHash = hashSecret(secret, salt, params)
        val verifier = wrapper?.wrap(rawHash) ?: rawHash
        val encoder = Base64.getEncoder().withoutPadding()
        val wrapFlag = if (wrapper != null) ",w=1" else ""
        return PREFIX +
            "m=${params.memoryKiB},t=${params.iterations},p=${params.parallelism}$wrapFlag\$" +
            encoder.encodeToString(salt) + "\$" +
            encoder.encodeToString(verifier)
    }

    /**
     * Verify [candidate] against a stored record.
     * Returns false for malformed records — never throws, never falls open.
     * Legacy plaintext is NOT accepted here; callers migrate it explicitly
     * via [verifyAndMigrate] so the plaintext path stays visible in audits.
     */
    fun verify(candidate: String, stored: String?, wrapper: VerifierWrapper? = null): Boolean {
        val parsed = parse(stored) ?: return false
        val expectedHash = if (parsed.wrapped) {
            wrapper?.unwrap(parsed.verifier) ?: return false
        } else {
            parsed.verifier
        }
        val actualHash = hashSecret(candidate, parsed.salt, parsed.params)
        return MessageDigest.isEqual(actualHash, expectedHash)
    }

    sealed interface VerifyOutcome {
        /** Candidate correct; [migratedRecord] non-null when legacy plaintext was upgraded. */
        data class Ok(val migratedRecord: String?) : VerifyOutcome

        /** Candidate wrong. */
        data object Wrong : VerifyOutcome

        /** No lock set at all. */
        data object NoLock : VerifyOutcome
    }

    /**
     * Verify, migrating legacy plaintext to a vault record on success.
     * The caller must persist [VerifyOutcome.Ok.migratedRecord] immediately,
     * overwriting the plaintext.
     */
    fun verifyAndMigrate(
        candidate: String,
        stored: String?,
        wrapper: VerifierWrapper? = null
    ): VerifyOutcome {
        if (stored.isNullOrBlank()) return VerifyOutcome.NoLock
        if (isVaultRecord(stored)) {
            return if (verify(candidate, stored, wrapper)) {
                VerifyOutcome.Ok(migratedRecord = null)
            } else {
                VerifyOutcome.Wrong
            }
        }
        // Legacy plaintext: constant-time compare, then upgrade.
        val matches = MessageDigest.isEqual(
            stored.toByteArray(Charsets.UTF_8),
            candidate.trim().toByteArray(Charsets.UTF_8)
        )
        return if (matches) {
            VerifyOutcome.Ok(migratedRecord = createRecord(candidate.trim(), wrapper))
        } else {
            VerifyOutcome.Wrong
        }
    }

    private fun hashSecret(
        secret: String,
        salt: ByteArray,
        params: Argon2id.Params
    ): ByteArray {
        val passwordBytes = secret.trim().toByteArray(Charsets.UTF_8)
        try {
            return Argon2id.hash(passwordBytes, salt, params)
        } finally {
            passwordBytes.fill(0)
        }
    }

    /**
     * Raw (unwrapped) record for encrypted-backup export. Returns the stored
     * record unchanged when it is not wrapped; null when unwrapping fails.
     */
    fun exportRawRecord(stored: String?, wrapper: VerifierWrapper?): String? {
        val parsed = parse(stored) ?: return null
        if (!parsed.wrapped) return stored
        val rawHash = wrapper?.unwrap(parsed.verifier) ?: return null
        val encoder = Base64.getEncoder().withoutPadding()
        return PREFIX +
            "m=${parsed.params.memoryKiB},t=${parsed.params.iterations}," +
            "p=${parsed.params.parallelism}\$" +
            encoder.encodeToString(parsed.salt) + "\$" +
            encoder.encodeToString(rawHash)
    }

    /**
     * Re-wrap a raw record with this device's wrapper for storage.
     * Already-wrapped records are returned unchanged.
     */
    fun importRawRecord(record: String, wrapper: VerifierWrapper?): String? {
        val parsed = parse(record) ?: return null
        if (parsed.wrapped || wrapper == null) return record
        val encoder = Base64.getEncoder().withoutPadding()
        return PREFIX +
            "m=${parsed.params.memoryKiB},t=${parsed.params.iterations}," +
            "p=${parsed.params.parallelism},w=1\$" +
            encoder.encodeToString(parsed.salt) + "\$" +
            encoder.encodeToString(wrapper.wrap(parsed.verifier))
    }

    private class Parsed(
        val params: Argon2id.Params,
        val salt: ByteArray,
        val verifier: ByteArray,
        val wrapped: Boolean
    )

    private fun parse(stored: String?): Parsed? {
        if (!isVaultRecord(stored)) return null
        return try {
            val parts = stored!!.removePrefix(PREFIX).split('$')
            if (parts.size != 3) return null
            val fields = parts[0].split(',').associate {
                val kv = it.split('=', limit = 2)
                kv[0] to kv[1].toInt()
            }
            val decoder = Base64.getDecoder()
            val salt = decoder.decode(padBase64(parts[1]))
            val verifier = decoder.decode(padBase64(parts[2]))
            if (salt.size < 8 || verifier.size < 16) return null
            Parsed(
                params = Argon2id.Params(
                    memoryKiB = fields["m"] ?: return null,
                    iterations = fields["t"] ?: return null,
                    parallelism = fields["p"] ?: return null,
                    hashLength = 32,
                    saltLength = salt.size
                ),
                salt = salt,
                verifier = verifier,
                wrapped = fields["w"] == 1
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun padBase64(value: String): String {
        val remainder = value.length % 4
        return if (remainder == 0) value else value + "=".repeat(4 - remainder)
    }
}

/**
 * Brute-force limiter for PIN entry, pure logic over persisted state.
 *
 * Policy: [FREE_ATTEMPTS] wrong tries are free; then lockout doubles from
 * [BASE_LOCKOUT_MS] up to [MAX_LOCKOUT_MS]. A success resets everything.
 * State is a single string so it can live in encrypted preferences:
 * "failures|lockoutUntilEpochMs".
 */
object LockAttemptLimiter {

    const val FREE_ATTEMPTS = 5
    const val BASE_LOCKOUT_MS = 30_000L
    const val MAX_LOCKOUT_MS = 15 * 60_000L

    data class State(val failures: Int = 0, val lockoutUntilMs: Long = 0L) {
        fun encode(): String = "$failures|$lockoutUntilMs"

        companion object {
            fun decode(raw: String?): State {
                if (raw.isNullOrBlank()) return State()
                val parts = raw.split('|')
                if (parts.size != 2) return State()
                val failures = parts[0].toIntOrNull() ?: return State()
                val until = parts[1].toLongOrNull() ?: return State()
                return State(failures.coerceAtLeast(0), until.coerceAtLeast(0))
            }
        }
    }

    /** Milliseconds the user must still wait; 0 means an attempt is allowed. */
    fun remainingLockoutMs(state: State, nowMs: Long): Long =
        (state.lockoutUntilMs - nowMs).coerceAtLeast(0L)

    fun isLockedOut(state: State, nowMs: Long): Boolean =
        remainingLockoutMs(state, nowMs) > 0L

    /** Record a wrong attempt; returns the new state to persist. */
    fun onFailure(state: State, nowMs: Long): State {
        val failures = state.failures + 1
        if (failures < FREE_ATTEMPTS) return State(failures, 0L)
        val over = failures - FREE_ATTEMPTS
        val lockout = minOf(BASE_LOCKOUT_MS shl minOf(over, 10), MAX_LOCKOUT_MS)
        return State(failures, nowMs + lockout)
    }

    /** Record a success; clears the slate. */
    fun onSuccess(): State = State()

    /** Arabic wait message for the lock UI; null when not locked out. */
    fun lockoutMessageAr(state: State, nowMs: Long): String? {
        val remaining = remainingLockoutMs(state, nowMs)
        if (remaining <= 0L) return null
        val seconds = (remaining + 999) / 1000
        return if (seconds < 60) {
            "محاولات كثيرة خاطئة. انتظر $seconds ثانية ثم حاول مجددًا"
        } else {
            val minutes = (seconds + 59) / 60
            "محاولات كثيرة خاطئة. انتظر $minutes دقيقة ثم حاول مجددًا"
        }
    }
}
