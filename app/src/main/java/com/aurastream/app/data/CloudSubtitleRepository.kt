package com.aurastream.app.data

import android.content.Context
import android.util.Log
import androidx.annotation.Keep
import androidx.core.content.edit
import com.aurastream.app.R
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.IgnoreExtraProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

@Keep
@IgnoreExtraProperties
data class SharedSubtitleRecord(
    val videoId: Long = 0L,
    val epNum: Long = 0L,
    val detectedLanguage: String = "",
    val vtt: String = "",
    val cueCount: Long = 0L,
    val createdBy: String = "",
    val createdAt: Timestamp? = null,
    val updatedAt: Timestamp? = null
)

/**
 * Shared Cloud CC cache stored in Firestore at `/shared_subtitles/{videoId}_{epNum}`.
 * Strictly enabled ONLY for the Personal Edition (`com.aurastream.app`). Public Edition
 * never reads from or writes to `/shared_subtitles` and uses manual subtitle import / local CC only.
 *
 * Includes a persistent backup ledger so already-uploaded episodes incur zero redundant writes
 * across app restarts, plus an automatic throttled background backup sweep that uploads any
 * locally cached captions generated offline or before signing in.
 *
 * This App Created by AAA. All rights reserved.
 */
object CloudSubtitleRepository {
    private const val TAG = "CloudSubtitleRepo"
    internal const val COLLECTION_SHARED_SUBTITLES = "shared_subtitles"
    internal const val MAX_VTT_BYTES = 120_000
    internal const val MAX_CUE_COUNT = 2_000
    private const val DOWNLOAD_TIMEOUT_MS = 4_000L
    private const val UPLOAD_TIMEOUT_MS = 10_000L
    private const val BACKUP_PREFS_NAME = "aura_cloud_cc_backup"
    private const val MAX_LEDGER_ENTRIES = 2_500
    private const val AUTO_BACKUP_MAX_PER_SWEEP = 40
    private const val AUTO_BACKUP_SPACING_MS = 600L
    private const val AUTO_BACKUP_INITIAL_DELAY_MS = 3_500L
    internal const val REMOTE_OWNED_PREFIX = "remote_owned:"
    internal const val REMOTE_OWNED_TTL_MS = 7L * 24L * 60L * 60L * 1_000L
    private val DOC_ID_REGEX = Regex("^[1-9][0-9]{0,11}_[1-9][0-9]{0,4}$")

    private val uploadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val uploadedHashByKey = ConcurrentHashMap<String, String>()
    private val activeBackupSweepJob = AtomicReference<Job?>(null)
    @Volatile
    private var ledgerLoadedFromDisk = false
    private val ledgerLock = Any()

    internal fun sharedSubtitleDocId(videoId: Int, epNum: Int): String? {
        if (videoId <= 0 || epNum <= 0) return null
        val id = "${videoId}_$epNum"
        return id.takeIf { DOC_ID_REGEX.matches(it) }
    }

    internal fun isCloudCcEnabledForCurrentEdition(
        isPublicEdition: Boolean = GeminiApiKeyPool.currentIsPublicEdition()
    ): Boolean = !isPublicEdition

    /**
     * Firestore Security Rules `string.size()` measures UTF-8 byte length rather than UTF-16 chars.
     */
    internal fun isUtf8ByteSizeWithinLimit(text: String, maxBytes: Int = MAX_VTT_BYTES): Boolean {
        if (text.isEmpty() || text.length > maxBytes) return false
        return text.toByteArray(Charsets.UTF_8).size <= maxBytes
    }

    internal fun sanitizeSharedLanguage(raw: String): String =
        raw.replace('\r', ' ')
            .replace('\n', ' ')
            .trim()
            .take(64)
            .ifBlank { "English" }

    internal fun formatRemoteOwnedValue(nowMs: Long = System.currentTimeMillis()): String =
        "$REMOTE_OWNED_PREFIX$nowMs"

    internal fun shouldSkipBackupForLedgerValue(
        ledgerValue: String?,
        payloadHash: String,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (ledgerValue.isNullOrBlank()) return false
        if (ledgerValue == payloadHash) return true
        if (ledgerValue.startsWith(REMOTE_OWNED_PREFIX)) {
            val recordedMs = ledgerValue.removePrefix(REMOTE_OWNED_PREFIX).toLongOrNull() ?: 0L
            if (recordedMs > 0L && nowMs - recordedMs in 0L until REMOTE_OWNED_TTL_MS) {
                return true
            }
        }
        return false
    }

