package com.aurastream.app.data

import android.content.Context
import android.util.Log
import androidx.annotation.Keep
import androidx.core.content.edit
import com.aurastream.app.BuildConfig
import com.aurastream.app.R
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.IgnoreExtraProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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
 * Shared Cloud CC cache backed primarily by Cloudflare R2 CDN (`pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/cc`)
 * with create-only contributions via `aurastream-cc-store.aaateam2.workers.dev/v1/cc/{docId}` and
 * legacy Firestore `/shared_subtitles/{videoId}_{epNum}` read fallback.
 * Strictly enabled ONLY for the Personal Edition (`com.aurastream.app`). Public Edition
 * never reads from or writes to Cloudflare R2 Cloud CC or `/shared_subtitles` and uses
 * manual subtitle import / local CC only.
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
    internal const val R2_CC_PUBLIC_BASE_URL = "https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/cc"
    internal const val R2_CC_SERIES_BASE_URL = "$R2_CC_PUBLIC_BASE_URL/series"
    internal const val R2_CC_MANIFEST_URL = "$R2_CC_PUBLIC_BASE_URL/manifest.json"
    internal const val R2_CC_INDEX_URL = "$R2_CC_PUBLIC_BASE_URL/index.json"
    internal const val R2_CC_PACK_ZIP_URL = "$R2_CC_PUBLIC_BASE_URL/packs/aurastream-cc-pack-all.zip"
    internal const val R2_CC_UPLOAD_BASE_URL = "https://aurastream-cc-store.aaateam2.workers.dev/v1/cc"
    internal const val MAX_VTT_BYTES = 120_000
    internal const val MAX_CUE_COUNT = 2_000
    private const val DOWNLOAD_TIMEOUT_MS = 4_000L
    private const val UPLOAD_TIMEOUT_MS = 10_000L
    private const val PACK_DOWNLOAD_TIMEOUT_MS = 90_000L
    private const val BACKUP_PREFS_NAME = "aura_cloud_cc_backup"
    private const val MANIFEST_PREFS_NAME = "aura_r2_cc_manifest"
    private const val MANIFEST_FILE_NAME = "aura_r2_cc_manifest.json"
    private const val KEY_MANIFEST_FETCHED_AT = "manifest_fetched_at_ms"
    private const val KEY_PACK_SYNCED_UPDATED_AT = "r2_pack_synced_updated_at"
    private const val KEY_PACK_SYNCED_EPISODES = "r2_pack_synced_episodes"
    private const val KEY_PACK_SYNCED_SERIES = "r2_pack_synced_series"
    private const val KEY_PACK_SYNCED_BYTES = "r2_pack_synced_bytes"
    private const val KEY_PACK_SYNCED_AT_MS = "r2_pack_synced_at_ms"
    private const val MANIFEST_TTL_MS = 5L * 60L * 1_000L
    private const val MANIFEST_FAIL_RETRY_MS = 120_000L
    private const val MAX_SERIES_BUNDLE_BYTES = 2 * 1024 * 1024
    private const val MAX_MANIFEST_BYTES = 5 * 1024 * 1024
    private const val MAX_LEDGER_ENTRIES = 20_000
    private const val AUTO_BACKUP_MAX_PER_SWEEP = 40
    private const val AUTO_BACKUP_SPACING_MS = 600L
    private const val AUTO_BACKUP_INITIAL_DELAY_MS = 3_500L
    internal const val REMOTE_OWNED_PREFIX = "remote_owned:"
    internal const val REMOTE_OWNED_TTL_MS = 7L * 24L * 60L * 60L * 1_000L
    private val DOC_ID_REGEX = Regex("^[1-9][0-9]{0,11}_[1-9][0-9]{0,4}$")

    @Volatile
    internal var testR2DownloaderOverride: (suspend (docId: String) -> String?)? = null

    @Volatile
    internal var testR2UploaderOverride: (suspend (docId: String, vtt: String) -> Boolean)? = null

    @Volatile
    internal var testR2ManifestDownloaderOverride: (suspend () -> String?)? = null

    @Volatile
    internal var testR2SeriesDownloaderOverride: (suspend (videoId: Int) -> String?)? = null

    @Volatile
    internal var testR2PackDownloaderOverride: (suspend (destTmpFile: File) -> String?)? = null

    internal data class R2PackSyncStatus(
        val syncedEpisodes: Int = 0,
        val totalR2Episodes: Int = 0,
        val totalR2Series: Int = 0,
        val packBytes: Long = 0L,
        val lastSyncedAtMs: Long = 0L,
        val updatedAtTag: String = "",
        val upToDate: Boolean = false,
        val errorMessage: String? = null
    )

    @Volatile
    private var offlinePaused: Boolean = false

    fun setOfflinePaused(paused: Boolean) {
        offlinePaused = paused
        if (paused) cancelPendingBackups()
    }

    fun isOfflinePaused(): Boolean = offlinePaused

    private fun isCloudCcNetworkAllowed(): Boolean =
        isCloudCcEnabledForCurrentEdition() && !offlinePaused

    private val r2HttpClient: OkHttpClient
        get() = AuraApiClient.getDerivedHttpClient("r2_cc") {
            dispatcher(okhttp3.Dispatcher().apply {
                maxRequests = 16
                maxRequestsPerHost = 6
            })
            pingInterval(0L, TimeUnit.SECONDS)
            connectTimeout(6L, TimeUnit.SECONDS)
            readTimeout(6L, TimeUnit.SECONDS)
            writeTimeout(6L, TimeUnit.SECONDS)
            callTimeout(8L, TimeUnit.SECONDS)
        }

    private fun isUnitTestMockTransportActive(): Boolean =
        VoiceSubtitleEngine.testFirebaseStreamOverride != null ||
            VoiceSubtitleEngine.testAudioChunksOverride != null ||
            GeminiApiKeyPool.testHttpExecutorOverride != null ||
            CloudflareAiClient.testEndpointOverride != null

    private fun isRunningUnderUnitTest(): Boolean =
        android.os.Build.FINGERPRINT.equals("robolectric", ignoreCase = true) ||
            isUnitTestMockTransportActive()

    private val uploadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val uploadedHashByKey = ConcurrentHashMap<String, String>()
    private val activeBackupSweepJob = AtomicReference<Job?>(null)
    private val seriesCatalogRef = AtomicReference<Map<Int, Set<Int>>>(emptyMap())
    private val manifestLoaded = AtomicBoolean(false)
    @Volatile
    private var manifestFetchedAtMs: Long = 0L
    @Volatile
    private var manifestLastAttemptMs: Long = 0L
    private val inFlightManifestJob = AtomicReference<CompletableDeferred<Boolean>?>(null)
    private val fetchedSeriesInSession = ConcurrentHashMap.newKeySet<Int>()
    private val inFlightSeriesJobs = ConcurrentHashMap<Int, CompletableDeferred<Int>>()
    private val inFlightPackSyncJob = AtomicReference<CompletableDeferred<R2PackSyncStatus>?>(null)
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
        val user = FirebaseAuth.getInstance().currentUser ?: return@runCatching null
        if (user.isAnonymous) return@runCatching null
        user.uid.takeIf { it.isNotBlank() && !CloudUserSyncRepository.isDisallowedGuestUid(it) }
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
        recordLedgerEntriesBatch(context, mapOf(docId to value))
    }

    private fun recordLedgerEntriesBatch(context: Context, entries: Map<String, String>) {
        if (entries.isEmpty()) return
        ensureLedgerLoaded(context)
        uploadedHashByKey.putAll(entries)
        runCatching {
            val prefs = context.applicationContext
                .getSharedPreferences(BACKUP_PREFS_NAME, Context.MODE_PRIVATE)
            if (uploadedHashByKey.size > MAX_LEDGER_ENTRIES) {
                val excess = uploadedHashByKey.size - (MAX_LEDGER_ENTRIES - 500)
                val keysToDrop = uploadedHashByKey.keys.take(excess)
                keysToDrop.forEach { uploadedHashByKey.remove(it) }
                prefs.edit {
                    keysToDrop.forEach { remove(it) }
                    entries.forEach { (k, v) -> putString(k, v) }
                }
            } else {
                prefs.edit {
                    entries.forEach { (k, v) -> putString(k, v) }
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

    fun isEpisodeListedInManifest(videoId: Int, epNum: Int): Boolean? {
        if (!isCloudCcEnabledForCurrentEdition() || !manifestLoaded.get()) return null
        return seriesCatalogRef.get()[videoId]?.contains(epNum) == true
    }

    fun hasSeriesInManifest(videoId: Int): Boolean =
        isCloudCcEnabledForCurrentEdition() && manifestLoaded.get() && !seriesCatalogRef.get()[videoId].isNullOrEmpty()

    fun knownManifestEpisodesForSeries(videoId: Int): Set<Int> {
        if (!isCloudCcEnabledForCurrentEdition() || !manifestLoaded.get()) return emptySet()
        return seriesCatalogRef.get()[videoId].orEmpty()
    }

    internal fun shouldUpgradeLocalToCuratedR2(
        context: Context,
        videoId: Int,
        epNum: Int,
        offlineEpisodeDir: File? = null
    ): Boolean {
        if (!isCloudCcEnabledForCurrentEdition() || videoId <= 0 || epNum <= 0) return false
        if (isEpisodeListedInManifest(videoId, epNum) != true) return false
        val note = VoiceSubtitleEngine.readLocalSubtitleSourceNote(context, videoId, epNum, offlineEpisodeDir)
        return note != VoiceSubtitleEngine.SOURCE_NOTE_MANUAL &&
            note != VoiceSubtitleEngine.SOURCE_NOTE_CLOUD_CURATED
    }

    internal fun readSavedR2PackSyncStatus(context: Context): R2PackSyncStatus {
        val appCtx = context.applicationContext
        val packFile = VoiceSubtitleEngine.curatedR2PackFile(appCtx)
        val hasPack = packFile.isFile && packFile.length() > 22L
        val prefs = appCtx.getSharedPreferences(MANIFEST_PREFS_NAME, Context.MODE_PRIVATE)
        val syncedEps = if (hasPack) prefs.getInt(KEY_PACK_SYNCED_EPISODES, 0) else 0
        val syncedSeries = if (hasPack) prefs.getInt(KEY_PACK_SYNCED_SERIES, 0) else 0
        val updatedAtTag = if (hasPack) prefs.getString(KEY_PACK_SYNCED_UPDATED_AT, "").orEmpty() else ""
        val syncedAtMs = if (hasPack) prefs.getLong(KEY_PACK_SYNCED_AT_MS, 0L) else 0L
        val bytes = if (hasPack) packFile.length() else 0L
        val knownSeries = seriesCatalogRef.get().size
        val knownEps = seriesCatalogRef.get().values.sumOf { it.size }
        return R2PackSyncStatus(
            syncedEpisodes = syncedEps,
            totalR2Episodes = maxOf(knownEps, syncedEps),
            totalR2Series = maxOf(knownSeries, syncedSeries),
            packBytes = bytes,
            lastSyncedAtMs = syncedAtMs,
            updatedAtTag = updatedAtTag,
            upToDate = hasPack && updatedAtTag.isNotEmpty()
        )
    }

    /**
     * Downloads or incrementally updates the full curated R2 CC pack (`aurastream-cc-pack-all.zip`)
     * into `filesDir/r2_curated_pack/aurastream-cc-pack-all.zip` on Personal Edition only.
     * Single ZIP storage keeps ~14,000+ captions offline in <25 MB with zero cache-prune collisions.
     */
    internal suspend fun syncFullR2CcPackIfPersonal(
        context: Context,
        forceSync: Boolean = false,
        onProgress: (percent: Int, bytesRead: Long, totalBytes: Long) -> Unit = { _, _, _ -> }
    ): R2PackSyncStatus = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        if (!isCloudCcNetworkAllowed()) {
            return@withContext readSavedR2PackSyncStatus(appCtx)
        }
        val candidate = CompletableDeferred<R2PackSyncStatus>()
        var existing: CompletableDeferred<R2PackSyncStatus>? = null
        while (true) {
            val current = inFlightPackSyncJob.get()
            if (current != null) {
                existing = current
                break
            }
            if (inFlightPackSyncJob.compareAndSet(null, candidate)) break
        }
        if (existing != null) {
            return@withContext try {
                existing.await()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                readSavedR2PackSyncStatus(appCtx)
            }
        }

        var result = readSavedR2PackSyncStatus(appCtx)
        var cancelled = false
        val tmpZip = File(appCtx.cacheDir, "r2_curated_pack_dl_${System.nanoTime()}.tmp")
        try {
            val prefs = appCtx.getSharedPreferences(MANIFEST_PREFS_NAME, Context.MODE_PRIVATE)
            val savedUpdatedAt = prefs.getString(KEY_PACK_SYNCED_UPDATED_AT, "").orEmpty()
            val packFile = VoiceSubtitleEngine.curatedR2PackFile(appCtx)
            val hasPackNow = packFile.isFile && packFile.length() > 22L

            val packOverride = testR2PackDownloaderOverride
            if (packOverride != null) {
                val updatedTag = packOverride(tmpZip).orEmpty().ifBlank { "test-pack" }
                val installedCount = VoiceSubtitleEngine.installCuratedR2PackZipFile(appCtx, tmpZip)
                if (installedCount > 0) {
                    val syncedAt = System.currentTimeMillis()
                    val finalLen = VoiceSubtitleEngine.curatedR2PackFile(appCtx).length()
                    prefs.edit {
                        putString(KEY_PACK_SYNCED_UPDATED_AT, updatedTag)
                        putInt(KEY_PACK_SYNCED_EPISODES, installedCount)
                        putInt(KEY_PACK_SYNCED_SERIES, maxOf(seriesCatalogRef.get().size, 1))
                        putLong(KEY_PACK_SYNCED_BYTES, finalLen)
                        putLong(KEY_PACK_SYNCED_AT_MS, syncedAt)
                    }
                    result = R2PackSyncStatus(
                        syncedEpisodes = installedCount,
                        totalR2Episodes = installedCount,
                        totalR2Series = maxOf(seriesCatalogRef.get().size, 1),
                        packBytes = finalLen,
                        lastSyncedAtMs = syncedAt,
                        updatedAtTag = updatedTag,
                        upToDate = true
                    )
                }
                return@withContext result
            }

            if (isRunningUnderUnitTest()) return@withContext result

            val callerJob = currentCoroutineContext()[Job]
            val indexReq = Request.Builder()
                .url(R2_CC_INDEX_URL)
                .header("Accept", "application/json")
                .header("User-Agent", "AuraStream-Android/${BuildConfig.VERSION_NAME}")
                .build()
            val indexCall = r2HttpClient.newCall(indexReq)
            val indexCancelHandle = callerJob?.invokeOnCompletion { cause ->
                if (cause != null) indexCall.cancel()
            }
            val indexObj = try {
                runCatching {
                    indexCall.execute().use { resp ->
                        if (!resp.isSuccessful) null
                        else resp.body?.readUtf8Bounded(MAX_MANIFEST_BYTES.toLong())
                            ?.takeIf { it.isNotBlank() && it.length <= MAX_MANIFEST_BYTES }
                            ?.let(::JSONObject)
                    }
                }.getOrNull()
            } finally {
                indexCancelHandle?.dispose()
            } ?: return@withContext result.copy(errorMessage = "Could not check R2 CC index")

            val remoteUpdatedAt = indexObj.optString("updatedAt", "").trim()
            val remoteTotalEps = indexObj.optInt("totalEpisodes", 0).coerceAtLeast(0)
            val remotePackBytes = indexObj.optLong("packBytes", 0L).coerceAtLeast(0L)
            val remotePackUrl = indexObj.optString("packUrl", R2_CC_PACK_ZIP_URL)
                .takeIf { it.startsWith("$R2_CC_PUBLIC_BASE_URL/") } ?: R2_CC_PACK_ZIP_URL

            if (!forceSync && hasPackNow && remoteUpdatedAt.isNotEmpty() && remoteUpdatedAt == savedUpdatedAt) {
                result = result.copy(
                    totalR2Episodes = maxOf(remoteTotalEps, result.syncedEpisodes),
                    upToDate = true
                )
                return@withContext result
            }

            onProgress(5, 0L, remotePackBytes)
            val packClient = r2HttpClient.newBuilder()
                .readTimeout(PACK_DOWNLOAD_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .callTimeout(PACK_DOWNLOAD_TIMEOUT_MS * 2L, TimeUnit.MILLISECONDS)
                .build()
            val packReq = Request.Builder()
                .url(remotePackUrl)
                .header("User-Agent", "AuraStream-Android/${BuildConfig.VERSION_NAME}")
                .build()
            val packCall = packClient.newCall(packReq)
            val packCancelHandle = callerJob?.invokeOnCompletion { cause ->
                if (cause != null) packCall.cancel()
            }
            val downloadedOk = try {
                packCall.execute().use { resp ->
                    if (!resp.isSuccessful) return@use false
                val body = resp.body ?: return@use false
                val total = body.contentLength().takeIf { it > 0L } ?: remotePackBytes
                var readTotal = 0L
                var lastReportedPct = 5
                val buf = ByteArray(16 * 1024)
                tmpZip.outputStream().use { out ->
                    body.byteStream().use { input ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            readTotal += n.toLong()
                            if (readTotal > 95L * 1024L * 1024L) {
                                throw java.io.IOException("R2 pack exceeds max size")
                            }
                            if (total > 0L) {
                                val pct = ((readTotal * 90L) / total).toInt().coerceIn(5, 95)
                                if (pct >= lastReportedPct + 4) {
                                    lastReportedPct = pct
                                    onProgress(pct, readTotal, total)
                                }
                            }
                        }
                    }
                    out.flush()
                }
                readTotal > 22L
                }
            } finally {
                packCancelHandle?.dispose()
            }
            if (!downloadedOk) {
                return@withContext result.copy(errorMessage = "Could not download R2 CC pack")
            }

            onProgress(97, tmpZip.length(), tmpZip.length())
            val installedCount = VoiceSubtitleEngine.installCuratedR2PackZipFile(appCtx, tmpZip)
            if (installedCount <= 0) {
                return@withContext result.copy(errorMessage = "Downloaded R2 CC pack was invalid")
            }

            ensureManifestLoaded(appCtx, forceRefresh = false)
            val seriesCnt = maxOf(seriesCatalogRef.get().size, indexObj.optJSONArray("ids")?.length() ?: 0, 1)
            val syncedAt = System.currentTimeMillis()
            val finalLen = VoiceSubtitleEngine.curatedR2PackFile(appCtx).length()
            prefs.edit {
                putString(KEY_PACK_SYNCED_UPDATED_AT, remoteUpdatedAt.ifBlank { syncedAt.toString() })
                putInt(KEY_PACK_SYNCED_EPISODES, maxOf(remoteTotalEps, installedCount))
                putInt(KEY_PACK_SYNCED_SERIES, seriesCnt)
                putLong(KEY_PACK_SYNCED_BYTES, finalLen)
                putLong(KEY_PACK_SYNCED_AT_MS, syncedAt)
            }
            onProgress(100, finalLen, finalLen)
            result = R2PackSyncStatus(
                syncedEpisodes = installedCount,
                totalR2Episodes = maxOf(remoteTotalEps, installedCount),
                totalR2Series = seriesCnt,
                packBytes = finalLen,
                lastSyncedAtMs = syncedAt,
                updatedAtTag = remoteUpdatedAt,
                upToDate = true
            )
            result
        } catch (ce: CancellationException) {
            cancelled = true
            throw ce
        } catch (e: Throwable) {
            result = result.copy(errorMessage = e.message ?: "R2 sync failed")
            result
        } finally {
            if (tmpZip.exists()) runCatching { tmpZip.delete() }
            inFlightPackSyncJob.compareAndSet(candidate, null)
            if (cancelled) {
                candidate.cancel(CancellationException("R2 CC pack sync cancelled"))
            } else {
                candidate.complete(result)
            }
        }
    }

    fun ensureManifestLoadedAsync(context: Context) {
        if (!isCloudCcNetworkAllowed()) return
        if (testR2ManifestDownloaderOverride == null && isRunningUnderUnitTest()) return
        val nowMs = System.currentTimeMillis()
        if (manifestLoaded.get() && nowMs - manifestFetchedAtMs < MANIFEST_TTL_MS) return
        val appCtx = context.applicationContext
        uploadScope.launch {
            runCatching { ensureManifestLoaded(appCtx) }
        }
    }

    suspend fun ensureManifestLoaded(
        context: Context,
        forceRefresh: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        if (!isCloudCcNetworkAllowed()) return@withContext false
        val appCtx = context.applicationContext
        val nowMs = System.currentTimeMillis()
        if (!forceRefresh && testR2ManifestDownloaderOverride == null &&
            manifestLoaded.get() && nowMs - manifestFetchedAtMs in 0L until MANIFEST_TTL_MS
        ) {
            return@withContext true
        }
        val candidate = CompletableDeferred<Boolean>()
        var existing: CompletableDeferred<Boolean>? = null
        while (true) {
            val current = inFlightManifestJob.get()
            if (current != null) {
                existing = current
                break
            }
            if (inFlightManifestJob.compareAndSet(null, candidate)) break
        }
        if (existing != null) {
            return@withContext try {
                existing.await()
            } catch (ce: CancellationException) {
                currentCoroutineContext().ensureActive()
                manifestLoaded.get()
            } catch (_: Throwable) {
                manifestLoaded.get()
            }
        }
        var result = false
        var cancelled = false
        try {
            val prefs = appCtx.getSharedPreferences(MANIFEST_PREFS_NAME, Context.MODE_PRIVATE)
            val manifestFile = File(appCtx.filesDir, MANIFEST_FILE_NAME)
            val diskFetchedAt = prefs.getLong(KEY_MANIFEST_FETCHED_AT, 0L)
            if (!forceRefresh && testR2ManifestDownloaderOverride == null &&
                manifestFile.exists() && manifestFile.isFile &&
                diskFetchedAt > 0L && nowMs - diskFetchedAt in 0L until MANIFEST_TTL_MS
            ) {
                val diskJson = runCatching { manifestFile.readText(Charsets.UTF_8) }.getOrNull()
                if (!diskJson.isNullOrBlank() && applyManifestJson(diskJson)) {
                    manifestFetchedAtMs = diskFetchedAt
                    manifestLoaded.set(true)
                    result = true
                    return@withContext true
                }
            }

            if (!forceRefresh && testR2ManifestDownloaderOverride == null &&
                manifestLastAttemptMs > 0L && nowMs - manifestLastAttemptMs in 0L until MANIFEST_FAIL_RETRY_MS
            ) {
                result = manifestLoaded.get()
                return@withContext result
            }

            val rawJson = try {
                fetchManifestJson()
            } catch (ce: CancellationException) {
                cancelled = true
                throw ce
            } catch (_: Throwable) {
                currentCoroutineContext().ensureActive()
                null
            }
            manifestLastAttemptMs = System.currentTimeMillis()
            if (!rawJson.isNullOrBlank() && applyManifestJson(rawJson)) {
                val fetchedNow = System.currentTimeMillis()
                manifestFetchedAtMs = fetchedNow
                manifestLoaded.set(true)
                runCatching {
                    manifestFile.writeText(rawJson, Charsets.UTF_8)
                    prefs.edit { putLong(KEY_MANIFEST_FETCHED_AT, fetchedNow) }
                }
                result = true
            } else if (!manifestLoaded.get() && manifestFile.exists() && manifestFile.isFile) {
                val staleJson = runCatching { manifestFile.readText(Charsets.UTF_8) }.getOrNull()
                if (!staleJson.isNullOrBlank() && applyManifestJson(staleJson)) {
                    manifestFetchedAtMs = diskFetchedAt
                    manifestLoaded.set(true)
                    result = true
                } else {
                    result = false
                }
            } else {
                result = manifestLoaded.get()
            }
            result
        } catch (ce: CancellationException) {
            cancelled = true
            throw ce
        } finally {
            inFlightManifestJob.compareAndSet(candidate, null)
            if (cancelled) {
                candidate.cancel(CancellationException("Cloud subtitle manifest load cancelled"))
            } else {
                candidate.complete(result)
            }
        }
    }

    private fun applyManifestJson(rawJson: String): Boolean {
        return runCatching {
            if (rawJson.length > MAX_MANIFEST_BYTES) return false
            val root = JSONObject(rawJson)
            val seriesObj = root.optJSONObject("series") ?: return false
            val parsed = HashMap<Int, Set<Int>>(seriesObj.length())
            val keys = seriesObj.keys()
            while (keys.hasNext()) {
                val vidKey = keys.next()
                val vid = vidKey.toIntOrNull()?.takeIf { it > 0 } ?: continue
                val arr = seriesObj.optJSONArray(vidKey) ?: continue
                val eps = LinkedHashSet<Int>(arr.length())
                for (i in 0 until arr.length()) {
                    val ep = arr.optInt(i, 0)
                    if (ep in 1..5000) eps.add(ep)
                }
                if (eps.isNotEmpty()) {
                    parsed[vid] = eps
                }
            }
            if (parsed.isEmpty()) return false
            val previous = seriesCatalogRef.get()
            parsed.forEach { (vid, newEps) ->
                val oldEps = previous[vid]
                if (oldEps != null && newEps.any { it !in oldEps }) {
                    fetchedSeriesInSession.remove(vid)
                }
            }
            seriesCatalogRef.set(parsed)
            true
        }.getOrDefault(false)
    }

    private suspend fun fetchManifestJson(): String? {
        testR2ManifestDownloaderOverride?.let { override ->
            return override()
        }
        if (isRunningUnderUnitTest()) return null
        return fetchR2TextUrl(R2_CC_MANIFEST_URL, MAX_MANIFEST_BYTES)
    }

    private data class R2FetchResult(val body: String?, val isDefinitiveMiss: Boolean)

    private suspend fun fetchSeriesBundleJson(videoId: Int): R2FetchResult {
        testR2SeriesDownloaderOverride?.let { override ->
            val res = override(videoId)
            return R2FetchResult(res, isDefinitiveMiss = res == null)
        }
        if (isRunningUnderUnitTest()) return R2FetchResult(null, isDefinitiveMiss = false)
        return fetchR2TextUrlResult("$R2_CC_SERIES_BASE_URL/$videoId.json", MAX_SERIES_BUNDLE_BYTES)
    }

    private suspend fun fetchR2TextUrl(url: String, maxChars: Int): String? =
        fetchR2TextUrlResult(url, maxChars).body

    private suspend fun fetchR2TextUrlResult(url: String, maxChars: Int): R2FetchResult {
        if (!isCloudCcNetworkAllowed()) return R2FetchResult(null, isDefinitiveMiss = false)
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "AuraStream-Android/${BuildConfig.VERSION_NAME}")
            .get()
            .build()
        val call = r2HttpClient.newCall(req)
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        return try {
            call.execute().use { resp ->
                if (resp.code == 404) return@use R2FetchResult(null, isDefinitiveMiss = true)
                if (!resp.isSuccessful) return@use R2FetchResult(null, isDefinitiveMiss = false)
                val body = resp.body?.readUtf8Bounded(maxChars.toLong().coerceAtLeast(1L)).orEmpty()
                if (body.isBlank() || body.length > maxChars) {
                    R2FetchResult(null, isDefinitiveMiss = false)
                } else {
                    R2FetchResult(body, isDefinitiveMiss = false)
                }
            }
        } catch (ce: CancellationException) {
            call.cancel()
            throw ce
        } finally {
            cancelHandle?.dispose()
        }
    }

    /**
     * Fetches `cc/series/{videoId}.json` once per session for Personal Edition, hydrating every
     * available episode of that drama into durable local cache in a single CDN request while
     * never overwriting manually imported user subtitles.
     */
    suspend fun prefetchSeriesIfPersonal(
        context: Context,
        videoId: Int,
        offlineEpisodeDirResolver: ((Int, Int) -> File?)? = null
    ): Int = withContext(Dispatchers.IO) {
        if (!isCloudCcNetworkAllowed() || videoId <= 0) return@withContext 0
        if (fetchedSeriesInSession.contains(videoId)) return@withContext 0
        if (manifestLoaded.get() && seriesCatalogRef.get()[videoId].isNullOrEmpty() && testR2SeriesDownloaderOverride == null) {
            return@withContext 0
        }

        val appCtx = context.applicationContext
        val candidate = CompletableDeferred<Int>()
        val existing = inFlightSeriesJobs.putIfAbsent(videoId, candidate)
        if (existing != null) {
            return@withContext try {
                existing.await()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                0
            }
        }
        var hydratedCount = 0
        var cancelled = false
        try {
            val fetchRes = try {
                fetchSeriesBundleJson(videoId)
            } catch (ce: CancellationException) {
                cancelled = true
                throw ce
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                Log.d(TAG, "R2 series bundle fetch skipped for $videoId: ${e.message}")
                R2FetchResult(null, isDefinitiveMiss = false)
            }
            val rawJson = fetchRes.body
            var parsedBundle = false
            val batchLedgerEntries = LinkedHashMap<String, String>()
            if (!rawJson.isNullOrBlank()) {
                val root = runCatching { JSONObject(rawJson) }.getOrNull()
                val episodesObj = root?.optJSONObject("episodes")
                if (episodesObj != null) {
                    parsedBundle = true
                    val discoveredEps = LinkedHashSet<Int>(episodesObj.length())
                    val keys = episodesObj.keys()
                    while (keys.hasNext()) {
                        currentCoroutineContext().ensureActive()
                        val epKey = keys.next()
                        val epNum = epKey.toIntOrNull()?.takeIf { it in 1..5000 } ?: continue
                        val docId = sharedSubtitleDocId(videoId, epNum) ?: continue
                        val rawVtt = episodesObj.optString(epKey, "").trimStart('\uFEFF').trimStart()
                        if (!rawVtt.startsWith("WEBVTT") || !isUtf8ByteSizeWithinLimit(rawVtt)) continue
                        discoveredEps.add(epNum)

                        val offlineDir = offlineEpisodeDirResolver?.invoke(videoId, epNum)
                        if (VoiceSubtitleEngine.isManuallyImportedLocalSubtitle(appCtx, videoId, epNum, offlineDir)) {
                            continue
                        }
                        val track = persistDownloadedVtt(
                            context = appCtx,
                            docId = docId,
                            videoId = videoId,
                            epNum = epNum,
                            rawVtt = rawVtt,
                            languageHint = "",
                            offlineEpisodeDir = offlineDir,
                            pendingLedgerBatch = batchLedgerEntries
                        )
                        if (track != null) {
                            VoiceSubtitleEngine.putMemoryCache(
                                VoiceSubtitleEngine.cacheKey(videoId, epNum),
                                track
                            )
                            hydratedCount++
                        }
                    }
                    if (batchLedgerEntries.isNotEmpty()) {
                        recordLedgerEntriesBatch(appCtx, batchLedgerEntries)
                    }
                    if (discoveredEps.isNotEmpty()) {
                        while (true) {
                            val cur = seriesCatalogRef.get()
                            val prevEps = cur[videoId].orEmpty()
                            val next = HashMap(cur).apply { put(videoId, prevEps + discoveredEps) }
                            if (seriesCatalogRef.compareAndSet(cur, next)) break
                        }
                    }
                }
            }
            // Only mark fetched in session on valid bundle parse or definitive HTTP 404 (never transient errors).
            if (parsedBundle || fetchRes.isDefinitiveMiss) {
                fetchedSeriesInSession.add(videoId)
            }
            hydratedCount
        } catch (ce: CancellationException) {
            cancelled = true
            throw ce
        } finally {
            inFlightSeriesJobs.remove(videoId, candidate)
            if (cancelled) {
                candidate.cancel(CancellationException("Cloud subtitle series prefetch cancelled"))
            } else {
                candidate.complete(hydratedCount)
            }
        }
    }

    /**
     * Attempts to download a shared English WebVTT subtitle track for Personal Edition only.
     * Uses the compact R2 catalog manifest to skip known misses cleanly, fetches the per-series
     * R2 JSON bundle in one shot when available, falls back to direct R2 `.vtt` and legacy
     * Firestore `/shared_subtitles`, and returns null immediately on Public Edition or offline.
     */
    suspend fun tryDownloadIfPersonal(
        context: Context,
        videoId: Int,
        epNum: Int,
        offlineEpisodeDir: File? = null
    ): EpisodeSubtitleTrack? = withContext(Dispatchers.IO) {
        if (!isCloudCcNetworkAllowed()) return@withContext null
        val docId = sharedSubtitleDocId(videoId, epNum) ?: return@withContext null
        if (VoiceSubtitleEngine.isManuallyImportedLocalSubtitle(context, videoId, epNum, offlineEpisodeDir)) {
            return@withContext null
        }

        val nowMs = System.currentTimeMillis()
        if (manifestLoaded.get() && (nowMs - manifestFetchedAtMs) !in 0L until MANIFEST_TTL_MS) {
            ensureManifestLoadedAsync(context)
        }
        val listedInManifest = !manifestLoaded.get() || seriesCatalogRef.get()[videoId]?.contains(epNum) == true

        if (listedInManifest) {
            // Path 1A: One-shot Per-Series R2 JSON bundle (hydrates all episodes of the drama)
            if ((testR2SeriesDownloaderOverride != null ||
                    (testR2DownloaderOverride == null && (!manifestLoaded.get() || hasSeriesInManifest(videoId)))) &&
                !fetchedSeriesInSession.contains(videoId)
            ) {
                val hydrated = try {
                    prefetchSeriesIfPersonal(context, videoId) { vid, ep ->
                        if (vid == videoId && ep == epNum) offlineEpisodeDir else null
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    0
                }
                if (hydrated > 0 &&
                    !VoiceSubtitleEngine.isManuallyImportedLocalSubtitle(context, videoId, epNum, offlineEpisodeDir) &&
                    VoiceSubtitleEngine.readLocalSubtitleSourceNote(context, videoId, epNum, offlineEpisodeDir) ==
                    VoiceSubtitleEngine.SOURCE_NOTE_CLOUD_CURATED
                ) {
                    val loaded = VoiceSubtitleEngine.loadCachedSubtitles(context, videoId, epNum, offlineEpisodeDir)
                    if (loaded != null && loaded.cues.isNotEmpty() && loaded.sourceLabel != "Imported") {
                        val hasOffline = if (offlineEpisodeDir != null && !loaded.isFromOfflineBundle) {
                            VoiceSubtitleEngine.copyCachedSubtitleToOfflineDir(
                                context = context,
                                videoId = videoId,
                                epNum = epNum,
                                offlineEpisodeDir = offlineEpisodeDir,
                                overwriteNonManual = true
                            )
                        } else {
                            loaded.isFromOfflineBundle
                        }
                        return@withContext loaded.copy(sourceLabel = "Cloud CC", isFromOfflineBundle = hasOffline)
                    }
                }
            }

            // Path 1B: Direct single-episode R2 CDN .vtt
            if (testR2DownloaderOverride != null || !isRunningUnderUnitTest()) {
                val r2Vtt = try {
                    fetchFromR2(docId)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Log.d(TAG, "R2 Cloud CC lookup skipped for $docId: ${e.message}")
                    null
                }
                if (!r2Vtt.isNullOrBlank()) {
                    val track = persistDownloadedVtt(
                        context = context,
                        docId = docId,
                        videoId = videoId,
                        epNum = epNum,
                        rawVtt = r2Vtt,
                        languageHint = "",
                        offlineEpisodeDir = offlineEpisodeDir
                    )
                    if (track != null) return@withContext track
                }
            }
        }

        // Path 2: Legacy Firestore /shared_subtitles fallback (signed-in Personal users only)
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
            val track = persistDownloadedVtt(
                context = context,
                docId = docId,
                videoId = videoId,
                epNum = epNum,
                rawVtt = record.vtt,
                languageHint = record.detectedLanguage,
                offlineEpisodeDir = offlineEpisodeDir
            )
            if (track != null && (testR2UploaderOverride != null || !isUnitTestMockTransportActive())) {
                val canonicalVtt = VoiceSubtitleEngine.formatWebVtt(track.detectedLanguage, track.cues)
                uploadScope.launch {
                    runCatching { uploadToR2(docId, canonicalVtt) }
                }
            }
            track
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            Log.d(TAG, "Cloud CC lookup failed for $docId: ${e.message}")
            null
        }
    }

    private suspend fun fetchFromR2(docId: String): String? {
        testR2DownloaderOverride?.let { override ->
            return override(docId)
        }
        if (!isCloudCcNetworkAllowed()) return null
        val req = Request.Builder()
            .url("$R2_CC_PUBLIC_BASE_URL/$docId.vtt")
            .header("User-Agent", "AuraStream-Android/${BuildConfig.VERSION_NAME}")
            .get()
            .build()
        val call = r2HttpClient.newCall(req)
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        return try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.readUtf8Bounded(MAX_VTT_BYTES.toLong()).orEmpty()
                body.takeIf { it.isNotBlank() }
            }
        } catch (ce: CancellationException) {
            call.cancel()
            throw ce
        } finally {
            cancelHandle?.dispose()
        }
    }

    private suspend fun uploadToR2(docId: String, vtt: String): Boolean {
        if (!isCloudCcNetworkAllowed()) return false
        testR2UploaderOverride?.let { override ->
            return override(docId, vtt)
        }
        if (isRunningUnderUnitTest()) return false
        val req = Request.Builder()
            .url("$R2_CC_UPLOAD_BASE_URL/$docId")
            .header("X-AuraStream-Edition", "personal")
            .header("X-AuraStream-Version", BuildConfig.VERSION_NAME)
            .header("User-Agent", "AuraStream-Android/${BuildConfig.VERSION_NAME}")
            .post(vtt.toRequestBody("text/vtt; charset=utf-8".toMediaType()))
            .build()
        val call = r2HttpClient.newCall(req)
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        return try {
            call.execute().use { resp ->
                resp.isSuccessful
            }
        } catch (ce: CancellationException) {
            call.cancel()
            throw ce
        } catch (e: Exception) {
            Log.d(TAG, "R2 Cloud CC upload skipped for $docId: ${e.message}")
            false
        } finally {
            cancelHandle?.dispose()
        }
    }

    private fun persistDownloadedVtt(
        context: Context,
        docId: String,
        videoId: Int,
        epNum: Int,
        rawVtt: String,
        languageHint: String,
        offlineEpisodeDir: File?,
        pendingLedgerBatch: MutableMap<String, String>? = null
    ): EpisodeSubtitleTrack? {
        val normalizedVtt = rawVtt.trimStart('\uFEFF').trimStart()
        if (!normalizedVtt.startsWith("WEBVTT") || !isUtf8ByteSizeWithinLimit(normalizedVtt)) {
            return null
        }
        val (rawLang, cues) = VoiceSubtitleEngine.parseWebVtt(normalizedVtt)
        if (cues.isEmpty()) return null

        val lang = sanitizeSharedLanguage(languageHint.ifBlank { rawLang })
        val isVerifiedV2 = normalizedVtt.lineSequence().take(10).any { it.trim() == "NOTE VerifiedV2: 1" }
        val onlineFile = VoiceSubtitleEngine.onlineSubtitleFile(context, videoId, epNum)
        VoiceSubtitleEngine.saveSubtitlesToFile(
            file = onlineFile,
            detectedLanguage = lang,
            cues = cues,
            sourceNote = VoiceSubtitleEngine.SOURCE_NOTE_CLOUD_CURATED,
            verifiedV2 = isVerifiedV2
        )
        val savedOffline = if (offlineEpisodeDir != null) {
            VoiceSubtitleEngine.saveSubtitlesToFile(
                file = VoiceSubtitleEngine.offlineSubtitleFile(offlineEpisodeDir),
                detectedLanguage = lang,
                cues = cues,
                sourceNote = VoiceSubtitleEngine.SOURCE_NOTE_CLOUD_CURATED,
                verifiedV2 = isVerifiedV2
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
        if (pendingLedgerBatch != null) {
            pendingLedgerBatch[docId] = canonicalHash
        } else {
            recordLedgerEntry(context, docId, canonicalHash)
        }
        return track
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
        if (!isCloudCcNetworkAllowed()) return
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
        if (!isCloudCcNetworkAllowed()) return
        if (cues.isEmpty() || cues.size > MAX_CUE_COUNT) return
        val docId = sharedSubtitleDocId(videoId, epNum) ?: return
        val appCtx = context.applicationContext
        uploadScope.launch {
            if (VoiceSubtitleEngine.isManuallyImportedLocalSubtitle(appCtx, videoId, epNum)) return@launch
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
     * to Cloudflare R2 Cloud CC (strictly Personal Edition only, gently throttled).
     */
    fun scheduleAutoBackupAllLocalIfPersonal(
        context: Context,
        initialDelayMs: Long = AUTO_BACKUP_INITIAL_DELAY_MS
    ) {
        if (!isCloudCcNetworkAllowed()) return
        val appCtx = context.applicationContext
        val previous = activeBackupSweepJob.get()
        if (previous != null && previous.isActive) return

        val job = uploadScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                if (initialDelayMs > 0L) delay(initialDelayMs)
                if (!isCloudCcNetworkAllowed()) return@launch
                ensureLedgerLoaded(appCtx)

                val localRefs = VoiceSubtitleEngine.listDurableLocalSubtitles(appCtx)
                var uploadedCount = 0
                for (ref in localRefs) {
                    currentCoroutineContext().ensureActive()
                    if (uploadedCount >= AUTO_BACKUP_MAX_PER_SWEEP) break
                    if (!isCloudCcNetworkAllowed()) break
                    val docId = sharedSubtitleDocId(ref.videoId, ref.epNum) ?: continue
                    if (VoiceSubtitleEngine.isManuallyImportedLocalSubtitle(appCtx, ref.videoId, ref.epNum)) continue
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
        if (activeBackupSweepJob.compareAndSet(previous, job)) {
            job.start()
        } else {
            job.cancel()
        }
    }

    internal suspend fun uploadSharedSubtitle(
        context: Context,
        docId: String,
        videoId: Int,
        epNum: Int,
        detectedLanguage: String,
        cues: List<SubtitleCue>
    ): Boolean {
        if (!isCloudCcNetworkAllowed()) return false
        ensureLedgerLoaded(context)

        val safeLang = sanitizeSharedLanguage(detectedLanguage)
        val vtt = VoiceSubtitleEngine.formatWebVtt(safeLang, cues)
        if (!vtt.startsWith("WEBVTT") || !isUtf8ByteSizeWithinLimit(vtt)) {
            Log.d(TAG, "Cloud CC upload skipped for $docId: payload exceeds $MAX_VTT_BYTES UTF-8 bytes")
            return false
        }
        val payloadHash = CloudUserSyncRepository.sha256Hex(vtt)
        if (shouldSkipBackupForLedgerValue(uploadedHashByKey[docId], payloadHash)) return false

        // Primary: Cloudflare R2 Cloud CC store (zero Firebase write quota, Personal Edition only)
        if (testR2UploaderOverride != null || !isRunningUnderUnitTest()) {
            val r2Ok = uploadToR2(docId, vtt)
            if (r2Ok) {
                recordLedgerEntry(context, docId, payloadHash)
                return true
            }
        }

        // Legacy fallback: Firestore /shared_subtitles only if R2 upload failed and user is signed in
        val uid = getSignedInUidOrNull() ?: return false
        val db = getFirestoreOrNull(context) ?: return false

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

    internal fun clearManifestCacheForTesting(context: Context) {
        val appCtx = context.applicationContext
        VoiceSubtitleEngine.clearCuratedR2Pack(appCtx)
        runCatching { File(appCtx.filesDir, MANIFEST_FILE_NAME).delete() }
        runCatching { appCtx.getSharedPreferences(MANIFEST_PREFS_NAME, Context.MODE_PRIVATE).edit(commit = true) { clear() } }
    }

    internal fun clearSessionDedupForTesting() {
        offlinePaused = false
        testR2DownloaderOverride = null
        testR2UploaderOverride = null
        testR2ManifestDownloaderOverride = null
        testR2SeriesDownloaderOverride = null
        testR2PackDownloaderOverride = null
        uploadedHashByKey.clear()
        seriesCatalogRef.set(emptyMap())
        manifestLoaded.set(false)
        manifestFetchedAtMs = 0L
        manifestLastAttemptMs = 0L
        inFlightManifestJob.getAndSet(null)?.cancel()
        inFlightPackSyncJob.getAndSet(null)?.cancel()
        fetchedSeriesInSession.clear()
        inFlightSeriesJobs.values.forEach { it.cancel() }
        inFlightSeriesJobs.clear()
        ledgerLoadedFromDisk = false
        cancelPendingBackups()
    }
}
