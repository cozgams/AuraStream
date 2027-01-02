package com.aurastream.app.data

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.aurastream.app.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/**
 * In-App One-Tap Website & Cloudflare CDN APK Auto-Updater.
 * Prioritizes free Cloudflare Pages & R2 endpoints (unlimited bandwidth, zero rate limits),
 * falling back to GitHub web redirects before touching the rate-limited GitHub REST API.
 * This App Created by AAA. All rights reserved.
 */
data class AppUpdateInfo(
    val versionName: String,
    val tagName: String,
    val title: String,
    val releaseNotes: String,
    val downloadUrl: String,
    val assetName: String,
    val sizeBytes: Long,
    val publishedAt: String,
    val htmlUrl: String,
    val sha256: String = ""
)

data class AppUpdateState(
    val isChecking: Boolean = false,
    val availableUpdate: AppUpdateInfo? = null,
    val isUpToDate: Boolean = false,
    val isDownloading: Boolean = false,
    val downloadProgressPercent: Int = 0,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val downloadedApkPath: String? = null,
    val needsInstallPermission: Boolean = false,
    val dismissedBanner: Boolean = false,
    val errorMessage: String? = null,
    val lastCheckedAtMs: Long = 0L
)

enum class InstallLaunchResult {
    LAUNCHED,
    NEEDS_UNKNOWN_SOURCES_PERMISSION,
    FILE_INVALID,
    FAILED
}

object AppUpdater {
    const val GITHUB_LATEST_RELEASE_API = "https://api.github.com/repos/cozgams/AuraStream/releases/latest"
    const val GITHUB_RELEASES_PAGE = "https://github.com/cozgams/AuraStream/releases/latest"
    const val GITHUB_RELEASES_LATEST_REDIRECT_URL = "https://github.com/cozgams/AuraStream/releases/latest"
    const val OFFICIAL_APP_STORE_URL = "https://aurastream-app-store.pages.dev/"
    const val OFFICIAL_DOWNLOAD_PAGE_URL = "https://aurastream-app-store.pages.dev/download/"
    const val OFFICIAL_STORE_RELEASE_JSON_URL = "https://aurastream-app-store.pages.dev/release.json"
    const val OFFICIAL_STORE_VERSION_JSON_URL = "https://aurastream-app-store.pages.dev/version.json"
    const val OFFICIAL_WEBSITE_APK_URL = "https://aurastream-app-store.pages.dev/download-apk"
    const val OFFICIAL_APP_ADS_TXT_URL = "https://aurastream-app-store.pages.dev/app-ads.txt"
    const val CLOUDFLARE_R2_FALLBACK_APK_URL = "https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/aurastream.apk"
    const val CLOUDFLARE_R2_RELEASE_JSON_URL = "https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/release.json"
    const val DEFAULT_MIN_APK_BYTES = 1024L * 1024L // 1 MB minimum sanity threshold for real APKs

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val X86_ABI_REGEX = Regex("""(^|[^a-z0-9])x86([^_0-9]|$)""")
    private val MULTI_WHITESPACE_REGEX = Regex("\\s+")
    private val downloadMutex = Mutex()
    private val STALE_PART_MAX_AGE_MS = 24L * 60L * 60L * 1000L
    private val APK_FILENAME_VER_REGEX = Regex("""v?(\d+\.\d+\.\d+)""")
    private val SAFE_ASSET_NAME_REGEX = Regex("[^A-Za-z0-9._-]")
    private val SHA256_HEX_REGEX = Regex("^[0-9a-f]{64}$")

    private fun client(timeoutSeconds: Long = 35L): OkHttpClient = AuraApiClient.buildHttpClient(timeoutSeconds)

