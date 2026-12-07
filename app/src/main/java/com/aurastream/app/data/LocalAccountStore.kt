package com.aurastream.app.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

enum class AuthMode(val label: String) {
    GOOGLE("Google Cloud"),
    EMAIL("Email Account"),
    GUEST("Guest")
}

@Serializable
data class LocalSession(
    val mode: AuthMode,
    val email: String = "",
    val displayName: String = "",
    val accountKey: String = "guest_local"
)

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
        runCatching {
            json.decodeFromString<LocalSession>(raw)
        }.getOrNull()
    }

    fun saveActiveSession(session: LocalSession) = synchronized(accountLock) {
        prefs.edit().putString(KEY_ACTIVE_SESSION, json.encodeToString(session)).apply()
    }

    fun clearActiveSession() = synchronized(accountLock) {
        prefs.edit().remove(KEY_ACTIVE_SESSION).apply()
    }

    fun startGuestSession(customName: String = "Guest Viewer"): LocalSession = synchronized(accountLock) {
        val existingName = prefs.getString(KEY_GUEST_NAME, null)?.takeIf { it.isNotBlank() }
        val resolvedName = existingName ?: customName.trim().ifBlank { "Guest Viewer" }.take(60)
        val session = LocalSession(
            mode = AuthMode.GUEST,
            email = "",
            displayName = resolvedName,
            accountKey = GUEST_ACCOUNT_KEY
        )
        saveActiveSession(session)
        session
    }

    fun startGoogleFallbackSession(
        email: String,
        displayName: String,
        googleUid: String = ""
    ): LocalSession = synchronized(accountLock) {
        val normalizedEmail = normalizeEmail(email)
        val cleanName = displayName.trim().take(60).ifBlank {
            normalizedEmail.substringBefore("@").take(40).ifBlank { "Google Account" }
        }
        val uidSeed = googleUid.trim().ifBlank {
            if (normalizedEmail.isNotBlank()) {
                val digest = MessageDigest.getInstance("SHA-256")
                    .digest(normalizedEmail.toByteArray(Charsets.UTF_8))
                digest.take(10).joinToString("") { "%02x".format(Locale.US, it) }
            } else {
                "google_local"
            }
        }
        val session = LocalSession(
            mode = AuthMode.GOOGLE,
            email = normalizedEmail,
            displayName = cleanName,
            accountKey = computeGoogleAccountKey(uidSeed)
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

        val session = LocalSession(
            mode = AuthMode.EMAIL,
            email = normalizedEmail,
            displayName = cleanName,
            accountKey = computeEmailAccountKey(normalizedEmail)
        )
        saveActiveSession(session)
        Result.success(session)
    }

    fun signInEmailAccount(email: String, password: String): Result<LocalSession> = synchronized(accountLock) {
        val normalizedEmail = normalizeEmail(email)
        if (!isValidEmail(normalizedEmail)) {
            return@synchronized Result.failure(IllegalArgumentException("Please enter a valid email address."))
        }
        if (password.isEmpty()) {
            return@synchronized Result.failure(IllegalArgumentException("Please enter your password."))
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
        if (!MessageDigest.isEqual(actualHash, expectedHash)) {
            return@synchronized Result.failure(IllegalArgumentException("Incorrect password. Please try again."))
        }

        val session = LocalSession(
            mode = AuthMode.EMAIL,
            email = account.emailNormalized,
            displayName = account.displayName.ifBlank { account.emailNormalized.substringBefore("@") },
            accountKey = computeEmailAccountKey(account.emailNormalized)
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
                prefs.edit().putString(KEY_GUEST_NAME, clean).apply()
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
                LocalSession(
                    mode = AuthMode.EMAIL,
                    email = acct.emailNormalized,
                    displayName = acct.displayName.ifBlank { acct.emailNormalized.substringBefore("@") },
                    accountKey = computeEmailAccountKey(acct.emailNormalized)
                )
            }
    }

    fun resetPasswordWithDisplayName(
        email: String,
        displayName: String,
        newPassword: String
    ): Result<LocalSession> = synchronized(accountLock) {
        val normalizedEmail = normalizeEmail(email)
        if (!isValidEmail(normalizedEmail)) {
            return@synchronized Result.failure(IllegalArgumentException("Please enter a valid email address."))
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
            return@synchronized Result.failure(
                IllegalArgumentException("Display name does not match the registered account name.")
            )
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

        val session = LocalSession(
            mode = AuthMode.EMAIL,
            email = existing.emailNormalized,
            displayName = existing.displayName.ifBlank { emailPrefix },
            accountKey = computeEmailAccountKey(existing.emailNormalized)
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
            val active = loadActiveSession()
            if (active?.mode == AuthMode.EMAIL && normalizeEmail(active.email) == normalizedEmail) {
                clearActiveSession()
            }
        }
        removed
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
            prefs.edit().putString(KEY_EMAIL_ACCOUNTS, backup).apply()
            parsed
        }.getOrDefault(emptyMap())
    }

    private fun persistEmailAccounts(accounts: Map<String, StoredEmailAccount>) {
        val encoded = json.encodeToString(accounts)
        prefs.edit()
            .putString(KEY_EMAIL_ACCOUNTS, encoded)
            .putString(KEY_EMAIL_ACCOUNTS_BACKUP, encoded)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "aurastream_accounts_v1"
        private const val KEY_ACTIVE_SESSION = "active_local_session"
        private const val KEY_EMAIL_ACCOUNTS = "email_accounts_map"
        private const val KEY_EMAIL_ACCOUNTS_BACKUP = "email_accounts_map_backup"
        private const val KEY_GUEST_NAME = "guest_display_name"
        const val GUEST_ACCOUNT_KEY = "guest_local"
        const val MIN_PASSWORD_LENGTH = 8
        private const val MAX_PASSWORD_LENGTH = 128
        private const val SALT_BYTES = 16
        private const val PBKDF2_ITERATIONS = 65_536
        private const val PBKDF2_KEY_BITS = 256

        private val EMAIL_REGEX = Regex("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")

        fun normalizeEmail(raw: String): String = raw.trim().lowercase().take(200)

        fun isValidEmail(raw: String): Boolean {
            val normalized = normalizeEmail(raw)
            return normalized.isNotBlank() && normalized.length <= 200 && EMAIL_REGEX.matches(normalized)
        }

        fun computeEmailAccountKey(email: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(normalizeEmail(email).toByteArray(Charsets.UTF_8))
            val hex = digest.take(10).joinToString("") { "%02x".format(Locale.US, it) }
            return "email_$hex"
        }

        fun computeGoogleAccountKey(uid: String): String {
            val safe = uid.filter { it.isLetterOrDigit() || it == '_' || it == '-' }.take(48)
            return "google_${safe.ifBlank { "user" }}"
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

        private fun pbkdf2Hash(password: CharArray, salt: ByteArray): ByteArray {
            val spec = PBEKeySpec(password, salt, PBKDF2_ITERATIONS, PBKDF2_KEY_BITS)
            return try {
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
            }
        }
    }
}
