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
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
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
    val email: String = "",
    val displayName: String = "",
    val routingMode: String = ApiKeyRoutingMode.AUTO.name,
    val ccEnabled: Boolean = true,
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
        val uid = auth.currentUser?.uid?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Google authentication required for cloud sync.")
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
                        Result.success(null)
                    } else {
                        val data = snapshot.toObject(
                            CloudUserSettings::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                        )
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
                val docRef = db.collection(COLLECTION_USERS).document(uid)
                val completed = withTimeoutOrNull(CLOUD_WRITE_TIMEOUT_MS) {
                    val existing = docRef.get().await()
                    if (!existing.exists()) {
                        docRef.set(toCreateSettingsMap(sanitized)).await()
                    } else {
                        try {
                            docRef.update(toUpdateSettingsMap(sanitized)).await()
                        } catch (ffe: FirebaseFirestoreException) {
                            if (ffe.code == FirebaseFirestoreException.Code.NOT_FOUND) {
                                docRef.set(toCreateSettingsMap(sanitized)).await()
                            } else {
                                throw ffe
                            }
                        }
                    }
                    true
                } ?: throw IllegalStateException("Cloud settings sync timed out")
                if (completed) Result.success(Unit) else Result.failure(IllegalStateException("Cloud settings sync incomplete"))
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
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
                val encrypted = encryptCloudKey(uid, key.plainKey)
                val provider = if (key.providerName.equals("GROQ", ignoreCase = true)) "GROQ" else "GEMINI"
                val label = key.label.trim().take(40).ifBlank { "Key" }
                val masked = key.maskedPreview.trim().take(64).ifBlank { GeminiApiKeyPool.maskApiKey(key.plainKey) }
                val fp = key.keyFingerprint.trim().take(64)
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
                    "provider" to provider,
                    "encryptedPayload" to encrypted,
                    "maskedPreview" to masked,
                    "enabled" to key.enabled,
                    "addedAtMs" to addedMs,
                    "updatedAt" to FieldValue.serverTimestamp()
                )

                val completed = withTimeoutOrNull(CLOUD_WRITE_TIMEOUT_MS) {
                    val existing = docRef.get().await()
                    if (!existing.exists()) {
                        docRef.set(createMap).await()
                    } else {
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

    companion object {
        private const val TAG = "FirestoreError"
        private const val COLLECTION_USERS = "users"
        private const val SUBCOLLECTION_API_KEYS = "api_keys"
        private const val CLOUD_WRITE_TIMEOUT_MS = 10_000L
        private const val PAYLOAD_PREFIX = "cv1:"
        private val DOC_ID_REGEX = Regex("[^a-zA-Z0-9_\\-]")

        fun sanitizeDocId(rawId: String): String {
            val cleaned = DOC_ID_REGEX.replace(rawId.trim(), "_").take(128)
            return cleaned.ifBlank { "key_${System.currentTimeMillis()}" }
        }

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
            val validRouting = if (raw.routingMode in setOf("AUTO", "API_KEYS_FIRST", "FIREBASE_FIRST")) {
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
            return raw.copy(
                uid = uid,
                email = raw.email.trim().take(200),
                displayName = raw.displayName.trim().take(80),
                routingMode = validRouting,
                ccTextSize = validTextSize,
                ccStyle = validCcStyle,
                ccPosX = clampedX.toDouble(),
                ccPosY = clampedY.toDouble(),
                ccTextScale = raw.ccTextScale?.takeIf { it.isFinite() }?.let {
                    VoiceSubtitleEngine.clampCcTextScale(it.toFloat()).toDouble()
                },
                ccBgOpacity = raw.ccBgOpacity?.takeIf { it.isFinite() }?.let {
                    com.aurastream.app.ui.screens.clampCcBgOpacity(it.toFloat()).toDouble()
                },
                ccPosXLandscape = raw.ccPosXLandscape?.takeIf { it.isFinite() }?.let {
                    VoiceSubtitleEngine.clampCcPosition(it.toFloat(), VoiceSubtitleEngine.DEFAULT_CC_POS_Y).first.toDouble()
                },
                ccPosYLandscape = raw.ccPosYLandscape?.takeIf { it.isFinite() }?.let {
                    VoiceSubtitleEngine.clampCcPosition(VoiceSubtitleEngine.DEFAULT_CC_POS_X, it.toFloat()).second.toDouble()
                },
                playbackSpeed = safePlaybackSpeed,
                streamQualityMode = validStreamQuality,
                downloadQuality = validDownloadQuality,
                themePreference = validTheme,
                accentColor = validAccent,
                autoSkipIntroSec = raw.autoSkipIntroSec.coerceIn(0, 90),
                videoScaleMode = validScaleMode
            )
        }

        internal fun toCreateSettingsMap(s: CloudUserSettings): Map<String, Any> = buildMap {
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

        internal fun toUpdateSettingsMap(s: CloudUserSettings): Map<String, Any> = buildMap {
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
    }
}
