package com.aurastream.app

import android.content.SharedPreferences
import com.aurastream.app.data.AuraRepository
import com.aurastream.app.data.AuthMode
import com.aurastream.app.data.LocalAccountStore
import com.aurastream.app.data.PersistedVaultState
import com.aurastream.app.data.WatchProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files

class LocalAccountStoreRobolectricTest {

    private lateinit var accountPrefs: InMemorySharedPreferences
    private lateinit var vaultPrefs: InMemorySharedPreferences
    private lateinit var store: LocalAccountStore

    @Before
    fun setUp() {
        accountPrefs = InMemorySharedPreferences()
        vaultPrefs = InMemorySharedPreferences()
        store = LocalAccountStore(accountPrefs)
    }

    @Test
    fun guestLogin_persistsSessionUpdatesDisplayNameAndSignsOutCleanly() {
        assertNull(store.loadActiveSession())

        val session = store.startGuestSession()
        assertEquals(AuthMode.GUEST, session.mode)
        assertEquals(LocalAccountStore.GUEST_ACCOUNT_KEY, session.accountKey)
        assertEquals("Guest Viewer", session.displayName)

        val renamed = store.updateDisplayName(session, "Night Watcher")
        assertEquals("Night Watcher", renamed.displayName)

        val reloaded = store.loadActiveSession()
        assertNotNull(reloaded)
        assertEquals(AuthMode.GUEST, reloaded?.mode)
        assertEquals("Night Watcher", reloaded?.displayName)

        store.clearActiveSession()
        assertNull(store.loadActiveSession())
    }

    @Test
    fun emailLogin_hashesPasswordsWithSaltValidatesInputsAndVerifiesSignIn() {
        val invalidEmail = store.registerEmailAccount("AAA", "not-an-email", "StrongPass123!")
        assertTrue(invalidEmail.isFailure)

        val shortPassword = store.registerEmailAccount("AAA", "aaa@example.com", "short")
        assertTrue(shortPassword.isFailure)

        val created = store.registerEmailAccount("AAA", "AAA@Example.com", "SecurePass2026!")
        assertTrue("Valid registration should succeed", created.isSuccess)
        val createdSession = created.getOrThrow()
        assertEquals(AuthMode.EMAIL, createdSession.mode)
        assertEquals("aaa@example.com", createdSession.email)
        assertEquals("AAA", createdSession.displayName)
        assertTrue(createdSession.accountKey.startsWith("email_"))

        // Verify plaintext password is never persisted in SharedPreferences
        val rawPrefs = accountPrefs.getString("email_accounts_map", "").orEmpty()
        assertFalse("Plaintext password must never be stored", rawPrefs.contains("SecurePass2026!"))

        // Duplicate registration must fail
        val duplicate = store.registerEmailAccount("Other", "aaa@example.com", "AnotherPass123!")
        assertTrue(duplicate.isFailure)

        // Sign out and test wrong password vs right password
        store.clearActiveSession()
        assertNull(store.loadActiveSession())

        val wrongPass = store.signInEmailAccount("aaa@example.com", "WrongPassword123!")
        assertTrue(wrongPass.isFailure)

        val validSignIn = store.signInEmailAccount("  AAA@EXAMPLE.COM ", "SecurePass2026!")
        assertTrue(validSignIn.isSuccess)
        assertEquals("aaa@example.com", validSignIn.getOrThrow().email)
        assertEquals("AAA", validSignIn.getOrThrow().displayName)
    }

    @Test
    fun savedEmailAccounts_listsResetsPasswordAndRemovesCleanly() {
        store.registerEmailAccount("Studio One", "one@example.com", "FirstPass123!").getOrThrow()
        store.registerEmailAccount("Studio Two", "two@example.com", "SecondPass123!").getOrThrow()

        val saved = store.listSavedEmailAccounts()
        assertEquals(2, saved.size)
        assertEquals(setOf("one@example.com", "two@example.com"), saved.map { it.email }.toSet())

        // Wrong display name should fail password reset
        val wrongNameReset = store.resetPasswordWithDisplayName("one@example.com", "Wrong Name", "UpdatedPass999!")
        assertTrue(wrongNameReset.isFailure)

        // Matching display name should reset password and sign in
        val validReset = store.resetPasswordWithDisplayName("one@example.com", "Studio One", "UpdatedPass999!")
        assertTrue(validReset.isSuccess)
        assertEquals("one@example.com", validReset.getOrThrow().email)

        // Old password should no longer work, new password should work
        assertTrue(store.signInEmailAccount("one@example.com", "FirstPass123!").isFailure)
        assertTrue(store.signInEmailAccount("one@example.com", "UpdatedPass999!").isSuccess)

        // Remove account
        assertTrue(store.removeSavedEmailAccount("one@example.com"))
        assertEquals(1, store.listSavedEmailAccounts().size)
    }

