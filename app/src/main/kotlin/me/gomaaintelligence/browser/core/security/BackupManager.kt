package me.gomaaintelligence.browser.core.security

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import me.gomaaintelligence.browser.core.database.AppDatabase
import me.gomaaintelligence.browser.core.engine.GeckoSessionPool
import me.gomaaintelligence.browser.core.model.AIService
import me.gomaaintelligence.browser.core.model.Session
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

private const val TAG = "BackupManager"
private const val BACKUP_FORMAT_V1 = "colai-backup-v1"
private const val BACKUP_FORMAT = "monzoma-backup-v2"

/** Backup-password KDF: stronger than the PIN profile; paid once per backup. */
private val BACKUP_KDF_PARAMS = Argon2id.Params(
    memoryKiB = 32 * 1024, iterations = 3, parallelism = 1
)
private const val PBKDF2_ITERATIONS = 100_000
private const val KEY_LENGTH_BITS = 256
private const val GCM_TAG_LENGTH_BITS = 128
private const val SALT_LENGTH_BYTES = 16
private const val IV_LENGTH_BYTES = 12

/**
 * Granular options selecting which application data categories to export.
 */
data class BackupOptions(
    val includeLogins: Boolean = true,
    val includeServices: Boolean = true,
    val includeSecurity: Boolean = true,
    val includePreferences: Boolean = true
)

/**
 * Granular options selecting which application data categories to restore.
 */
data class RestoreOptions(
    val restoreLogins: Boolean = true,
    val restoreServices: Boolean = true,
    val restoreSecurity: Boolean = true,
    val restorePreferences: Boolean = true
)

/**
 * Decrypted backup manifest summary presented to the user before restoration.
 */
data class BackupInspection(
    val timestamp: Long,
    val hasLogins: Boolean,
    val hasServices: Boolean,
    val hasSecurity: Boolean,
    val hasPreferences: Boolean,
    val serviceCount: Int,
    val sessionCount: Int,
    /** Identity names in the backup, for the pre-restore preview. */
    val identityNames: List<String> = emptyList(),
    /** Declared exit countries per identity name, for the preview. */
    val identityCountries: Map<String, String> = emptyMap(),
    val hasImportedExits: Boolean = false,
    val hasIdentityPhotos: Boolean = false
)

/**
 * Handles military-grade AES-256-GCM encrypted backup, inspection, and selective restore
 * of application preferences, session PIN locks, AI services, and persistent Gecko profile logins.
 */
object BackupManager {