    private fun downloadApkClient(): OkHttpClient =
        AuraApiClient.buildHttpClient(60L)
            .newBuilder()
            .connectTimeout(30L, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(60L, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(0L, java.util.concurrent.TimeUnit.SECONDS)
            .build()

    internal data class SelectedApkAsset(
        val name: String,
        val downloadUrl: String,
        val sizeBytes: Long,
        val sha256: String = ""
    )

    internal fun normalizeSha256(raw: String?): String {
        val cleaned = raw?.trim()
            ?.removePrefix("sha256:")
            ?.removePrefix("SHA256:")
            ?.trim()
            ?.lowercase(java.util.Locale.ROOT)
            .orEmpty()
        return cleaned.takeIf { SHA256_HEX_REGEX.matches(it) }.orEmpty()
    }

    internal fun computeFileSha256(file: File): String? {
        if (!file.exists() || !file.isFile) return null
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            FileInputStream(file).use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read > 0) digest.update(buffer, 0, read)
                }
            }
            val bytes = digest.digest()
            val chars = CharArray(bytes.size * 2)
            val hex = "0123456789abcdef"
            for (i in bytes.indices) {
                val v = bytes[i].toInt() and 0xFF
                chars[i * 2] = hex[v ushr 4]
                chars[i * 2 + 1] = hex[v and 0x0F]
            }
            String(chars)
        }.getOrNull()
    }

    internal fun verifyApkSha256(file: File, expectedSha256: String): Boolean {
        val normalizedExpected = normalizeSha256(expectedSha256)
        if (normalizedExpected.isEmpty()) return true
        val actual = computeFileSha256(file) ?: return false
        return actual.equals(normalizedExpected, ignoreCase = true)
    }

    fun normalizeVersion(raw: String): String {
        val trimmed = raw.trim().removePrefix("v").removePrefix("V")
        return trimmed
            .substringBefore('-')
            .substringBefore('+')
            .trim()
    }

    /**
     * Compares semantic versions numerically (e.g. "v0.1.100" > "0.1.74" > "0.1.73").
     * Returns true strictly when [remoteVersionOrTag] is newer than [currentVersion].
     */
    fun isNewerVersion(remoteVersionOrTag: String, currentVersion: String): Boolean {
        val remoteParts = parseNumericSegments(normalizeVersion(remoteVersionOrTag)) ?: return false
        val currentParts = parseNumericSegments(normalizeVersion(currentVersion)) ?: return false
        val maxLen = maxOf(remoteParts.size, currentParts.size)
        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val c = currentParts.getOrElse(i) { 0 }
            if (r != c) return r > c
        }
        return false
    }

    private fun parseNumericSegments(normalized: String): List<Int>? {
        if (normalized.isBlank()) return null
        val tokens = normalized.split('.')
        val nums = ArrayList<Int>(tokens.size)
        for (token in tokens) {
            val value = token.trim().toIntOrNull() ?: return null
            if (value < 0) return null
            nums.add(value)
        }
        return nums.takeIf { it.isNotEmpty() }
    }

    private fun detectApkAbiTag(lowerName: String): String? {
        return when {
            lowerName.contains("arm64-v8a") || lowerName.contains("arm64") || lowerName.contains("aarch64") -> "arm64-v8a"
            lowerName.contains("armeabi-v7a") || lowerName.contains("armeabi") || lowerName.contains("armv7") -> "armeabi-v7a"
            lowerName.contains("x86_64") || lowerName.contains("amd64") -> "x86_64"
            X86_ABI_REGEX.containsMatchIn(lowerName) -> "x86"
            else -> null
        }
    }

    internal fun selectBestApkAsset(
        assets: JsonArray,
        supportedAbis: Array<String> = runCatching { Build.SUPPORTED_ABIS ?: emptyArray() }.getOrDefault(emptyArray()),
        isPublicEdition: Boolean = BuildConfig.ADS_ENABLED
    ): SelectedApkAsset? {
        var bestAsset: SelectedApkAsset? = null
        var bestScore = Int.MIN_VALUE
        val normalizedAbis = supportedAbis.map { it.trim().lowercase(java.util.Locale.ROOT) }.filter { it.isNotEmpty() }

        for (element in assets) {
            val obj = element as? JsonObject ?: continue
            val name = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val url = obj["browser_download_url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val size = obj["size"]?.jsonPrimitive?.longOrNull ?: 0L
            val assetSha256 = normalizeSha256(
                obj["sha256"]?.jsonPrimitive?.contentOrNull
                    ?: obj["digest"]?.jsonPrimitive?.contentOrNull
            )
            if (!name.endsWith(".apk", ignoreCase = true) || !url.startsWith("https://", ignoreCase = true)) {
                continue
            }
            val lower = name.lowercase(java.util.Locale.ROOT)
            val isDebug = lower.contains("debug")
            val isUniversal = lower.contains("universal")
            val abiTag = if (isUniversal) null else detectApkAbiTag(lower)
            val baseScore = when {
                !isDebug && (lower.contains("release") || isUniversal) -> 100
                !isDebug && lower.startsWith("aurastream_v") -> 95
                !isDebug && lower.contains("latest") -> 90
                !isDebug -> 80
                else -> 10
            }
            val isNamedPublic = lower.contains("public")
            val isNamedPersonal = lower.contains("personal")
            if ((isPublicEdition && isNamedPersonal && !isNamedPublic) ||
                (!isPublicEdition && isNamedPublic && !isNamedPersonal)
            ) {
                continue
            }
            val editionAdjustment = if (isPublicEdition) {
                when {
                    isNamedPublic -> 40
                    isNamedPersonal -> -80
                    else -> -20
                }
            } else {
                when {
                    isNamedPersonal -> 40
                    isNamedPublic -> -80
                    else -> 15
                }
            }
            val abiAdjustment = when {
                abiTag == null -> 0
                normalizedAbis.isEmpty() -> -25
                else -> {
                    val abiRank = normalizedAbis.indexOf(abiTag)
                    when {
                        abiRank == 0 -> 15
                        abiRank > 0 -> (10 - abiRank).coerceAtLeast(2)
                        else -> -75
                    }
                }
            }
            val score = baseScore + editionAdjustment + abiAdjustment
            if (score > bestScore) {
                bestScore = score
                bestAsset = SelectedApkAsset(
                    name = name,
                    downloadUrl = url,
                    sizeBytes = size,
                    sha256 = assetSha256
                )
            }
        }
        return bestAsset
    }

    internal fun stripEmojis(raw: String): String {
        if (raw.isEmpty()) return raw
        return buildString(raw.length) {
            for (ch in raw) {
                val code = ch.code
                if (!ch.isSurrogate() &&
                    code !in 0x2300..0x23FF &&
                    code !in 0x2600..0x27BF &&
                    code !in 0x2B00..0x2BFF &&
                    code != 0xFE0F &&
                    code != 0x200D
                ) {
                    append(ch)
                }
            }
        }
    }

    fun sanitizeReleaseNotes(rawNotes: String): String {
        if (rawNotes.isBlank()) return "Performance improvements, smoother video playback, and stability fixes."
        val noEmoji = stripEmojis(rawNotes)
        val cleaned = noEmoji
            .replace("\r\n", "\n")
            .lines()
            .map { line ->
                line.trim()
                    .removePrefix("### ")
                    .removePrefix("## ")
                    .removePrefix("# ")
                    .replace("**", "")
                    .trim()
            }
            .filter { it.isNotBlank() }
            .take(8)
            .joinToString("\n")
        return cleaned.ifBlank { "Performance improvements, smoother video playback, and stability fixes." }
    }

    fun parseLatestReleaseJson(
        jsonText: String,
        currentVersion: String,
        isPublicEdition: Boolean = BuildConfig.ADS_ENABLED
    ): AppUpdateInfo? {
        val root = runCatching { json.parseToJsonElement(jsonText).jsonObject }.getOrNull() ?: return null
        if (root["draft"]?.jsonPrimitive?.booleanOrNull == true) return null
        if (root["prerelease"]?.jsonPrimitive?.booleanOrNull == true) return null

        val tagName = (root["tag_name"]?.jsonPrimitive?.contentOrNull
            ?: root["version"]?.jsonPrimitive?.contentOrNull)
            ?.trim()
            .orEmpty()
        if (tagName.isBlank()) return null
        if (!isNewerVersion(tagName, currentVersion)) return null

        val assets = root["assets"]?.jsonArray
        val selected = if (assets != null) {
            selectBestApkAsset(assets, isPublicEdition = isPublicEdition)
        } else {
            val rawUrl = (root["download_url"]?.jsonPrimitive?.contentOrNull
                ?: root["browser_download_url"]?.jsonPrimitive?.contentOrNull
                ?: root["apk_url"]?.jsonPrimitive?.contentOrNull
                ?: root["url"]?.jsonPrimitive?.contentOrNull)
                ?.trim()
                .orEmpty()
            val channel = root["channel"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase(java.util.Locale.ROOT).orEmpty()
            val manifestFilename = (root["asset_name"]?.jsonPrimitive?.contentOrNull?.trim()
                ?: root["filename"]?.jsonPrimitive?.contentOrNull?.trim()).orEmpty()
            val filenameLower = manifestFilename.lowercase(java.util.Locale.ROOT)
            val isR2PublicManifest = channel == "public" ||
                filenameLower.contains("public") ||
                (channel.isEmpty() && filenameLower.endsWith(".apk") && !filenameLower.contains("personal") && rawUrl.isBlank())
            val isPersonalOnlyManifest = channel == "personal" || filenameLower.contains("personal")

            // Never cross-update Personal Edition with a Public Edition APK or vice versa.
            if (!isPublicEdition && isR2PublicManifest) {
                return null
            }
            if (isPublicEdition && isPersonalOnlyManifest && !isR2PublicManifest) {
                return null
            }

            val directUrl = when {
                rawUrl.startsWith("https://", ignoreCase = true) -> rawUrl
                isR2PublicManifest && isPublicEdition -> CLOUDFLARE_R2_FALLBACK_APK_URL
                else -> ""
            }
            if (directUrl.startsWith("https://", ignoreCase = true)) {
                val defaultAssetName = if (isPublicEdition) {
                    "AuraStream_v${normalizeVersion(tagName)}_public_ads_release.apk"
                } else {
                    "AuraStream_v${normalizeVersion(tagName)}_personal_release.apk"
                }
                val assetName = manifestFilename
                    .takeIf { it.endsWith(".apk", ignoreCase = true) }
                    ?: defaultAssetName
                val sizeBytes = root["size"]?.jsonPrimitive?.longOrNull
                    ?: root["size_bytes"]?.jsonPrimitive?.longOrNull
                    ?: 0L
                val editionSha256Key = if (isPublicEdition) "sha256_public" else "sha256_personal"
                val rootSha256 = normalizeSha256(
                    root[editionSha256Key]?.jsonPrimitive?.contentOrNull
                        ?: root["sha256"]?.jsonPrimitive?.contentOrNull
                        ?: root["apk_sha256"]?.jsonPrimitive?.contentOrNull
                        ?: root["digest"]?.jsonPrimitive?.contentOrNull
                )
                SelectedApkAsset(
                    name = assetName,
                    downloadUrl = directUrl,
                    sizeBytes = sizeBytes,
                    sha256 = rootSha256
                )
            } else {
                null
            }
        } ?: return null

        val normalizedVersion = normalizeVersion(tagName)
        val title = stripEmojis(root["name"]?.jsonPrimitive?.contentOrNull.orEmpty())
            .replace(MULTI_WHITESPACE_REGEX, " ")
            .trim()
            .takeIf { it.isNotBlank() } ?: "AuraStream v$normalizedVersion"
        val body = (root["body"]?.jsonPrimitive?.contentOrNull
            ?: root["notes"]?.jsonPrimitive?.contentOrNull).orEmpty()
        val publishedAt = root["published_at"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val htmlUrl = root["html_url"]?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf { it.startsWith("https://", ignoreCase = true) }
            ?: OFFICIAL_DOWNLOAD_PAGE_URL

        return AppUpdateInfo(
            versionName = normalizedVersion,
            tagName = tagName,
            title = title,
            releaseNotes = sanitizeReleaseNotes(body),
            downloadUrl = selected.downloadUrl,
            assetName = selected.name,
            sizeBytes = selected.sizeBytes,
            publishedAt = publishedAt,
            htmlUrl = htmlUrl,
            sha256 = selected.sha256
        )
    }

    fun openOfficialDownloadPage(context: Context, url: String = OFFICIAL_DOWNLOAD_PAGE_URL): Boolean {
        val safeUrl = url.trim().takeIf { it.startsWith("https://", ignoreCase = true) }
            ?: OFFICIAL_DOWNLOAD_PAGE_URL
        val hostActivity = findActivity(context)?.takeUnless { it.isFinishing || it.isDestroyed }
        val launchContext: Context = hostActivity ?: context
        com.aurastream.app.ui.components.ExternalKeySetupTracker.prepareForExternalLaunch(launchContext)
        val launched = runCatching {
            val intent = Intent(Intent.ACTION_VIEW, safeUrl.toUri()).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                if (hostActivity == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            launchContext.startActivity(intent)
            true
        }.getOrDefault(false)
        if (!launched) {
            com.aurastream.app.ui.components.ExternalKeySetupTracker.consumeIfActive()
        }
        return launched
    }

    fun shareOfficialAppStoreLink(context: Context): Boolean {
        val hostActivity = findActivity(context)?.takeUnless { it.isFinishing || it.isDestroyed }
        val launchContext: Context = hostActivity ?: context
        com.aurastream.app.ui.components.ExternalKeySetupTracker.prepareForExternalLaunch(launchContext)
        val launched = runCatching {
            val shareText = "Download AuraStream for Android from the official store:\n$OFFICIAL_DOWNLOAD_PAGE_URL"
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "AuraStream for Android")
                putExtra(Intent.EXTRA_TEXT, shareText)
            }
            val chooser = Intent.createChooser(sendIntent, "Share AuraStream").apply {
                if (hostActivity == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            launchContext.startActivity(chooser)
            true
        }.getOrDefault(false)
        if (!launched) {
            com.aurastream.app.ui.components.ExternalKeySetupTracker.consumeIfActive()
        }
        return launched
    }

    /**
     * Validates that a downloaded APK exists, meets size threshold, and starts with valid ZIP/APK PK header.
     */
    fun verifyApkFile(file: File, minSizeBytes: Long = DEFAULT_MIN_APK_BYTES): Boolean {
        if (!file.exists() || !file.isFile || file.length() < minSizeBytes) return false
        return runCatching {
            val header = ByteArray(4)
            RandomAccessFile(file, "r").use { raf ->
                if (raf.read(header) < 4) return false
            }
            header[0] == 0x50.toByte() &&
                header[1] == 0x4B.toByte() &&
                header[2] == 0x03.toByte() &&
                header[3] == 0x04.toByte()
        }.getOrDefault(false)
    }

    /**
     * Deeply verifies that an APK is a non-truncated ZIP archive containing a valid AndroidManifest.xml
     * before handing it to the Android system package installer.
     */
    fun verifyInstallableApkArchive(
        file: File,
        minSizeBytes: Long = DEFAULT_MIN_APK_BYTES
    ): Boolean {
        if (!verifyApkFile(file, minSizeBytes)) return false
        return runCatching {
            ZipFile(file).use { zip ->
                val manifest = zip.getEntry("AndroidManifest.xml") ?: return false
                if (manifest.size == 0L) return false
                val hasPayload = zip.getEntry("classes.dex") != null ||
                    zip.getEntry("resources.arsc") != null ||
                    zip.entries().asSequence().any { entry ->
                        entry.name.startsWith("classes") && entry.name.endsWith(".dex")
                    }
                hasPayload
            }
        }.getOrDefault(false)
    }

    internal fun verifyApkPackageMatches(
        context: Context,
        file: File,
        expectedVersionName: String = ""
    ): Boolean {
        if (!verifyInstallableApkArchive(file)) return false
        val expectedPkg = context.packageName.trim()
        if (expectedPkg.isEmpty()) return true
        val archiveInfo = runCatching {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageArchiveInfo(
                    file.absolutePath,
                    android.content.pm.PackageManager.PackageInfoFlags.of(0L)
                )
            } else {
                context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
            }
        }.getOrNull()
        val archivePkg = archiveInfo?.packageName?.trim()
        // If PackageManager returned archive metadata, require exact packageName match so
        // Personal Edition never installs Public Edition (or vice versa).
        if (!(archivePkg.isNullOrEmpty() || archivePkg == expectedPkg)) return false
        val archiveVer = archiveInfo?.versionName?.trim()
        if (!archiveVer.isNullOrEmpty()) {
            if (!isNewerVersion(archiveVer, BuildConfig.VERSION_NAME)) return false
            val normExpected = normalizeVersion(expectedVersionName)
            if (normExpected.isNotBlank() && normalizeVersion(archiveVer) != normExpected) return false
        }
        return AuraSecurityGuard.verifyArchiveSigningMatchesInstalled(context, file)
    }

    internal tailrec fun findActivity(context: Context?): Activity? = when (context) {
        is Activity -> context
        is ContextWrapper -> findActivity(context.baseContext)
        else -> null
    }

    private data class WebsiteManifestProbe(
        val update: AppUpdateInfo? = null,
        val sawValidJson: Boolean = false,
        val latestVersionName: String? = null,
        val releaseNotes: String = "",
        val publishedAt: String = ""
    )

    private suspend fun probeFreeWebsiteManifests(
        currentVersion: String,
        isPublicEdition: Boolean = BuildConfig.ADS_ENABLED
    ): WebsiteManifestProbe {
        val manifestUrls = if (isPublicEdition) {
            listOf(
                OFFICIAL_STORE_RELEASE_JSON_URL,
                CLOUDFLARE_R2_RELEASE_JSON_URL,
                OFFICIAL_STORE_VERSION_JSON_URL
            )
        } else {
            listOf(
                OFFICIAL_STORE_VERSION_JSON_URL,
                OFFICIAL_STORE_RELEASE_JSON_URL,
                CLOUDFLARE_R2_RELEASE_JSON_URL
            )
        }
        var sawValidJson = false
        var bestVersionName: String? = null
        var bestNotes = ""
        var bestPublishedAt = ""
        val callerJob = currentCoroutineContext()[Job]

        for (manifestUrl in manifestUrls) {
            currentCoroutineContext().ensureActive()
            val req = Request.Builder()
                .url(manifestUrl)
                .header("Accept", "application/json")
                .header("Cache-Control", "no-cache, no-store, max-age=0")
                .header("Pragma", "no-cache")
                .header("User-Agent", "AuraStream-Android/$currentVersion")
                .get()
                .build()
            val call = client(15L).newCall(req)
            val cancelHandle = callerJob?.invokeOnCompletion { cause ->
                if (cause != null) call.cancel()
            }
            val bodyStr = try {
                call.execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string().orEmpty() else ""
                }
            } catch (ce: CancellationException) {
                call.cancel()
                throw ce
            } catch (_: Throwable) {
                currentCoroutineContext().ensureActive()
                ""
            } finally {
                cancelHandle?.dispose()
            }
            if (bodyStr.isBlank()) continue
            val rootObj = runCatching { json.parseToJsonElement(bodyStr).jsonObject }.getOrNull() ?: continue
            sawValidJson = true

            val rawTag = (rootObj["tag_name"]?.jsonPrimitive?.contentOrNull
                ?: rootObj["version"]?.jsonPrimitive?.contentOrNull)
                ?.trim()
                .orEmpty()
            val normalizedTag = normalizeVersion(rawTag)
            if (normalizedTag.isNotBlank() &&
                (bestVersionName == null || isNewerVersion(normalizedTag, bestVersionName))
            ) {
                bestVersionName = normalizedTag
                bestNotes = (rootObj["body"]?.jsonPrimitive?.contentOrNull
                    ?: rootObj["notes"]?.jsonPrimitive?.contentOrNull).orEmpty()
                bestPublishedAt = rootObj["published_at"]?.jsonPrimitive?.contentOrNull.orEmpty()
            }

            val parsed = parseLatestReleaseJson(
                jsonText = bodyStr,
                currentVersion = currentVersion,
                isPublicEdition = isPublicEdition
            )
            if (parsed != null) {
                return WebsiteManifestProbe(
                    update = parsed,
                    sawValidJson = true,
                    latestVersionName = parsed.versionName,
                    releaseNotes = parsed.releaseNotes,
                    publishedAt = parsed.publishedAt
                )
            }
        }
        return WebsiteManifestProbe(
            update = null,
            sawValidJson = sawValidJson,
            latestVersionName = bestVersionName,
            releaseNotes = bestNotes,
            publishedAt = bestPublishedAt
        )
    }

    private suspend fun verifyHeadApkContentLength(url: String, currentVersion: String): Long? {
        val callerJob = currentCoroutineContext()[Job]
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "AuraStream-Android/$currentVersion")
            .head()
            .build()
        val call = client(15L).newCall(req)
        val cancelHandle = callerJob?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        return try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val ct = resp.header("Content-Type").orEmpty().lowercase()
                if (ct.startsWith("text/") || ct.contains("application/json") || ct.contains("xml")) {
                    return@use null
                }
                val len = resp.header("Content-Length")?.toLongOrNull() ?: 0L
                if (len in 1L until DEFAULT_MIN_APK_BYTES) return@use null
                len
            }
        } catch (ce: CancellationException) {
            call.cancel()
            throw ce
        } catch (_: Throwable) {
            currentCoroutineContext().ensureActive()
            null
        } finally {
            cancelHandle?.dispose()
        }
    }

    private suspend fun resolveDirectVersionUpdate(
        remoteVersionName: String,
        currentVersion: String,
        isPublicEdition: Boolean,
        releaseNotes: String = "",
        publishedAt: String = "",
        preferGitHubOnly: Boolean = false
    ): AppUpdateInfo? {
        val cleanRemote = normalizeVersion(remoteVersionName)
        if (cleanRemote.isBlank() || !isNewerVersion(cleanRemote, currentVersion)) return null
        val assetName = if (isPublicEdition) {
            "AuraStream_v${cleanRemote}_public_ads_release.apk"
        } else {
            "AuraStream_v${cleanRemote}_personal_release.apk"
        }
        val candidateUrls = if (isPublicEdition && !preferGitHubOnly) {
            listOf(
                OFFICIAL_WEBSITE_APK_URL,
                CLOUDFLARE_R2_FALLBACK_APK_URL,
                "https://github.com/cozgams/AuraStream/releases/download/v$cleanRemote/$assetName"
            )
        } else {
            listOf(
                "https://github.com/cozgams/AuraStream/releases/download/v$cleanRemote/$assetName"
            )
        }
        for (url in candidateUrls) {
            val len = verifyHeadApkContentLength(url, currentVersion)
            if (len != null) {
                return AppUpdateInfo(
                    versionName = cleanRemote,
                    tagName = "v$cleanRemote",
                    title = "AuraStream v$cleanRemote",
                    releaseNotes = sanitizeReleaseNotes(releaseNotes),
                    downloadUrl = url,
                    assetName = assetName,
                    sizeBytes = len,
                    publishedAt = publishedAt,
                    htmlUrl = if (isPublicEdition) OFFICIAL_DOWNLOAD_PAGE_URL else "https://github.com/cozgams/AuraStream/releases/tag/v$cleanRemote"
                )
            }
        }
        return null
    }

    private suspend fun resolveGitHubWebRedirectVersion(currentVersion: String): String? {
        val callerJob = currentCoroutineContext()[Job]
        val noRedirectClient = client(15L).newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
        val req = Request.Builder()
            .url(GITHUB_RELEASES_LATEST_REDIRECT_URL)
            .header("User-Agent", "AuraStream-Android/$currentVersion")
            .head()
            .build()
        val call = noRedirectClient.newCall(req)
        val cancelHandle = callerJob?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        return try {
            call.execute().use { resp ->
                val location = resp.header("Location").orEmpty()
                val idx = location.indexOf("/releases/tag/")
                if (idx >= 0) {
                    location.substring(idx + "/releases/tag/".length)
                        .substringBefore('?')
                        .substringBefore('#')
                        .trim()
                        .takeIf { it.isNotBlank() }
                } else {
                    null
                }
            }
        } catch (ce: CancellationException) {
            call.cancel()
            throw ce
        } catch (_: Throwable) {
            currentCoroutineContext().ensureActive()
            null
        } finally {
            cancelHandle?.dispose()
        }
    }

    suspend fun checkForUpdate(
        currentVersion: String = BuildConfig.VERSION_NAME,
        isPublicEdition: Boolean = BuildConfig.ADS_ENABLED
    ): Result<AppUpdateInfo?> = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        if (AuraApiClient.offlineOnlyMode) {
            return@withContext Result.failure(java.io.IOException("Offline-Only Mode is active"))
        }

        // 1. Check our free Cloudflare website & R2 CDN manifests FIRST (zero rate limits, free bandwidth).
        val websiteProbe = probeFreeWebsiteManifests(currentVersion, isPublicEdition)
        if (websiteProbe.update != null) {
            return@withContext Result.success(websiteProbe.update)
        }
        if (websiteProbe.sawValidJson) {
            val remoteVer = websiteProbe.latestVersionName
            if (!isPublicEdition && !remoteVer.isNullOrBlank() && isNewerVersion(remoteVer, currentVersion)) {
                val directPersonal = resolveDirectVersionUpdate(
                    remoteVersionName = remoteVer,
                    currentVersion = currentVersion,
                    isPublicEdition = false,
                    releaseNotes = websiteProbe.releaseNotes,
                    publishedAt = websiteProbe.publishedAt
                )
                if (directPersonal != null) {
                    return@withContext Result.success(directPersonal)
                }
            }
            // If Cloudflare website/R2 manifest lags behind currentVersion, fall through to GitHub Releases.
        }

        // 2. GitHub Web redirect lookup (bypasses api.github.com's 60 req/hr REST limit completely).
        val redirectedTag = resolveGitHubWebRedirectVersion(currentVersion)
        if (!redirectedTag.isNullOrBlank()) {
            if (!isNewerVersion(redirectedTag, currentVersion)) {
                return@withContext Result.success(null)
            }
            val directUpdate = resolveDirectVersionUpdate(
                remoteVersionName = redirectedTag,
                currentVersion = currentVersion,
                isPublicEdition = isPublicEdition,
                preferGitHubOnly = websiteProbe.sawValidJson
            )
            if (directUpdate != null) {
                return@withContext Result.success(directUpdate)
            }
        }

        // 3. Final fallback: GitHub Releases REST API (only hit if both website CDN and web redirect fail).
        val request = Request.Builder()
            .url(GITHUB_LATEST_RELEASE_API)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "AuraStream-Android/$currentVersion")
            .get()
            .build()
        val call = client().newCall(request)
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        try {
            try {
                call.execute().use { response ->
                    when (response.code) {
                        200 -> {
                            val body = response.body?.string().orEmpty()
                            Result.success(parseLatestReleaseJson(body, currentVersion, isPublicEdition))
                        }
                        404 -> Result.success(null)
                        403, 429 -> Result.failure(
                            IllegalStateException("Update check temporarily busy. Open aurastream-app-store.pages.dev to download.")
                        )
                        else -> Result.failure(IllegalStateException("Update server returned HTTP ${response.code}"))
                    }
                }
            } catch (ce: CancellationException) {
                call.cancel()
                throw ce
            } catch (err: Throwable) {
                currentCoroutineContext().ensureActive()
                Result.failure(err)
            }
        } finally {
            cancelHandle?.dispose()
        }
    }

    private val CONTENT_RANGE_START_REGEX = Regex("""^bytes\s+(\d+)-(\d+)/(\d+|\*)$""", RegexOption.IGNORE_CASE)

    /**
     * Verifies that an HTTP 206 Content-Range header starts at [expectedStartByte] so appending
     * to an existing partial file can never silently corrupt the downloaded artifact.
     */
    internal fun isMatchingPartialContentRange(contentRange: String?, expectedStartByte: Long): Boolean {
        if (expectedStartByte < 0L) return false
        val raw = contentRange?.trim() ?: return false
        val match = CONTENT_RANGE_START_REGEX.matchEntire(raw) ?: return false
        val start = match.groupValues[1].toLongOrNull() ?: return false
        val end = match.groupValues[2].toLongOrNull() ?: return false
        if (end < start) return false
        return start == expectedStartByte
    }

    fun updateCacheDir(context: Context): File {
        val dir = File(context.cacheDir, "updates")
        if (dir.exists() && !dir.isDirectory) {
            runCatching { dir.delete() }
        }
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun targetApkFile(context: Context, update: AppUpdateInfo): File {
        val updatesDir = updateCacheDir(context)
        val safeVersion = normalizeVersion(update.versionName)
            .replace(SAFE_ASSET_NAME_REGEX, "_")
            .trimStart('.')
            .ifBlank { "latest" }
        val fallbackName = "AuraStream_v$safeVersion.apk"
        val rawSafe = update.assetName
            .replace(SAFE_ASSET_NAME_REGEX, "_")
            .trimStart('.')
            .takeIf { it.isNotBlank() && it != "." && it != ".." }
            ?: fallbackName
        val withExt = if (rawSafe.endsWith(".apk", ignoreCase = true)) rawSafe else "$rawSafe.apk"
        val normalizedName = if (safeVersion != "latest" && !withExt.contains(safeVersion)) {
            withExt.removeSuffix(".apk").removeSuffix(".APK") + "_v$safeVersion.apk"
        } else {
            withExt
        }
        val candidate = File(updatesDir, normalizedName)
        val confined = runCatching {
            val baseCanonical = updatesDir.canonicalPath
            val targetCanonical = candidate.canonicalPath
            targetCanonical.startsWith("$baseCanonical${File.separator}")
        }.getOrDefault(false)
        return if (confined) candidate else File(updatesDir, fallbackName)
    }

    fun cleanupStaleUpdateApks(context: Context): Int {
        if (!downloadMutex.tryLock()) return 0
        var deleted = 0
        val now = System.currentTimeMillis()
        try {
            runCatching {
                val updatesDir = File(context.cacheDir, "updates")
                if (!updatesDir.isDirectory) return 0
                updatesDir.listFiles()?.forEach { child ->
                    if (!child.isFile) return@forEach
                    val name = child.name
                    val lower = name.lowercase()
                    if (lower.endsWith(".part") || lower.endsWith(".part.meta")) {
                        if (now - child.lastModified() > STALE_PART_MAX_AGE_MS && child.delete()) {
                            deleted++
                        }
                    } else if (lower.endsWith(".apk")) {
                        if (now - child.lastModified() < 5L * 60L * 1000L) return@forEach
                        val archiveVer = runCatching {
                            @Suppress("DEPRECATION")
                            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                context.packageManager.getPackageArchiveInfo(
                                    child.absolutePath,
                                    android.content.pm.PackageManager.PackageInfoFlags.of(0L)
                                )
                            } else {
                                context.packageManager.getPackageArchiveInfo(child.absolutePath, 0)
                            }
                            info?.versionName?.trim()
                        }.getOrNull()
                        val inferredVer = archiveVer?.takeIf { it.isNotBlank() }
                            ?: APK_FILENAME_VER_REGEX.find(name)?.groupValues?.getOrNull(1)
                        val isStaleOrInvalid = inferredVer.isNullOrBlank() ||
                            !isNewerVersion(inferredVer, BuildConfig.VERSION_NAME) ||
                            !verifyInstallableApkArchive(child)
                        if (isStaleOrInvalid && child.delete()) {
                            deleted++
                        }
                    }
                }
            }
        } finally {
            downloadMutex.unlock()
        }
        return deleted
    }

    /**
     * Safely clears cached APK update directories only when no update download is holding [downloadMutex].
     */
    fun tryClearUpdateCacheDirs(context: Context): Long {
        if (!downloadMutex.tryLock()) return 0L
        return try {
            listOf(File(context.cacheDir, "updates"), File(context.cacheDir, "app_updates")).sumOf { dir ->
                runCatching {
                    if (dir.exists()) {
                        val size = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                        dir.deleteRecursively()
                        size
                    } else 0L
                }.getOrDefault(0L)
            }
        } finally {
            downloadMutex.unlock()
        }
    }

    suspend fun downloadApk(
        context: Context,
        update: AppUpdateInfo,
        onProgress: (downloadedBytes: Long, totalBytes: Long, percent: Int) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        if (AuraApiClient.offlineOnlyMode) {
            return@withContext Result.failure(java.io.IOException("Offline-Only Mode is active"))
        }
        downloadMutex.withLock {
        val updatesDir = updateCacheDir(context)
        val finalFile = targetApkFile(context, update)

        val cachedSizeMatches = update.sizeBytes <= 0L || finalFile.length() == update.sizeBytes
        if (cachedSizeMatches &&
            verifyApkPackageMatches(context, finalFile, expectedVersionName = update.versionName) &&
            verifyApkSha256(finalFile, update.sha256)
        ) {
            val len = finalFile.length()
            onProgress(len, len, 100)
            return@withLock Result.success(finalFile)
        }
        if (finalFile.exists()) {
            finalFile.delete()
        }

        val tempFile = File(updatesDir, "${finalFile.name}.part")
        val tempMetaFile = File(updatesDir, "${finalFile.name}.part.meta")
        val expectedSha = normalizeSha256(update.sha256)
        val expectedPartSig = "${update.downloadUrl}|${update.sizeBytes}|$expectedSha"
        val canResumeExistingPart = tempFile.exists() &&
            tempFile.length() > 0L &&
            runCatching { tempMetaFile.readText() == expectedPartSig }.getOrDefault(false) &&
            (update.sizeBytes <= 0L || tempFile.length() < update.sizeBytes)

        // Clean stale APKs/partials from older update attempts to save phone storage
        runCatching {
            updatesDir.listFiles()?.forEach { child ->
                if (!child.isFile) return@forEach
                val keepForResume = canResumeExistingPart &&
                    (child.name == tempFile.name || child.name == tempMetaFile.name)
                if (child.name != finalFile.name && !keepForResume) {
                    child.delete()
                }
            }
        }
        if (!canResumeExistingPart) {
            if (tempFile.exists()) tempFile.delete()
            if (tempMetaFile.exists()) tempMetaFile.delete()
        }
        val existingPartLen = if (canResumeExistingPart && tempFile.exists()) tempFile.length() else 0L
        val minUpdateFreeBytes = 25L * 1024L * 1024L // Reserve space for APK download + Android installer unpack
        val estimatedRemainingApk = if (update.sizeBytes > 0L) {
            (update.sizeBytes - existingPartLen).coerceAtLeast(0L)
        } else {
            0L
        }
        val freeBytesBefore = AuraRepository.queryAllocatableFreeBytesOrNull(context, updatesDir)
        if (freeBytesBefore != null && freeBytesBefore < minUpdateFreeBytes + estimatedRemainingApk) {
            val freeMb = (freeBytesBefore / (1024L * 1024L)).coerceAtLeast(0L)
            return@withLock Result.failure(
                StorageFullException(
                    freeBytes = freeBytesBefore,
                    requiredBytes = minUpdateFreeBytes + estimatedRemainingApk,
                    message = "Storage full (${freeMb} MB free) — free up space before downloading update"
                )
            )
        }
        runCatching { tempMetaFile.writeText(expectedPartSig) }

        val mirrorUrls = buildList {
            add(update.downloadUrl)
            if (update.downloadUrl.equals(CLOUDFLARE_R2_FALLBACK_APK_URL, ignoreCase = true)) {
                add(OFFICIAL_WEBSITE_APK_URL)
            } else if (update.downloadUrl.equals(OFFICIAL_WEBSITE_APK_URL, ignoreCase = true)) {
                add(CLOUDFLARE_R2_FALLBACK_APK_URL)
            }
            val normVer = normalizeVersion(update.versionName)
            if (normVer.isNotBlank() &&
                (update.downloadUrl.equals(OFFICIAL_WEBSITE_APK_URL, ignoreCase = true) ||
                    update.downloadUrl.equals(CLOUDFLARE_R2_FALLBACK_APK_URL, ignoreCase = true))
            ) {
                val editionSlug = if (BuildConfig.ADS_ENABLED) "public_ads" else "personal"
                add("https://github.com/cozgams/AuraStream/releases/download/v$normVer/AuraStream_v${normVer}_${editionSlug}_release.apk")
            }
        }

        val maxAttemptsPerUrl = 3
        var lastError: Throwable? = null

        for ((urlIdx, activeDownloadUrl) in mirrorUrls.withIndex()) {
            if (urlIdx > 0) {
                // Switched to fallback mirror — start fresh so bytes from different sources are never mixed.
                tempFile.delete()
                tempMetaFile.delete()
                runCatching { tempMetaFile.writeText("$activeDownloadUrl|${update.sizeBytes}|$expectedSha") }
            }
            var attempt = 0
            var rangeResetUsed = false

            while (attempt < maxAttemptsPerUrl) {
                currentCoroutineContext().ensureActive()
                val downloadClient = downloadApkClient()
                var existingBytes = if (tempFile.exists() && tempFile.length() > 0L) tempFile.length() else 0L
                val activePartSig = "$activeDownloadUrl|${update.sizeBytes}|$expectedSha"
                if (existingBytes == 0L && !tempMetaFile.exists()) {
                    runCatching { tempMetaFile.writeText(activePartSig) }
                }
                val reqBuilder = Request.Builder()
                    .url(activeDownloadUrl)
                    .header("Accept", "application/vnd.android.package-archive, application/octet-stream")
                    .header("User-Agent", "AuraStream-Android/${BuildConfig.VERSION_NAME}")
                    .get()
                if (existingBytes > 0L) {
                    reqBuilder.header("Range", "bytes=$existingBytes-")
                }
                val call = downloadClient.newCall(reqBuilder.build())
                val finished = AtomicBoolean(false)
                var bodyCancelWatcher: Job? = null
                var mirrorIntegrityFailed = false
                try {
                    val response = suspendCancellableCoroutine<okhttp3.Response> { cont ->
                        cont.invokeOnCancellation { call.cancel() }
                        try {
                            call.enqueue(object : okhttp3.Callback {
                                override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                                    if (cont.isActive) {
                                        cont.resumeWith(Result.failure(e))
                                    }
                                }

                                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                                    if (cont.isActive) {
                                        cont.resume(response) { _, value, _ ->
                                            runCatching { value.close() }
                                        }
                                    } else {
                                        runCatching { response.close() }
                                    }
                                }
                            })
                        } catch (re: java.util.concurrent.RejectedExecutionException) {
                            if (cont.isActive) {
                                cont.resumeWith(
                                    Result.failure(
                                        java.io.IOException("HTTP dispatcher recycled during download attempt", re)
                                    )
                                )
                            }
                        }
                    }
                    val callerJob = currentCoroutineContext()[Job]
                    bodyCancelWatcher = callerJob?.let { parentJob ->
                        CoroutineScope(parentJob).launch(
                            context = Dispatchers.Unconfined,
                            start = CoroutineStart.UNDISPATCHED
                        ) {
                            try {
                                awaitCancellation()
                            } finally {
                                if (!finished.get()) {
                                    call.cancel()
                                }
                            }
                        }
                    }
                    var retryImmediately = false
                    response.use { resp ->
                        if (resp.code == 416 && existingBytes > 0L && !rangeResetUsed) {
                            rangeResetUsed = true
                            tempFile.delete()
                            tempMetaFile.delete()
                            runCatching { tempMetaFile.writeText(activePartSig) }
                            existingBytes = 0L
                            retryImmediately = true
                            return@use
                        }
                        if (resp.code == 416) {
                            tempFile.delete()
                            tempMetaFile.delete()
                        }
                        if (!resp.isSuccessful && resp.code != 206) {
                            throw IllegalStateException("Download failed (HTTP ${resp.code})")
                        }
                        val body = resp.body ?: throw IllegalStateException("Empty APK response")
                        val contentRangeHeader = resp.header("Content-Range")
                        if (resp.code == 206 && existingBytes > 0L && !isMatchingPartialContentRange(contentRangeHeader, existingBytes)) {
                            tempFile.delete()
                            tempMetaFile.delete()
                            if (!rangeResetUsed) {
                                rangeResetUsed = true
                                runCatching { tempMetaFile.writeText(activePartSig) }
                                existingBytes = 0L
                                retryImmediately = true
                                return@use
                            }
                            throw java.io.IOException("Server returned mismatched Content-Range while resuming APK download")
                        }
                        val isAppend = resp.code == 206 && existingBytes > 0L
                        val remainingLen = body.contentLength()
                        val expectedTotalBytes = when {
                            isAppend && remainingLen > 0L -> existingBytes + remainingLen
                            remainingLen > 0L -> remainingLen
                            else -> update.sizeBytes
                        }
                        var downloaded = if (isAppend) existingBytes else 0L
                        val remainingToWrite = if (expectedTotalBytes > 0L) {
                            (expectedTotalBytes - downloaded).coerceAtLeast(0L)
                        } else {
                            0L
                        }
                        val freeBeforeWrite = AuraRepository.queryAllocatableFreeBytesOrNull(context, updatesDir)
                        if (freeBeforeWrite != null && freeBeforeWrite < minUpdateFreeBytes + remainingToWrite) {
                            val freeMb = (freeBeforeWrite / (1024L * 1024L)).coerceAtLeast(0L)
                            throw StorageFullException(
                                freeBytes = freeBeforeWrite,
                                requiredBytes = minUpdateFreeBytes + remainingToWrite,
                                message = "Storage full (${freeMb} MB free) — free up space before downloading update"
                            )
                        }
                        var lastEmitMs = (System.nanoTime() / 1_000_000L) - 150L
                        if (isAppend && expectedTotalBytes > 0L) {
                            val resumePct = ((downloaded * 100L) / expectedTotalBytes).toInt().coerceIn(1, 99)
                            onProgress(downloaded, expectedTotalBytes, resumePct)
                            lastEmitMs = System.nanoTime() / 1_000_000L
                        }

                        body.byteStream().use { input ->
                            FileOutputStream(tempFile, isAppend).use { output ->
                                val buffer = ByteArray(32 * 1024)
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val read = input.read(buffer)
                                    if (read < 0) break
                                    if (read > 0) {
                                        output.write(buffer, 0, read)
                                        downloaded += read
                                        val now = System.nanoTime() / 1_000_000L
                                        if (now - lastEmitMs >= 150L) {
                                            lastEmitMs = now
                                            val pct = if (expectedTotalBytes > 0L) {
                                                ((downloaded * 100L) / expectedTotalBytes).toInt().coerceIn(1, 99)
                                            } else {
                                                0
                                            }
                                            onProgress(downloaded, expectedTotalBytes, pct)
                                        }
                                    }
                                }
                                output.flush()
                            }
                        }

                        if (expectedTotalBytes > 0L && downloaded < expectedTotalBytes) {
                            throw java.io.IOException("Incomplete APK download ($downloaded / $expectedTotalBytes bytes)")
                        }
                        if (!verifyApkPackageMatches(context, tempFile, expectedVersionName = update.versionName)) {
                            tempFile.delete()
                            tempMetaFile.delete()
                            if (!isAppend) mirrorIntegrityFailed = true
                            throw IllegalStateException("Downloaded APK failed integrity or edition check")
                        }
                        if (!verifyApkSha256(tempFile, expectedSha)) {
                            tempFile.delete()
                            tempMetaFile.delete()
                            if (!isAppend) mirrorIntegrityFailed = true
                            throw SecurityException("Downloaded APK SHA-256 checksum mismatch")
                        }
                        if (!tempFile.renameTo(finalFile)) {
                            if (finalFile.exists()) finalFile.delete()
                            if (!tempFile.renameTo(finalFile)) {
                                tempFile.copyTo(finalFile, overwrite = true)
                                tempFile.delete()
                            }
                        }
                        tempMetaFile.delete()
                        val finalSize = finalFile.length()
                        onProgress(finalSize, finalSize, 100)
                        return@withLock Result.success(finalFile)
                    }
                    if (retryImmediately) continue
                    attempt++
                } catch (ce: CancellationException) {
                    call.cancel()
                    throw ce
                } catch (t: Throwable) {
                    call.cancel()
                    currentCoroutineContext().ensureActive()
                    lastError = t
                    if (AuraRepository.isStorageFullException(t)) {
                        tempFile.delete()
                        tempMetaFile.delete()
                        return@withLock Result.failure(t)
                    }
                    // If a fresh full download from this mirror failed integrity/SHA-256 verification,
                    // fail over immediately to the next mirror instead of re-downloading the same stale APK.
                    if (mirrorIntegrityFailed) {
                        break
                    }
                    attempt++
                    if (attempt < maxAttemptsPerUrl) {
                        kotlinx.coroutines.delay(500L * attempt)
                    }
                } finally {
                    finished.set(true)
                    bodyCancelWatcher?.cancel()
                }
            }
        }
        if ((tempFile.exists() && tempFile.length() == 0L) ||
            (lastError?.message?.contains("416") == true)
        ) {
            tempFile.delete()
            tempMetaFile.delete()
        }
        Result.failure(lastError ?: IllegalStateException("APK download failed"))
        }
    }

    fun launchApkInstaller(context: Context, apkFile: File, alreadyVerified: Boolean = false): InstallLaunchResult {
        if (alreadyVerified) {
            if (!apkFile.isFile || apkFile.length() <= 0L) return InstallLaunchResult.FILE_INVALID
        } else if (!verifyApkPackageMatches(context, apkFile)) {
            return InstallLaunchResult.FILE_INVALID
        }
        return runCatching {
            val hostActivity = findActivity(context)?.takeUnless { it.isFinishing || it.isDestroyed }
            val launchContext: Context = hostActivity ?: context.applicationContext
            val needsNewTask = hostActivity == null

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !launchContext.packageManager.canRequestPackageInstalls()) {
                val settingsIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    "package:${launchContext.packageName}".toUri()
                ).apply {
                    if (needsNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                com.aurastream.app.ui.components.ExternalKeySetupTracker.prepareForExternalLaunch(launchContext)
                val openedUnknown = runCatching {
                    launchContext.startActivity(settingsIntent)
                    true
                }.getOrElse {
                    val detailsIntent = Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        "package:${launchContext.packageName}".toUri()
                    ).apply {
                        if (needsNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    runCatching { launchContext.startActivity(detailsIntent); true }.getOrDefault(false)
                }
                if (!openedUnknown) {
                    com.aurastream.app.ui.components.ExternalKeySetupTracker.consumeIfActive()
                    return InstallLaunchResult.FAILED
                }
                return InstallLaunchResult.NEEDS_UNKNOWN_SOURCES_PERMISSION
            }
            val apkUri = FileProvider.getUriForFile(
                launchContext,
                "${launchContext.packageName}.fileprovider",
                apkFile
            )
            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                clipData = ClipData.newRawUri("AuraStream APK", apkUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (needsNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            com.aurastream.app.ui.components.ExternalKeySetupTracker.prepareForExternalLaunch(launchContext)
            val launchedView = runCatching {
                launchContext.startActivity(viewIntent)
                true
            }.getOrDefault(false)
            if (launchedView) return InstallLaunchResult.LAUNCHED

            @Suppress("DEPRECATION")
            val installPackageIntent = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                data = apkUri
                clipData = ClipData.newRawUri("AuraStream APK", apkUri)
                putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (needsNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val launchedInstall = runCatching {
                launchContext.startActivity(installPackageIntent)
                true
            }.getOrDefault(false)
            if (launchedInstall) {
                InstallLaunchResult.LAUNCHED
            } else {
                com.aurastream.app.ui.components.ExternalKeySetupTracker.consumeIfActive()
                InstallLaunchResult.FAILED
            }
        }.getOrDefault(InstallLaunchResult.FAILED)
    }
}