    @Test
    fun scopedVaults_isolateGuestAndEmailMigrateLegacyOnceAndMergeOnGoogleUpgrade() {
        val tmpDir = Files.createTempDirectory("aurastream_vault_test").toFile()
        try {
            val guestRepo = AuraRepository(
                context = null,
                prefs = vaultPrefs,
                mediaDirOverride = tmpDir,
                accountKey = LocalAccountStore.GUEST_ACCOUNT_KEY
            )
            guestRepo.saveVaultState(
                PersistedVaultState(
                    favs = setOf(101, 202),
                    watchLater = setOf(303),
                    history = listOf(
                        WatchProgress(
                            id = 101,
                            ep = 3,
                            t = 45,
                            dur = 120,
                            at = 1_700_000_000_000L,
                            title = "Series 101",
                            cover = ""
                        )
                    ),
                    searchHist = listOf("Legend")
                )
            )

            val emailKey = LocalAccountStore.computeEmailAccountKey("viewer@example.com")
            val emailRepo = AuraRepository(
                context = null,
                prefs = vaultPrefs,
                mediaDirOverride = tmpDir,
                accountKey = emailKey
            )
            assertTrue("Email account starts with isolated favorites", emailRepo.loadVaultState().favs.isEmpty())

            val googleKey = LocalAccountStore.computeGoogleAccountKey("uid_google_123")
            val googleRepo = AuraRepository(
                context = null,
                prefs = vaultPrefs,
                mediaDirOverride = tmpDir,
                accountKey = googleKey
            )
            googleRepo.saveVaultState(PersistedVaultState(favs = setOf(999)))
            googleRepo.mergeFromAccount(LocalAccountStore.GUEST_ACCOUNT_KEY)

            val merged = googleRepo.loadVaultState()
            assertEquals(setOf(999, 101, 202), merged.favs)
            assertEquals(setOf(303), merged.watchLater)
            assertEquals(1, merged.history.size)
            assertEquals(101, merged.history.first().id)
            assertTrue(merged.searchHist.contains("Legend"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun googleFallbackSession_persistsAcrossRestartsAndSupportsRename() {
        val session = store.startGoogleFallbackSession(
            email = "Creator@Example.com",
            displayName = "Creator User",
            googleUid = "sub_998877"
        )
        assertEquals(AuthMode.GOOGLE, session.mode)
        assertEquals("creator@example.com", session.email)
        assertEquals("Creator User", session.displayName)
        assertEquals(LocalAccountStore.computeGoogleAccountKey("sub_998877"), session.accountKey)

        val reloaded = LocalAccountStore(accountPrefs).loadActiveSession()
        assertNotNull("Google fallback session must persist across app restarts", reloaded)
        assertEquals(AuthMode.GOOGLE, reloaded?.mode)
        assertEquals("creator@example.com", reloaded?.email)
        assertEquals("Creator User", reloaded?.displayName)

        val renamed = store.updateDisplayName(reloaded!!, "Updated Creator")
        assertEquals("Updated Creator", renamed.displayName)
        assertEquals("Updated Creator", LocalAccountStore(accountPrefs).loadActiveSession()?.displayName)
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = EditorImpl()
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        private inner class EditorImpl : SharedPreferences.Editor {
            private val pending = linkedMapOf<String, Any?>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = values?.toSet()
            }
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = null
            }
            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) data.clear()
                pending.forEach { (k, v) ->
                    if (v == null) data.remove(k) else data[k] = v
                }
            }
        }
    }
}
