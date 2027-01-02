package com.aurastream.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

enum class AuthMode(val label: String) {
    EMAIL("Email Account"),
    GOOGLE("Google Account"),
    GUEST("Guest")
}

@Serializable
data class LocalSession(
    val mode: AuthMode,
    val email: String = "",
    val displayName: String = "",
    val accountKey: String = "",
    val userId: String = ""
) {
    fun resolvedUserId(): String {
        val clean = userId.trim()
        if (clean.isNotEmpty() && !LocalAccountStore.isGuestAccountKey(clean)) return clean
        if (mode == AuthMode.GUEST || LocalAccountStore.isGuestAccountKey(accountKey)) return ""
        return LocalAccountStore.computePublicUserId(accountKey)
    }
}

@Serializable
data class StoredEmailAccount(
    val emailNormalized: String,
    val displayName: String,
    val saltHex: String,
    val passwordHashHex: String,
    val createdAtMs: Long = System.currentTimeMillis()
)

class LocalAccountStore internal constructor(
    private val prefs: SharedPreferences
) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    )

    private val accountLock = Any()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun loadActiveSession(): LocalSession? = synchronized(accountLock) {
        val raw = prefs.getString(KEY_ACTIVE_SESSION, null) ?: return@synchronized null
        val parsed = runCatching {
            json.decodeFromString<LocalSession>(raw)
        }.getOrNull() ?: return@synchronized null
        if (parsed.mode != AuthMode.GUEST && !isGuestAccountKey(parsed.accountKey) && parsed.userId.isBlank()) {
            val backfilled = parsed.copy(userId = computePublicUserId(parsed.accountKey))
            saveActiveSession(backfilled)
            return@synchronized backfilled
        }
        parsed
    }

    fun saveActiveSession(session: LocalSession) = synchronized(accountLock) {
        prefs.edit { putString(KEY_ACTIVE_SESSION, json.encodeToString(session)) }
    }

    fun clearActiveSession() = synchronized(accountLock) {
        prefs.edit { remove(KEY_ACTIVE_SESSION) }
    }

    /**
     * Permanently removes any legacy guest session record and guest display name metadata from
     * local account storage so guest accounts never linger in databases.
     */
    fun purgeLegacyGuestSessionMetadata() = synchronized(accountLock) {
        val current = loadActiveSession()
        prefs.edit {
            remove(KEY_GUEST_NAME)
            if (current == null || current.mode == AuthMode.GUEST || isGuestAccountKey(current.accountKey)) {
                remove(KEY_ACTIVE_SESSION)
            }
        }
    }

    @Deprecated("Guest accounts are removed from AuraStream databases; kept only for legacy migration tests.")
    fun startGuestSession(customName: String = "Guest Viewer"): LocalSession = synchronized(accountLock) {
        val existingName = prefs.getString(KEY_GUEST_NAME, null)?.takeIf { it.isNotBlank() }
        val resolvedName = existingName ?: customName.trim().ifBlank { "Guest Viewer" }.take(60)
        val session = LocalSession(
            mode = AuthMode.GUEST,
            email = "",
            displayName = resolvedName,
            accountKey = GUEST_ACCOUNT_KEY,
            userId = ""
        )
        saveActiveSession(session)
        session
    }

    fun signInGoogleAccount(
        uid: String,
        email: String,
        displayName: String
    ): LocalSession = synchronized(accountLock) {
        val normalizedEmail = normalizeEmail(email)
        val cleanUid = uid.trim().replace(Regex("[^A-Za-z0-9_\\-]"), "_")
        val cleanName = displayName.trim().take(60)
            .ifBlank { normalizedEmail.substringBefore("@").take(40).ifBlank { "Google Member" } }
        val acctKey = computeGoogleAccountKey(cleanUid)
        val session = LocalSession(
            mode = AuthMode.GOOGLE,
            email = normalizedEmail,
            displayName = cleanName,
            accountKey = acctKey,
            userId = computePublicUserId(acctKey)
        )
        saveActiveSession(session)
        session
    }

    fun registerEmailAccount(
        displayName: String,
        email: String,
        password: String
    ): Result<LocalSession> = synchronized(accountLock) {
        val normalizedEmail = normalizeEmail(email)
        if (!isValidEmail(normalizedEmail)) {
            return@synchronized Result.failure(IllegalArgumentException("Please enter a valid email address."))
        }
        if (password.length < MIN_PASSWORD_LENGTH) {
            return@synchronized Result.failure(
                IllegalArgumentException("Password must be at least $MIN_PASSWORD_LENGTH characters.")
            )
        }
        if (password.length > MAX_PASSWORD_LENGTH) {
            return@synchronized Result.failure(IllegalArgumentException("Password is too long."))
        }

        val accounts = loadEmailAccounts().toMutableMap()
        if (accounts.containsKey(normalizedEmail)) {
            return@synchronized Result.failure(
                IllegalStateException("An account with this email already exists. Switch to Sign In.")
            )
        }

        val cleanName = displayName.trim().take(60)
            .ifBlank { normalizedEmail.substringBefore("@").take(40).ifBlank { "AuraStream User" } }
        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val hash = pbkdf2Hash(password.toCharArray(), salt)

        accounts[normalizedEmail] = StoredEmailAccount(
            emailNormalized = normalizedEmail,
            displayName = cleanName,
            saltHex = bytesToHex(salt),
            passwordHashHex = bytesToHex(hash),
            createdAtMs = System.currentTimeMillis()
        )
        persistEmailAccounts(accounts)

        val acctKey = computeEmailAccountKey(normalizedEmail)
        val session = LocalSession(
            mode = AuthMode.EMAIL,
            email = normalizedEmail,
            displayName = cleanName,
            accountKey = acctKey,
            userId = computePublicUserId(acctKey)
        )
        saveActiveSession(session)
        Result.success(session)
    }

    fun signInEmailAccount(
        email: String,
        password: String,
        nowMs: Long = System.currentTimeMillis()
    ): Result<LocalSession> = synchronized(accountLock) {
        val normalizedEmail = normalizeEmail(email)
        if (!isValidEmail(normalizedEmail)) {
            return@synchronized Result.failure(IllegalArgumentException("Please enter a valid email address."))
        }
        if (password.isEmpty()) {
            return@synchronized Result.failure(IllegalArgumentException("Please enter your password."))
        }

        val lockoutRemainingSec = checkSignInLockoutRemainingSeconds(normalizedEmail, nowMs)
        if (lockoutRemainingSec > 0) {
            return@synchronized Result.failure(
                IllegalStateException("Too many failed attempts. Try again in ${lockoutRemainingSec}s.")
            )
        }

        val account = loadEmailAccounts()[normalizedEmail]
            ?: return@synchronized Result.failure(
                IllegalArgumentException("No local email account found for $normalizedEmail. Create an account first.")
            )

        val salt = hexToBytes(account.saltHex)
            ?: return@synchronized Result.failure(IllegalStateException("Account credentials could not be verified."))
        val expectedHash = hexToBytes(account.passwordHashHex)
            ?: return@synchronized Result.failure(IllegalStateException("Account credentials could not be verified."))

        val actualHash = pbkdf2Hash(password.toCharArray(), salt)
        val matchedPrimary = MessageDigest.isEqual(actualHash, expectedHash)
        val matchedLegacySha1 = !matchedPrimary &&
            MessageDigest.isEqual(pbkdf2Sha1Hash(password.toCharArray(), salt), expectedHash)
        if (!matchedPrimary && !matchedLegacySha1) {
            val lockedSec = recordFailedSignInAttempt(normalizedEmail, nowMs)
            return@synchronized if (lockedSec > 0) {
                Result.failure(IllegalStateException("Too many failed attempts. Try again in ${lockedSec}s."))
            } else {
                Result.failure(IllegalArgumentException("Incorrect password. Please try again."))
            }
        }
        if (matchedLegacySha1) {
            val accounts = loadEmailAccounts().toMutableMap()
            accounts[normalizedEmail] = account.copy(passwordHashHex = bytesToHex(actualHash))
            persistEmailAccounts(accounts)
        }

        clearFailedSignInAttempts(normalizedEmail)
        val acctKey = computeEmailAccountKey(account.emailNormalized)
        val session = LocalSession(
            mode = AuthMode.EMAIL,
            email = account.emailNormalized,
            displayName = account.displayName.ifBlank { account.emailNormalized.substringBefore("@") },
            accountKey = acctKey,
            userId = computePublicUserId(acctKey)
        )
        saveActiveSession(session)
        Result.success(session)
    }

    fun signInWithPhonePasskeyForSavedAccount(email: String): Result<LocalSession> = synchronized(accountLock) {
        val normalizedEmail = normalizeEmail(email)
        if (!isValidEmail(normalizedEmail)) {
            return@synchronized Result.failure(IllegalArgumentException("Please select a saved email account."))
        }
        val account = loadEmailAccounts()[normalizedEmail]
            ?: return@synchronized Result.failure(
                IllegalArgumentException("No saved account found for $normalizedEmail.")
            )
        clearFailedSignInAttempts(normalizedEmail)
        val acctKey = computeEmailAccountKey(account.emailNormalized)
        val session = LocalSession(
            mode = AuthMode.EMAIL,
            email = account.emailNormalized,
            displayName = account.displayName.ifBlank { account.emailNormalized.substringBefore("@") },
            accountKey = acctKey,
            userId = computePublicUserId(acctKey)
        )
        saveActiveSession(session)
        Result.success(session)
    }

    fun updateDisplayName(session: LocalSession, newName: String): LocalSession = synchronized(accountLock) {
        val clean = newName.trim().take(60)
        if (clean.isBlank()) return@synchronized session
        val updated = session.copy(displayName = clean)
        when (session.mode) {
            AuthMode.GUEST -> {
                prefs.edit { putString(KEY_GUEST_NAME, clean) }
                saveActiveSession(updated)
            }
            AuthMode.EMAIL -> {
                val normalizedKey = normalizeEmail(session.email)
                val accounts = loadEmailAccounts().toMutableMap()
                val existing = accounts[normalizedKey]
                if (existing != null) {
                    accounts[normalizedKey] = existing.copy(displayName = clean)
                    persistEmailAccounts(accounts)
                }
                saveActiveSession(updated.copy(email = normalizedKey.ifBlank { session.email }))
            }
            AuthMode.GOOGLE -> {
                saveActiveSession(updated)
            }
        }
        updated
    }

    fun listSavedEmailAccounts(): List<LocalSession> = synchronized(accountLock) {
        loadEmailAccounts()
            .values
            .sortedByDescending { it.createdAtMs }
            .map { acct ->
                val acctKey = computeEmailAccountKey(acct.emailNormalized)
                LocalSession(
                    mode = AuthMode.EMAIL,
                    email = acct.emailNormalized,
                    displayName = acct.displayName.ifBlank { acct.emailNormalized.substringBefore("@") },
                    accountKey = acctKey,
                    userId = computePublicUserId(acctKey)
                )
            }
    }

    fun resetPasswordWithDisplayName(
        email: String,
        displayName: String,
        newPassword: String,
        nowMs: Long = System.currentTimeMillis()
    ): Result<LocalSession> = synchronized(accountLock) {
        val normalizedEmail = normalizeEmail(email)
        if (!isValidEmail(normalizedEmail)) {
            return@synchronized Result.failure(IllegalArgumentException("Please enter a valid email address."))
        }
        val lockoutRemainingSec = checkSignInLockoutRemainingSeconds(normalizedEmail, nowMs)
        if (lockoutRemainingSec > 0) {
            return@synchronized Result.failure(
                IllegalStateException("Too many failed attempts. Try again in ${lockoutRemainingSec}s.")
            )
        }
        val accounts = loadEmailAccounts().toMutableMap()
        val existing = accounts[normalizedEmail]
            ?: return@synchronized Result.failure(
                IllegalArgumentException("No local email account found for $normalizedEmail.")
            )
        val cleanInputName = displayName.trim()
        val expectedName = existing.displayName.trim()
        val emailPrefix = normalizedEmail.substringBefore("@")
        val targetName = expectedName.ifBlank { emailPrefix }
        val nameMatches = cleanInputName.isNotBlank() &&
            cleanInputName.equals(targetName, ignoreCase = true)
        if (!nameMatches) {
            val lockedSec = recordFailedSignInAttempt(normalizedEmail, nowMs)
            return@synchronized if (lockedSec > 0) {
                Result.failure(IllegalStateException("Too many failed attempts. Try again in ${lockedSec}s."))
            } else {
                Result.failure(IllegalArgumentException("Display name does not match the registered account name."))
            }
        }
        if (newPassword.length < MIN_PASSWORD_LENGTH) {
            return@synchronized Result.failure(
                IllegalArgumentException("New password must be at least $MIN_PASSWORD_LENGTH characters.")
            )
        }
        if (newPassword.length > MAX_PASSWORD_LENGTH) {
            return@synchronized Result.failure(IllegalArgumentException("New password is too long."))
        }

        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val hash = pbkdf2Hash(newPassword.toCharArray(), salt)
        accounts[normalizedEmail] = existing.copy(
            saltHex = bytesToHex(salt),
            passwordHashHex = bytesToHex(hash)
        )
        persistEmailAccounts(accounts)
        clearFailedSignInAttempts(normalizedEmail)

        val acctKey = computeEmailAccountKey(existing.emailNormalized)
        val session = LocalSession(
            mode = AuthMode.EMAIL,
            email = existing.emailNormalized,
            displayName = existing.displayName.ifBlank { emailPrefix },
            accountKey = acctKey,
            userId = computePublicUserId(acctKey)
        )
        saveActiveSession(session)
        Result.success(session)
    }

    fun removeSavedEmailAccount(email: String): Boolean = synchronized(accountLock) {
        val normalizedEmail = normalizeEmail(email)
        val accounts = loadEmailAccounts().toMutableMap()
        val removed = accounts.remove(normalizedEmail) != null
        if (removed) {
            persistEmailAccounts(accounts)
            clearFailedSignInAttempts(normalizedEmail)
            val active = loadActiveSession()
            if (active?.mode == AuthMode.EMAIL && normalizeEmail(active.email) == normalizedEmail) {
                clearActiveSession()
            }
        }
        removed
    }

    private fun checkSignInLockoutRemainingSeconds(normalizedEmail: String, nowMs: Long): Int {
        val acctKey = computeEmailAccountKey(normalizedEmail)
        val untilKey = "$KEY_LOCKOUT_UNTIL_PREFIX$acctKey"
        var untilMs = prefs.getLong(untilKey, 0L)
        if (untilMs <= 0L) return 0
        // Clamp against backward wall-clock jumps so device clock rollback cannot freeze sign-in
        if (untilMs - nowMs > SIGNIN_COOLDOWN_MS) {
            untilMs = nowMs + SIGNIN_COOLDOWN_MS
            prefs.edit { putLong(untilKey, untilMs) }
        }
        if (untilMs > nowMs) {
            return (((untilMs - nowMs) + 999L) / 1000L).toInt().coerceAtLeast(1)
        }
        clearFailedSignInAttempts(normalizedEmail)
        return 0
    }

    private fun recordFailedSignInAttempt(normalizedEmail: String, nowMs: Long): Int {
        val acctKey = computeEmailAccountKey(normalizedEmail)
        val countKey = "$KEY_FAILED_COUNT_PREFIX$acctKey"
        val untilKey = "$KEY_LOCKOUT_UNTIL_PREFIX$acctKey"
        val nextCount = prefs.getInt(countKey, 0) + 1
        return if (nextCount >= MAX_SIGNIN_ATTEMPTS) {
            prefs.edit {
                putInt(countKey, 0)
                putLong(untilKey, nowMs + SIGNIN_COOLDOWN_MS)
            }
            (SIGNIN_COOLDOWN_MS / 1000L).toInt()
        } else {
            prefs.edit { putInt(countKey, nextCount) }
            0
        }
    }

    private fun clearFailedSignInAttempts(normalizedEmail: String) {
        val acctKey = computeEmailAccountKey(normalizedEmail)
        prefs.edit {
            remove("$KEY_FAILED_COUNT_PREFIX$acctKey")
            remove("$KEY_LOCKOUT_UNTIL_PREFIX$acctKey")
        }
    }

    private fun loadEmailAccounts(): Map<String, StoredEmailAccount> {
        val primary = prefs.getString(KEY_EMAIL_ACCOUNTS, null)
        if (!primary.isNullOrBlank()) {
            val parsed = runCatching {
                json.decodeFromString<Map<String, StoredEmailAccount>>(primary)
            }.getOrNull()
            if (parsed != null) return parsed
        }
        val backup = prefs.getString(KEY_EMAIL_ACCOUNTS_BACKUP, null) ?: return emptyMap()
        return runCatching {
            val parsed = json.decodeFromString<Map<String, StoredEmailAccount>>(backup)
            prefs.edit { putString(KEY_EMAIL_ACCOUNTS, backup) }
            parsed
        }.getOrDefault(emptyMap())
    }

    private fun persistEmailAccounts(accounts: Map<String, StoredEmailAccount>) {
        val encoded = json.encodeToString(accounts)
        prefs.edit {
            putString(KEY_EMAIL_ACCOUNTS, encoded)
            putString(KEY_EMAIL_ACCOUNTS_BACKUP, encoded)
        }
    }

    companion object {
        private const val PREFS_NAME = "aurastream_accounts_v1"
        private const val KEY_ACTIVE_SESSION = "active_local_session"
        private const val KEY_EMAIL_ACCOUNTS = "email_accounts_map"
        private const val KEY_EMAIL_ACCOUNTS_BACKUP = "email_accounts_map_backup"
        private const val KEY_GUEST_NAME = "guest_display_name"
        private const val KEY_FAILED_COUNT_PREFIX = "signin_fail_count_"
        private const val KEY_LOCKOUT_UNTIL_PREFIX = "signin_lockout_until_"
        const val GUEST_ACCOUNT_KEY = "guest_local"
        const val MIN_PASSWORD_LENGTH = 8
        private const val MAX_PASSWORD_LENGTH = 128
        internal const val MAX_SIGNIN_ATTEMPTS = 5
        internal const val SIGNIN_COOLDOWN_MS = 30_000L
        private const val SALT_BYTES = 16
        private const val PBKDF2_ITERATIONS = 65_536
        private const val PBKDF2_KEY_BITS = 256

        private val EMAIL_REGEX = Regex("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")

        fun normalizeEmail(raw: String): String = raw.trim().lowercase(Locale.ROOT).take(200)

        fun isValidEmail(raw: String): Boolean {
            val normalized = normalizeEmail(raw)
            if (normalized.isBlank() || normalized.length > 200 || !EMAIL_REGEX.matches(normalized)) {
                return false
            }
            val atIdx = normalized.indexOf('@')
            if (atIdx <= 0 || atIdx >= normalized.lastIndex) return false
            val local = normalized.substring(0, atIdx)
            val domain = normalized.substring(atIdx + 1)
            val domainLabels = domain.split('.')
            return !local.startsWith('.') &&
                !local.endsWith('.') &&
                !local.contains("..") &&
                !domain.startsWith('.') &&
                !domain.endsWith('.') &&
                !domain.contains("..") &&
                domainLabels.size >= 2 &&
                domainLabels.all { label ->
                    label.isNotEmpty() && !label.startsWith('-') && !label.endsWith('-')
                }
        }

        fun computeEmailAccountKey(email: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(normalizeEmail(email).toByteArray(Charsets.UTF_8))
            val hex = digest.take(10).joinToString("") { "%02x".format(Locale.US, it) }
            return "email_$hex"
        }

        fun computeGoogleAccountKey(uid: String): String {
            val clean = uid.trim().replace(Regex("[^A-Za-z0-9_\\-]"), "_")
            return "google_$clean"
        }

        fun isGuestAccountKey(accountKey: String?): Boolean {
            val norm = accountKey?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return norm.isEmpty() ||
                norm == GUEST_ACCOUNT_KEY ||
                norm.startsWith("guest") ||
                norm.startsWith("anon") ||
                norm == "default"
        }

        /**
         * Derives a permanent, deterministic, human-readable AuraStream Member ID (`AS-XXXXXXXX`)
         * for every signed-in Google or Email account. Never generates an ID for guest keys.
         */
        fun computePublicUserId(accountKey: String): String {
            val clean = accountKey.trim()
            if (isGuestAccountKey(clean)) return ""
            val alphabet = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("AuraStreamMemberIdV1:$clean".toByteArray(Charsets.UTF_8))
            val sb = StringBuilder(11).append("AS-")
            for (i in 0 until 8) {
                val idx = (digest[i].toInt() and 0xFF) % alphabet.length
                sb.append(alphabet[idx])
            }
            return sb.toString()
        }

        private fun bytesToHex(bytes: ByteArray): String =
            bytes.joinToString("") { "%02x".format(Locale.US, it) }

        private fun hexToBytes(hex: String): ByteArray? {
            if (hex.isEmpty() || hex.length % 2 != 0) return null
            return runCatching {
                ByteArray(hex.length / 2) { idx ->
                    hex.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
                }
            }.getOrNull()
        }

        internal fun pbkdf2Sha1Hash(password: CharArray, salt: ByteArray): ByteArray {
            val spec = PBEKeySpec(password, salt, PBKDF2_ITERATIONS, PBKDF2_KEY_BITS)
            return try {
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).encoded
            } catch (_: Exception) {
                val digest = MessageDigest.getInstance("SHA-256")
                digest.update(salt)
                digest.digest(String(password).toByteArray(Charsets.UTF_8))
            } finally {
                spec.clearPassword()
            }
        }

        internal fun pbkdf2Hash(password: CharArray, salt: ByteArray): ByteArray {
            val spec = PBEKeySpec(password, salt, PBKDF2_ITERATIONS, PBKDF2_KEY_BITS)
            return try {
                val factory = try {
                    SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                } catch (_: java.security.NoSuchAlgorithmException) {
                    // Android 7.0/7.1 (API 24-25) does not include PBKDF2WithHmacSHA256; fall back cleanly.
                    SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
                }
                factory.generateSecret(spec).encoded
            } catch (_: Exception) {
                val digest = MessageDigest.getInstance("SHA-256")
                digest.update(salt)
                digest.digest(String(password).toByteArray(Charsets.UTF_8))
            } finally {
                spec.clearPassword()
            }
        }
    }
}
