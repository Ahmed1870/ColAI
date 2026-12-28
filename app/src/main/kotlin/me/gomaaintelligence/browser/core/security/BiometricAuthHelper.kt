package me.gomaaintelligence.browser.core.security

import android.content.Context
import android.content.ContextWrapper
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

enum class BiometricAvailability {
    AVAILABLE,
    NOT_ENROLLED,
    UNAVAILABLE
}

/**
 * Prevents background App Lock from triggering when ColAI intentionally launches
 * system sheets (document pickers, photo pickers, runtime permissions, or BiometricPrompt).
 */
object AppLockGuard {
    @Volatile
    private var suppressNextStop: Boolean = false

    fun suppressNextStop() {
        suppressNextStop = true
    }

    fun consumeSuppression(): Boolean {
        val wasSuppressed = suppressNextStop
        suppressNextStop = false
        return wasSuppressed
    }

    fun clear() {
        suppressNextStop = false
    }
}

/**
 * Wraps AndroidX BiometricManager and BiometricPrompt for UI-level biometric gates
 * across App Lock, isolated container sessions, and الهويات.
 */
object BiometricAuthHelper {

    private const val ALLOWED_AUTHENTICATORS =
        BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.BIOMETRIC_WEAK

    fun checkAvailability(context: Context): BiometricAvailability {
        val manager = BiometricManager.from(context.applicationContext)
        return when (manager.canAuthenticate(ALLOWED_AUTHENTICATORS)) {
            BiometricManager.BIOMETRIC_SUCCESS -> BiometricAvailability.AVAILABLE
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> BiometricAvailability.NOT_ENROLLED
            else -> BiometricAvailability.UNAVAILABLE
        }
    }

    fun isBiometricAvailable(context: Context): Boolean {
        return checkAvailability(context) == BiometricAvailability.AVAILABLE
    }

    fun authenticate(
        context: Context,
        title: String,
        subtitle: String,
        negativeButtonText: String = "Use PIN",
        onSuccess: () -> Unit,
        onError: ((String) -> Unit)? = null,
        onFailed: (() -> Unit)? = null
    ) {
        val activity = findFragmentActivity(context)
        if (activity == null) {
            onError?.invoke("Biometric prompt requires an active window.")
            return
        }
        if (!isBiometricAvailable(activity)) {
            onError?.invoke("No biometrics enrolled on this device.")
            return
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                super.onAuthenticationSucceeded(result)
                AppLockGuard.clear()
                onSuccess()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                super.onAuthenticationError(errorCode, errString)
                AppLockGuard.clear()
                // User-cancelled / negative-button taps return control quietly to the PIN keypad
                val isUserCancel = errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                    errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                    errorCode == BiometricPrompt.ERROR_CANCELED
                if (!isUserCancel) {
                    onError?.invoke(errString.toString())
                }
            }

            override fun onAuthenticationFailed() {
                super.onAuthenticationFailed()
                onFailed?.invoke()
            }
        }

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setNegativeButtonText(negativeButtonText)
            .setAllowedAuthenticators(ALLOWED_AUTHENTICATORS)
            .build()

        AppLockGuard.suppressNextStop()
        BiometricPrompt(activity, executor, callback).authenticate(promptInfo)
    }

    /**
     * Crypto-bound unlock: the prompt carries a CryptoObject cipher whose
     * KeyStore key requires a strong biometric per use. Success means the
     * vault token actually decrypted and matched — not merely that the
     * prompt returned OK. Any failure leaves PIN entry available.
     */
    fun authenticateCrypto(
        context: Context,
        title: String,
        subtitle: String,
        storage: EncryptedStorage,
        negativeButtonText: String = "Use PIN",
        onSuccess: () -> Unit,
        onError: ((String) -> Unit)? = null,
        onFailed: (() -> Unit)? = null
    ) {
        val activity = findFragmentActivity(context)
        if (activity == null) {
            onError?.invoke("Biometric prompt requires an active window.")
            return
        }
        val stored = storage.biometricStoredToken()
        val expected = storage.biometricExpectedToken()
        if (stored == null || expected == null) {
            onError?.invoke("Biometric unlock is not enrolled. Use PIN, then re-enable it in Settings.")
            return
        }
        val cipher = when (val prepared = VaultKeys.prepareBiometricUnlock(stored)) {
            is VaultKeys.BiometricPrepare.Ready -> prepared.cipher
            VaultKeys.BiometricPrepare.KeyInvalidated -> {
                // New biometric enrolled on device: drop the dead enrolment.
                storage.setBiometricUnlockEnabled(false)
                onError?.invoke("Biometrics changed on this device. Use PIN, then re-enable biometric unlock.")
                return
            }
            VaultKeys.BiometricPrepare.NotEnrolled -> {
                onError?.invoke("Biometric unlock is not enrolled. Use PIN.")
                return
            }
            is VaultKeys.BiometricPrepare.Failed -> {
                onError?.invoke("Biometric unlock unavailable. Use PIN.")
                return
            }
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                super.onAuthenticationSucceeded(result)
                AppLockGuard.clear()
                val authenticatedCipher = result.cryptoObject?.cipher
                if (authenticatedCipher != null &&
                    VaultKeys.completeBiometricUnlock(authenticatedCipher, stored, expected)
                ) {
                    onSuccess()
                } else {
                    onError?.invoke("Biometric unlock failed verification. Use PIN.")
                }
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                super.onAuthenticationError(errorCode, errString)
                AppLockGuard.clear()
                val isUserCancel = errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                    errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                    errorCode == BiometricPrompt.ERROR_CANCELED
                if (!isUserCancel) {
                    onError?.invoke(errString.toString())
                }
            }

            override fun onAuthenticationFailed() {
                super.onAuthenticationFailed()
                onFailed?.invoke()
            }
        }

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setNegativeButtonText(negativeButtonText)
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()

        AppLockGuard.suppressNextStop()
        BiometricPrompt(activity, executor, callback)
            .authenticate(promptInfo, BiometricPrompt.CryptoObject(cipher))
    }

    private tailrec fun findFragmentActivity(context: Context): FragmentActivity? {
        return when (context) {
            is FragmentActivity -> context
            is ContextWrapper -> findFragmentActivity(context.baseContext)
            else -> null
        }
    }
}