    private fun getFirestoreOrNull(context: Context): FirebaseFirestore? = runCatching {
        val dbId = context.applicationContext.getString(R.string.firestore_database_id)
        FirebaseFirestore.getInstance(dbId)
    }.getOrNull()

    private fun getSignedInUidOrNull(): String? = runCatching {
        FirebaseAuth.getInstance().currentUser?.uid?.takeIf { it.isNotBlank() }
    }.getOrNull()

    private fun ensureLedgerLoaded(context: Context) {
        if (ledgerLoadedFromDisk) return
        synchronized(ledgerLock) {
            if (ledgerLoadedFromDisk) return
            runCatching {
                val prefs = context.applicationContext
                    .getSharedPreferences(BACKUP_PREFS_NAME, Context.MODE_PRIVATE)
                prefs.all.forEach { (k, v) ->
                    val str = v as? String
                    if (!str.isNullOrBlank() && DOC_ID_REGEX.matches(k)) {
                        uploadedHashByKey[k] = str
                    }
                }
            }
            ledgerLoadedFromDisk = true
        }
    }

    private fun recordLedgerEntry(context: Context, docId: String, value: String) {
        ensureLedgerLoaded(context)
        uploadedHashByKey[docId] = value
        runCatching {
            val prefs = context.applicationContext
                .getSharedPreferences(BACKUP_PREFS_NAME, Context.MODE_PRIVATE)
            if (uploadedHashByKey.size > MAX_LEDGER_ENTRIES) {
                val excess = uploadedHashByKey.size - (MAX_LEDGER_ENTRIES - 200)
                val keysToDrop = uploadedHashByKey.keys.take(excess)
                keysToDrop.forEach { uploadedHashByKey.remove(it) }
                prefs.edit {
                    keysToDrop.forEach { remove(it) }
                    putString(docId, value)
                }
            } else {
                prefs.edit {
                    putString(docId, value)
                }
            }
        }
    }

    /**
     * Cancels any active background Cloud CC auto-backup sweep (e.g., on sign-out or ViewModel teardown).
     */
    fun cancelPendingBackups() {
        activeBackupSweepJob.getAndSet(null)?.cancel()
    }

    /**
     * Attempts to download a shared English WebVTT subtitle track for Personal Edition only.
     * Returns null immediately on Public Edition, when signed out, when offline, or when missing.
     */
    suspend fun tryDownloadIfPersonal(
        context: Context,
        videoId: Int,
        epNum: Int,
        offlineEpisodeDir: File? = null
    ): EpisodeSubtitleTrack? = withContext(Dispatchers.IO) {
        if (!isCloudCcEnabledForCurrentEdition()) return@withContext null
        val docId = sharedSubtitleDocId(videoId, epNum) ?: return@withContext null
        if (getSignedInUidOrNull() == null) return@withContext null
        val db = getFirestoreOrNull(context) ?: return@withContext null

        try {
            val snap = withTimeoutOrNull(DOWNLOAD_TIMEOUT_MS) {
                db.collection(COLLECTION_SHARED_SUBTITLES)
                    .document(docId)
                    .get()
                    .await()
            } ?: return@withContext null
            if (!snap.exists()) return@withContext null

            val record = snap.toObject(
                SharedSubtitleRecord::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            ) ?: return@withContext null
            if ((record.videoId > 0L && record.videoId != videoId.toLong()) ||
                (record.epNum > 0L && record.epNum != epNum.toLong())
            ) {
                return@withContext null
            }
            if (!record.vtt.startsWith("WEBVTT") || !isUtf8ByteSizeWithinLimit(record.vtt)) {
                return@withContext null
            }
            val (rawLang, cues) = VoiceSubtitleEngine.parseWebVtt(record.vtt)
            if (cues.isEmpty()) return@withContext null

            val lang = sanitizeSharedLanguage(record.detectedLanguage.ifBlank { rawLang })
            val onlineFile = VoiceSubtitleEngine.onlineSubtitleFile(context, videoId, epNum)
            VoiceSubtitleEngine.saveSubtitlesToFile(onlineFile, lang, cues)
            val savedOffline = if (offlineEpisodeDir != null) {
                VoiceSubtitleEngine.saveSubtitlesToFile(
                    VoiceSubtitleEngine.offlineSubtitleFile(offlineEpisodeDir),
                    lang,
                    cues
                )
            } else {
                false
            }
            val track = EpisodeSubtitleTrack(
                videoId = videoId,
                epNum = epNum,
                detectedLanguage = lang,
                cues = cues,
                isGenerating = false,
                isPartial = false,
                sourceLabel = "Cloud CC",
                isFromOfflineBundle = savedOffline
            )
            // Persist downloaded hash so the auto-backup sweep never circularly re-uploads it.
            val canonicalHash = CloudUserSyncRepository.sha256Hex(
                VoiceSubtitleEngine.formatWebVtt(lang, cues)
            )
            recordLedgerEntry(context, docId, canonicalHash)
            track
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.d(TAG, "Cloud CC lookup skipped for $docId: ${e.message}")
            null
        }
    }

