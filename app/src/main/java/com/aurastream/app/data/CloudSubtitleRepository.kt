package com.aurastream.app.data

import android.content.Context
import android.util.Log
import com.aurastream.app.R
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Automatic crowd-cached cloud subtitle store backed by Firebase Firestore.
 *
 * Documents live at `/shared_subtitles/{videoId}_{epNum}_en` inside the app's named
 * Firestore database (`R.string.firestore_database_id`). When an episode's captions are
 * missing locally, AuraStream checks Firestore (~100ms, zero AI calls), saves any hit into
 * durable local storage (`filesDir/aura_subtitles`) for instant offline reuse, and uploads
 * newly generated complete tracks so neither the user nor other signed-in devices need to
 * regenerate the same episode again.
 *
 * Planned future high-scale CDN backend: Cloudflare R2 (`docs/cloud-subtitle-storage.md`).
 *
 * This App Created by AAA. All rights reserved.
 */
enum class CloudUploadStatus {
    UPLOADED,
    ALREADY_IN_CLOUD,
    FAILED
}

object CloudSubtitleRepository {
    private const val TAG = "CloudSubtitleRepo"
    internal const val COLLECTION_SHARED_SUBTITLES = "shared_subtitles"
    internal const val TARGET_LANGUAGE = "en"
    internal const val MAX_VTT_BYTES = 65_536
    private const val MAX_CUE_COUNT = 2_000
    private const val CLOUD_FETCH_TIMEOUT_MS = 1_800L
    private const val CLOUD_UPLOAD_TIMEOUT_MS = 8_000L
    private const val MISS_CACHE_TTL_MS = 5 * 60_000L
    private const val MAX_MISS_CACHE_ENTRIES = 256
    private const val MAX_CONFIRMED_CLOUD_ENTRIES = 1_000
    private const val CLOUD_INDEX_PREFS = "aura_cloud_cc_index"
    private const val KEY_CONFIRMED_DOC_IDS = "confirmed_cloud_cc_ids"

    private val recentCloudMisses = ConcurrentHashMap<String, Long>()
    private val confirmedInCloudDocIds: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val persistedIndexLock = Any()
    @Volatile
    private var persistedIndexLoaded = false
    private val cloudFetchScope = CoroutineScope(
        SupervisorJob() +
            Dispatchers.IO +
            kotlinx.coroutines.CoroutineExceptionHandler { _, t ->
                Log.w(TAG, "Background cloud subtitle fetch failed: ${t.message}")
            }
    )
    private val inFlightFetches = ConcurrentHashMap<String, Deferred<EpisodeSubtitleTrack?>>()

    // Test hooks for deterministic JVM verification without hitting live Firebase endpoints.
    internal var testFetchOverride: (suspend (Int, Int) -> EpisodeSubtitleTrack?)? = null
    internal var testUploadOverride: (suspend (Int, Int, String, List<SubtitleCue>) -> Boolean)? = null
    internal var testDetailedUploadOverride: (suspend (Int, Int, String, List<SubtitleCue>) -> CloudUploadStatus)? = null

    private fun hasActiveTestOverrides(): Boolean =
        testFetchOverride != null || testUploadOverride != null || testDetailedUploadOverride != null

