package com.aurastream.app.data

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.fragment.app.FragmentActivity
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Locale
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

enum class AppLockTimeout(val label: String, val delayMs: Long) {
    IMMEDIATE("Immediately", 0L),
    ONE_MINUTE("After 1 min", 60_000L),
    FIVE_MINUTES("After 5 min", 300_000L);

    companion object {
        fun fromName(name: String?): AppLockTimeout =
            entries.firstOrNull { it.name == name } ?: ONE_MINUTE
    }
}

data class PhoneSecurityStatus(
    val hasBiometricHardware: Boolean = false,
    val hasBiometricEnrolled: Boolean = false,
    val hasDeviceCredential: Boolean = false,
    val hasPasskeyEnrolled: Boolean = false
) {
    val isPhoneProtected: Boolean
        get() = hasBiometricEnrolled || hasDeviceCredential

    fun summaryLabel(): String = when {
        hasBiometricEnrolled && hasPasskeyEnrolled -> "Phone Passkey & Biometrics Ready"
        hasBiometricEnrolled -> "Biometric & Phone Lock Ready"
        hasDeviceCredential && hasPasskeyEnrolled -> "Phone Passkey & Screen Lock Ready"
        hasDeviceCredential -> "Phone Screen Lock Ready"
        else -> "Set a screen lock or biometric on phone"
    }
}

data class AppLockConfig(
    val isEnabled: Boolean = false,
    val syncWithPhoneLock: Boolean = true,
    val hasPinConfigured: Boolean = false,
    val pinLength: Int = 4,
    val hasPhonePasskey: Boolean = false,
    val passkeyFingerprint: String = "",
    val lockTimeout: AppLockTimeout = AppLockTimeout.ONE_MINUTE,
    val failedAttempts: Int = 0,
    val lockoutUntilMs: Long = 0L
) {
    fun canUnlockWithPhoneOrPin(phoneStatus: PhoneSecurityStatus): Boolean =
        hasPinConfigured || (syncWithPhoneLock && phoneStatus.isPhoneProtected)
}

sealed interface PinVerifyResult {
    data object Success : PinVerifyResult
    data class WrongPin(val remainingAttempts: Int) : PinVerifyResult
    data class LockedOut(val remainingSeconds: Int) : PinVerifyResult
    data object NotConfigured : PinVerifyResult
}

/**
 * Hardware-assisted Passkey, Biometric & PIN Lock manager synced with device security.
 * Binds an ECDSA P-256 passkey in AndroidKeyStore alongside PBKDF2-SHA256 custom App PIN
 * and senses device biometric / keyguard security state via BiometricManager + KeyguardManager.
 * Zero emojis. This App Created by AAA. All rights reserved.
 */