    /**
     * Fire-and-forget best-effort upload of completed English CC to `/shared_subtitles`
     * strictly on Personal Edition when signed in with Google.
     */
    fun tryUploadIfPersonalAsync(
        context: Context,
        videoId: Int,
        epNum: Int,
        detectedLanguage: String,
        cues: List<SubtitleCue>
    ) {
        if (!isCloudCcEnabledForCurrentEdition()) return
        if (cues.isEmpty() || cues.size > MAX_CUE_COUNT) return
        val docId = sharedSubtitleDocId(videoId, epNum) ?: return
        val appCtx = context.applicationContext
        uploadScope.launch {
            uploadSharedSubtitle(appCtx, docId, videoId, epNum, detectedLanguage, cues)
        }
    }

    /**
     * Checks the persistent backup ledger for an existing local CC track and quietly uploads it
     * if it was generated offline or before signing in (0 writes when already backed up).
     */
    fun tryBackupExistingLocalIfPersonalAsync(
        context: Context,
        videoId: Int,
        epNum: Int,
        detectedLanguage: String,
        cues: List<SubtitleCue>
    ) {
        if (!isCloudCcEnabledForCurrentEdition()) return
        if (cues.isEmpty() || cues.size > MAX_CUE_COUNT) return
        val docId = sharedSubtitleDocId(videoId, epNum) ?: return
        if (getSignedInUidOrNull() == null) return
        val appCtx = context.applicationContext
        uploadScope.launch {
            ensureLedgerLoaded(appCtx)
            val safeLang = sanitizeSharedLanguage(detectedLanguage)
            val vtt = VoiceSubtitleEngine.formatWebVtt(safeLang, cues)
            if (!vtt.startsWith("WEBVTT") || !isUtf8ByteSizeWithinLimit(vtt)) return@launch
            val payloadHash = CloudUserSyncRepository.sha256Hex(vtt)
            if (shouldSkipBackupForLedgerValue(uploadedHashByKey[docId], payloadHash)) return@launch
            uploadSharedSubtitle(appCtx, docId, videoId, epNum, safeLang, cues)
        }
    }

