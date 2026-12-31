package com.aurastream.app.data

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.aurastream.app.R
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

data class GoogleAuthIdentity(
    val uid: String,
    val email: String,
    val displayName: String
)

sealed interface GoogleInteractiveOutcome {
    data class Success(val identity: GoogleAuthIdentity) : GoogleInteractiveOutcome
    data object Cancelled : GoogleInteractiveOutcome
    data class Error(val message: String) : GoogleInteractiveOutcome
}

/**
 * Jetpack Credential Manager helper for Google Sign-In backed by Firebase Authentication.
 * This App Created by AAA. All rights reserved.
 */
object GoogleCredentialAuthHelper {
    private const val TAG = "GoogleCredAuth"

    tailrec fun Context?.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

    /**
     * Checks whether Firebase already has a signed-in Google user matching current credentials,
     * otherwise tries Credential Manager's silent GetGoogleIdOption for returning users.
     */
    suspend fun attemptAutoSignIn(context: Context): GoogleAuthIdentity? {
        val existing = runCatching { FirebaseAuth.getInstance().currentUser }.getOrNull()
        if (existing != null && !existing.isAnonymous) {
            return GoogleAuthIdentity(
                uid = existing.uid,
                email = existing.email.orEmpty(),
                displayName = existing.displayName.orEmpty()
            )
        }
        val activity = context.findActivity() ?: return null
        val clientId = runCatching {
            context.getString(R.string.default_web_client_id)
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null

        val googleIdOption = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(true)
            .setServerClientId(clientId)
            .setAutoSelectEnabled(true)
            .build()

        val request = GetCredentialRequest.Builder()
            .addCredentialOption(googleIdOption)
            .build()

        return try {
            val credentialManager = CredentialManager.create(context.applicationContext)
            val result = credentialManager.getCredential(activity, request)
            val cred = result.credential
            if (cred is CustomCredential && cred.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                val idToken = GoogleIdTokenCredential.createFrom(cred.data).idToken
                val authResult = FirebaseAuth.getInstance().signInWithCredential(
                    GoogleAuthProvider.getCredential(idToken, null)
                ).await()
                val user = authResult.user ?: return null
                GoogleAuthIdentity(
                    uid = user.uid,
                    email = user.email.orEmpty(),
                    displayName = user.displayName.orEmpty()
                )
            } else {
                null
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: NoCredentialException) {
            null
        } catch (e: GetCredentialCancellationException) {
            Log.w(TAG, "Auto Google sign-in canceled by user", e)
            null
        } catch (e: Exception) {
            Log.w(TAG, "Silent Google auto-sign-in skipped: ${e.message}")
            null
        }
    }

    /**
     * Launches the interactive Google account picker and completes Firebase Google credential auth.
     */
    suspend fun launchInteractiveSignIn(context: Context): GoogleInteractiveOutcome {
        val activity = context.findActivity()
            ?: return GoogleInteractiveOutcome.Error("Unable to find an active screen for Google Sign-In.")
        val clientId = runCatching {
            context.getString(R.string.default_web_client_id)
        }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: return GoogleInteractiveOutcome.Error("Google Sign-In configuration is missing from this build.")

        val credentialManager = CredentialManager.create(context.applicationContext)
        val signInOption = GetSignInWithGoogleOption.Builder(clientId).build()
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(signInOption)
            .build()

        return try {
            val response = try {
                credentialManager.getCredential(activity, request)
            } catch (noCred: NoCredentialException) {
                Log.w(TAG, "GetSignInWithGoogleOption found no credential; retrying GetGoogleIdOption fallback", noCred)
                val fallbackOption = GetGoogleIdOption.Builder()
                    .setFilterByAuthorizedAccounts(false)
                    .setServerClientId(clientId)
                    .setAutoSelectEnabled(false)
                    .build()
                val fallbackRequest = GetCredentialRequest.Builder()
                    .addCredentialOption(fallbackOption)
                    .build()
                credentialManager.getCredential(activity, fallbackRequest)
            }
            val credential = response.credential
            if (credential !is CustomCredential ||
                credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
            ) {
                return GoogleInteractiveOutcome.Error("Unsupported credential returned by Google.")
            }
            val googleCred = GoogleIdTokenCredential.createFrom(credential.data)
            val authResult = FirebaseAuth.getInstance().signInWithCredential(
                GoogleAuthProvider.getCredential(googleCred.idToken, null)
            ).await()
            val user = authResult.user
                ?: return GoogleInteractiveOutcome.Error("Firebase authentication returned no user profile.")
            GoogleInteractiveOutcome.Success(
                GoogleAuthIdentity(
                    uid = user.uid,
                    email = user.email.orEmpty().ifBlank { googleCred.id },
                    displayName = user.displayName.orEmpty().ifBlank { googleCred.displayName.orEmpty() }
                )
            )
        } catch (e: GetCredentialCancellationException) {
            Log.w(TAG, "Google sign-in canceled by user", e)
            GoogleInteractiveOutcome.Cancelled
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: NoCredentialException) {
            GoogleInteractiveOutcome.Error(
                "No Google account found on this device. Add one in Android Settings or sign in with Email."
            )
        } catch (e: GetCredentialException) {
            Log.e(TAG, "Google Credential Manager error", e)
            val rawMsg = e.errorMessage?.toString().orEmpty()
            val friendly = when {
                rawMsg.contains("10:", ignoreCase = true) || rawMsg.contains("developer_error", ignoreCase = true) ->
                    "Google Sign-In verification failed (SHA-1/OAuth config). Try again or use Email."
                rawMsg.contains("network", ignoreCase = true) ->
                    "Network error while contacting Google. Check your connection and try again."
                rawMsg.isNotBlank() -> rawMsg.take(140)
                else -> "Google Sign-In failed. Check Google Play Services on your device."
            }
            GoogleInteractiveOutcome.Error(friendly)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.e(TAG, "Google sign-in failed", e)
            val msg = e.message.orEmpty()
            val friendly = when {
                msg.contains("api key not valid", ignoreCase = true) ||
                    msg.contains("api_key_invalid", ignoreCase = true) ||
                    (msg.contains("internal error", ignoreCase = true) && msg.contains("api key", ignoreCase = true)) ->
                    "Google Sign-In is temporarily unavailable in this build. Please update AuraStream or sign in with Email."
                msg.contains("network", ignoreCase = true) ->
                    "Network error connecting to Firebase. Check your connection."
                msg.contains("disabled", ignoreCase = true) ->
                    "This Google account is disabled in Firebase Authentication."
                else -> msg.take(130).ifBlank { "Unable to complete Google Sign-In." }
            }
            GoogleInteractiveOutcome.Error(friendly)
        }
    }

    /**
     * Clears Credential Manager state and signs out of Firebase Auth safely on a NonCancellable context.
     */
    suspend fun signOutGoogleSafely(context: Context) {
        withContext(NonCancellable) {
            runCatching {
                CredentialManager.create(context.applicationContext)
                    .clearCredentialState(ClearCredentialStateRequest())
            }.onFailure {
                Log.w(TAG, "Failed clearing CredentialManager state: ${it.message}")
            }
            runCatching {
                FirebaseAuth.getInstance().signOut()
            }.onFailure {
                Log.w(TAG, "Firebase signOut warning: ${it.message}")
            }
        }
    }
}
