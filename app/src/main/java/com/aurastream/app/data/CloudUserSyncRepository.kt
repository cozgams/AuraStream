package com.aurastream.app.data

import android.content.Context
import android.util.Base64
import android.util.Log
import androidx.annotation.Keep
import com.aurastream.app.R
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

enum class OperationType {
    CREATE,
    UPDATE,
    DELETE,
    GET,
    LIST,
    WRITE
}

@Keep
@IgnoreExtraProperties
data class CloudUserSettings(
    val uid: String = "",
    val userId: String? = null,
    val memberId: String? = null,
    val email: String = "",
    val displayName: String = "",
    val routingMode: String = ApiKeyRoutingMode.AUTO.name,
    val ccEnabled: Boolean = true,
    val aiCcEnabled: Boolean? = null,
    val ccTextSize: String = CcTextSize.MEDIUM.name,
    val ccStyle: String = CcStyle.STUDIO.name,
    val ccPosX: Double = VoiceSubtitleEngine.DEFAULT_CC_POS_X.toDouble(),
    val ccPosY: Double = VoiceSubtitleEngine.DEFAULT_CC_POS_Y.toDouble(),
    val ccTextScale: Double? = null,
    val ccBgOpacity: Double? = null,
    val ccPosXLandscape: Double? = null,
    val ccPosYLandscape: Double? = null,
    val playbackSpeed: Double = 1.0,
    val streamQualityMode: String = StreamQualityMode.AUTO.name,
    val downloadQuality: String = DownloadQuality.AUTO.name,
    val themePreference: String = ThemePreference.LIGHT.name,
    val accentColor: String = AccentColor.BLUE.name,
    val autoSkipIntroSec: Int = 0,
    val fullEpisodePreCache: Boolean = true,
    val nextEpisodePreload: Boolean = true,
    val stopAfterOneEp: Boolean = false,
    val loopSingleEpisode: Boolean = false,
    val muteOnStartup: Boolean = false,
    val pictureInPictureEnabled: Boolean = true,
    val wifiOnlyDownload: Boolean = false,
    val autoDownloadNext: Boolean = false,
    val autoDeleteWatched: Boolean = false,
    val videoScaleMode: String = VideoScaleMode.SHORTS.name,
    val onboardingCompleted: Boolean = false,
    val blContentMode: String? = null,
    val hiddenTags: List<String>? = null,
    val dismissedVideoIds: List<Long>? = null,
    val avatar: String? = null,
    val avatarColor: String? = null,
    val bio: String? = null,
    val createdAt: Timestamp? = null,
    val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudApiKeyRecord(
    @com.google.firebase.firestore.DocumentId
    val id: String = "",
    val userId: String = "",
    val label: String = "",
    val provider: String = "GEMINI",
    val encryptedPayload: String = "",
    val maskedPreview: String = "",
    val keyFingerprint: String = "",
    val enabled: Boolean = true,
    val addedAtMs: Long = 0L,
    val createdAt: Timestamp? = null,
    val updatedAt: Timestamp? = null
)

data class SyncablePlainApiKey(
    val id: String,
    val label: String,
    val providerName: String,
    val plainKey: String,
    val maskedPreview: String,
    val keyFingerprint: String,
    val enabled: Boolean,
    val addedAtMs: Long
)

data class RestoredCloudApiKey(
    val id: String,
    val label: String,
    val providerName: String,
    val plainKey: String,
    val maskedPreview: String,
    val keyFingerprint: String,
    val enabled: Boolean,
    val addedAtMs: Long
)

@Keep
@IgnoreExtraProperties
data class CloudUserLibrary(
    val userId: String = "",
    val likes: List<Long> = emptyList(),
    val favs: List<Long> = emptyList(),
    val watchLater: List<Long> = emptyList(),
    val follows: List<Long> = emptyList(),
    val historyJson: String = "[]",
    val remindersJson: String = "[]",
    val collectionsJson: String = "[]",
    val libraryUpdatedAtMs: Long = 0L,
    val createdAt: Timestamp? = null,
    val updatedAt: Timestamp? = null
)

data class DecodedUserLibrary(
    val likes: Set<Int> = emptySet(),
    val favs: Set<Int> = emptySet(),
    val watchLater: Set<Int> = emptySet(),
    val follows: Set<Int> = emptySet(),
    val history: List<WatchProgress> = emptyList(),
    val reminders: List<EpisodeReminder> = emptyList(),
    val collections: List<DramaCollection> = emptyList(),
    val libraryUpdatedAtMs: Long = 0L
)

/**
 * Cloud Firestore sync repository for signed-in Google users.
 * Stores user playback/CC settings at `/users/{uid}` and encrypted API keys at
 * `/users/{uid}/api_keys/{keyId}` so users' keys and preferences automatically restore
 * across logins and devices.
 *
 * This App Created by AAA. All rights reserved.
 */
class CloudUserSyncRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = FirebaseAuth.getInstance()
) {
    constructor(context: Context) : this(
        db = FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        ),
        auth = FirebaseAuth.getInstance()
    )

    // Session-scoped dedup hashes (uid to SHA-256 digest of last confirmed payload).
    // Cuts redundant Firestore writes when identical state is re-scheduled.
    private val lastUploadedSettingsHash = AtomicReference<Pair<String, String>?>(null)
    private val lastUploadedLibraryHash = AtomicReference<Pair<String, String>?>(null)

    private fun handleFirestoreError(
        error: Throwable,
        operationType: OperationType,
        path: String
    ) {
        val currentUser = auth.currentUser
        val payload = runCatching {
            JSONObject().apply {
                put("error", GeminiApiKeyPool.redactSecrets(error.message ?: error.javaClass.simpleName))
                put("operationType", operationType.name.lowercase(Locale.ROOT))
                put("path", path)
                put(
                    "authInfo",
                    JSONObject().apply {
                        put("userId", currentUser?.uid.orEmpty())
                        put("hasEmail", !currentUser?.email.isNullOrBlank())
                    }
                )
            }.toString()
        }.getOrElse { "{\"error\":\"firestore_error\",\"path\":\"$path\"}" }
        Log.e(TAG, payload, error)
    }

    private fun requireActiveUid(expectedUid: String): String {
        val currentUser = auth.currentUser
            ?: throw IllegalStateException("Google authentication required for cloud sync.")
        if (currentUser.isAnonymous) {
            throw SecurityException("Guest and anonymous users are blocked from cloud databases.")
        }
        val uid = currentUser.uid.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Google authentication required for cloud sync.")
        if (isDisallowedGuestUid(uid) || isDisallowedGuestUid(expectedUid)) {
            throw SecurityException("Guest and anonymous user IDs are blocked from cloud databases.")
        }
        if (uid != expectedUid) {
            throw SecurityException("Authenticated user mismatch for cloud sync.")
        }
        return uid
    }

    fun observeUserSettings(uid: String): Flow<Result<CloudUserSettings?>> = flow {
        val path = "$COLLECTION_USERS/$uid"
        val verifiedUid = try {
            if (uid.isBlank()) throw IllegalArgumentException("User ID is required for cloud sync.")
            requireActiveUid(uid)
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            emit(Result.failure(e))
            return@flow
        }
        emitAll(
            db.collection(COLLECTION_USERS)
                .document(verifiedUid)
                .snapshots(MetadataChanges.EXCLUDE)
                .map { snapshot ->
                    if (!snapshot.exists()) {
                        val cached = lastUploadedSettingsHash.get()
                        if (cached != null && cached.first == verifiedUid) {
                            lastUploadedSettingsHash.compareAndSet(cached, null)
                        }
                        Result.success(null)
                    } else {
                        val data = snapshot.toObject(
                            CloudUserSettings::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                        )
                        if (data != null) {
                            val remoteHash = computeSettingsPayloadHash(sanitizeSettings(verifiedUid, data))
                            val cached = lastUploadedSettingsHash.get()
                            if (cached != null && cached.first == verifiedUid && cached.second != remoteHash) {
                                lastUploadedSettingsHash.compareAndSet(cached, null)
                            }
                        }
                        Result.success(data)
                    }
                }
                .catch { error ->
                    if (error is CancellationException) throw error
                    val firestoreErr = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    handleFirestoreError(firestoreErr ?: error, OperationType.GET, path)
                    emit(Result.failure(firestoreErr ?: error))
                }
        )
    }

    fun observeSyncedApiKeys(uid: String): Flow<Result<List<RestoredCloudApiKey>>> = flow {
        val path = "$COLLECTION_USERS/$uid/$SUBCOLLECTION_API_KEYS"
        val verifiedUid = try {
            if (uid.isBlank()) throw IllegalArgumentException("User ID is required for cloud sync.")
            requireActiveUid(uid)
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, path)
            emit(Result.failure(e))
            return@flow
        }
        emitAll(
            db.collection(COLLECTION_USERS)
                .document(verifiedUid)
                .collection(SUBCOLLECTION_API_KEYS)
                .snapshots(MetadataChanges.EXCLUDE)
                .map { querySnap ->
                    val restored = querySnap.documents.mapNotNull { doc ->
                        val record = doc.toObject(
                            CloudApiKeyRecord::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                        ) ?: return@mapNotNull null
                        val decrypted = decryptCloudKey(verifiedUid, record.encryptedPayload) ?: return@mapNotNull null
                        RestoredCloudApiKey(
                            id = doc.id,
                            label = record.label,
                            providerName = record.provider,
                            plainKey = decrypted,
                            maskedPreview = record.maskedPreview,
                            keyFingerprint = record.keyFingerprint,
                            enabled = record.enabled,
                            addedAtMs = record.addedAtMs
                        )
                    }
                    Result.success(restored)
                }
                .catch { error ->
                    if (error is CancellationException) throw error
                    val firestoreErr = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    handleFirestoreError(firestoreErr ?: error, OperationType.LIST, path)
                    emit(Result.failure(firestoreErr ?: error))
                }
        )
    }

    suspend fun saveUserSettings(uid: String, settings: CloudUserSettings): Result<Unit> =
        withContext(Dispatchers.IO) {
            val path = "$COLLECTION_USERS/$uid"
            try {
                requireActiveUid(uid)
                val sanitized = sanitizeSettings(uid, settings)
                val payloadHash = computeSettingsPayloadHash(sanitized)
                val cached = lastUploadedSettingsHash.get()
                if (cached != null && cached.first == uid && cached.second == payloadHash) {
                    return@withContext Result.success(Unit)
                }
                val docRef = db.collection(COLLECTION_USERS).document(uid)
                suspend fun writeSettingsPayload(legacyOnly: Boolean) {
                    val updateMap = if (legacyOnly) toLegacyUpdateSettingsMap(sanitized) else toUpdateSettingsMap(sanitized)
                    val createMap = if (legacyOnly) toLegacyCreateSettingsMap(sanitized) else toCreateSettingsMap(sanitized)
                    try {
                        docRef.update(updateMap).await()
                    } catch (ffe: FirebaseFirestoreException) {
                        if (ffe.code == FirebaseFirestoreException.Code.NOT_FOUND) {
                            docRef.set(createMap).await()
                        } else {
                            throw ffe
                        }
                    }
                }
                val completed = withTimeoutOrNull(CLOUD_WRITE_TIMEOUT_MS) {
                    // Update first (0 reads, 1 write); fall back to create only if missing.
                    // If live Firestore rules have not yet deployed extended optional fields, fall back
                    // transparently to the baseline rules field map so cloud sync never breaks.
                    try {
                        writeSettingsPayload(legacyOnly = false)
                    } catch (ffe: FirebaseFirestoreException) {
                        if (ffe.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                            writeSettingsPayload(legacyOnly = true)
                        } else {
                            throw ffe
                        }
                    }
                    true
                } ?: throw IllegalStateException("Cloud settings sync timed out")
                if (completed) {
                    lastUploadedSettingsHash.set(uid to payloadHash)
                    Result.success(Unit)
                } else {
                    lastUploadedSettingsHash.set(null)
                    Result.failure(IllegalStateException("Cloud settings sync incomplete"))
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                lastUploadedSettingsHash.set(null)
                handleFirestoreError(e, OperationType.WRITE, path)
                Result.failure(e)
            }
        }

    fun observeUserLibrary(uid: String): Flow<Result<CloudUserLibrary?>> = flow {
        val path = "$COLLECTION_USERS/$uid/$SUBCOLLECTION_LIBRARY/$DOC_LIBRARY_MAIN"
        val verifiedUid = try {
            if (uid.isBlank()) throw IllegalArgumentException("User ID is required for cloud library sync.")
            requireActiveUid(uid)
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            emit(Result.failure(e))
            return@flow
        }
        emitAll(
            db.collection(COLLECTION_USERS)
                .document(verifiedUid)
                .collection(SUBCOLLECTION_LIBRARY)
                .document(DOC_LIBRARY_MAIN)
                .snapshots(MetadataChanges.EXCLUDE)
                .map { snap ->
                    if (!snap.exists()) {
                        val cached = lastUploadedLibraryHash.get()
                        if (cached != null && cached.first == verifiedUid) {
                            lastUploadedLibraryHash.compareAndSet(cached, null)
                        }
                        Result.success(null)
                    } else {
                        val parsed = snap.toObject(
                            CloudUserLibrary::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                        )
                        if (parsed != null) {
                            val remoteHash = computeLibraryPayloadHash(sanitizeLibrary(verifiedUid, parsed))
                            val cached = lastUploadedLibraryHash.get()
                            if (cached != null && cached.first == verifiedUid && cached.second != remoteHash) {
                                lastUploadedLibraryHash.compareAndSet(cached, null)
                            }
                        }
                        Result.success(parsed)
                    }
                }
                .catch { error ->
                    if (error is CancellationException) throw error
                    val firestoreErr = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    handleFirestoreError(firestoreErr ?: error, OperationType.GET, path)
                    emit(Result.failure(firestoreErr ?: error))
                }
        )
    }

    suspend fun saveUserLibrary(uid: String, library: CloudUserLibrary): Result<Unit> =
        withContext(Dispatchers.IO) {
            val path = "$COLLECTION_USERS/$uid/$SUBCOLLECTION_LIBRARY/$DOC_LIBRARY_MAIN"
            try {
                requireActiveUid(uid)
                val sanitized = sanitizeLibrary(uid, library)
                val payloadHash = computeLibraryPayloadHash(sanitized)
                val cached = lastUploadedLibraryHash.get()
                if (cached != null && cached.first == uid && cached.second == payloadHash) {
                    return@withContext Result.success(Unit)
                }
                val docRef = db.collection(COLLECTION_USERS)
                    .document(uid)
                    .collection(SUBCOLLECTION_LIBRARY)
                    .document(DOC_LIBRARY_MAIN)
                val completed = withTimeoutOrNull(CLOUD_WRITE_TIMEOUT_MS) {
                    // Update first (0 reads, 1 write); fall back to create only if missing.
                    try {
                        docRef.update(toUpdateLibraryMap(sanitized)).await()
                    } catch (ffe: FirebaseFirestoreException) {
                        if (ffe.code == FirebaseFirestoreException.Code.NOT_FOUND) {
                            docRef.set(toCreateLibraryMap(sanitized)).await()
                        } else {
                            throw ffe
                        }
                    }
                    true
                } ?: throw IllegalStateException("Cloud library sync timed out")
                if (completed) {
                    lastUploadedLibraryHash.set(uid to payloadHash)
                    Result.success(Unit)
                } else {
                    lastUploadedLibraryHash.set(null)
                    Result.failure(IllegalStateException("Cloud library sync incomplete"))
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                lastUploadedLibraryHash.set(null)
                handleFirestoreError(e, OperationType.WRITE, path)
                Result.failure(e)
            }
        }

    suspend fun upsertSyncedApiKey(uid: String, key: SyncablePlainApiKey): Result<Unit> =
        withContext(Dispatchers.IO) {
            val safeId = sanitizeDocId(key.id)
            val path = "$COLLECTION_USERS/$uid/$SUBCOLLECTION_API_KEYS/$safeId"
            try {
                requireActiveUid(uid)
                val cleanPlainKey = key.plainKey.trim()
                require(cleanPlainKey.isNotEmpty()) { "API key value cannot be blank." }
                val encrypted = encryptCloudKey(uid, cleanPlainKey)
                val provider = if (key.providerName.equals("GROQ", ignoreCase = true)) "GROQ" else "GEMINI"
                val label = key.label.trim().take(40).ifBlank { "Key" }
                val masked = key.maskedPreview.trim().take(64).ifBlank { GeminiApiKeyPool.maskApiKey(cleanPlainKey) }
                // Ensure keyFingerprint is always non-empty (required by firestore.rules).
                val fp = key.keyFingerprint.trim().take(64).ifBlank { sha256Hex(cleanPlainKey) }
                val addedMs = key.addedAtMs.coerceAtLeast(0L)

                val docRef = db.collection(COLLECTION_USERS)
                    .document(uid)
                    .collection(SUBCOLLECTION_API_KEYS)
                    .document(safeId)

                val createMap = mapOf(
                    "userId" to uid,
                    "label" to label,
                    "provider" to provider,
                    "encryptedPayload" to encrypted,
                    "maskedPreview" to masked,
                    "keyFingerprint" to fp,
                    "enabled" to key.enabled,
                    "addedAtMs" to addedMs,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                val updateMap = mapOf(
                    "label" to label,
                    "encryptedPayload" to encrypted,
                    "maskedPreview" to masked,
                    "enabled" to key.enabled,
                    "updatedAt" to FieldValue.serverTimestamp()
                )

                val completed = withTimeoutOrNull(CLOUD_WRITE_TIMEOUT_MS) {
                    // Update first (0 reads, 1 write); fall back to create only if missing.
                    try {
                        docRef.update(updateMap).await()
                    } catch (ffe: FirebaseFirestoreException) {
                        if (ffe.code == FirebaseFirestoreException.Code.NOT_FOUND) {
                            docRef.set(createMap).await()
                        } else {
                            throw ffe
                        }
                    }
                    true
                } ?: throw IllegalStateException("Cloud API key sync timed out")
                if (completed) Result.success(Unit) else Result.failure(IllegalStateException("Cloud API key sync incomplete"))
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.WRITE, path)
                Result.failure(e)
            }
        }

    suspend fun deleteSyncedApiKey(uid: String, keyId: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            val safeId = sanitizeDocId(keyId)
            val path = "$COLLECTION_USERS/$uid/$SUBCOLLECTION_API_KEYS/$safeId"
            try {
                requireActiveUid(uid)
                val completed = withTimeoutOrNull(CLOUD_WRITE_TIMEOUT_MS) {
                    db.collection(COLLECTION_USERS)
                        .document(uid)
                        .collection(SUBCOLLECTION_API_KEYS)
                        .document(safeId)
                        .delete()
                        .await()
                    true
                } ?: throw IllegalStateException("Cloud API key delete timed out")
                if (completed) Result.success(Unit) else Result.failure(IllegalStateException("Cloud API key delete incomplete"))
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.DELETE, path)
                Result.failure(e)
            }
        }

    /**
     * Permanently deletes the signed-in owner's cloud settings, library, and encrypted API keys
     * from Firestore (`/users/{uid}`, `/users/{uid}/library/main`, and `/users/{uid}/api_keys/{keyId}`).
     */
    suspend fun deleteUserCloudData(uid: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            val path = "$COLLECTION_USERS/$uid"
            try {
                requireActiveUid(uid)
                val userDoc = db.collection(COLLECTION_USERS).document(uid)
                val completed = withTimeoutOrNull(CLOUD_WRITE_TIMEOUT_MS * 2L) {
                    val keyDocs = runCatching {
                        userDoc.collection(SUBCOLLECTION_API_KEYS).get().await().documents
                    }.getOrDefault(emptyList())
                    keyDocs.forEach { doc ->
                        runCatching { doc.reference.delete().await() }
                    }
                    runCatching {
                        userDoc.collection(SUBCOLLECTION_LIBRARY).document(DOC_LIBRARY_MAIN).delete().await()
                    }
                    userDoc.delete().await()
                    true
                } ?: throw IllegalStateException("Cloud account deletion timed out")
                if (completed) {
                    lastUploadedSettingsHash.set(null)
                    lastUploadedLibraryHash.set(null)
                    Result.success(Unit)
                } else {
                    Result.failure(IllegalStateException("Cloud account deletion incomplete"))
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.DELETE, path)
                Result.failure(e)
            }
        }

    companion object {
        private const val TAG = "FirestoreError"
        private const val COLLECTION_USERS = "users"
        private const val SUBCOLLECTION_API_KEYS = "api_keys"
        private const val CLOUD_WRITE_TIMEOUT_MS = 10_000L
        private const val PAYLOAD_PREFIX = "cv1:"
        private val DOC_ID_REGEX = Regex("[^a-zA-Z0-9_\\-]")
        private val MEMBER_ID_REGEX = Regex("^AS-[A-Z0-9]{8}$")
        private val PRESET_AVATAR_REGEX = Regex("^preset:[a-z0-9_]{1,32}$")
        private val HEX_COLOR_REGEX = Regex("^#[0-9A-Fa-f]{6}$")

        fun isDisallowedGuestUid(uid: String?): Boolean {
            val norm = uid?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return norm.isEmpty() ||
                norm == LocalAccountStore.GUEST_ACCOUNT_KEY ||
                norm.startsWith("guest") ||
                norm.startsWith("anon")
        }

        fun sanitizeDocId(rawId: String): String {
            val cleaned = DOC_ID_REGEX.replace(rawId.trim(), "_").take(128)
            return cleaned.ifBlank { "key_${System.currentTimeMillis()}" }
        }

        internal fun sha256Hex(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(input.toByteArray(StandardCharsets.UTF_8))
            val chars = CharArray(digest.size * 2)
            val hex = "0123456789abcdef"
            for (i in digest.indices) {
                val b = digest[i].toInt() and 0xFF
                chars[i * 2] = hex[b ushr 4]
                chars[i * 2 + 1] = hex[b and 0x0F]
            }
            return String(chars)
        }

        internal fun computeSettingsPayloadHash(s: CloudUserSettings): String = sha256Hex(
            buildString {
                append(s.uid).append('|')
                append(s.userId.orEmpty()).append('|')
                append(s.memberId.orEmpty()).append('|')
                append(s.email).append('|')
                append(s.displayName).append('|')
                append(s.routingMode).append('|')
                append(s.ccEnabled).append('|')
                append(s.aiCcEnabled).append('|')
                append(s.ccTextSize).append('|')
                append(s.ccStyle).append('|')
                append(s.ccPosX).append('|')
                append(s.ccPosY).append('|')
                append(s.ccTextScale).append('|')
                append(s.ccBgOpacity).append('|')
                append(s.ccPosXLandscape).append('|')
                append(s.ccPosYLandscape).append('|')
                append(s.playbackSpeed).append('|')
                append(s.streamQualityMode).append('|')
                append(s.downloadQuality).append('|')
                append(s.themePreference).append('|')
                append(s.accentColor).append('|')
                append(s.autoSkipIntroSec).append('|')
                append(s.fullEpisodePreCache).append('|')
                append(s.nextEpisodePreload).append('|')
                append(s.stopAfterOneEp).append('|')
                append(s.loopSingleEpisode).append('|')
                append(s.muteOnStartup).append('|')
                append(s.pictureInPictureEnabled).append('|')
                append(s.wifiOnlyDownload).append('|')
                append(s.autoDownloadNext).append('|')
                append(s.autoDeleteWatched).append('|')
                append(s.videoScaleMode).append('|')
                append(s.onboardingCompleted).append('|')
                append(s.blContentMode.orEmpty()).append('|')
                append(s.hiddenTags.orEmpty().joinToString(",")).append('|')
                append(s.dismissedVideoIds.orEmpty().joinToString(",")).append('|')
                append(s.avatar.orEmpty()).append('|')
                append(s.avatarColor.orEmpty()).append('|')
                append(s.bio.orEmpty())
            }
        )

        internal fun computeLibraryPayloadHash(lib: CloudUserLibrary): String = sha256Hex(
            buildString {
                append(lib.userId).append('|')
                append(lib.likes.joinToString(",")).append('|')
                append(lib.favs.joinToString(",")).append('|')
                append(lib.watchLater.joinToString(",")).append('|')
                append(lib.follows.joinToString(",")).append('|')
                append(lib.historyJson).append('|')
                append(lib.remindersJson).append('|')
                append(lib.collectionsJson).append('|')
                append(lib.libraryUpdatedAtMs)
            }
        )

        private fun deriveUidKey(uid: String): SecretKeySpec {
            val material = "AuraStreamCloudVaultV1:${uid.trim()}:gen-lang-client-0344533483"
            val hash = MessageDigest.getInstance("SHA-256")
                .digest(material.toByteArray(StandardCharsets.UTF_8))
            return SecretKeySpec(hash, "AES")
        }

        fun encryptCloudKey(uid: String, plainKey: String): String {
            val keySpec = deriveUidKey(uid)
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(128, iv))
            val encrypted = cipher.doFinal(plainKey.trim().toByteArray(StandardCharsets.UTF_8))
            val combined = ByteArray(1 + iv.size + encrypted.size)
            combined[0] = iv.size.toByte()
            System.arraycopy(iv, 0, combined, 1, iv.size)
            System.arraycopy(encrypted, 0, combined, 1 + iv.size, encrypted.size)
            return PAYLOAD_PREFIX + Base64.encodeToString(combined, Base64.NO_WRAP)
        }

        fun decryptCloudKey(uid: String, payload: String): String? {
            if (!payload.startsWith(PAYLOAD_PREFIX)) return null
            return runCatching {
                val raw = Base64.decode(payload.removePrefix(PAYLOAD_PREFIX), Base64.NO_WRAP)
                if (raw.size < 14) return@runCatching null
                val ivLen = raw[0].toInt() and 0xFF
                if (ivLen < 12 || raw.size <= 1 + ivLen) return@runCatching null
                val iv = raw.copyOfRange(1, 1 + ivLen)
                val ct = raw.copyOfRange(1 + ivLen, raw.size)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, deriveUidKey(uid), GCMParameterSpec(128, iv))
                String(cipher.doFinal(ct), StandardCharsets.UTF_8).takeIf { it.isNotBlank() }
            }.getOrNull()
        }

        internal fun sanitizeSettings(uid: String, raw: CloudUserSettings): CloudUserSettings {
            val validRouting = if (raw.routingMode in setOf("AUTO", "CLOUDFLARE_FIRST", "API_KEYS_FIRST", "FIREBASE_FIRST")) {
                raw.routingMode
            } else {
                ApiKeyRoutingMode.AUTO.name
            }
            val validTextSize = if (raw.ccTextSize in setOf("SMALL", "MEDIUM", "LARGE")) {
                raw.ccTextSize
            } else {
                CcTextSize.MEDIUM.name
            }
            val validCcStyle = if (raw.ccStyle in setOf("STUDIO", "CINEMA", "HIGH_CONTRAST")) {
                raw.ccStyle
            } else {
                CcStyle.STUDIO.name
            }
            val validStreamQuality = StreamQualityMode.entries
                .firstOrNull { it.name == raw.streamQualityMode.trim() }
                ?.name
                ?: StreamQualityMode.AUTO.name
            val validDownloadQuality = DownloadQuality.entries
                .firstOrNull { it.name == raw.downloadQuality.trim() }
                ?.name
                ?: DownloadQuality.AUTO.name
            val validTheme = ThemePreference.entries
                .firstOrNull { it.name == raw.themePreference.trim() }
                ?.name
                ?: ThemePreference.LIGHT.name
            val validAccent = AccentColor.entries
                .firstOrNull { it.name == raw.accentColor.trim() }
                ?.name
                ?: AccentColor.BLUE.name
            val validScaleMode = VideoScaleMode.entries
                .firstOrNull { it.name == raw.videoScaleMode.trim() }
                ?.name
                ?: VideoScaleMode.SHORTS.name
            val safePosX = if (raw.ccPosX.isFinite()) raw.ccPosX.toFloat() else VoiceSubtitleEngine.DEFAULT_CC_POS_X
            val safePosY = if (raw.ccPosY.isFinite()) raw.ccPosY.toFloat() else VoiceSubtitleEngine.DEFAULT_CC_POS_Y
            val (clampedX, clampedY) = VoiceSubtitleEngine.clampCcPosition(safePosX, safePosY)
            val safePlaybackSpeed = if (raw.playbackSpeed.isFinite()) {
                raw.playbackSpeed.coerceIn(0.5, 3.0)
            } else {
                1.0
            }
            val validMemberId = raw.memberId
                ?.trim()
                ?.uppercase(Locale.ROOT)
                ?.takeIf { MEMBER_ID_REGEX.matches(it) }
                ?: LocalAccountStore.computePublicUserId(LocalAccountStore.computeGoogleAccountKey(uid))
                    .takeIf { MEMBER_ID_REGEX.matches(it) }
            val validBlMode = raw.blContentMode
                ?.trim()
                ?.takeIf { it in setOf("HIDE", "SHOW_LESS", "OFF") }
            val validHiddenTags = raw.hiddenTags
                ?.map { FeedContentFilter.canonicalTagKey(it) }
                ?.filter { it.isNotBlank() && it.length <= 40 }
                ?.distinct()
                ?.take(FeedContentFilter.MAX_HIDDEN_TAGS)
            val validDismissedIds = raw.dismissedVideoIds
                ?.filter { it in 1L..Int.MAX_VALUE.toLong() }
                ?.distinct()
                ?.take(FeedContentFilter.MAX_DISMISSED_VIDEO_IDS)
            val validAvatar = raw.avatar?.trim()?.let { av ->
                when {
                    av.isEmpty() -> ""
                    PRESET_AVATAR_REGEX.matches(av) -> av
                    else -> null
                }
            }
            val validAvatarColor = raw.avatarColor?.trim()?.takeIf { HEX_COLOR_REGEX.matches(it) }
            val validBio = raw.bio?.trim()?.take(80)
            return raw.copy(
                uid = uid,
                userId = uid,
                memberId = validMemberId,
                email = raw.email.trim().take(200),
                displayName = raw.displayName.trim().take(80),
                routingMode = validRouting,
                ccTextSize = validTextSize,
                ccStyle = validCcStyle,
                ccPosX = (kotlin.math.round(clampedX.toDouble() * 1000.0) / 1000.0).coerceIn(0.0, 1.0),
                ccPosY = (kotlin.math.round(clampedY.toDouble() * 1000.0) / 1000.0).coerceIn(0.0, 1.0),
                ccTextScale = raw.ccTextScale?.takeIf { it.isFinite() }?.let {
                    val clamped = VoiceSubtitleEngine.clampCcTextScale(it.toFloat()).toDouble()
                    (kotlin.math.round(clamped * 100.0) / 100.0).coerceIn(0.65, 2.0)
                },
                ccBgOpacity = raw.ccBgOpacity?.takeIf { it.isFinite() }?.let {
                    val clamped = com.aurastream.app.ui.screens.clampCcBgOpacity(it.toFloat()).toDouble()
                    (kotlin.math.round(clamped * 100.0) / 100.0).coerceIn(0.0, 1.0)
                },
                ccPosXLandscape = raw.ccPosXLandscape?.takeIf { it.isFinite() }?.let {
                    val clamped = VoiceSubtitleEngine.clampCcPosition(it.toFloat(), VoiceSubtitleEngine.DEFAULT_CC_POS_Y).first.toDouble()
                    (kotlin.math.round(clamped * 1000.0) / 1000.0).coerceIn(0.0, 1.0)
                },
                ccPosYLandscape = raw.ccPosYLandscape?.takeIf { it.isFinite() }?.let {
                    val clamped = VoiceSubtitleEngine.clampCcPosition(VoiceSubtitleEngine.DEFAULT_CC_POS_X, it.toFloat()).second.toDouble()
                    (kotlin.math.round(clamped * 1000.0) / 1000.0).coerceIn(0.0, 1.0)
                },
                playbackSpeed = (kotlin.math.round(safePlaybackSpeed * 100.0) / 100.0).coerceIn(0.5, 3.0),
                streamQualityMode = validStreamQuality,
                downloadQuality = validDownloadQuality,
                themePreference = validTheme,
                accentColor = validAccent,
                autoSkipIntroSec = raw.autoSkipIntroSec.coerceIn(0, 90),
                videoScaleMode = validScaleMode,
                blContentMode = validBlMode,
                hiddenTags = validHiddenTags,
                dismissedVideoIds = validDismissedIds,
                avatar = validAvatar,
                avatarColor = validAvatarColor,
                bio = validBio
            )
        }

        internal fun toLegacyCreateSettingsMap(s: CloudUserSettings): Map<String, Any> = buildMap {
            put("uid", s.uid)
            put("email", s.email)
            put("displayName", s.displayName)
            put("routingMode", s.routingMode)
            put("ccEnabled", s.ccEnabled)
            put("ccTextSize", s.ccTextSize)
            put("ccStyle", s.ccStyle)
            put("ccPosX", s.ccPosX)
            put("ccPosY", s.ccPosY)
            s.ccTextScale?.takeIf { it.isFinite() }?.let { put("ccTextScale", it) }
            s.ccBgOpacity?.takeIf { it.isFinite() }?.let { put("ccBgOpacity", it) }
            s.ccPosXLandscape?.takeIf { it.isFinite() }?.let { put("ccPosXLandscape", it) }
            s.ccPosYLandscape?.takeIf { it.isFinite() }?.let { put("ccPosYLandscape", it) }
            put("playbackSpeed", s.playbackSpeed)
            put("streamQualityMode", s.streamQualityMode)
            put("downloadQuality", s.downloadQuality)
            put("themePreference", s.themePreference)
            put("accentColor", s.accentColor)
            put("autoSkipIntroSec", s.autoSkipIntroSec)
            put("fullEpisodePreCache", s.fullEpisodePreCache)
            put("nextEpisodePreload", s.nextEpisodePreload)
            put("stopAfterOneEp", s.stopAfterOneEp)
            put("loopSingleEpisode", s.loopSingleEpisode)
            put("muteOnStartup", s.muteOnStartup)
            put("pictureInPictureEnabled", s.pictureInPictureEnabled)
            put("wifiOnlyDownload", s.wifiOnlyDownload)
            put("autoDownloadNext", s.autoDownloadNext)
            put("autoDeleteWatched", s.autoDeleteWatched)
            put("videoScaleMode", s.videoScaleMode)
            put("onboardingCompleted", s.onboardingCompleted)
            put("createdAt", FieldValue.serverTimestamp())
            put("updatedAt", FieldValue.serverTimestamp())
        }

        internal fun toLegacyUpdateSettingsMap(s: CloudUserSettings): Map<String, Any> = buildMap {
            put("email", s.email)
            put("displayName", s.displayName)
            put("routingMode", s.routingMode)
            put("ccEnabled", s.ccEnabled)
            put("ccTextSize", s.ccTextSize)
            put("ccStyle", s.ccStyle)
            put("ccPosX", s.ccPosX)
            put("ccPosY", s.ccPosY)
            s.ccTextScale?.takeIf { it.isFinite() }?.let { put("ccTextScale", it) }
            s.ccBgOpacity?.takeIf { it.isFinite() }?.let { put("ccBgOpacity", it) }
            s.ccPosXLandscape?.takeIf { it.isFinite() }?.let { put("ccPosXLandscape", it) }
            s.ccPosYLandscape?.takeIf { it.isFinite() }?.let { put("ccPosYLandscape", it) }
            put("playbackSpeed", s.playbackSpeed)
            put("streamQualityMode", s.streamQualityMode)
            put("downloadQuality", s.downloadQuality)
            put("themePreference", s.themePreference)
            put("accentColor", s.accentColor)
            put("autoSkipIntroSec", s.autoSkipIntroSec)
            put("fullEpisodePreCache", s.fullEpisodePreCache)
            put("nextEpisodePreload", s.nextEpisodePreload)
            put("stopAfterOneEp", s.stopAfterOneEp)
            put("loopSingleEpisode", s.loopSingleEpisode)
            put("muteOnStartup", s.muteOnStartup)
            put("pictureInPictureEnabled", s.pictureInPictureEnabled)
            put("wifiOnlyDownload", s.wifiOnlyDownload)
            put("autoDownloadNext", s.autoDownloadNext)
            put("autoDeleteWatched", s.autoDeleteWatched)
            put("videoScaleMode", s.videoScaleMode)
            put("onboardingCompleted", s.onboardingCompleted)
            put("updatedAt", FieldValue.serverTimestamp())
        }

        internal fun toCreateSettingsMap(s: CloudUserSettings): Map<String, Any> = buildMap {
            putAll(toLegacyCreateSettingsMap(s))
            s.userId?.takeIf { it.isNotBlank() }?.let { put("userId", it) }
            s.memberId?.takeIf { MEMBER_ID_REGEX.matches(it) }?.let { put("memberId", it) }
            s.aiCcEnabled?.let { put("aiCcEnabled", it) }
            s.blContentMode?.let { put("blContentMode", it) }
            s.hiddenTags?.let { put("hiddenTags", it) }
            s.dismissedVideoIds?.let { put("dismissedVideoIds", it) }
            s.avatar?.let { put("avatar", it) }
            s.avatarColor?.let { put("avatarColor", it) }
            s.bio?.let { put("bio", it) }
        }

        internal fun toUpdateSettingsMap(s: CloudUserSettings): Map<String, Any> = buildMap {
            putAll(toLegacyUpdateSettingsMap(s))
            s.userId?.takeIf { it.isNotBlank() }?.let { put("userId", it) }
            s.memberId?.takeIf { MEMBER_ID_REGEX.matches(it) }?.let { put("memberId", it) }
            s.aiCcEnabled?.let { put("aiCcEnabled", it) }
            s.blContentMode?.let { put("blContentMode", it) }
            s.hiddenTags?.let { put("hiddenTags", it) }
            s.dismissedVideoIds?.let { put("dismissedVideoIds", it) }
            s.avatar?.let { put("avatar", it) }
            s.avatarColor?.let { put("avatarColor", it) }
            s.bio?.let { put("bio", it) }
        }

        const val SUBCOLLECTION_LIBRARY = "library"
        const val DOC_LIBRARY_MAIN = "main"
        private const val MAX_HISTORY_JSON_CHARS = 120_000
        private const val MAX_REMINDERS_JSON_CHARS = 40_000
        private const val MAX_COLLECTIONS_JSON_CHARS = 40_000

        private val libraryJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }

        internal fun encodeLibrarySnapshot(
            uid: String,
            decoded: DecodedUserLibrary
        ): CloudUserLibrary {
            val safeHistory = decoded.history.distinctBy { it.id }.take(40)
            var historyStr = runCatching { libraryJson.encodeToString(safeHistory) }.getOrDefault("[]")
            if (historyStr.toByteArray(Charsets.UTF_8).size > MAX_HISTORY_JSON_CHARS) {
                var trimmed = safeHistory
                while (trimmed.isNotEmpty() && historyStr.toByteArray(Charsets.UTF_8).size > MAX_HISTORY_JSON_CHARS) {
                    trimmed = trimmed.dropLast(1)
                    historyStr = runCatching { libraryJson.encodeToString(trimmed) }.getOrDefault("[]")
                }
            }
            val safeReminders = decoded.reminders.distinctBy { it.videoId }.take(120)
            var remindersStr = runCatching { libraryJson.encodeToString(safeReminders) }.getOrDefault("[]")
            if (remindersStr.toByteArray(Charsets.UTF_8).size > MAX_REMINDERS_JSON_CHARS) {
                var trimmed = safeReminders
                while (trimmed.isNotEmpty() && remindersStr.toByteArray(Charsets.UTF_8).size > MAX_REMINDERS_JSON_CHARS) {
                    trimmed = trimmed.dropLast(1)
                    remindersStr = runCatching { libraryJson.encodeToString(trimmed) }.getOrDefault("[]")
                }
            }
            val safeCollections = decoded.collections
                .distinctBy { it.id }
                .take(40)
                .map { col ->
                    col.copy(
                        name = col.name.trim().take(40).ifBlank { "Collection" },
                        videoIds = col.videoIds.filter { it > 0 }.distinct().take(200)
                    )
                }
            var collectionsStr = runCatching { libraryJson.encodeToString(safeCollections) }.getOrDefault("[]")
            if (collectionsStr.toByteArray(Charsets.UTF_8).size > MAX_COLLECTIONS_JSON_CHARS) {
                var trimmed = safeCollections
                while (trimmed.isNotEmpty() && collectionsStr.toByteArray(Charsets.UTF_8).size > MAX_COLLECTIONS_JSON_CHARS) {
                    trimmed = trimmed.dropLast(1)
                    collectionsStr = runCatching { libraryJson.encodeToString(trimmed) }.getOrDefault("[]")
                }
            }
            return sanitizeLibrary(
                uid = uid,
                raw = CloudUserLibrary(
                    userId = uid,
                    likes = decoded.likes.filter { it > 0 }.distinct().take(1000).map { it.toLong() },
                    favs = decoded.favs.filter { it > 0 }.distinct().take(1000).map { it.toLong() },
                    watchLater = decoded.watchLater.filter { it > 0 }.distinct().take(1000).map { it.toLong() },
                    follows = decoded.follows.filter { it > 0 }.distinct().take(500).map { it.toLong() },
                    historyJson = historyStr,
                    remindersJson = remindersStr,
                    collectionsJson = collectionsStr,
                    libraryUpdatedAtMs = decoded.libraryUpdatedAtMs.coerceAtLeast(0L)
                )
            )
        }

        internal fun decodeLibrarySnapshot(cloud: CloudUserLibrary): DecodedUserLibrary {
            val history = runCatching {
                libraryJson.decodeFromString<List<WatchProgress>>(cloud.historyJson.ifBlank { "[]" })
            }.getOrDefault(emptyList()).distinctBy { it.id }.take(40)
            val reminders = runCatching {
                libraryJson.decodeFromString<List<EpisodeReminder>>(cloud.remindersJson.ifBlank { "[]" })
            }.getOrDefault(emptyList()).distinctBy { it.videoId }.take(120)
            val collections = runCatching {
                libraryJson.decodeFromString<List<DramaCollection>>(cloud.collectionsJson.ifBlank { "[]" })
            }.getOrDefault(emptyList())
                .filter { it.id.isNotBlank() && it.name.isNotBlank() }
                .distinctBy { it.id }
                .take(40)
                .map { col ->
                    col.copy(
                        name = col.name.trim().take(40),
                        videoIds = col.videoIds.filter { it > 0 }.distinct().take(200)
                    )
                }
            return DecodedUserLibrary(
                likes = cloud.likes.mapNotNull { it.toInt().takeIf { id -> id > 0 } }.toSet(),
                favs = cloud.favs.mapNotNull { it.toInt().takeIf { id -> id > 0 } }.toSet(),
                watchLater = cloud.watchLater.mapNotNull { it.toInt().takeIf { id -> id > 0 } }.toSet(),
                follows = cloud.follows.mapNotNull { it.toInt().takeIf { id -> id > 0 } }.toSet(),
                history = history,
                reminders = reminders,
                collections = collections,
                libraryUpdatedAtMs = cloud.libraryUpdatedAtMs.coerceAtLeast(0L)
            )
        }

        internal fun sanitizeLibrary(uid: String, raw: CloudUserLibrary): CloudUserLibrary {
            fun safeJsonArrayUtf8(rawJson: String, maxBytes: Int): String {
                val trimmed = rawJson.ifBlank { "[]" }
                return if (trimmed.toByteArray(Charsets.UTF_8).size <= maxBytes) trimmed else "[]"
            }
            return raw.copy(
                userId = uid,
                likes = raw.likes.filter { it > 0L }.distinct().take(1000),
                favs = raw.favs.filter { it > 0L }.distinct().take(1000),
                watchLater = raw.watchLater.filter { it > 0L }.distinct().take(1000),
                follows = raw.follows.filter { it > 0L }.distinct().take(500),
                historyJson = safeJsonArrayUtf8(raw.historyJson, MAX_HISTORY_JSON_CHARS),
                remindersJson = safeJsonArrayUtf8(raw.remindersJson, MAX_REMINDERS_JSON_CHARS),
                collectionsJson = safeJsonArrayUtf8(raw.collectionsJson, MAX_COLLECTIONS_JSON_CHARS),
                libraryUpdatedAtMs = raw.libraryUpdatedAtMs.coerceAtLeast(0L)
            )
        }

        internal fun toCreateLibraryMap(lib: CloudUserLibrary): Map<String, Any> = buildMap {
            put("userId", lib.userId)
            put("likes", lib.likes)
            put("favs", lib.favs)
            put("watchLater", lib.watchLater)
            put("follows", lib.follows)
            put("historyJson", lib.historyJson)
            put("remindersJson", lib.remindersJson)
            put("collectionsJson", lib.collectionsJson)
            put("libraryUpdatedAtMs", lib.libraryUpdatedAtMs)
            put("createdAt", FieldValue.serverTimestamp())
            put("updatedAt", FieldValue.serverTimestamp())
        }

        internal fun toUpdateLibraryMap(lib: CloudUserLibrary): Map<String, Any> = buildMap {
            put("likes", lib.likes)
            put("favs", lib.favs)
            put("watchLater", lib.watchLater)
            put("follows", lib.follows)
            put("historyJson", lib.historyJson)
            put("remindersJson", lib.remindersJson)
            put("collectionsJson", lib.collectionsJson)
            put("libraryUpdatedAtMs", lib.libraryUpdatedAtMs)
            put("updatedAt", FieldValue.serverTimestamp())
        }

        /**
         * Merges local and cloud library snapshots deterministically so switching devices or
         * logging back in restores full favorites, watch later, collections, reminders, and
         * watch progress without dropping newer edits.
         */
        internal fun mergeLibrarySnapshots(
            local: DecodedUserLibrary,
            cloud: DecodedUserLibrary
        ): Pair<DecodedUserLibrary, Boolean> {
            val localIsEmpty = local.likes.isEmpty() &&
                local.favs.isEmpty() &&
                local.watchLater.isEmpty() &&
                local.follows.isEmpty() &&
                local.history.isEmpty() &&
                local.reminders.isEmpty() &&
                local.collections.isEmpty()
            if (localIsEmpty && (local.libraryUpdatedAtMs == 0L || cloud.libraryUpdatedAtMs >= local.libraryUpdatedAtMs)) {
                return cloud to false
            }

            val cloudIsEmpty = cloud.likes.isEmpty() &&
                cloud.favs.isEmpty() &&
                cloud.watchLater.isEmpty() &&
                cloud.follows.isEmpty() &&
                cloud.history.isEmpty() &&
                cloud.reminders.isEmpty() &&
                cloud.collections.isEmpty()
            val cloudIsAuthoritative = cloud.libraryUpdatedAtMs >= local.libraryUpdatedAtMs
            val isLegacyMigration = local.libraryUpdatedAtMs == 0L ||
                (cloud.libraryUpdatedAtMs == 0L && !cloudIsEmpty)

            val mergedHistory = when {
                isLegacyMigration -> {
                    val mergedHistoryMap = LinkedHashMap<Int, WatchProgress>()
                    (local.history + cloud.history).forEach { entry ->
                        val existing = mergedHistoryMap[entry.id]
                        if (existing == null || entry.at > existing.at || (entry.at == existing.at && entry.ep > existing.ep)) {
                            mergedHistoryMap[entry.id] = entry
                        }
                    }
                    mergedHistoryMap.values.sortedByDescending { it.at }.take(40)
                }
                cloudIsAuthoritative -> cloud.history.distinctBy { it.id }.take(40)
                else -> local.history.distinctBy { it.id }.take(40)
            }

            // When both sides carry real libraryUpdatedAtMs timestamps, strictly newer side is authoritative
            // for sets/collections/reminders so intentional deletions or removals on either device are never
            // resurrected. Fall back to additive union during migration when either side is unstamped.
            val mergedLikes = when {
                isLegacyMigration -> local.likes + cloud.likes
                cloudIsAuthoritative -> cloud.likes
                else -> local.likes
            }
            val mergedFavs = when {
                isLegacyMigration -> local.favs + cloud.favs
                cloudIsAuthoritative -> cloud.favs
                else -> local.favs
            }
            val mergedWatchLater = when {
                isLegacyMigration -> local.watchLater + cloud.watchLater
                cloudIsAuthoritative -> cloud.watchLater
                else -> local.watchLater
            }
            val mergedFollows = when {
                isLegacyMigration -> local.follows + cloud.follows
                cloudIsAuthoritative -> cloud.follows
                else -> local.follows
            }

            val mergedReminders = when {
                isLegacyMigration -> {
                    val byId = LinkedHashMap<Int, EpisodeReminder>()
                    (cloud.reminders + local.reminders).forEach { rem ->
                        val prev = byId[rem.videoId]
                        byId[rem.videoId] = if (prev == null) rem else rem.copy(
                            lastKnownEpisodeCount = maxOf(prev.lastKnownEpisodeCount, rem.lastKnownEpisodeCount),
                            latestSeenEpisodeCount = maxOf(prev.latestSeenEpisodeCount, rem.latestSeenEpisodeCount),
                            isFinished = prev.isFinished || rem.isFinished
                        )
                    }
                    byId.values.toList()
                }
                cloudIsAuthoritative -> cloud.reminders
                else -> local.reminders
            }

            val mergedCollections = when {
                isLegacyMigration -> {
                    val byId = LinkedHashMap<String, DramaCollection>()
                    cloud.collections.forEach { byId[it.id] = it }
                    local.collections.forEach { loc ->
                        val prev = byId[loc.id]
                        byId[loc.id] = if (prev == null) {
                            loc
                        } else {
                            val newer = if (loc.updatedAt >= prev.updatedAt) loc else prev
                            newer.copy(videoIds = (prev.videoIds + loc.videoIds).distinct().take(200))
                        }
                    }
                    byId.values.sortedByDescending { it.updatedAt }.take(40)
                }
                cloudIsAuthoritative -> cloud.collections
                else -> local.collections
            }

            val merged = DecodedUserLibrary(
                likes = mergedLikes,
                favs = mergedFavs,
                watchLater = mergedWatchLater,
                follows = mergedFollows,
                history = mergedHistory,
                reminders = mergedReminders,
                collections = mergedCollections,
                libraryUpdatedAtMs = maxOf(local.libraryUpdatedAtMs, cloud.libraryUpdatedAtMs)
            )
            val shouldPushBackToCloud = merged != cloud
            return merged to shouldPushBackToCloud
        }
    }
}