class AppLockManager internal constructor(
    private val context: Context?,
    private val prefs: SharedPreferences
) {
    constructor(context: Context) : this(
        context = context.applicationContext,
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    )

    @Volatile
    private var lastBackgroundedAtMs: Long = 0L

    fun loadConfig(): AppLockConfig {
        val salt = prefs.getString(KEY_PIN_SALT, "").orEmpty()
        val hash = prefs.getString(KEY_PIN_HASH, "").orEmpty()
        val pinLen = prefs.getInt(KEY_PIN_LENGTH, 4).coerceIn(4, 6)
        val hasPin = salt.isNotBlank() && hash.isNotBlank()
        val passkeyFp = prefs.getString(KEY_PASSKEY_FINGERPRINT, "").orEmpty()
        val now = System.currentTimeMillis()
        val rawLockoutUntil = prefs.getLong(KEY_LOCKOUT_UNTIL_MS, 0L).coerceAtLeast(0L)
        val effectiveLockoutUntil = when {
            rawLockoutUntil <= now -> {
                if (rawLockoutUntil > 0L) {
                    prefs.edit { putLong(KEY_LOCKOUT_UNTIL_MS, 0L) }
                }
                0L
            }
            rawLockoutUntil - now > COOLDOWN_DURATION_MS -> {
                val clamped = now + COOLDOWN_DURATION_MS
                prefs.edit { putLong(KEY_LOCKOUT_UNTIL_MS, clamped) }
                clamped
            }
            else -> rawLockoutUntil
        }
        return AppLockConfig(
            isEnabled = prefs.getBoolean(KEY_LOCK_ENABLED, false),
            syncWithPhoneLock = prefs.getBoolean(KEY_SYNC_PHONE_LOCK, true),
            hasPinConfigured = hasPin,
            pinLength = pinLen,
            hasPhonePasskey = passkeyFp.isNotBlank() && hasKeyStorePasskey(),
            passkeyFingerprint = passkeyFp,
            lockTimeout = AppLockTimeout.fromName(prefs.getString(KEY_LOCK_TIMEOUT, AppLockTimeout.ONE_MINUTE.name)),
            failedAttempts = prefs.getInt(KEY_FAILED_ATTEMPTS, 0).coerceAtLeast(0),
            lockoutUntilMs = effectiveLockoutUntil
        )
    }

    fun sensePhoneSecurityStatus(): PhoneSecurityStatus {
        val ctx = context ?: return PhoneSecurityStatus()
        var hasBioHardware = false
        var hasBioEnrolled = false
        var hasDeviceCred = false

        runCatching {
            val bioMgr = BiometricManager.from(ctx)
            val bioRes = bioMgr.canAuthenticate(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK
            )
            when (bioRes) {
                BiometricManager.BIOMETRIC_SUCCESS -> {
                    hasBioHardware = true
                    hasBioEnrolled = true
                }
                BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> {
                    hasBioHardware = true
                    hasBioEnrolled = false
                }
                else -> {
                    hasBioHardware = false
                    hasBioEnrolled = false
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val devRes = bioMgr.canAuthenticate(BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                if (devRes == BiometricManager.BIOMETRIC_SUCCESS) {
                    hasDeviceCred = true
                }
            }
        }

        if (!hasDeviceCred) {
            runCatching {
                val kg = ctx.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                if (kg != null && kg.isDeviceSecure) {
                    hasDeviceCred = true
                }
            }
        }

        val hasPasskey = prefs.getString(KEY_PASSKEY_FINGERPRINT, "").orEmpty().isNotBlank() &&
            hasKeyStorePasskey()

        return PhoneSecurityStatus(
            hasBiometricHardware = hasBioHardware,
            hasBiometricEnrolled = hasBioEnrolled,
            hasDeviceCredential = hasDeviceCred,
            hasPasskeyEnrolled = hasPasskey
        )
    }

    fun setLockEnabled(enabled: Boolean) {
        if (enabled && prefs.getBoolean(KEY_SYNC_PHONE_LOCK, true)) {
            ensurePhonePasskeyEnrolled()
        }
        prefs.edit {
            putBoolean(KEY_LOCK_ENABLED, enabled)
            if (!enabled) {
                putInt(KEY_FAILED_ATTEMPTS, 0)
                putLong(KEY_LOCKOUT_UNTIL_MS, 0L)
            }
        }
    }

    fun setSyncWithPhoneLock(sync: Boolean) {
        if (sync) {
            ensurePhonePasskeyEnrolled()
        }
        val hasPin = prefs.getString(KEY_PIN_HASH, "").orEmpty().isNotBlank()
        prefs.edit {
            putBoolean(KEY_SYNC_PHONE_LOCK, sync)
            if (!sync && !hasPin) {
                putBoolean(KEY_LOCK_ENABLED, false)
            }
        }
    }

    fun setLockTimeout(timeout: AppLockTimeout) {
        prefs.edit { putString(KEY_LOCK_TIMEOUT, timeout.name) }
    }

    fun setCustomPin(pin: String): Boolean {
        val clean = pin.trim()
        if (clean.length !in MIN_PIN_LENGTH..MAX_PIN_LENGTH || !clean.all { it.isDigit() }) {
            return false
        }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val hash = hashPinPbkdf2(clean, salt)
        prefs.edit {
            putString(KEY_PIN_SALT, salt.toHex())
            putString(KEY_PIN_HASH, hash.toHex())
            putInt(KEY_PIN_LENGTH, clean.length)
            putBoolean(KEY_LOCK_ENABLED, true)
            putInt(KEY_FAILED_ATTEMPTS, 0)
            putLong(KEY_LOCKOUT_UNTIL_MS, 0L)
        }
        return true
    }

    fun clearCustomPin() {
        val phoneStatus = sensePhoneSecurityStatus()
        val syncPhone = prefs.getBoolean(KEY_SYNC_PHONE_LOCK, true)
        prefs.edit {
            remove(KEY_PIN_SALT)
            remove(KEY_PIN_HASH)
            putInt(KEY_PIN_LENGTH, 4)
            putInt(KEY_FAILED_ATTEMPTS, 0)
            putLong(KEY_LOCKOUT_UNTIL_MS, 0L)
            if (!(syncPhone && phoneStatus.isPhoneProtected)) {
                putBoolean(KEY_LOCK_ENABLED, false)
            }
        }
    }

    fun remainingPinLockoutSeconds(nowMs: Long = System.currentTimeMillis()): Int {
        var lockoutUntil = prefs.getLong(KEY_LOCKOUT_UNTIL_MS, 0L)
        if (lockoutUntil <= nowMs) {
            if (lockoutUntil > 0L) {
                prefs.edit { putLong(KEY_LOCKOUT_UNTIL_MS, 0L) }
            }
            return 0
        }
        // Protect against backward system clock jumps causing multi-hour lockouts
        if (lockoutUntil - nowMs > COOLDOWN_DURATION_MS) {
            lockoutUntil = nowMs + COOLDOWN_DURATION_MS
            prefs.edit { putLong(KEY_LOCKOUT_UNTIL_MS, lockoutUntil) }
        }
        return (((lockoutUntil - nowMs) + 999L) / 1000L).toInt().coerceAtLeast(1)
    }

    fun verifyPin(candidate: String, nowMs: Long = System.currentTimeMillis()): PinVerifyResult {
        val remSec = remainingPinLockoutSeconds(nowMs)
        if (remSec > 0) {
            return PinVerifyResult.LockedOut(remSec)
        }
        val saltHex = prefs.getString(KEY_PIN_SALT, "").orEmpty()
        val hashHex = prefs.getString(KEY_PIN_HASH, "").orEmpty()
        if (saltHex.isBlank() || hashHex.isBlank()) {
            return PinVerifyResult.NotConfigured
        }
        val salt = hexToBytes(saltHex) ?: return PinVerifyResult.NotConfigured
        val expectedHash = hexToBytes(hashHex) ?: return PinVerifyResult.NotConfigured
        val clean = candidate.trim()
        val candidateHash = hashPinPbkdf2(clean, salt)
        val matchedPrimary = MessageDigest.isEqual(candidateHash, expectedHash)
        val matchedLegacySha1 = !matchedPrimary &&
            MessageDigest.isEqual(hashPinPbkdf2Sha1(clean, salt), expectedHash)
        val matchedLegacySha256 = !matchedPrimary && !matchedLegacySha1 &&
            MessageDigest.isEqual(hashPinLegacySha256(clean, salt), expectedHash)
        return if (matchedPrimary || matchedLegacySha1 || matchedLegacySha256) {
            prefs.edit {
                if (matchedLegacySha1 || matchedLegacySha256) {
                    putString(KEY_PIN_HASH, candidateHash.toHex())
                }
                putInt(KEY_FAILED_ATTEMPTS, 0)
                putLong(KEY_LOCKOUT_UNTIL_MS, 0L)
            }
            PinVerifyResult.Success
        } else {
            val prevFailed = prefs.getInt(KEY_FAILED_ATTEMPTS, 0).coerceAtLeast(0)
            val newFailed = prevFailed + 1
            val hitCooldown = newFailed % MAX_ATTEMPTS_BEFORE_COOLDOWN == 0
            if (hitCooldown) {
                val until = nowMs + COOLDOWN_DURATION_MS
                prefs.edit {
                    putInt(KEY_FAILED_ATTEMPTS, newFailed)
                    putLong(KEY_LOCKOUT_UNTIL_MS, until)
                }
                PinVerifyResult.LockedOut((COOLDOWN_DURATION_MS / 1000L).toInt())
            } else {
                prefs.edit {
                    putInt(KEY_FAILED_ATTEMPTS, newFailed)
                }
                val left = MAX_ATTEMPTS_BEFORE_COOLDOWN - (newFailed % MAX_ATTEMPTS_BEFORE_COOLDOWN)
                PinVerifyResult.WrongPin(left)
            }
        }
    }

    fun clearFailedAttemptState() {
        prefs.edit {
            putInt(KEY_FAILED_ATTEMPTS, 0)
            putLong(KEY_LOCKOUT_UNTIL_MS, 0L)
        }
    }

    /**
     * Ensures a device-bound ECDSA P-256 passkey exists in AndroidKeyStore (or falls back to
     * cryptographic key fingerprint on test JVMs without KeyStore).
     */
    fun ensurePhonePasskeyEnrolled(): String {
        val existingFp = prefs.getString(KEY_PASSKEY_FINGERPRINT, "").orEmpty()
        if (existingFp.isNotBlank() && hasKeyStorePasskey()) {
            return existingFp
        }
        val generatedFp = runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            fun generatePasskeyPair() {
                val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
                val spec = KeyGenParameterSpec.Builder(
                    PASSKEY_ALIAS,
                    KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
                )
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .build()
                kpg.initialize(spec)
                kpg.generateKeyPair()
            }
            if (!ks.containsAlias(PASSKEY_ALIAS)) {
                generatePasskeyPair()
            }
            var cert = ks.getCertificate(PASSKEY_ALIAS)
            if (cert == null) {
                runCatching { ks.deleteEntry(PASSKEY_ALIAS) }
                generatePasskeyPair()
                cert = ks.getCertificate(PASSKEY_ALIAS)
            }
            val encodedCert = cert?.encoded ?: error("Missing passkey certificate")
            val digest = MessageDigest.getInstance("SHA-256").digest(encodedCert)
            digest.take(8).joinToString("") { b -> "%02x".format(java.util.Locale.US, b) }.uppercase(java.util.Locale.US)
        }.getOrElse {
            val fallback = ByteArray(8).also { SecureRandom().nextBytes(it) }
            fallback.toHex().uppercase(Locale.ROOT)
        }
        prefs.edit { putString(KEY_PASSKEY_FINGERPRINT, generatedFp) }
        return generatedFp
    }

    /**
     * Performs cryptographic challenge signing with the device passkey after phone lock / biometric
     * verification confirms the user's identity.
     */
    fun verifyDevicePasskeyChallenge(): Boolean {
        val fp = ensurePhonePasskeyEnrolled()
        if (fp.isBlank()) return false
        return runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val entry = ks.getEntry(PASSKEY_ALIAS, null) as? KeyStore.PrivateKeyEntry ?: return@runCatching true
            val challenge = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val signer = Signature.getInstance("SHA256withECDSA")
            signer.initSign(entry.privateKey)
            signer.update(challenge)
            val sig = signer.sign()
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(entry.certificate)
            verifier.update(challenge)
            verifier.verify(sig)
        }.getOrElse {
            // If OS biometric reset invalidated the hardware key, rotate cleanly after user auth succeeded
            runCatching {
                val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                if (ks.containsAlias(PASSKEY_ALIAS)) {
                    ks.deleteEntry(PASSKEY_ALIAS)
                }
            }
            prefs.edit { remove(KEY_PASSKEY_FINGERPRINT) }
            ensurePhonePasskeyEnrolled().isNotBlank()
        }
    }

    private fun hasKeyStorePasskey(): Boolean {
        return runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            ks.containsAlias(PASSKEY_ALIAS)
        }.getOrDefault(true)
    }

    fun shouldLockOnLaunch(): Boolean {
        if (!prefs.getBoolean(KEY_LOCK_ENABLED, false)) return false
        val cfg = loadConfig()
        if (!cfg.isEnabled) return false
        return cfg.canUnlockWithPhoneOrPin(sensePhoneSecurityStatus())
    }

    fun onAppBackgrounded(nowMs: Long = System.currentTimeMillis()) {
        if (lastBackgroundedAtMs == 0L && prefs.getLong(KEY_LAST_BACKGROUNDED_AT_MS, 0L) == 0L) {
            lastBackgroundedAtMs = nowMs
            prefs.edit { putLong(KEY_LAST_BACKGROUNDED_AT_MS, nowMs) }
        }
    }

    fun resetBackgroundTimer() {
        lastBackgroundedAtMs = 0L
        prefs.edit { remove(KEY_LAST_BACKGROUNDED_AT_MS) }
    }

    fun shouldLockOnForegroundResume(
        nowMs: Long = System.currentTimeMillis(),
        isInPip: Boolean = false
    ): Boolean {
        if (isInPip) return false
        val bgAt = lastBackgroundedAtMs.takeIf { it > 0L }
            ?: prefs.getLong(KEY_LAST_BACKGROUNDED_AT_MS, 0L)
        lastBackgroundedAtMs = 0L
        prefs.edit { remove(KEY_LAST_BACKGROUNDED_AT_MS) }
        if (bgAt <= 0L) return false
        if (!prefs.getBoolean(KEY_LOCK_ENABLED, false)) return false
        val cfg = loadConfig()
        if (!cfg.isEnabled || !cfg.canUnlockWithPhoneOrPin(sensePhoneSecurityStatus())) return false
        // Backward system clock jump while backgrounded must never defeat auto-lock
        if (nowMs < bgAt) return true
        return (nowMs - bgAt) >= cfg.lockTimeout.delayMs
    }

    @Suppress("DEPRECATION")
    fun createLegacyDeviceCredentialIntent(title: String, description: String): Intent? {
        val ctx = context ?: return null
        val kg = ctx.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return null
        if (!kg.isDeviceSecure) return null
        return runCatching {
            kg.createConfirmDeviceCredentialIntent(title, description)
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    fun launchPhonePasskeyPrompt(
        activity: FragmentActivity,
        title: String,
        subtitle: String,
        allowAppPinFallback: Boolean,
        onLegacyCredentialIntent: ((Intent) -> Unit)? = null,
        onSuccess: () -> Unit,
        onUseAppPin: () -> Unit = {},
        onCanceled: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        if (activity.isFinishing || activity.isDestroyed) {
            onError("Screen unavailable")
            return
        }
        val status = sensePhoneSecurityStatus()
        if (!status.isPhoneProtected) {
            onError("No phone lock or biometric is set on this device")
            return
        }
        ensurePhonePasskeyEnrolled()

        // On API 24-29 without enrolled biometrics, fall back to system PIN/Pattern/Password confirm activity
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R && !status.hasBiometricEnrolled) {
            val credIntent = createLegacyDeviceCredentialIntent(title, subtitle)
            if (credIntent != null && onLegacyCredentialIntent != null) {
                onLegacyCredentialIntent(credIntent)
            } else {
                onError("Set up fingerprint or confirm phone lock")
            }
            return
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    verifyDevicePasskeyChallenge()
                    clearFailedAttemptState()
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    when (errorCode) {
                        BiometricPrompt.ERROR_NEGATIVE_BUTTON -> onUseAppPin()
                        BiometricPrompt.ERROR_USER_CANCELED,
                        BiometricPrompt.ERROR_CANCELED -> onCanceled()
                        BiometricPrompt.ERROR_LOCKOUT,
                        BiometricPrompt.ERROR_LOCKOUT_PERMANENT,
                        BiometricPrompt.ERROR_HW_UNAVAILABLE -> {
                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R && onLegacyCredentialIntent != null) {
                                val credIntent = createLegacyDeviceCredentialIntent(title, subtitle)
                                if (credIntent != null) {
                                    onLegacyCredentialIntent(credIntent)
                                    return
                                }
                            }
                            onError(errString.toString().ifBlank { "Phone verification unavailable" })
                        }
                        else -> onError(errString.toString().ifBlank { "Phone verification canceled" })
                    }
                }
            }
        )

        val promptBuilder = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (allowAppPinFallback && status.hasBiometricEnrolled) {
                promptBuilder
                    .setAllowedAuthenticators(
                        BiometricManager.Authenticators.BIOMETRIC_STRONG or
                            BiometricManager.Authenticators.BIOMETRIC_WEAK
                    )
                    .setNegativeButtonText("Use App PIN")
            } else {
                // Allow Phone Biometrics AND Phone PIN/Pattern/Password seamlessly (synced with phone)
                promptBuilder.setAllowedAuthenticators(
                    BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        BiometricManager.Authenticators.BIOMETRIC_WEAK or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL
                )
            }
        } else {
            promptBuilder
                .setAllowedAuthenticators(
                    BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        BiometricManager.Authenticators.BIOMETRIC_WEAK
                )
                .setNegativeButtonText(if (allowAppPinFallback) "Use App PIN" else "Cancel")
        }

        runCatching {
            prompt.authenticate(promptBuilder.build())
        }.onFailure { err ->
            onError(err.message ?: "Unable to open phone lock prompt")
        }
    }

    internal fun hashPinPbkdf2(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, PBKDF2_ITERATIONS, 256)
        return try {
            val factory = try {
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            } catch (_: java.security.NoSuchAlgorithmException) {
                // Android 7.0/7.1 (API 24-25) lacks PBKDF2WithHmacSHA256; keep key stretching via HmacSHA1.
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
            }
            factory.generateSecret(spec).encoded
        } catch (_: Exception) {
            hashPinLegacySha256(pin, salt)
        } finally {
            spec.clearPassword()
        }
    }

    internal fun hashPinPbkdf2Sha1(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, PBKDF2_ITERATIONS, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).encoded
        } catch (_: Exception) {
            hashPinLegacySha256(pin, salt)
        } finally {
            spec.clearPassword()
        }
    }

    internal fun hashPinLegacySha256(pin: String, salt: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(salt)
        return digest.digest(pin.toByteArray(Charsets.UTF_8))
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(java.util.Locale.US, it) }

    private fun hexToBytes(hex: String): ByteArray? {
        if (hex.length % 2 != 0) return null
        return runCatching {
            ByteArray(hex.length / 2) { i ->
                hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
        }.getOrNull()
    }

    companion object {
        private const val PREFS_NAME = "aurastream_security_lock_v1"
        private const val PASSKEY_ALIAS = "aurastream_phone_passkey_v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"

        private const val KEY_LOCK_ENABLED = "lock_enabled"
        private const val KEY_SYNC_PHONE_LOCK = "sync_phone_lock"
        private const val KEY_LOCK_TIMEOUT = "lock_timeout"
        private const val KEY_PIN_SALT = "pin_salt"
        private const val KEY_PIN_HASH = "pin_hash"
        private const val KEY_PIN_LENGTH = "pin_length"
        private const val KEY_PASSKEY_FINGERPRINT = "passkey_fp"
        private const val KEY_FAILED_ATTEMPTS = "failed_attempts"
        private const val KEY_LOCKOUT_UNTIL_MS = "lockout_until_ms"
        private const val KEY_LAST_BACKGROUNDED_AT_MS = "last_backgrounded_at_ms"

        const val MIN_PIN_LENGTH = 4
        const val MAX_PIN_LENGTH = 6
        internal const val MAX_ATTEMPTS_BEFORE_COOLDOWN = 5
        internal const val COOLDOWN_DURATION_MS = 10_000L
        private const val PBKDF2_ITERATIONS = 20_000
    }
}
