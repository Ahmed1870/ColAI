package me.gomaaintelligence.browser.core.security

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * Secure key-value vault utilizing Android Jetpack Security with Android KeyStore MasterKey.
 *
 * Uses:
 * - AES-256-SIV for deterministic key encryption
 * - AES-256-GCM for authenticated payload encryption
 *
 * Persists sensitive session credentials, theme settings, SSO toggles, and device state.
 */
class EncryptedStorage internal constructor(
    private val prefs: SharedPreferences,
    private val wrapperProvider: () -> PinVault.VerifierWrapper? = { null }
) {

    companion object {
        private const val TAG = "EncryptedStorage"
        private const val PREFS_FILE_NAME = "colai_secure_vault"

        // Common Keys
        const val KEY_THEME_MODE = "theme_mode" // "light", "dark", "system"
        const val KEY_CONTRAST_LEVEL = "contrast_level" // "relaxed", "high"
        const val KEY_ONBOARDING_COMPLETED = "onboarding_completed"
        const val KEY_OPEN_LINKS_PROMPT_SEEN = "open_links_prompt_seen"
        const val KEY_ACTIVE_SERVICE_ID = "active_service_id"
        const val KEY_ACTIVE_SESSION_ID = "active_session_id"
        const val KEY_USER_AGENT_OVERRIDE = "user_agent_override"
        const val KEY_DESKTOP_MODE_DEFAULT = "desktop_mode_default"
        const val KEY_DO_NOT_TRACK = "do_not_track"
        const val KEY_CONTENT_BLOCKING = "content_blocking_enabled"
        const val KEY_MASTER_RECOVERY_KEY = "master_recovery_key"
        const val KEY_BIOMETRIC_UNLOCK_ENABLED = "biometric_unlock_enabled"
        const val KEY_APP_LOCK_PIN = "app_lock_pin"
        const val KEY_APP_LOCK_TIMEOUT_MS = "app_lock_timeout_ms"
        const val KEY_BIOMETRIC_TOKEN = "biometric_token_v1"
        const val KEY_BIOMETRIC_TOKEN_EXPECTED = "biometric_token_expected_v1"
        const val KEY_IMPORTED_EXITS = "imported_exits_v1"
        const val KEY_WIDGET_SERVICE_ID = "widget_service_id"
        const val KEY_WIDGET_SESSION_ID = "widget_session_id"

        const val APP_LOCK_TIMEOUT_IMMEDIATE_MS = 0L
        const val APP_LOCK_TIMEOUT_1M_MS = 60_000L
        const val APP_LOCK_TIMEOUT_5M_MS = 300_000L

        const val TARGET_HOMEPAGE = "home"

        @Volatile
        private var instance: EncryptedStorage? = null

        /**
         * Returns singleton instance of [EncryptedStorage].
         */
        fun getInstance(context: Context): EncryptedStorage {
            return instance ?: synchronized(this) {
                instance ?: create(context).also { instance = it }
            }
        }

        /**
         * Factory method creating hardware-backed EncryptedSharedPreferences.
         */
        private fun create(context: Context): EncryptedStorage {
            val appContext = context.applicationContext
            return try {
                val masterKey = MasterKey.Builder(appContext)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build()

                val encryptedPrefs = EncryptedSharedPreferences.create(
                    appContext,
                    PREFS_FILE_NAME,
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                )
                EncryptedStorage(encryptedPrefs)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to initialize EncryptedSharedPreferences with KeyStore, recreating...", e)
                try {
                    // In case of corrupted KeyStore entries (e.g. app reinstall or backup restore)
                    appContext.getSharedPreferences(PREFS_FILE_NAME, Context.MODE_PRIVATE).edit().clear().apply()
                    val masterKey = MasterKey.Builder(appContext)
                        .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                        .build()
                    val encryptedPrefs = EncryptedSharedPreferences.create(
                        appContext,
                        PREFS_FILE_NAME,
                        masterKey,
                        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                    )
                    EncryptedStorage(encryptedPrefs) { VaultKeys.verifierWrapper() }
                } catch (fallbackException: Exception) {
                    Log.e(TAG, "Fatal fallback error creating EncryptedSharedPreferences", fallbackException)
                    throw fallbackException
                }
            }
        }

        /**
         * Test factory allowing injection of standard or mock SharedPreferences for JVM tests.
         */
        fun forTesting(sharedPreferences: SharedPreferences): EncryptedStorage {
            return EncryptedStorage(sharedPreferences)
        }
    }

    fun putString(key: String, value: String?) {
        prefs.edit().putString(key, value).apply()
    }

    fun getString(key: String, defaultValue: String? = null): String? {
        return prefs.getString(key, defaultValue)
    }

    fun putBoolean(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
    }

    fun getBoolean(key: String, defaultValue: Boolean = false): Boolean {
        return prefs.getBoolean(key, defaultValue)
    }

    fun putInt(key: String, value: Int) {
        prefs.edit().putInt(key, value).apply()
    }

    fun getInt(key: String, defaultValue: Int = 0): Int {
        return prefs.getInt(key, defaultValue)
    }

    fun putLong(key: String, value: Long) {
        prefs.edit().putLong(key, value).apply()
    }

    fun getLong(key: String, defaultValue: Long = 0L): Long {
        return prefs.getLong(key, defaultValue)
    }

    fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }

    fun contains(key: String): Boolean {
        return prefs.contains(key)
    }

    fun clear() {
        prefs.edit().clear().apply()
    }

    // High-level App Preference Accessors

    fun getThemeMode(): String {
        return getString(KEY_THEME_MODE, "system") ?: "system"
    }

    fun setThemeMode(mode: String) {
        putString(KEY_THEME_MODE, mode)
    }

    fun getContrastLevel(): String {
        val raw = getString(KEY_CONTRAST_LEVEL, "relaxed") ?: "relaxed"
        // Normalize legacy "standard" value so Settings segmented control always matches "relaxed" or "high".
        return if (raw == "high") "high" else "relaxed"
    }

    fun setContrastLevel(level: String) {
        putString(KEY_CONTRAST_LEVEL, level)
    }

    fun isOnboardingCompleted(): Boolean {
        return getBoolean(KEY_ONBOARDING_COMPLETED, false)
    }

    fun setOnboardingCompleted(completed: Boolean) {
        putBoolean(KEY_ONBOARDING_COMPLETED, completed)
    }

    fun hasSeenOpenLinksPrompt(): Boolean {
        return getBoolean(KEY_OPEN_LINKS_PROMPT_SEEN, false)
    }

    fun setOpenLinksPromptSeen(seen: Boolean) {
        putBoolean(KEY_OPEN_LINKS_PROMPT_SEEN, seen)
    }

    fun getActiveServiceId(): String? {
        return getString(KEY_ACTIVE_SERVICE_ID)
    }

    fun setActiveServiceId(serviceId: String?) {
        putString(KEY_ACTIVE_SERVICE_ID, serviceId)
    }

    fun getActiveSessionId(): String? {
        return getString(KEY_ACTIVE_SESSION_ID)
    }

    fun setActiveSessionId(sessionId: String?) {
        putString(KEY_ACTIVE_SESSION_ID, sessionId)
    }

    fun getWidgetServiceId(): String {
        return getString(KEY_WIDGET_SERVICE_ID) ?: TARGET_HOMEPAGE
    }

    fun setWidgetServiceId(serviceId: String?) {
        putString(KEY_WIDGET_SERVICE_ID, serviceId)
    }

    fun getWidgetSessionId(): String? {
        return getString(KEY_WIDGET_SESSION_ID)
    }

    fun setWidgetSessionId(sessionId: String?) {
        putString(KEY_WIDGET_SESSION_ID, sessionId)
    }

    fun setWidgetTarget(serviceId: String?, sessionId: String?) {
        setWidgetServiceId(serviceId)
        setWidgetSessionId(sessionId)
    }

    fun isDoNotTrackEnabled(): Boolean {
        return getBoolean(KEY_DO_NOT_TRACK, true)
    }

    fun setDoNotTrackEnabled(enabled: Boolean) {
        putBoolean(KEY_DO_NOT_TRACK, enabled)
    }

    fun isContentBlockingEnabled(): Boolean {
        return getBoolean(KEY_CONTENT_BLOCKING, true)
    }

    fun setContentBlockingEnabled(enabled: Boolean) {
        putBoolean(KEY_CONTENT_BLOCKING, enabled)
    }

    fun isDesktopModeDefault(): Boolean {
        return getBoolean(KEY_DESKTOP_MODE_DEFAULT, false)
    }

    fun setDesktopModeDefault(enabled: Boolean) {
        putBoolean(KEY_DESKTOP_MODE_DEFAULT, enabled)
    }


    /** Every identity always uses its own isolated container; no shared container exists. */
    fun resolveEffectiveContextId(session: me.gomaaintelligence.browser.core.model.Session): String = session.id

    // --- PIN locks: Argon2id records + KeyStore wrap + attempt limiter ---
    // Plaintext PINs are never stored. Legacy plaintext (pre-vault builds)
    // is migrated to a vault record on first successful verification.

    private fun wrapper(): PinVault.VerifierWrapper? = wrapperProvider()

    private fun limiterState(scope: String): LockAttemptLimiter.State =
        LockAttemptLimiter.State.decode(prefs.getString("lock_attempts_$scope", null))

    private fun saveLimiterState(scope: String, state: LockAttemptLimiter.State) {
        prefs.edit().putString("lock_attempts_$scope", state.encode()).commit()
    }

    /** Milliseconds until another attempt is allowed for [scope]; 0 = allowed. */
    fun lockoutRemainingMs(scope: String): Long =
        LockAttemptLimiter.remainingLockoutMs(limiterState(scope), System.currentTimeMillis())

    fun lockoutMessageAr(scope: String): String? =
        LockAttemptLimiter.lockoutMessageAr(limiterState(scope), System.currentTimeMillis())

    /**
     * Shared verify path: lockout gate first, then Argon2id record check
     * (migrating legacy plaintext), then limiter bookkeeping.
     * Returns true when there is no lock or the candidate is correct.
     */
    private fun verifySecret(scope: String, storageKey: String, candidate: String): Boolean {
        val stored = prefs.getString(storageKey, null)
        if (stored.isNullOrBlank()) return true
        val now = System.currentTimeMillis()
        val state = limiterState(scope)
        if (LockAttemptLimiter.isLockedOut(state, now)) return false
        return when (val outcome = PinVault.verifyAndMigrate(candidate, stored, wrapper())) {
            is PinVault.VerifyOutcome.Ok -> {
                outcome.migratedRecord?.let { record ->
                    prefs.edit().putString(storageKey, record).commit()
                }
                saveLimiterState(scope, LockAttemptLimiter.onSuccess())
                true
            }
            PinVault.VerifyOutcome.Wrong -> {
                saveLimiterState(scope, LockAttemptLimiter.onFailure(state, now))
                false
            }
            PinVault.VerifyOutcome.NoLock -> true
        }
    }

    private fun setSecret(storageKey: String, secret: String?) {
        if (secret.isNullOrBlank()) {
            prefs.edit().remove(storageKey).commit()
        } else {
            val record = PinVault.createRecord(secret.trim(), wrapper())
            prefs.edit().putString(storageKey, record).commit()
        }
    }

    /** Associates an optional PIN lock with an isolated [sessionId]. Null removes it. */
    fun setSessionPin(sessionId: String, pin: String?) {
        setSecret("session_pin_$sessionId", pin)
        if (pin.isNullOrBlank()) {
            prefs.edit().remove("lock_attempts_session_$sessionId").commit()
        }
    }

    fun removeSessionPin(sessionId: String) {
        setSessionPin(sessionId, null)
    }

    fun isSessionPinLocked(sessionId: String): Boolean =
        !prefs.getString("session_pin_$sessionId", null).isNullOrBlank()

    fun verifySessionPin(sessionId: String, inputPin: String): Boolean =
        verifySecret("session_$sessionId", "session_pin_$sessionId", inputPin)

    /** Vault record for backup export; never plaintext. Legacy migrates first. */
    fun exportSessionPinRecord(sessionId: String): String? =
        exportRecord("session_pin_$sessionId")

    fun importSessionPinRecord(sessionId: String, record: String) {
        importRecord("session_pin_$sessionId", record)
    }

    // --- Biometric Unlock and App Lock ---

    fun isBiometricUnlockEnabled(): Boolean {
        return getBoolean(KEY_BIOMETRIC_UNLOCK_ENABLED, false)
    }

    fun setBiometricUnlockEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_BIOMETRIC_UNLOCK_ENABLED, enabled).commit()
        if (!enabled) {
            prefs.edit()
                .remove(KEY_BIOMETRIC_TOKEN)
                .remove(KEY_BIOMETRIC_TOKEN_EXPECTED)
                .commit()
            VaultKeys.deleteBiometricKey()
        }
    }

    /**
     * Enrol crypto-bound biometric unlock: a random token is encrypted with
     * a KeyStore key that only a strong biometric can use. Returns false if
     * enrolment failed; the enabled flag is only set on success.
     */
    fun enrolBiometricUnlock(): Boolean {
        val token = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        val stored = VaultKeys.enrolBiometricToken(token) ?: return false
        val encoder = java.util.Base64.getEncoder()
        prefs.edit()
            .putString(KEY_BIOMETRIC_TOKEN, encoder.encodeToString(stored))
            .putString(KEY_BIOMETRIC_TOKEN_EXPECTED, encoder.encodeToString(token))
            .putBoolean(KEY_BIOMETRIC_UNLOCK_ENABLED, true)
            .commit()
        token.fill(0)
        return true
    }

    fun biometricStoredToken(): ByteArray? =
        prefs.getString(KEY_BIOMETRIC_TOKEN, null)?.let {
            runCatching { java.util.Base64.getDecoder().decode(it) }.getOrNull()
        }

    fun biometricExpectedToken(): ByteArray? =
        prefs.getString(KEY_BIOMETRIC_TOKEN_EXPECTED, null)?.let {
            runCatching { java.util.Base64.getDecoder().decode(it) }.getOrNull()
        }

    fun setAppLockPin(pin: String?) {
        setSecret(KEY_APP_LOCK_PIN, pin)
        if (pin.isNullOrBlank()) {
            prefs.edit().remove("lock_attempts_app").commit()
        }
    }

    fun removeAppLockPin() {
        setAppLockPin(null)
    }

    fun isAppLockEnabled(): Boolean =
        !prefs.getString(KEY_APP_LOCK_PIN, null).isNullOrBlank()

    fun verifyAppLockPin(inputPin: String): Boolean =
        verifySecret("app", KEY_APP_LOCK_PIN, inputPin)

    fun exportAppLockRecord(): String? = exportRecord(KEY_APP_LOCK_PIN)

    fun importAppLockRecord(record: String) = importRecord(KEY_APP_LOCK_PIN, record)

    fun getAppLockTimeoutMs(): Long {
        return prefs.getLong(KEY_APP_LOCK_TIMEOUT_MS, APP_LOCK_TIMEOUT_IMMEDIATE_MS)
    }

    fun setAppLockTimeoutMs(timeoutMs: Long) {
        prefs.edit().putLong(KEY_APP_LOCK_TIMEOUT_MS, timeoutMs.coerceAtLeast(0L)).apply()
    }

    // --- Master Recovery Key (universal reset for forgotten locks) ---
    // Stored only as an Argon2id vault record, like every other secret.

    fun setMasterRecoveryKey(key: String?) {
        setSecret(KEY_MASTER_RECOVERY_KEY, key)
    }

    fun hasMasterRecoveryKey(): Boolean =
        !prefs.getString(KEY_MASTER_RECOVERY_KEY, null).isNullOrBlank()

    fun verifyMasterRecoveryKey(key: String): Boolean {
        if (!hasMasterRecoveryKey()) return false
        return verifySecret("recovery", KEY_MASTER_RECOVERY_KEY, key)
    }

    fun exportMasterRecoveryRecord(): String? = exportRecord(KEY_MASTER_RECOVERY_KEY)

    fun importMasterRecoveryRecord(record: String) =
        importRecord(KEY_MASTER_RECOVERY_KEY, record)

    /**
     * Record for backup. A legacy plaintext value is hashed on the spot so
     * plaintext never leaves the device, even inside an encrypted backup.
     */
    private fun exportRecord(storageKey: String): String? {
        val stored = prefs.getString(storageKey, null) ?: return null
        if (stored.isBlank()) return null
        if (PinVault.isVaultRecord(stored)) {
            // Export the raw record; the backup envelope encrypts it and the
            // receiving device re-wraps with its own KeyStore key.
            return PinVault.exportRawRecord(stored, wrapper())
        }
        val migrated = PinVault.createRecord(stored.trim(), wrapper())
        prefs.edit().putString(storageKey, migrated).commit()
        return PinVault.exportRawRecord(migrated, wrapper())
    }

    /**
     * Import a record from backup. Vault records are stored as-is; a legacy
     * plaintext value from an old backup is hashed immediately, never stored.
     */
    private fun importRecord(storageKey: String, record: String) {
        if (record.isBlank()) return
        val toStore = if (PinVault.isVaultRecord(record)) {
            PinVault.importRawRecord(record, wrapper()) ?: return
        } else {
            PinVault.createRecord(record.trim(), wrapper())
        }
        prefs.edit().putString(storageKey, toStore).commit()
    }

    // --- Imported exits (WireGuard/SOCKS secrets, encrypted prefs only) ---

    fun saveImportedExits(exits: List<me.gomaaintelligence.browser.core.network.ImportedExit>) {
        val array = org.json.JSONArray()
        exits.forEach { exit ->
            val obj = org.json.JSONObject()
            obj.put("name", exit.displayName)
            obj.put("country", exit.declaredCountry)
            when (exit) {
                is me.gomaaintelligence.browser.core.network.ImportedExit.WireGuard -> {
                    obj.put("type", "wireguard")
                    obj.put("privateKey", exit.privateKey)
                    obj.put("addresses", org.json.JSONArray(exit.addresses))
                    obj.put("dns", org.json.JSONArray(exit.dns))
                    exit.mtu?.let { obj.put("mtu", it) }
                    obj.put("peerPublicKey", exit.peerPublicKey)
                    exit.presharedKey?.let { obj.put("presharedKey", it) }
                    obj.put("allowedIps", org.json.JSONArray(exit.allowedIps))
                    obj.put("endpointHost", exit.endpointHost)
                    obj.put("endpointPort", exit.endpointPort)
                    exit.persistentKeepalive?.let { obj.put("keepalive", it) }
                }
                is me.gomaaintelligence.browser.core.network.ImportedExit.Socks5 -> {
                    obj.put("type", "socks5")
                    obj.put("host", exit.host)
                    obj.put("port", exit.port)
                    exit.username?.let { obj.put("username", it) }
                    exit.password?.let { obj.put("password", it) }
                    obj.put("remoteDns", exit.remoteDns)
                }
            }
            array.put(obj)
        }
        prefs.edit().putString(KEY_IMPORTED_EXITS, array.toString()).commit()
    }

    fun loadImportedExits(): List<me.gomaaintelligence.browser.core.network.ImportedExit> {
        val raw = prefs.getString(KEY_IMPORTED_EXITS, null) ?: return emptyList()
        return try {
            val array = org.json.JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    val name = obj.getString("name")
                    val country = obj.getString("country")
                    when (obj.getString("type")) {
                        "wireguard" -> add(
                            me.gomaaintelligence.browser.core.network.ImportedExit.WireGuard(
                                displayName = name,
                                declaredCountry = country,
                                privateKey = obj.getString("privateKey"),
                                addresses = obj.getJSONArray("addresses").toStringList(),
                                dns = obj.optJSONArray("dns")?.toStringList() ?: emptyList(),
                                mtu = if (obj.has("mtu")) obj.getInt("mtu") else null,
                                peerPublicKey = obj.getString("peerPublicKey"),
                                presharedKey = if (obj.has("presharedKey")) {
                                    obj.getString("presharedKey")
                                } else {
                                    null
                                },
                                allowedIps = obj.getJSONArray("allowedIps").toStringList(),
                                endpointHost = obj.getString("endpointHost"),
                                endpointPort = obj.getInt("endpointPort"),
                                persistentKeepalive = if (obj.has("keepalive")) {
                                    obj.getInt("keepalive")
                                } else {
                                    null
                                }
                            )
                        )
                        "socks5" -> add(
                            me.gomaaintelligence.browser.core.network.ImportedExit.Socks5(
                                displayName = name,
                                declaredCountry = country,
                                host = obj.getString("host"),
                                port = obj.getInt("port"),
                                username = if (obj.has("username")) obj.getString("username") else null,
                                password = if (obj.has("password")) obj.getString("password") else null,
                                remoteDns = obj.optBoolean("remoteDns", true)
                            )
                        )
                    }
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("EncryptedStorage", "Imported exits unreadable", e)
            emptyList()
        }
    }

    fun addImportedExit(exit: me.gomaaintelligence.browser.core.network.ImportedExit) {
        val current = loadImportedExits().filterNot { it.displayName == exit.displayName }
        saveImportedExits(current + exit)
    }

    fun removeImportedExit(displayName: String) {
        saveImportedExits(loadImportedExits().filterNot { it.displayName == displayName })
    }

    private fun org.json.JSONArray.toStringList(): List<String> =
        buildList { for (i in 0 until length()) add(getString(i)) }

    // --- Per-Account Content Blocking & Tracking Protection ---

    fun isSessionContentBlockingEnabled(sessionId: String): Boolean {
        return prefs.getBoolean("content_blocking_$sessionId", false)
    }

    fun setSessionContentBlockingEnabled(sessionId: String, enabled: Boolean) {
        prefs.edit().putBoolean("content_blocking_$sessionId", enabled).apply()
    }

    // --- GeckoSession State Persistence (Restoration across Process Death) ---

    fun saveSessionState(sessionId: String, stateJson: String) {
        prefs.edit().putString("gecko_session_state_$sessionId", stateJson).apply()
    }

    fun getSessionState(sessionId: String): String? {
        return prefs.getString("gecko_session_state_$sessionId", null)
    }

    fun clearSessionState(sessionId: String) {
        prefs.edit().remove("gecko_session_state_$sessionId").apply()
    }


}