    fun resetForTesting(context: Context? = null) {
        testFetchOverride = null
        testUploadOverride = null
        testDetailedUploadOverride = null
        recentCloudMisses.clear()
        confirmedInCloudDocIds.clear()
        persistedIndexLoaded = false
        inFlightFetches.values.forEach { it.cancel() }
        inFlightFetches.clear()
        if (context != null) {
            runCatching {
                context.applicationContext
                    .getSharedPreferences(CLOUD_INDEX_PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .commit()
            }
        }
    }

    /**
     * Loads the persisted set of already-confirmed Firebase subtitle document IDs into memory
     * once per process so app restarts skip redundant Firestore reads in O(1).
     */
    fun warmUpIndex(context: Context) {
        ensurePersistedIndexLoaded(context)
    }

    private fun ensurePersistedIndexLoaded(context: Context) {
        if (persistedIndexLoaded || hasActiveTestOverrides()) return
        synchronized(persistedIndexLock) {
            if (persistedIndexLoaded || hasActiveTestOverrides()) return
            runCatching {
                val prefs = context.applicationContext.getSharedPreferences(CLOUD_INDEX_PREFS, Context.MODE_PRIVATE)
                val saved = prefs.getStringSet(KEY_CONFIRMED_DOC_IDS, null).orEmpty()
                if (saved.isNotEmpty()) {
                    confirmedInCloudDocIds.addAll(saved.take(MAX_CONFIRMED_CLOUD_ENTRIES))
                }
            }
            persistedIndexLoaded = true
        }
    }

    fun isConfirmedInCloud(videoId: Int, epNum: Int): Boolean =
        confirmedInCloudDocIds.contains(subtitleDocId(videoId, epNum))

    fun isConfirmedInCloud(context: Context, videoId: Int, epNum: Int): Boolean {
        ensurePersistedIndexLoaded(context)
        return confirmedInCloudDocIds.contains(subtitleDocId(videoId, epNum))
    }

    private fun markConfirmedInCloud(docId: String, context: Context? = null) {
        if (context != null) {
            ensurePersistedIndexLoaded(context)
        }
        val wasAlreadyPresent = confirmedInCloudDocIds.contains(docId)
        if (confirmedInCloudDocIds.size >= MAX_CONFIRMED_CLOUD_ENTRIES && !wasAlreadyPresent) {
            val iter = confirmedInCloudDocIds.iterator()
            var removed = 0
            while (iter.hasNext() && confirmedInCloudDocIds.size >= MAX_CONFIRMED_CLOUD_ENTRIES && removed < 100) {
                iter.next()
                iter.remove()
                removed++
            }
        }
        confirmedInCloudDocIds.add(docId)
        recentCloudMisses.remove(docId)
        if (!wasAlreadyPresent && context != null && !hasActiveTestOverrides()) {
            runCatching {
                val snapshot = HashSet(confirmedInCloudDocIds)
                context.applicationContext
                    .getSharedPreferences(CLOUD_INDEX_PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putStringSet(KEY_CONFIRMED_DOC_IDS, snapshot)
                    .apply()
            }
        }
    }

    fun subtitleDocId(videoId: Int, epNum: Int, language: String = TARGET_LANGUAGE): String =
        "${videoId}_${epNum}_$language"

    internal fun isValidUploadVttPayload(vtt: String): Boolean {
        if (!vtt.startsWith("WEBVTT")) return false
        val utf8Bytes = vtt.toByteArray(Charsets.UTF_8).size
        return utf8Bytes in 12..MAX_VTT_BYTES
    }

    fun clearRecentMisses() {
        recentCloudMisses.clear()
    }

    internal fun isRecentMissForTest(videoId: Int, epNum: Int): Boolean =
        isRecentMiss(subtitleDocId(videoId, epNum))

    private fun isRecentMiss(docId: String): Boolean {
        val recordedAt = recentCloudMisses[docId] ?: return false
        if (System.currentTimeMillis() - recordedAt <= MISS_CACHE_TTL_MS) {
            return true
        }
        recentCloudMisses.remove(docId, recordedAt)
        return false
    }

    private fun recordMiss(docId: String) {
        if (recentCloudMisses.size >= MAX_MISS_CACHE_ENTRIES && !recentCloudMisses.containsKey(docId)) {
            val now = System.currentTimeMillis()
            val iter = recentCloudMisses.entries.iterator()
            var removed = 0
            while (iter.hasNext() && (recentCloudMisses.size >= MAX_MISS_CACHE_ENTRIES || removed < 16)) {
                val entry = iter.next()
                if (now - entry.value > MISS_CACHE_TTL_MS || recentCloudMisses.size >= MAX_MISS_CACHE_ENTRIES) {
                    iter.remove()
                    removed++
                }
            }
        }
        recentCloudMisses[docId] = System.currentTimeMillis()
    }

    private fun resolveDb(context: Context): FirebaseFirestore? {
        return runCatching {
            val dbId = context.applicationContext.getString(R.string.firestore_database_id)
            FirebaseFirestore.getInstance(dbId)
        }.getOrNull()
    }

    private fun currentSignedInUid(): String? {
        return runCatching {
            FirebaseAuth.getInstance().currentUser?.uid?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    private fun handleFirestoreError(
        error: Throwable,
        operationType: OperationType,
        path: String
    ) {
        val uid = currentSignedInUid().orEmpty()
        val payload = runCatching {
            JSONObject().apply {
                put("error", GeminiApiKeyPool.redactSecrets(error.message ?: error.javaClass.simpleName))
                put("operationType", operationType.name.lowercase(Locale.ROOT))
                put("path", path)
                put("userId", uid)
            }.toString()
        }.getOrElse { "{\"error\":\"firestore_error\",\"path\":\"$path\"}" }
        Log.w(TAG, payload)
    }

    /**
     * Automatically looks up `/shared_subtitles/{videoId}_{epNum}_en` for signed-in users.
     * Coalesces concurrent lookups for the same episode so prefetch and active playback share
     * one fast Firestore read (~100ms) instead of issuing duplicate requests.
     * Returns null quietly if unsigned-in, offline, timed out, or not yet generated in cloud.
     */
    suspend fun fetchSharedSubtitle(
        context: Context,
        videoId: Int,
        epNum: Int
    ): EpisodeSubtitleTrack? = withContext(Dispatchers.IO) {
        if (videoId < 1 || epNum !in 1..5000) return@withContext null
        val docId = subtitleDocId(videoId, epNum)
        if (isRecentMiss(docId)) return@withContext null

        val appCtx = context.applicationContext
        var retryAttempt = 0
        while (retryAttempt++ < 8) {
            val existingInFlight = inFlightFetches[docId]
            if (existingInFlight != null && !existingInFlight.isCancelled) {
                try {
                    existingInFlight.start()
                    return@withContext existingInFlight.await()
                } catch (ce: CancellationException) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    inFlightFetches.remove(docId, existingInFlight)
                    continue
                }
            } else if (existingInFlight != null) {
                inFlightFetches.remove(docId, existingInFlight)
            }

            // Run the shared Firestore read on cloudFetchScope so cancelling a background prefetch
            // caller cannot abort or poison a concurrent active-player caller awaiting the same episode.
            lateinit var candidate: Deferred<EpisodeSubtitleTrack?>
            candidate = cloudFetchScope.async(start = CoroutineStart.LAZY) {
                try {
                    executeSharedSubtitleFetch(appCtx, videoId, epNum, docId)
                } finally {
                    inFlightFetches.remove(docId, candidate)
                }
            }
            val racedExisting = inFlightFetches.putIfAbsent(docId, candidate)
            if (racedExisting == null) {
                candidate.start()
                return@withContext candidate.await()
            }
            candidate.cancel()
            if (racedExisting.isCancelled) {
                inFlightFetches.remove(docId, racedExisting)
                continue
            }
            try {
                racedExisting.start()
                return@withContext racedExisting.await()
            } catch (ce: CancellationException) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                inFlightFetches.remove(docId, racedExisting)
            }
        }
        null
    }

    private suspend fun executeSharedSubtitleFetch(
        context: Context,
        videoId: Int,
        epNum: Int,
        docId: String
    ): EpisodeSubtitleTrack? {
        testFetchOverride?.let { override ->
            val result = override(videoId, epNum)
            if (result != null && result.cues.isNotEmpty()) {
                markConfirmedInCloud(docId)
                return result
            } else {
                recordMiss(docId)
                return null
            }
        }
        val uid = currentSignedInUid()
        if (uid.isNullOrBlank()) return null
        val db = resolveDb(context) ?: return null
        val path = "$COLLECTION_SHARED_SUBTITLES/$docId"

        return try {
            val snap = withTimeoutOrNull(CLOUD_FETCH_TIMEOUT_MS) {
                db.collection(COLLECTION_SHARED_SUBTITLES).document(docId).get().await()
            } ?: return null
            if (!snap.exists()) {
                if (!snap.metadata.isFromCache) {
                    recordMiss(docId)
                }
                return null
            }

            val data = snap.getData(DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) ?: run {
                recordMiss(docId)
                return null
            }
            val engineVersion = (data["engineVersion"] as? Number)?.toInt() ?: 0
            if (engineVersion < VoiceSubtitleEngine.CURRENT_CC_CACHE_SCHEMA_VERSION) {
                recordMiss(docId)
                return null
            }
            val rawVtt = (data["vtt"] as? String).orEmpty()
            if (rawVtt.length < 12 || !rawVtt.startsWith("WEBVTT")) {
                recordMiss(docId)
                return null
            }
            val (parsedLang, parsedCues) = VoiceSubtitleEngine.parseWebVtt(rawVtt)
            if (parsedCues.isEmpty()) {
                recordMiss(docId)
                return null
            }

            val detectedLang = (data["detectedLanguage"] as? String)
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: parsedLang

            markConfirmedInCloud(docId, context)
            EpisodeSubtitleTrack(
                videoId = videoId,
                epNum = epNum,
                detectedLanguage = detectedLang,
                cues = parsedCues,
                isGenerating = false,
                isPartial = false,
                completedChunks = 1,
                totalChunks = 1,
                sourceLabel = "Cloud CC",
                isFromOfflineBundle = false
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            null
        }
    }

    /**
     * Automatically uploads a complete, validated WebVTT track to `/shared_subtitles/{videoId}_{epNum}_en`.
     * Skips redundant writes if cloud already stores an equal-or-better version (saving free-tier write quota).
     */
    suspend fun uploadSharedSubtitle(
        context: Context,
        videoId: Int,
        epNum: Int,
        detectedLanguage: String,
        cues: List<SubtitleCue>
    ): Boolean = uploadSharedSubtitleDetailed(
        context = context,
        videoId = videoId,
        epNum = epNum,
        detectedLanguage = detectedLanguage,
        cues = cues
    ) != CloudUploadStatus.FAILED

    /**
     * Uploads a complete WebVTT track and reports whether it was newly written ([CloudUploadStatus.UPLOADED]),
     * skipped because Firebase already holds an equal-or-better track ([CloudUploadStatus.ALREADY_IN_CLOUD]),
     * or failed ([CloudUploadStatus.FAILED]).
     */
    suspend fun uploadSharedSubtitleDetailed(
        context: Context,
        videoId: Int,
        epNum: Int,
        detectedLanguage: String,
        cues: List<SubtitleCue>
    ): CloudUploadStatus = withContext(Dispatchers.IO) {
        if (videoId < 1 || epNum !in 1..5000 || cues.isEmpty()) return@withContext CloudUploadStatus.FAILED
        if (cues.size > MAX_CUE_COUNT) return@withContext CloudUploadStatus.FAILED
        val docId = subtitleDocId(videoId, epNum)
        val vtt = VoiceSubtitleEngine.formatWebVtt(detectedLanguage, cues)
        if (!isValidUploadVttPayload(vtt)) return@withContext CloudUploadStatus.FAILED

        testDetailedUploadOverride?.let { override ->
            val status = override(videoId, epNum, detectedLanguage, cues)
            if (status != CloudUploadStatus.FAILED) markConfirmedInCloud(docId)
            return@withContext status
        }
        testUploadOverride?.let { override ->
            val ok = override(videoId, epNum, detectedLanguage, cues)
            if (ok) markConfirmedInCloud(docId)
            return@withContext if (ok) CloudUploadStatus.UPLOADED else CloudUploadStatus.FAILED
        }
        val uid = currentSignedInUid() ?: return@withContext CloudUploadStatus.FAILED
        val db = resolveDb(context) ?: return@withContext CloudUploadStatus.FAILED

        val path = "$COLLECTION_SHARED_SUBTITLES/$docId"
        val docRef = db.collection(COLLECTION_SHARED_SUBTITLES).document(docId)
        val currentEngineVersion = VoiceSubtitleEngine.CURRENT_CC_CACHE_SCHEMA_VERSION
        val safeLang = detectedLanguage.trim().take(40)

        try {
            val result = withTimeoutOrNull(CLOUD_UPLOAD_TIMEOUT_MS) {
                val existingSnap = try {
                    docRef.get().await()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    handleFirestoreError(e, OperationType.GET, path)
                    return@withTimeoutOrNull CloudUploadStatus.FAILED
                }
                if (existingSnap.exists()) {
                    val existingData = existingSnap.getData(DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    val existingVer = (existingData?.get("engineVersion") as? Number)?.toInt() ?: 0
                    val existingCues = (existingData?.get("cueCount") as? Number)?.toInt() ?: 0
                    val shouldUpgrade = currentEngineVersion > existingVer ||
                        (currentEngineVersion == existingVer && cues.size > existingCues)
                    if (!shouldUpgrade) {
                        return@withTimeoutOrNull CloudUploadStatus.ALREADY_IN_CLOUD
                    }
                    val existingCreatedAt = existingData?.get("createdAt") as? Timestamp
                        ?: return@withTimeoutOrNull CloudUploadStatus.FAILED
                    val updatePayload = mapOf(
                        "videoId" to videoId,
                        "epNum" to epNum,
                        "language" to TARGET_LANGUAGE,
                        "detectedLanguage" to safeLang,
                        "engineVersion" to currentEngineVersion,
                        "cueCount" to cues.size,
                        "vtt" to vtt,
                        "uploadedByUid" to uid,
                        "createdAt" to existingCreatedAt,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                    docRef.set(updatePayload).await()
                    CloudUploadStatus.UPLOADED
                } else {
                    val createPayload = mapOf(
                        "videoId" to videoId,
                        "epNum" to epNum,
                        "language" to TARGET_LANGUAGE,
                        "detectedLanguage" to safeLang,
                        "engineVersion" to currentEngineVersion,
                        "cueCount" to cues.size,
                        "vtt" to vtt,
                        "uploadedByUid" to uid,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                    docRef.set(createPayload).await()
                    CloudUploadStatus.UPLOADED
                }
            } ?: CloudUploadStatus.FAILED
            if (result != CloudUploadStatus.FAILED) {
                markConfirmedInCloud(docId, context)
            }
            result
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            CloudUploadStatus.FAILED
        }
    }
}
