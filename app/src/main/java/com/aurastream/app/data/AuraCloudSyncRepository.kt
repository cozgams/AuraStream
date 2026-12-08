package com.aurastream.app.data

import android.content.Context
import androidx.annotation.Keep
import com.aurastream.app.R
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.PersistentCacheSettings
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.ServerTimestamp
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

@Keep
@IgnoreExtraProperties
data class CloudUserVault(
    @DocumentId val id: String = "",
    val userId: String = "",
    val displayName: String = "",
    val email: String = "",
    val themePreference: String = ThemePreference.LIGHT.name,
    val accentColor: String = AccentColor.BLUE.name,
    val downloadQuality: String = DownloadQuality.AUTO.name,
    val baseLineUrl: String = AuraApiClient.DEFAULT_BASE_URL,
    val autoSkipIntroSec: Long = 0L,
    val audioSyncOffsetMs: Long = 0L,
    val muteOnStartup: Boolean = false,
    val preferHevc: Boolean = true,
    val autoLine: Boolean = true,
    val stopAfterOneEp: Boolean = false,
    val streamQualityMode: String = StreamQualityMode.AUTO.name,
    val likes: List<Long> = emptyList(),
    val favs: List<Long> = emptyList(),
    val watchLater: List<Long> = emptyList(),
    val follows: List<Long> = emptyList(),
    val searchHist: List<String> = emptyList(),
    val userGeminiApiKey: String = "",
    val userGeminiApiKeys: List<String> = emptyList(),
    val apiKeyPromptDismissed: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudWatchHistoryEntry(
    @DocumentId val id: String = "",
    val userId: String = "",
    val videoId: Long = 0L,
    val ep: Long = 1L,
    val positionSec: Long = 0L,
    val durationSec: Long = 120L,
    val title: String = "",
    val cover: String = "",
    val episodeCount: Long = 1L,
    val finished: Boolean = true,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

class AuraCloudSyncRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth? = runCatching { Firebase.auth }.getOrNull()
) {
    constructor(context: Context) : this(
        configureBoundedCache(
            FirebaseFirestore.getInstance(
                context.applicationContext.getString(R.string.firestore_database_id)
            )
        )
    )

    private fun requireSignedInUid(expectedUserId: String): String {
        val uid = auth?.currentUser?.uid
        check(!uid.isNullOrBlank()) { "User must be signed in with Google before accessing cloud sync." }
        check(uid == expectedUserId) { "Signed-in user changed; refusing cross-user write." }
        return uid
    }

    fun observeUserVault(userId: String): Flow<CloudUserVault?> {
        require(userId.isNotBlank()) { "userId must not be blank" }
        return db.collection("users")
            .document(userId)
            .snapshots()
            .map { snapshot ->
                if (snapshot.exists()) {
                    snapshot.toObject(
                        CloudUserVault::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )?.let { vault ->
                        val decodedPrimary = AuraSecurityGuard.decodeSecretTokenFromStorage(vault.userGeminiApiKey)
                        val decodedPool = (vault.userGeminiApiKeys.map { AuraSecurityGuard.decodeSecretTokenFromStorage(it) } +
                            listOfNotNull(decodedPrimary.takeIf { it.isNotBlank() }))
                            .map { it.trim() }
                            .filter { it.isNotBlank() }
                            .distinct()
                            .take(20)
                        vault.copy(
                            baseLineUrl = AuraSecurityGuard.decodeNodeAliasFromStorage(vault.baseLineUrl),
                            userGeminiApiKey = decodedPool.firstOrNull().orEmpty(),
                            userGeminiApiKeys = decodedPool
                        )
                    }
                } else {
                    null
                }
            }
    }

    fun observeWatchHistory(userId: String): Flow<List<WatchProgress>> {
        require(userId.isNotBlank()) { "userId must not be blank" }
        return db.collection("users")
            .document(userId)
            .collection("watchHistory")
            .orderBy("updatedAt", Query.Direction.DESCENDING)
            .limit(40)
            .snapshots()
            .map { querySnapshot ->
                val entries = querySnapshot.toObjects(
                    CloudWatchHistoryEntry::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                )
                entries
                    .sortedByDescending { it.updatedAt ?: it.createdAt ?: Timestamp(0, 0) }
                    .mapNotNull { entry ->
                        val vid = entry.videoId.toInt()
                        if (vid <= 0) return@mapNotNull null
                        val updatedMs = (entry.updatedAt ?: entry.createdAt)?.toDate()?.time
                            ?: System.currentTimeMillis()
                        WatchProgress(
                            id = vid,
                            ep = entry.ep.toInt().coerceAtLeast(1),
                            t = entry.positionSec.toInt().coerceAtLeast(0),
                            dur = entry.durationSec.toInt().coerceAtLeast(1),
                            at = updatedMs,
                            title = entry.title.ifBlank { "Series #$vid" },
                            cover = entry.cover,
                            episodeCount = entry.episodeCount.toInt().coerceAtLeast(1),
                            isFinished = entry.finished
                        )
                    }
            }
    }

    suspend fun saveUserVault(
        userId: String,
        displayName: String,
        email: String?,
        state: PersistedVaultState
    ): Result<Unit> {
        val path = "users/$userId"
        return try {
            requireSignedInUid(userId)
            val docRef = db.collection("users").document(userId)
            val existing = docRef.get().await()
            val safeName = displayName.trim().take(100)
            val safeEmail = email?.trim()?.take(200)?.ifBlank { null }
            val safeTheme = runCatching { ThemePreference.valueOf(state.themePreference).name }
                .getOrDefault(ThemePreference.LIGHT.name)
            val safeAccent = runCatching { AccentColor.valueOf(state.accentColor).name }
                .getOrDefault(AccentColor.BLUE.name)
            val safeQuality = runCatching { DownloadQuality.valueOf(state.downloadQuality).name }
                .getOrDefault(DownloadQuality.AUTO.name)
            val safeStreamQuality = runCatching { StreamQualityMode.valueOf(state.streamQualityMode).name }
                .getOrDefault(StreamQualityMode.AUTO.name)
            val safeBaseLine = AuraSecurityGuard.encodeNodeAliasForStorage(state.customBaseLineUrl)
                .take(300)
            val rawPool = (state.userGeminiApiKeys + listOfNotNull(state.userGeminiApiKey.takeIf { it.isNotBlank() }))
                .map { AuraSecurityGuard.decodeSecretTokenFromStorage(it).trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .take(20)
            val encodedKeyPool = rawPool
                .mapNotNull { raw ->
                    val encoded = AuraSecurityGuard.encodeSecretTokenForStorage(raw)
                    if (encoded.isNotBlank() &&
                        encoded.length <= 512 &&
                        AuraSecurityGuard.decodeSecretTokenFromStorage(encoded) == raw
                    ) {
                        encoded
                    } else {
                        null
                    }
                }
            val encodedPrimaryKey = encodedKeyPool.firstOrNull { it.length <= 256 }.orEmpty()

            val mutableFields = mutableMapOf<String, Any?>(
                "displayName" to safeName,
                "email" to safeEmail,
                "themePreference" to safeTheme,
                "accentColor" to safeAccent,
                "downloadQuality" to safeQuality,
                "baseLineUrl" to safeBaseLine,
                "autoSkipIntroSec" to state.autoSkipIntroSec.coerceIn(0, 90),
                "audioSyncOffsetMs" to state.audioSyncOffsetMs.coerceIn(-500, 500),
                "muteOnStartup" to state.muteOnStartup,
                "preferHevc" to state.preferHevc,
                "autoLine" to state.autoLine,
                "stopAfterOneEp" to state.stopAfterOneEp,
                "streamQualityMode" to safeStreamQuality,
                "likes" to state.likes.asSequence().filter { it > 0 }.take(500).map { it.toLong() }.toList(),
                "favs" to state.favs.asSequence().filter { it > 0 }.take(500).map { it.toLong() }.toList(),
                "watchLater" to state.watchLater.asSequence().filter { it > 0 }.take(500).map { it.toLong() }.toList(),
                "follows" to state.follows.asSequence().filter { it > 0 }.take(500).map { it.toLong() }.toList(),
                "searchHist" to state.searchHist.asSequence().map { it.trim().take(80) }.filter { it.isNotEmpty() }.take(20).toList(),
                "userGeminiApiKey" to encodedPrimaryKey,
                "userGeminiApiKeys" to encodedKeyPool,
                "apiKeyPromptDismissed" to state.apiKeyPromptDismissed,
                "updatedAt" to FieldValue.serverTimestamp()
            )

            @Suppress("UNCHECKED_CAST")
            val filtered = mutableFields.filterValues { it != null } as Map<String, Any>

            val createPayload = filtered + mapOf(
                "userId" to userId,
                "createdAt" to FieldValue.serverTimestamp()
            )
            if (existing.exists()) {
                try {
                    docRef.update(filtered).await()
                } catch (e: CancellationException) {
                    throw e
                } catch (updateErr: Exception) {
                    if (isFirestoreNotFound(updateErr)) {
                        docRef.set(createPayload).await()
                    } else {
                        throw updateErr
                    }
                }
            } else {
                docRef.set(createPayload).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun upsertWatchHistory(userId: String, entry: WatchProgress): Result<Unit> {
        val docId = entry.id.toString()
        val path = "users/$userId/watchHistory/$docId"
        return try {
            requireSignedInUid(userId)
            require(entry.id >= 1) { "Invalid videoId for watchHistory" }
            val docRef = db.collection("users")
                .document(userId)
                .collection("watchHistory")
                .document(docId)
            val existing = docRef.get().await()
            val updateFields = mapOf<String, Any>(
                "ep" to entry.ep.coerceIn(1, 5000),
                "positionSec" to entry.t.coerceIn(0, 86400),
                "durationSec" to entry.dur.coerceIn(1, 86400),
                "title" to entry.title.trim().take(200).ifBlank { "Series #${entry.id}" },
                "cover" to entry.cover.trim().take(500),
                "episodeCount" to entry.episodeCount.coerceIn(1, 5000),
                "finished" to entry.isFinished,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            val createPayload = updateFields + mapOf(
                "userId" to userId,
                "videoId" to entry.id,
                "createdAt" to FieldValue.serverTimestamp()
            )
            if (existing.exists()) {
                try {
                    docRef.update(updateFields).await()
                } catch (e: CancellationException) {
                    throw e
                } catch (updateErr: Exception) {
                    if (isFirestoreNotFound(updateErr)) {
                        docRef.set(createPayload).await()
                    } else {
                        throw updateErr
                    }
                }
            } else {
                docRef.set(createPayload).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun clearWatchHistory(userId: String): Result<Unit> {
        val path = "users/$userId/watchHistory"
        return try {
            requireSignedInUid(userId)
            val docs = db.collection("users")
                .document(userId)
                .collection("watchHistory")
                .get()
                .await()
            if (!docs.isEmpty) {
                // Firestore WriteBatch supports max 500 ops; chunk at 400 for safety
                for (chunk in docs.documents.chunked(400)) {
                    val batch = db.batch()
                    chunk.forEach { batch.delete(it.reference) }
                    batch.commit().await()
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteWatchHistoryItem(userId: String, videoId: Int): Result<Unit> {
        val docId = videoId.toString()
        val path = "users/$userId/watchHistory/$docId"
        return try {
            requireSignedInUid(userId)
            require(videoId >= 1) { "Invalid videoId for deleteWatchHistoryItem" }
            db.collection("users")
                .document(userId)
                .collection("watchHistory")
                .document(docId)
                .delete()
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    suspend fun syncWatchHistoryBatch(userId: String, entries: List<WatchProgress>): Result<Unit> {
        if (entries.isEmpty()) return Result.success(Unit)
        val path = "users/$userId/watchHistory"
        return try {
            requireSignedInUid(userId)
            val validEntries = entries.filter { it.id >= 1 }.distinctBy { it.id }.take(40)
            if (validEntries.isEmpty()) return Result.success(Unit)
            val collectionRef = db.collection("users")
                .document(userId)
                .collection("watchHistory")
            val existingIds = collectionRef.get().await().documents.mapTo(HashSet()) { it.id }
            for (chunk in validEntries.chunked(400)) {
                val batch = db.batch()
                for (entry in chunk) {
                    val docId = entry.id.toString()
                    val docRef = collectionRef.document(docId)
                    val updateFields = mapOf<String, Any>(
                        "ep" to entry.ep.coerceIn(1, 5000),
                        "positionSec" to entry.t.coerceIn(0, 86400),
                        "durationSec" to entry.dur.coerceIn(1, 86400),
                        "title" to entry.title.trim().take(200).ifBlank { "Series #${entry.id}" },
                        "cover" to entry.cover.trim().take(500),
                        "episodeCount" to entry.episodeCount.coerceIn(1, 5000),
                        "finished" to entry.isFinished,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                    if (existingIds.contains(docId)) {
                        batch.update(docRef, updateFields)
                    } else {
                        val createPayload = updateFields + mapOf(
                            "userId" to userId,
                            "videoId" to entry.id,
                            "createdAt" to FieldValue.serverTimestamp()
                        )
                        batch.set(docRef, createPayload)
                    }
                }
                try {
                    batch.commit().await()
                } catch (batchErr: Exception) {
                    if (batchErr is CancellationException) throw batchErr
                    if (isFirestoreNotFound(batchErr)) {
                        for (entry in chunk) {
                            upsertWatchHistory(userId, entry).getOrThrow()
                        }
                    } else {
                        throw batchErr
                    }
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    companion object {
        const val FIRESTORE_DISK_CACHE_BYTES: Long = 20L * 1024L * 1024L // 20 MB bounded offline cache

        internal fun isFirestoreNotFound(t: Throwable): Boolean {
            var cur: Throwable? = t
            while (cur != null) {
                if (cur is com.google.firebase.firestore.FirebaseFirestoreException &&
                    cur.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.NOT_FOUND
                ) {
                    return true
                }
                cur = cur.cause
            }
            val msg = t.message.orEmpty()
            return msg.contains("NOT_FOUND", ignoreCase = true) ||
                msg.contains("No document to update", ignoreCase = true)
        }

        fun createOrNull(context: Context): AuraCloudSyncRepository? = runCatching {
            val appCtx = context.applicationContext ?: context
            if (com.google.firebase.FirebaseApp.getApps(appCtx).isEmpty()) return null
            val auth = runCatching { Firebase.auth }.getOrNull() ?: return null
            val db = configureBoundedCache(
                FirebaseFirestore.getInstance(appCtx.getString(R.string.firestore_database_id))
            )
            AuraCloudSyncRepository(db = db, auth = auth)
        }.getOrNull()

        fun configureBoundedCache(db: FirebaseFirestore): FirebaseFirestore {
            runCatching {
                val settings = FirebaseFirestoreSettings.Builder()
                    .setLocalCacheSettings(
                        PersistentCacheSettings.newBuilder()
                            .setSizeBytes(FIRESTORE_DISK_CACHE_BYTES)
                            .build()
                    )
                    .build()
                db.firestoreSettings = settings
            }
            return db
        }
    }
}