    /**
     * Automatically backs up locally cached durable WebVTT tracks that have not yet been synced
     * to `/shared_subtitles` (strictly Personal Edition only, signed in, gently throttled).
     */
    fun scheduleAutoBackupAllLocalIfPersonal(
        context: Context,
        initialDelayMs: Long = AUTO_BACKUP_INITIAL_DELAY_MS
    ) {
        if (!isCloudCcEnabledForCurrentEdition()) return
        if (getSignedInUidOrNull() == null) return
        val appCtx = context.applicationContext
        val previous = activeBackupSweepJob.get()
        if (previous != null && previous.isActive) return

        val job = uploadScope.launch {
            try {
                if (initialDelayMs > 0L) delay(initialDelayMs)
                if (!isCloudCcEnabledForCurrentEdition()) return@launch
                if (getSignedInUidOrNull() == null) return@launch
                ensureLedgerLoaded(appCtx)

                val localRefs = VoiceSubtitleEngine.listDurableLocalSubtitles(appCtx)
                var uploadedCount = 0
                for (ref in localRefs) {
                    currentCoroutineContext().ensureActive()
                    if (uploadedCount >= AUTO_BACKUP_MAX_PER_SWEEP) break
                    if (!isCloudCcEnabledForCurrentEdition() || getSignedInUidOrNull() == null) break
                    val docId = sharedSubtitleDocId(ref.videoId, ref.epNum) ?: continue
                    val parsed = runCatching {
                        VoiceSubtitleEngine.parseLocalCachedWebVtt(ref.file.readText(Charsets.UTF_8))
                    }.getOrNull() ?: continue
                    val (rawLang, cues) = parsed
                    if (cues.isEmpty() || cues.size > MAX_CUE_COUNT) continue
                    val safeLang = sanitizeSharedLanguage(rawLang)
                    val vtt = VoiceSubtitleEngine.formatWebVtt(safeLang, cues)
                    if (!vtt.startsWith("WEBVTT") || !isUtf8ByteSizeWithinLimit(vtt)) continue
                    val payloadHash = CloudUserSyncRepository.sha256Hex(vtt)
                    if (shouldSkipBackupForLedgerValue(uploadedHashByKey[docId], payloadHash)) continue

                    val uploaded = uploadSharedSubtitle(
                        context = appCtx,
                        docId = docId,
                        videoId = ref.videoId,
                        epNum = ref.epNum,
                        detectedLanguage = safeLang,
                        cues = cues
                    )
                    if (uploaded) {
                        uploadedCount++
                        delay(AUTO_BACKUP_SPACING_MS)
                    }
                }
                if (uploadedCount > 0) {
                    Log.d(TAG, "Auto-backed up $uploadedCount local CC track(s) to Cloud CC")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.d(TAG, "Cloud CC auto-backup sweep skipped: ${e.message}")
            } finally {
                activeBackupSweepJob.compareAndSet(coroutineContext[Job], null)
            }
        }
        if (!activeBackupSweepJob.compareAndSet(previous, job)) {
            job.cancel()
        }
    }

    private suspend fun uploadSharedSubtitle(
        context: Context,
        docId: String,
        videoId: Int,
        epNum: Int,
        detectedLanguage: String,
        cues: List<SubtitleCue>
    ): Boolean {
        if (!isCloudCcEnabledForCurrentEdition()) return false
        val uid = getSignedInUidOrNull() ?: return false
        val db = getFirestoreOrNull(context) ?: return false
        ensureLedgerLoaded(context)

        val safeLang = sanitizeSharedLanguage(detectedLanguage)
        val vtt = VoiceSubtitleEngine.formatWebVtt(safeLang, cues)
        if (!vtt.startsWith("WEBVTT") || !isUtf8ByteSizeWithinLimit(vtt)) {
            Log.d(TAG, "Cloud CC upload skipped for $docId: payload exceeds $MAX_VTT_BYTES UTF-8 bytes")
            return false
        }
        val payloadHash = CloudUserSyncRepository.sha256Hex(vtt)
        if (shouldSkipBackupForLedgerValue(uploadedHashByKey[docId], payloadHash)) return false

        val docRef = db.collection(COLLECTION_SHARED_SUBTITLES).document(docId)
        val updateMap = mapOf(
            "detectedLanguage" to safeLang,
            "vtt" to vtt,
            "cueCount" to cues.size.toLong(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        val createMap = mapOf(
            "videoId" to videoId.toLong(),
            "epNum" to epNum.toLong(),
            "detectedLanguage" to safeLang,
            "vtt" to vtt,
            "cueCount" to cues.size.toLong(),
            "createdBy" to uid,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )

        return try {
            val outcome = withTimeoutOrNull(UPLOAD_TIMEOUT_MS) {
                // Update first (0 reads, 1 write); create only if missing.
                try {
                    docRef.update(updateMap).await()
                    UPLOAD_OUTCOME_OK
                } catch (ffe: FirebaseFirestoreException) {
                    when (ffe.code) {
                        FirebaseFirestoreException.Code.NOT_FOUND -> {
                            docRef.set(createMap).await()
                            UPLOAD_OUTCOME_OK
                        }
                        FirebaseFirestoreException.Code.PERMISSION_DENIED -> {
                            // Another signed-in owner already published this episode; keep local copy intact.
                            UPLOAD_OUTCOME_REMOTE_OWNED
                        }
                        else -> throw ffe
                    }
                }
            }
            when (outcome) {
                UPLOAD_OUTCOME_OK -> {
                    recordLedgerEntry(context, docId, payloadHash)
                    true
                }
                UPLOAD_OUTCOME_REMOTE_OWNED -> {
                    recordLedgerEntry(context, docId, formatRemoteOwnedValue())
                    false
                }
                else -> false
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.d(TAG, "Cloud CC upload skipped for $docId: ${e.message}")
            false
        }
    }

    private const val UPLOAD_OUTCOME_OK = 1
    private const val UPLOAD_OUTCOME_REMOTE_OWNED = 2

    internal fun clearSessionDedupForTesting() {
        uploadedHashByKey.clear()
        ledgerLoadedFromDisk = false
        cancelPendingBackups()
    }
}