    /**
     * Creates an encrypted backup file written directly to [outputStream].
     *
     * @param context Application context
     * @param password User-supplied encryption password
     * @param outputStream Target output stream (e.g. from Storage Access Framework)
     * @param options Category options defining what data to include
     */
    suspend fun createBackup(
        context: Context,
        password: String,
        outputStream: OutputStream,
        options: BackupOptions = BackupOptions()
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            require(password.isNotBlank()) { "Backup password cannot be empty" }

            val db = AppDatabase.getDatabase(context)
            val storage = EncryptedStorage.getInstance(context)

            val services = if (options.includeServices) db.serviceDao().getAllServicesList() else emptyList()
            val sessions = if (options.includeServices) db.sessionDao().getAllSessionsList() else emptyList()

            // Construct payload JSON
            val payload = JSONObject().apply {
                put("version", 3)
                put("timestamp", System.currentTimeMillis())

                // 1. Preferences & App Settings
                if (options.includePreferences) {
                    val prefsObj = JSONObject().apply {
                        put("theme_mode", storage.getThemeMode())
                        put("contrast_level", storage.getContrastLevel())
                        put("desktop_mode_default", storage.isDesktopModeDefault())
                        put("do_not_track", storage.isDoNotTrackEnabled())
                        put("content_blocking_enabled", storage.isContentBlockingEnabled())

                        val cbObj = JSONObject()
                        db.sessionDao().getAllSessionsList().forEach { s ->
                            cbObj.put(s.id, storage.isSessionContentBlockingEnabled(s.id))
                        }
                        put("session_content_blocking", cbObj)
                    }
                    put("preferences", prefsObj)
                }

                // 2. Security & Session Locks
                if (options.includeSecurity) {
                    val securityObj = JSONObject().apply {
                        // Argon2id records only — plaintext secrets never enter
                        // a backup, even an encrypted one.
                        storage.exportMasterRecoveryRecord()?.let {
                            put("master_recovery_record", it)
                        }
                        storage.exportAppLockRecord()?.let { put("app_lock_record", it) }
                        put("app_lock_timeout_ms", storage.getAppLockTimeoutMs())
                        val pinsObj = JSONObject()
                        db.sessionDao().getAllSessionsList().forEach { s ->
                            storage.exportSessionPinRecord(s.id)?.let { pinsObj.put(s.id, it) }
                        }
                        put("session_pin_records", pinsObj)
                        // Imported exits (secrets inside the encrypted envelope).
                        val exitsArr = JSONArray()
                        storage.loadImportedExits().forEach { exit ->
                            val eObj = JSONObject()
                            eObj.put("name", exit.displayName)
                            eObj.put("country", exit.declaredCountry)
                            when (exit) {
                                is me.gomaaintelligence.browser.core.network.ImportedExit.WireGuard -> {
                                    eObj.put("type", "wireguard")
                                    eObj.put("privateKey", exit.privateKey)
                                    eObj.put("addresses", JSONArray(exit.addresses))
                                    eObj.put("dns", JSONArray(exit.dns))
                                    exit.mtu?.let { eObj.put("mtu", it) }
                                    eObj.put("peerPublicKey", exit.peerPublicKey)
                                    exit.presharedKey?.let { eObj.put("presharedKey", it) }
                                    eObj.put("allowedIps", JSONArray(exit.allowedIps))
                                    eObj.put("endpointHost", exit.endpointHost)
                                    eObj.put("endpointPort", exit.endpointPort)
                                    exit.persistentKeepalive?.let { eObj.put("keepalive", it) }
                                }
                                is me.gomaaintelligence.browser.core.network.ImportedExit.Socks5 -> {
                                    eObj.put("type", "socks5")
                                    eObj.put("host", exit.host)
                                    eObj.put("port", exit.port)
                                    exit.username?.let { eObj.put("username", it) }
                                    exit.password?.let { eObj.put("password", it) }
                                    eObj.put("remoteDns", exit.remoteDns)
                                }
                            }
                            exitsArr.put(eObj)
                        }
                        put("imported_exits", exitsArr)
                    }
                    put("security", securityObj)
                }

                // 3. AI Services & Container Sessions
                if (options.includeServices) {
                    val servicesArr = JSONArray()
                    services.forEach { s ->
                        val sObj = JSONObject().apply {
                            put("id", s.id)
                            put("name", s.name)
                            put("url", s.url)
                            put("faviconUrl", s.faviconUrl)
                            s.iconPath?.let { put("iconPath", it) }
                            s.customUserAgent?.let { put("customUserAgent", it) }
                            s.widgetSessionId?.let { put("widgetSessionId", it) }
                            put("notificationsEnabled", s.notificationsEnabled)
                            put("sortOrder", s.sortOrder)
                            put("createdAt", s.createdAt)
                        }
                        servicesArr.put(sObj)
                    }
                    put("services", servicesArr)

                    val sessionsArr = JSONArray()
                    sessions.forEach { s ->
                        val sObj = JSONObject().apply {
                            put("id", s.id)
                            put("serviceId", s.serviceId)
                            put("accountName", s.accountName)
                            put("isDefault", s.isDefault)
                            put("lastAccessed", s.lastAccessed)
                            s.cookieStorePath?.let { put("cookieStorePath", it) }
                            put("notificationsEnabled", s.notificationsEnabled)
                            s.themeMode?.let { put("themeMode", it) }
                            s.customColors?.let { put("customColors", it) }
                            put("createdAt", s.createdAt)
                            put("isPinned", s.isPinned)
                            put("isArchived", s.isArchived)
                            s.groupName?.let { put("groupName", it) }
                            put("routeKind", s.routeKind)
                            s.routeCountry?.let { put("routeCountry", it) }
                            put("routeEpoch", s.routeEpoch)
                            s.avatarPhotoPath?.let { put("avatarPhotoPath", it) }
                            storage.getSessionState(s.id)?.let { put("geckoSessionState", it) }
                        }
                        sessionsArr.put(sObj)
                    }
                    put("sessions", sessionsArr)
                }

                // 4. Web Logins, Cookies, and Gecko Profiles
                if (options.includeLogins) {
                    val mozillaDir = File(context.filesDir, "mozilla")
                    if (mozillaDir.exists()) {
                        val tempZip = File(context.cacheDir, "mozilla_temp_${System.currentTimeMillis()}.zip")
                        try {
                            tempZip.outputStream().use { fos ->
                                ZipOutputStream(fos.buffered()).use { zos ->
                                    zipDirectory(mozillaDir, zos, "")
                                }
                            }
                            if (tempZip.length() > 0) {
                                val zipBytes = tempZip.readBytes()
                                put("mozilla_profile_zip", Base64.getEncoder().encodeToString(zipBytes))
                                Log.i(TAG, "Packed Gecko profile into backup (${zipBytes.size} bytes compressed)")
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed to compress mozilla profile directory", e)
                        } finally {
                            tempZip.delete()
                        }
                    }
                }

                // 5. Pack Logos & Custom Service Images (optimized and deduplicated)
                try {
                    val logosDir = File(context.filesDir, "logos")
                    val referencedCustomNames = services.mapNotNull { it.iconPath?.let { p -> File(p).name } }.toSet()
                    val customFiles = context.filesDir.listFiles { _, name ->
                        name.startsWith("custom_") && name.endsWith(".png") && referencedCustomNames.contains(name)
                    }
                    val hasLogos = (logosDir.exists() && (logosDir.listFiles()?.isNotEmpty() == true)) || (!customFiles.isNullOrEmpty())
                    if (hasLogos) {
                        val baos = ByteArrayOutputStream()
                        ZipOutputStream(baos).use { zos ->
                            if (logosDir.exists()) {
                                zipDirectory(logosDir, zos, "logos")
                            }
                            customFiles?.forEach { customFile ->
                                writeOptimizedIcon(customFile, zos, customFile.name)
                            }
                        }
                        val zipBytes = baos.toByteArray()
                        if (zipBytes.isNotEmpty()) {
                            put("logos_zip", Base64.getEncoder().encodeToString(zipBytes))
                            Log.i(TAG, "Packed logos and custom icons into backup (${zipBytes.size} bytes compressed)")
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to compress logos directory", e)
                }
            }

            // 6. Identity gallery photos (already EXIF-stripped at import).
            try {
                val photosDir = File(
                    context.filesDir,
                    me.gomaaintelligence.browser.core.data.IdentityPhotoStore.DIRECTORY_NAME
                )
                val photoFiles = photosDir.listFiles { f -> f.isFile && f.name.endsWith(".jpg") }
                if (!photoFiles.isNullOrEmpty()) {
                    val baos = ByteArrayOutputStream()
                    ZipOutputStream(baos).use { zos ->
                        photoFiles.forEach { file ->
                            zos.putNextEntry(ZipEntry(file.name))
                            file.inputStream().buffered().use { it.copyTo(zos) }
                            zos.closeEntry()
                        }
                    }
                    payload.put(
                        "identity_photos_zip",
                        Base64.getEncoder().encodeToString(baos.toByteArray())
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to pack identity photos into backup", e)
            }

            val envelopeJson = encryptString(payload.toString(), password)

            outputStream.use { out ->
                out.write(envelopeJson.toByteArray(Charsets.UTF_8))
                out.flush()
            }

            Log.i(TAG, "Successfully exported encrypted backup with options: $options")
            Result.success(Unit)
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to create encrypted backup", e)
            Result.failure(e)
        }
    }

    /**
     * Inspects a backup file with [password] to determine its available data categories.
     * Allows presenting selective restore options to the user.
     */
    suspend fun inspectBackup(
        context: Context,
        password: String,
        inputStream: InputStream
    ): Result<BackupInspection> = withContext(Dispatchers.IO) {
        try {
            require(password.isNotBlank()) { "Password cannot be empty" }
            val rawJson = inputStream.use { it.bufferedReader(Charsets.UTF_8).readText() }
            val decryptedJson = decryptString(rawJson, password)
            val payload = JSONObject(decryptedJson)

            val timestamp = payload.optLong("timestamp", System.currentTimeMillis())
            val hasLogins = payload.has("mozilla_profile_zip")
            val hasServices = payload.has("services") || payload.has("sessions")
            val hasPreferences = payload.has("preferences")

            val hasSecurity = payload.has("security") ||
                (payload.has("preferences") && payload.getJSONObject("preferences").has("session_pins")) ||
                (payload.has("preferences") && payload.getJSONObject("preferences").has("master_recovery_key"))

            val serviceCount = payload.optJSONArray("services")?.length() ?: 0
            val sessionsArr = payload.optJSONArray("sessions")
            val sessionCount = sessionsArr?.length() ?: 0
            val identityNames = mutableListOf<String>()
            val identityCountries = mutableMapOf<String, String>()
            if (sessionsArr != null) {
                for (i in 0 until sessionsArr.length()) {
                    val sObj = sessionsArr.getJSONObject(i)
                    val name = sObj.optString("accountName", "")
                    if (name.isNotBlank()) {
                        identityNames.add(name)
                        val country = sObj.optString("routeCountry", "")
                        if (country.isNotBlank()) identityCountries[name] = country
                    }
                }
            }
            val hasImportedExits = payload.optJSONObject("security")
                ?.optJSONArray("imported_exits")?.let { it.length() > 0 } ?: false

            Result.success(
                BackupInspection(
                    timestamp = timestamp,
                    hasLogins = hasLogins,
                    hasServices = hasServices,
                    hasSecurity = hasSecurity,
                    hasPreferences = hasPreferences,
                    serviceCount = serviceCount,
                    sessionCount = sessionCount,
                    identityNames = identityNames,
                    identityCountries = identityCountries,
                    hasImportedExits = hasImportedExits,
                    hasIdentityPhotos = payload.has("identity_photos_zip")
                )
            )
        } catch (e: Throwable) {
            Log.e(TAG, "Failed inspecting backup file", e)
            Result.failure(e)
        }
    }

    /**
     * Decrypts and restores selected components from [inputStream] into the database and encrypted storage.
     *
     * @param context Application context
     * @param password User-supplied decryption password
     * @param inputStream Source input stream (e.g. from Storage Access Framework)
     * @param options Granular restore preferences
     */
    suspend fun restoreBackup(
        context: Context,
        password: String,
        inputStream: InputStream,
        options: RestoreOptions = RestoreOptions()
    ): Result<Int> = withContext(Dispatchers.IO) {
        try {
            require(password.isNotBlank()) { "Password cannot be empty" }

            val rawJson = inputStream.use { it.bufferedReader(Charsets.UTF_8).readText() }
            val decryptedJson = decryptString(rawJson, password)
            val payload = JSONObject(decryptedJson)

            val db = AppDatabase.getDatabase(context)
            val storage = EncryptedStorage.getInstance(context)

            // 1. Restore Preferences
            if (options.restorePreferences && payload.has("preferences")) {
                val prefsObj = payload.getJSONObject("preferences")
                if (prefsObj.has("theme_mode")) storage.setThemeMode(prefsObj.getString("theme_mode"))
                if (prefsObj.has("contrast_level")) storage.setContrastLevel(prefsObj.getString("contrast_level"))
                if (prefsObj.has("desktop_mode_default")) storage.setDesktopModeDefault(prefsObj.getBoolean("desktop_mode_default"))
                if (prefsObj.has("do_not_track")) storage.setDoNotTrackEnabled(prefsObj.getBoolean("do_not_track"))
                if (prefsObj.has("content_blocking_enabled")) storage.setContentBlockingEnabled(prefsObj.getBoolean("content_blocking_enabled"))

                if (prefsObj.has("session_content_blocking")) {
                    val cbObj = prefsObj.getJSONObject("session_content_blocking")
                    cbObj.keys().forEach { sid ->
                        storage.setSessionContentBlockingEnabled(sid, cbObj.getBoolean(sid))
                    }
                }
            }

            // 2. Restore Security & Locks
            if (options.restoreSecurity) {
                // Check v2 security object
                if (payload.has("security")) {
                    val secObj = payload.getJSONObject("security")
                    // v3 records; legacy plaintext keys are hashed on import,
                    // never stored. Biometric enrolment is device-bound and
                    // is deliberately NOT restored from backup.
                    if (secObj.has("master_recovery_record")) {
                        storage.importMasterRecoveryRecord(
                            secObj.getString("master_recovery_record")
                        )
                    } else if (secObj.has("master_recovery_key")) {
                        storage.importMasterRecoveryRecord(
                            secObj.getString("master_recovery_key")
                        )
                    }
                    if (secObj.has("app_lock_record")) {
                        storage.importAppLockRecord(secObj.getString("app_lock_record"))
                    } else if (secObj.has("app_lock_pin")) {
                        storage.importAppLockRecord(secObj.getString("app_lock_pin"))
                    }
                    if (secObj.has("app_lock_timeout_ms")) {
                        storage.setAppLockTimeoutMs(secObj.getLong("app_lock_timeout_ms"))
                    }
                    val pinRecords = when {
                        secObj.has("session_pin_records") ->
                            secObj.getJSONObject("session_pin_records")
                        secObj.has("session_pins") -> secObj.getJSONObject("session_pins")
                        else -> null
                    }
                    pinRecords?.keys()?.forEach { sid ->
                        storage.importSessionPinRecord(sid, pinRecords.getString(sid))
                    }
                    if (secObj.has("imported_exits")) {
                        val exitsArr = secObj.getJSONArray("imported_exits")
                        val restoredExits = mutableListOf<
                            me.gomaaintelligence.browser.core.network.ImportedExit>()
                        for (i in 0 until exitsArr.length()) {
                            val eObj = exitsArr.getJSONObject(i)
                            fun strList(key: String): List<String> {
                                val arr = eObj.optJSONArray(key) ?: return emptyList()
                                return buildList {
                                    for (j in 0 until arr.length()) add(arr.getString(j))
                                }
                            }
                            when (eObj.optString("type")) {
                                "wireguard" -> restoredExits.add(
                                    me.gomaaintelligence.browser.core.network
                                        .ImportedExit.WireGuard(
                                            displayName = eObj.getString("name"),
                                            declaredCountry = eObj.getString("country"),
                                            privateKey = eObj.getString("privateKey"),
                                            addresses = strList("addresses"),
                                            dns = strList("dns"),
                                            mtu = if (eObj.has("mtu")) eObj.getInt("mtu") else null,
                                            peerPublicKey = eObj.getString("peerPublicKey"),
                                            presharedKey = if (eObj.has("presharedKey")) {
                                                eObj.getString("presharedKey")
                                            } else {
                                                null
                                            },
                                            allowedIps = strList("allowedIps"),
                                            endpointHost = eObj.getString("endpointHost"),
                                            endpointPort = eObj.getInt("endpointPort"),
                                            persistentKeepalive = if (eObj.has("keepalive")) {
                                                eObj.getInt("keepalive")
                                            } else {
                                                null
                                            }
                                        )
                                )
                                "socks5" -> restoredExits.add(
                                    me.gomaaintelligence.browser.core.network
                                        .ImportedExit.Socks5(
                                            displayName = eObj.getString("name"),
                                            declaredCountry = eObj.getString("country"),
                                            host = eObj.getString("host"),
                                            port = eObj.getInt("port"),
                                            username = if (eObj.has("username")) {
                                                eObj.getString("username")
                                            } else {
                                                null
                                            },
                                            password = if (eObj.has("password")) {
                                                eObj.getString("password")
                                            } else {
                                                null
                                            },
                                            remoteDns = eObj.optBoolean("remoteDns", true)
                                        )
                                )
                            }
                        }
                        if (restoredExits.isNotEmpty()) {
                            storage.saveImportedExits(restoredExits)
                        }
                    }
                }

                // Also check v1 legacy location inside preferences
                if (payload.has("preferences")) {
                    val prefsObj = payload.getJSONObject("preferences")
                    if (prefsObj.has("master_recovery_key")) {
                        storage.setMasterRecoveryKey(prefsObj.getString("master_recovery_key"))
                    }
                    if (prefsObj.has("session_pins")) {
                        val pinsObj = prefsObj.getJSONObject("session_pins")
                        pinsObj.keys().forEach { sid ->
                            storage.setSessionPin(sid, pinsObj.getString(sid))
                        }
                    }
                }
            }

            // 3. Restore Logos & Custom Icons FIRST so images exist on disk for services
            if (payload.has("logos_zip")) {
                val logosZipBase64 = payload.getString("logos_zip")
                if (logosZipBase64.isNotBlank()) {
                    try {
                        val zipBytes = Base64.getDecoder().decode(logosZipBase64)
                        unzipDirectory(zipBytes, context.filesDir)
                        Log.i(TAG, "Successfully restored logos and custom icons from backup")
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed unpacking logos from backup", e)
                    }
                }
            }

            // 4. Restore Services with normalized icon paths across devices/user profiles
            var restoredServiceCount = 0
            if (options.restoreServices && payload.has("services")) {
                val servicesArr = payload.getJSONArray("services")
                for (i in 0 until servicesArr.length()) {
                    val sObj = servicesArr.getJSONObject(i)
                    val rawIconPath = if (sObj.has("iconPath")) sObj.getString("iconPath") else null
                    val normalizedIconPath = if (!rawIconPath.isNullOrBlank()) {
                        if (rawIconPath.startsWith("http://", ignoreCase = true) || rawIconPath.startsWith("https://", ignoreCase = true)) {
                            rawIconPath
                        } else {
                            val fileName = File(rawIconPath).name
                            if (rawIconPath.contains("/logos/")) {
                                File(File(context.filesDir, "logos"), fileName).absolutePath
                            } else {
                                File(context.filesDir, fileName).absolutePath
                            }
                        }
                    } else {
                        val cachedFile = File(File(context.filesDir, "logos"), "${sObj.getString("id").lowercase()}.png")
                        if (cachedFile.exists()) cachedFile.absolutePath else null
                    }

                    val service = AIService(
                        id = sObj.getString("id"),
                        name = sObj.getString("name"),
                        url = sObj.getString("url"),
                        faviconUrl = sObj.getString("faviconUrl"),
                        iconPath = normalizedIconPath,
                        customUserAgent = if (sObj.has("customUserAgent")) sObj.getString("customUserAgent") else null,
                        widgetSessionId = if (sObj.has("widgetSessionId")) sObj.getString("widgetSessionId") else null,
                        notificationsEnabled = sObj.optBoolean("notificationsEnabled", true),
                        sortOrder = sObj.optInt("sortOrder", 0),
                        createdAt = sObj.optLong("createdAt", System.currentTimeMillis())
                    )
                    db.serviceDao().insertService(service)
                    restoredServiceCount++
                }
            }

            // 5. Restore Sessions
            var restoredSessionCount = 0
            if (options.restoreServices && payload.has("sessions")) {
                val sessionsArr = payload.getJSONArray("sessions")
                for (i in 0 until sessionsArr.length()) {
                    val sObj = sessionsArr.getJSONObject(i)
                    val session = Session(
                        id = sObj.getString("id"),
                        serviceId = sObj.getString("serviceId"),
                        accountName = sObj.getString("accountName"),
                        isDefault = sObj.optBoolean("isDefault", false),
                        lastAccessed = sObj.optLong("lastAccessed", System.currentTimeMillis()),
                        cookieStorePath = if (sObj.has("cookieStorePath")) sObj.getString("cookieStorePath") else null,
                        notificationsEnabled = sObj.optBoolean("notificationsEnabled", true),
                        themeMode = if (sObj.has("themeMode")) sObj.getString("themeMode") else null,
                        customColors = if (sObj.has("customColors")) sObj.getString("customColors") else null,
                        createdAt = sObj.optLong("createdAt", System.currentTimeMillis()),
                        isPinned = sObj.optBoolean("isPinned", false),
                        isArchived = sObj.optBoolean("isArchived", false),
                        groupName = if (sObj.has("groupName")) sObj.getString("groupName") else null,
                        routeKind = sObj.optString("routeKind", "DIRECT"),
                        routeCountry = if (sObj.has("routeCountry")) {
                            sObj.getString("routeCountry")
                        } else {
                            null
                        },
                        routeEpoch = sObj.optLong("routeEpoch", 0),
                        avatarPhotoPath = if (sObj.has("avatarPhotoPath")) {
                            File(sObj.getString("avatarPhotoPath")).name
                        } else {
                            null
                        }
                    )
                    db.sessionDao().insertSession(session)
                    if (sObj.has("geckoSessionState")) {
                        storage.saveSessionState(session.id, sObj.getString("geckoSessionState"))
                    }
                    restoredSessionCount++
                }
            }

            // 5b. Restore identity gallery photos.
            if (payload.has("identity_photos_zip")) {
                try {
                    val zipBytes = Base64.getDecoder()
                        .decode(payload.getString("identity_photos_zip"))
                    val photosDir = File(
                        context.filesDir,
                        me.gomaaintelligence.browser.core.data.IdentityPhotoStore.DIRECTORY_NAME
                    )
                    unzipDirectory(zipBytes, photosDir)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed unpacking identity photos from backup", e)
                }
            }

            // 6. Restore Web Logins & Cookies (Gecko Profile)
            if (options.restoreLogins && payload.has("mozilla_profile_zip")) {
                val zipBase64 = payload.getString("mozilla_profile_zip")
                if (zipBase64.isNotBlank()) {
                    try {
                        val zipBytes = Base64.getDecoder().decode(zipBase64)
                        val mozillaDir = File(context.filesDir, "mozilla")
                        if (!mozillaDir.exists()) mozillaDir.mkdirs()

                        // Determine existing active default profile folder name on this device if any
                        val existingProfilesIni = File(mozillaDir, "profiles.ini")
                        val activeProfileName = if (existingProfilesIni.exists()) {
                            parseDefaultProfilePath(existingProfilesIni)
                        } else null

                        val activeProfileDir = if (activeProfileName != null && File(mozillaDir, activeProfileName).exists()) {
                            File(mozillaDir, activeProfileName)
                        } else {
                            mozillaDir.listFiles()?.firstOrNull { it.isDirectory && it.name.endsWith(".default") }
                        }

                        // Stage extraction in temporary cache directory to avoid any locked files or collisions
                        val stagingDir = File(context.cacheDir, "mozilla_stage_${System.currentTimeMillis()}")
                        stagingDir.mkdirs()
                        try {
                            unzipDirectory(zipBytes, stagingDir)

                            // Find the backed up default profile folder in staging
                            val stagedProfilesIni = File(stagingDir, "profiles.ini")
                            val stagedProfileName = if (stagedProfilesIni.exists()) {
                                parseDefaultProfilePath(stagedProfilesIni)
                            } else null

                            val sourceProfileDir = if (stagedProfileName != null && File(stagingDir, stagedProfileName).exists()) {
                                File(stagingDir, stagedProfileName)
                            } else {
                                stagingDir.listFiles()?.firstOrNull { it.isDirectory && it.name.endsWith(".default") }
                            }

                            if (sourceProfileDir != null && sourceProfileDir.exists()) {
                                // 1. Target the active profile directory on this device, or create target directory
                                val targetDir = activeProfileDir ?: File(mozillaDir, sourceProfileDir.name).also { it.mkdirs() }

                                // Delete WAL / SHM and lock files in target directory before copying to prevent SQLite journal replay
                                listOf(
                                    "cookies.sqlite-wal", "cookies.sqlite-shm",
                                    "storage.sqlite-wal", "storage.sqlite-shm",
                                    "webappsstore.sqlite-wal", "webappsstore.sqlite-shm",
                                    "formhistory.sqlite-wal", "formhistory.sqlite-shm",
                                    "permissions.sqlite-wal", "permissions.sqlite-shm",
                                    "lock", ".parentlock", "parent.lock"
                                ).forEach { fileName ->
                                    val f = File(targetDir, fileName)
                                    if (f.exists()) f.delete()
                                }

                                sourceProfileDir.copyRecursively(targetDir, overwrite = true)
                                cleanupLockFiles(targetDir)

                                // Also ensure profiles.ini exists and points to the target profile
                                val profilesIni = File(mozillaDir, "profiles.ini")
                                val iniContent = "[General]\nStartWithLastProfile=1\nVersion=2\n\n[Profile0]\nName=default\nIsRelative=1\nPath=${targetDir.name}\nDefault=1\n"
                                profilesIni.writeText(iniContent)

                                cleanupLockFiles(mozillaDir)
                                Log.i(TAG, "Successfully restored Gecko profile files into ${targetDir.name}")
                            } else {
                                Log.w(TAG, "No valid .default profile found in backup zip staging")
                            }
                        } finally {
                            stagingDir.deleteRecursively()
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed unpacking mozilla profile from backup", e)
                    }
                }
            }

            Log.i(TAG, "Successfully restored backup with options: $options")
            Result.success(restoredSessionCount)
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to restore backup", e)
            Result.failure(e)
        }
    }

    private val EXCLUDED_PROFILE_NAMES = setOf(
        "lock", "parent.lock", ".parentlock",
        "cache2", "cache", "thumbnails", "startupCache", "shader-cache",
        "safebrowsing", "security_state",
        "minidumps", "crashes", "Crash Reports", "Pending Pings",
        "saved-telemetry-pings", "jumpListCache",
        "datareporting", "gmp-gmpopenh264", "weave", "features",
        "sessionstore-backups", "AlternateDataStorage", "serviceworker.txt"
    )

    private fun zipDirectory(sourceDir: File, out: ZipOutputStream, basePath: String) {
        val files = sourceDir.listFiles() ?: return
        for (file in files) {
            val name = file.name
            try {
                if (java.nio.file.Files.isSymbolicLink(file.toPath())) {
                    continue
                }
            } catch (_: Exception) {
                continue
            }
            if (EXCLUDED_PROFILE_NAMES.contains(name) || name.endsWith(".lock") || name.endsWith(".tmp") || name.endsWith(".bak")) {
                continue
            }
            // Skip large media/blob files (> 10MB) - auth databases are tiny (< 5MB)
            if (file.isFile && file.length() > 10 * 1024 * 1024) {
                Log.d(TAG, "Skipping oversized file in backup: $name (${file.length()} bytes)")
                continue
            }
            val entryPath = if (basePath.isEmpty()) name else "$basePath/$name"
            if (entryPath.contains("storage/permanent/chrome") ||
                entryPath.contains("storage/temporary") ||
                entryPath.contains("/cache/") ||
                entryPath.endsWith("/cache") ||
                entryPath.contains("CacheStorage")
            ) {
                continue
            }
            if (file.isDirectory) {
                try {
                    out.putNextEntry(ZipEntry("$entryPath/"))
                    out.closeEntry()
                    zipDirectory(file, out, entryPath)
                } catch (e: Exception) {
                    Log.w(TAG, "Error writing zip directory entry: $entryPath", e)
                }
            } else {
                try {
                    out.putNextEntry(ZipEntry(entryPath))
                    file.inputStream().buffered().use { input -> input.copyTo(out) }
                    out.closeEntry()
                } catch (e: Exception) {
                    Log.w(TAG, "Skipping unreadable file during zip: $entryPath", e)
                    try { out.closeEntry() } catch (_: Exception) {}
                }
            }
        }
    }

    private fun unzipDirectory(zipBytes: ByteArray, targetDir: File) {
        if (!targetDir.exists()) targetDir.mkdirs()
        // Zip-bomb limits: a hostile backup must not fill the device.
        val maxEntries = 5_000
        val maxTotalBytes = 512L * 1024 * 1024
        val maxEntryBytes = 64L * 1024 * 1024
        var entryCount = 0
        var totalBytes = 0L
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                entryCount++
                if (entryCount > maxEntries) {
                    throw IllegalStateException("Backup archive has too many entries")
                }
                val outFile = File(targetDir, entry.name)
                // Prevent Zip Slip vulnerability (strictly check against target directory with separator)
                val canonicalTarget = targetDir.canonicalPath.let { if (it.endsWith(File.separator)) it else it + File.separator }
                if (!outFile.canonicalPath.startsWith(canonicalTarget)) {
                    Log.w(TAG, "Blocked Zip Slip attempt: ${entry.name}")
                    entry = zis.nextEntry
                    continue
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    outFile.outputStream().use { fos ->
                        val buffer = ByteArray(64 * 1024)
                        var entryBytes = 0L
                        while (true) {
                            val read = zis.read(buffer)
                            if (read <= 0) break
                            entryBytes += read
                            totalBytes += read
                            if (entryBytes > maxEntryBytes || totalBytes > maxTotalBytes) {
                                throw IllegalStateException(
                                    "Backup archive exceeds size limits"
                                )
                            }
                            fos.write(buffer, 0, read)
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    private fun writeOptimizedIcon(file: File, zos: ZipOutputStream, entryName: String) {
        try {
            if (file.length() > 256 * 1024) {
                val bitmap = BitmapFactory.decodeFile(file.absolutePath)
                if (bitmap != null) {
                    val maxDim = maxOf(bitmap.width, bitmap.height)
                    val scaledBitmap = if (maxDim > 512) {
                        val scale = 512f / maxDim
                        Bitmap.createScaledBitmap(
                            bitmap,
                            (bitmap.width * scale).toInt().coerceAtLeast(1),
                            (bitmap.height * scale).toInt().coerceAtLeast(1),
                            true
                        )
                    } else bitmap

                    zos.putNextEntry(ZipEntry(entryName))
                    scaledBitmap.compress(Bitmap.CompressFormat.PNG, 90, zos)
                    zos.closeEntry()
                    if (scaledBitmap != bitmap) scaledBitmap.recycle()
                    bitmap.recycle()
                    return
                }
            }
            zos.putNextEntry(ZipEntry(entryName))
            file.inputStream().use { input -> input.copyTo(zos) }
            zos.closeEntry()
        } catch (e: Exception) {
            Log.w(TAG, "Failed writing icon entry $entryName", e)
            try { zos.closeEntry() } catch (_: Exception) {}
        }
    }

    private fun parseDefaultProfilePath(profilesIni: File): String? {
        return try {
            val lines = profilesIni.readLines()
            var currentPath: String? = null
            var isDefault = false
            for (line in lines) {
                val trimmed = line.trim()
                if (trimmed.startsWith("[Profile")) {
                    if (isDefault && currentPath != null) return currentPath
                    currentPath = null
                    isDefault = false
                } else if (trimmed.startsWith("Path=")) {
                    currentPath = trimmed.substringAfter("Path=").trim()
                } else if (trimmed == "Default=1") {
                    isDefault = true
                }
            }
            if (isDefault && currentPath != null) currentPath else currentPath
        } catch (_: Exception) {
            null
        }
    }

    private fun updateDefaultProfilePath(profilesIni: File, newPath: String) {
        try {
            val lines = profilesIni.readLines()
            val newLines = lines.map { line ->
                if (line.trim().startsWith("Path=")) {
                    "Path=$newPath"
                } else line
            }
            profilesIni.writeText(newLines.joinToString("\n"))
        } catch (e: Exception) {
            Log.w(TAG, "Failed updating profiles.ini with new path: $newPath", e)
        }
    }

    private fun cleanupLockFiles(dir: File) {
        val files = dir.listFiles() ?: return
        for (f in files) {
            if (f.isDirectory) {
                cleanupLockFiles(f)
            } else if (f.name == "parent.lock" || f.name == ".parentlock" || f.name == "lock" || f.name.endsWith(".lock")) {
                try {
                    // Delete lock files and broken/stale lock symlinks
                    f.delete()
                } catch (_: Exception) {}
            }
        }
    }

    /**
     * Encrypts with the backup password: Argon2id (32 MiB, t=3) + AES-256-GCM,
     * format string bound as AAD so envelopes cannot be transplanted.
     */
    fun encryptString(plaintext: String, password: String): String {
        val cleanPassword = password.trim()
        require(cleanPassword.isNotBlank()) { "Backup password cannot be empty" }
        val random = SecureRandom()
        val salt = ByteArray(SALT_LENGTH_BYTES).also { random.nextBytes(it) }
        val iv = ByteArray(IV_LENGTH_BYTES).also { random.nextBytes(it) }
        val keyBytes = Argon2id.hash(
            cleanPassword.toByteArray(Charsets.UTF_8), salt, BACKUP_KDF_PARAMS
        )
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(keyBytes, "AES"),
            GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv)
        )
        cipher.updateAAD(BACKUP_FORMAT.toByteArray(Charsets.UTF_8))
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        keyBytes.fill(0)

        val envelope = JSONObject().apply {
            put("format", BACKUP_FORMAT)
            put("kdf", "argon2id")
            put("m", BACKUP_KDF_PARAMS.memoryKiB)
            put("t", BACKUP_KDF_PARAMS.iterations)
            put("p", BACKUP_KDF_PARAMS.parallelism)
            put("salt", Base64.getEncoder().encodeToString(salt))
            put("iv", Base64.getEncoder().encodeToString(iv))
            put("ciphertext", Base64.getEncoder().encodeToString(ciphertext))
        }
        return envelope.toString()
    }

    /**
     * Decrypts a v2 (Argon2id) envelope, or a legacy v1 (PBKDF2) envelope
     * from pre-vault builds. Wrong password / tampering fails the GCM tag.
     */
    fun decryptString(envelopeJson: String, password: String): String {
        val cleanPassword = password.trim()
        require(cleanPassword.isNotBlank()) { "Password cannot be empty" }
        val envelope = JSONObject(envelopeJson)
        val format = envelope.optString("format", "")
        val salt = Base64.getDecoder().decode(envelope.getString("salt"))
        val iv = Base64.getDecoder().decode(envelope.getString("iv"))
        val ciphertext = Base64.getDecoder().decode(envelope.getString("ciphertext"))

        val keyBytes = when (format) {
            BACKUP_FORMAT -> Argon2id.hash(
                cleanPassword.toByteArray(Charsets.UTF_8),
                salt,
                Argon2id.Params(
                    memoryKiB = envelope.getInt("m"),
                    iterations = envelope.getInt("t"),
                    parallelism = envelope.getInt("p")
                )
            )
            BACKUP_FORMAT_V1 -> deriveKey(cleanPassword, salt).encoded
            else -> throw IllegalArgumentException(
                "Unsupported or corrupt backup file format: $format"
            )
        }
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(keyBytes, "AES"),
                GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv)
            )
            if (format == BACKUP_FORMAT) {
                cipher.updateAAD(BACKUP_FORMAT.toByteArray(Charsets.UTF_8))
            }
            return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } finally {
            keyBytes.fill(0)
        }
    }

    /** Delete a backup file the user picked (SAF document). */
    fun deleteBackupFile(context: Context, uri: android.net.Uri): Boolean {
        return try {
            android.provider.DocumentsContract.deleteDocument(
                context.contentResolver, uri
            )
        } catch (e: Exception) {
            Log.w(TAG, "Deleting backup file failed", e)
            false
        }
    }

    private fun deriveKey(password: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, PBKDF2_ITERATIONS, KEY_LENGTH_BITS)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val keyBytes = factory.generateSecret(spec).encoded
        return SecretKeySpec(keyBytes, "AES")
    }
}
