package com.aurastream.app.data

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream

enum class BackupShareTarget(val label: String) {
    ANY("Share"),
    GOOGLE_DRIVE("Google Drive"),
    TELEGRAM("Telegram")
}

@Serializable
data class PortableLibraryBackup(
    val likes: Set<Int> = emptySet(),
    val favs: Set<Int> = emptySet(),
    val watchLater: Set<Int> = emptySet(),
    val follows: Set<Int> = emptySet(),
    val history: List<WatchProgress> = emptyList(),
    val reminders: List<EpisodeReminder> = emptyList(),
    val collections: List<DramaCollection> = emptyList(),
    val libraryUpdatedAtMs: Long = 0L
)

@Serializable
data class PersonalBackupSnapshot(
    val episodeCount: Int = 0,
    val seriesCount: Int = 0,
    val totalBytes: Long = 0L,
    val favCount: Int = 0,
    val historyCount: Int = 0,
    val updatedAtMs: Long = 0L,
    val hasBackupZip: Boolean = false
)

data class PersonalBackupRestoreResult(
    val importedCcCount: Int = 0,
    val importedKeys: List<Pair<Int, Int>> = emptyList(),
    val restoredLibrary: DecodedUserLibrary? = null,
    val sourceLabel: String = ""
)

/**
 * Automatic rolling CC pack + user library (favorites, history, collections, reminders) backup
 * manager designed for seamless Android Google Drive Auto Backup, one-tap Drive / Telegram
 * export, and single-tap restore after reinstalls or phone switches.
 *
 * Zero emojis. Zero secret persistence. All operations stay safe under Offline-Only Mode.
 * This App Created by AAA. All rights reserved.
 */
object PersonalCcBackupManager {

    internal const val BACKUP_DIR_NAME = "cc_backups"
    internal const val AUTO_BACKUP_ZIP_FILENAME = "aurastream-cc-pack.zip"
    internal const val PUBLIC_AUTO_BACKUP_ZIP_FILENAME = "aurastream-public-cc-pack.zip"
    internal const val BACKUP_META_FILENAME = "aurastream_cc_backup_meta.json"

    internal fun publicDownloadsBackupFilename(): String =
        if (AuraSecurityGuard.isPublicRestrictedUi) PUBLIC_AUTO_BACKUP_ZIP_FILENAME else AUTO_BACKUP_ZIP_FILENAME

    private fun publicDownloadsBackupPattern(): String =
        if (AuraSecurityGuard.isPublicRestrictedUi) "aurastream-public-cc-pack (%).zip" else "aurastream-cc-pack (%).zip"
    internal const val MAX_ANDROID_AUTO_BACKUP_BYTES = 18L * 1024L * 1024L

    internal const val GOOGLE_DRIVE_PACKAGE = "com.google.android.apps.docs"
    internal val TELEGRAM_PACKAGES = listOf(
        "org.telegram.messenger",
        "org.telegram.messenger.web",
        "org.thunderdog.challegram"
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val writeLock = Any()

    internal fun backupDir(context: Context): File =
        File(context.applicationContext.filesDir, BACKUP_DIR_NAME)

    private fun safeAccountSuffix(accountKey: String): String {
        val clean = accountKey.trim().replace(Regex("[^a-zA-Z0-9_\\-]"), "_").take(48)
        return if (clean.isEmpty() || clean == "default") "" else "_$clean"
    }

    internal fun autoBackupZipFile(context: Context, accountKey: String = "default"): File {
        val suffix = safeAccountSuffix(accountKey)
        val name = if (suffix.isEmpty()) AUTO_BACKUP_ZIP_FILENAME else "aurastream-cc-pack$suffix.zip"
        return File(backupDir(context), name)
    }

    internal fun backupMetaFile(context: Context, accountKey: String = "default"): File {
        val suffix = safeAccountSuffix(accountKey)
        val name = if (suffix.isEmpty()) BACKUP_META_FILENAME else "aurastream_cc_backup_meta$suffix.json"
        return File(backupDir(context), name)
    }

    private fun isLibraryEffectivelyEmpty(lib: DecodedUserLibrary?): Boolean {
        if (lib == null) return true
        return lib.likes.isEmpty() &&
            lib.favs.isEmpty() &&
            lib.watchLater.isEmpty() &&
            lib.follows.isEmpty() &&
            lib.history.isEmpty() &&
            lib.reminders.isEmpty() &&
            lib.collections.isEmpty()
    }

    internal fun encodeLibraryBackupJson(library: DecodedUserLibrary): ByteArray {
        val portable = PortableLibraryBackup(
            likes = library.likes,
            favs = library.favs,
            watchLater = library.watchLater,
            follows = library.follows,
            history = library.history.take(80),
            reminders = library.reminders.take(80),
            collections = library.collections.take(40),
            libraryUpdatedAtMs = library.libraryUpdatedAtMs
        )
        return json.encodeToString(portable).toByteArray(Charsets.UTF_8)
    }

    internal fun decodeLibraryBackupJson(rawJson: String): DecodedUserLibrary? {
        if (rawJson.isBlank()) return null
        return runCatching {
            val parsed = json.decodeFromString<PortableLibraryBackup>(rawJson)
            DecodedUserLibrary(
                likes = parsed.likes.filter { it > 0 }.toSet(),
                favs = parsed.favs.filter { it > 0 }.toSet(),
                watchLater = parsed.watchLater.filter { it > 0 }.toSet(),
                follows = parsed.follows.filter { it > 0 }.toSet(),
                history = parsed.history.distinctBy { it.id }.take(80),
                reminders = parsed.reminders.distinctBy { it.videoId }.take(80),
                collections = parsed.collections.distinctBy { it.id }.take(40),
                libraryUpdatedAtMs = parsed.libraryUpdatedAtMs.coerceAtLeast(0L)
            )
        }.getOrNull()
    }

    fun readBackupSnapshot(context: Context, accountKey: String = "default"): PersonalBackupSnapshot {
        val appCtx = context.applicationContext
        val zipFile = autoBackupZipFile(appCtx, accountKey)
        val hasZip = zipFile.isFile && zipFile.length() > 22L
        val metaFile = backupMetaFile(appCtx, accountKey)
        val parsed = if (metaFile.isFile) {
            runCatching {
                json.decodeFromString<PersonalBackupSnapshot>(metaFile.readText(Charsets.UTF_8))
            }.getOrNull()
        } else null
        return (parsed ?: PersonalBackupSnapshot()).copy(
            totalBytes = if (hasZip) zipFile.length() else 0L,
            hasBackupZip = hasZip
        )
    }

    fun refreshAutoBackupPack(
        context: Context,
        offlineEpisodeDirs: List<Triple<Int, Int, File>>,
        inMemoryTracks: Collection<EpisodeSubtitleTrack>,
        librarySnapshot: DecodedUserLibrary,
        mirrorToPublicDownloads: Boolean = true,
        accountKey: String = "default"
    ): PersonalBackupSnapshot = synchronized(writeLock) {
        val appCtx = context.applicationContext
        val dir = backupDir(appCtx).apply { mkdirs() }
        val targetZip = autoBackupZipFile(appCtx, accountKey)
        val tmpZip = File(dir, "${targetZip.name}.${System.nanoTime()}.tmp")

        val hasAnyLibraryData = !isLibraryEffectivelyEmpty(librarySnapshot)
        val priorityVideoIds = buildSet {
            addAll(librarySnapshot.favs)
            addAll(librarySnapshot.watchLater)
            librarySnapshot.history.forEach { add(it.id) }
            librarySnapshot.collections.forEach { col -> addAll(col.videoIds) }
        }
        val extraEntries = if (hasAnyLibraryData) {
            mapOf(VoiceSubtitleEngine.LIBRARY_BACKUP_ENTRY_NAME to encodeLibraryBackupJson(librarySnapshot))
        } else {
            emptyMap()
        }

        val exportRes = runCatching {
            tmpZip.outputStream().use { out ->
                VoiceSubtitleEngine.exportSubtitlePackToOutputStream(
                    context = appCtx,
                    outputStream = out,
                    offlineEpisodeDirs = offlineEpisodeDirs,
                    inMemoryTracks = inMemoryTracks,
                    extraEntries = extraEntries,
                    priorityVideoIds = priorityVideoIds,
                    maxTotalBytes = MAX_ANDROID_AUTO_BACKUP_BYTES
                )
            }
        }.getOrElse { VoiceSubtitleEngine.BulkSubtitleExportResult(0, 0, -1L) }

        // Guard: NEVER overwrite an existing internal or public Downloads backup with an empty pack
        // (prevents reinstall / fresh account switch from destroying or shadowing the user's real backup).
        val hasMeaningfulPayload = exportRes.exportedCount > 0 || hasAnyLibraryData
        var movedOrReplaced = false
        if (hasMeaningfulPayload && exportRes.totalBytes > 0L && tmpZip.isFile && tmpZip.length() > 22L) {
            movedOrReplaced = tmpZip.renameTo(targetZip) || runCatching {
                val backupExisting = if (targetZip.exists()) File(dir, "${targetZip.name}.prev") else null
                if (backupExisting != null) {
                    if (backupExisting.exists()) backupExisting.delete()
                    targetZip.renameTo(backupExisting)
                }
                val copied = runCatching {
                    tmpZip.copyTo(targetZip, overwrite = true)
                    true
                }.getOrDefault(false)
                if (!copied && backupExisting?.isFile == true && !targetZip.exists()) {
                    backupExisting.renameTo(targetZip)
                }
                backupExisting?.let { if (it.exists()) runCatching { it.delete() } }
                copied && targetZip.isFile && targetZip.length() > 22L
            }.getOrDefault(false)
            if (tmpZip.exists()) runCatching { tmpZip.delete() }
            if (movedOrReplaced && mirrorToPublicDownloads) {
                mirrorPackToPublicDownloadsQuietly(appCtx, targetZip)
            }
        } else {
            if (tmpZip.exists()) runCatching { tmpZip.delete() }
        }

        val nowMs = System.currentTimeMillis()
        val hasZipNow = targetZip.isFile && targetZip.length() > 22L
        val priorSnapshot = if (!movedOrReplaced && hasZipNow) readBackupSnapshot(appCtx, accountKey) else null
        val snapshot = PersonalBackupSnapshot(
            episodeCount = if (priorSnapshot != null && priorSnapshot.episodeCount > 0) {
                priorSnapshot.episodeCount
            } else {
                exportRes.exportedCount.coerceAtLeast(0)
            },
            seriesCount = if (priorSnapshot != null && priorSnapshot.seriesCount > 0) {
                priorSnapshot.seriesCount
            } else {
                exportRes.seriesCount.coerceAtLeast(0)
            },
            totalBytes = if (hasZipNow) targetZip.length() else 0L,
            favCount = if (movedOrReplaced) librarySnapshot.favs.size else (priorSnapshot?.favCount ?: librarySnapshot.favs.size),
            historyCount = if (movedOrReplaced) librarySnapshot.history.size else (priorSnapshot?.historyCount ?: librarySnapshot.history.size),
            updatedAtMs = if (movedOrReplaced && hasZipNow) nowMs else (priorSnapshot?.updatedAtMs ?: 0L),
            hasBackupZip = hasZipNow
        )
        if (movedOrReplaced || hasZipNow) {
            runCatching {
                backupMetaFile(appCtx, accountKey).writeText(json.encodeToString(snapshot), Charsets.UTF_8)
            }
        }
        snapshot
    }

    private fun mirrorPackToPublicDownloadsQuietly(context: Context, sourceZip: File) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || !sourceZip.isFile || sourceZip.length() <= 0L) return
        runCatching {
            val resolver = context.contentResolver
            val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/AuraStream/"
            val backupName = publicDownloadsBackupFilename()
            val backupPattern = publicDownloadsBackupPattern()
            var exactUri: Uri? = null
            val duplicateUris = mutableListOf<Uri>()
            resolver.query(
                collection,
                arrayOf(MediaStore.Downloads._ID, MediaStore.MediaColumns.DISPLAY_NAME),
                "(${MediaStore.MediaColumns.DISPLAY_NAME} = ? OR ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?) AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
                arrayOf(backupName, backupPattern, relativePath),
                "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val uri = Uri.withAppendedPath(collection, cursor.getLong(0).toString())
                    val name = cursor.getString(1)
                    if (name == backupName && exactUri == null) {
                        exactUri = uri
                    } else {
                        duplicateUris.add(uri)
                    }
                }
            }

            val hasHeadroom = runCatching {
                android.os.StatFs(Environment.getExternalStorageDirectory().path).availableBytes >=
                    sourceZip.length() + 128L * 1024L
            }.getOrDefault(true)
            if (!hasHeadroom) return

            fun copyZipTo(uri: Uri): Boolean {
                val outStream = runCatching { resolver.openOutputStream(uri, "wt") }.getOrNull() ?: return false
                return try {
                    outStream.use { out ->
                        FileInputStream(sourceZip).use { input ->
                            input.copyTo(out)
                        }
                        out.flush()
                    }
                    true
                } catch (_: Throwable) {
                    false
                }
            }

            // Prefer overwriting the canonical row in-place so Android MediaStore never auto-renames to "(1)".
            // Never delete an existing backup before a replacement row is completely written and finalized.
            val existingUri = exactUri
            val reused = existingUri != null && copyZipTo(existingUri)
            val targetUri = if (reused && existingUri != null) {
                existingUri
            } else {
                val inserted = resolver.insert(
                    collection,
                    ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, backupName)
                        put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                ) ?: return
                val outStream = runCatching { resolver.openOutputStream(inserted, "w") }.getOrNull()
                if (outStream == null) {
                    runCatching { resolver.delete(inserted, null, null) }
                    return
                }
                try {
                    outStream.use { out ->
                        FileInputStream(sourceZip).use { input ->
                            input.copyTo(out)
                        }
                        out.flush()
                    }
                    resolver.update(
                        inserted,
                        ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                        null,
                        null
                    )
                } catch (t: Throwable) {
                    runCatching { resolver.delete(inserted, null, null) }
                    throw t
                }
                if (existingUri != null && existingUri != inserted) {
                    runCatching { resolver.delete(existingUri, null, null) }
                }
                inserted
            }

            for (dupUri in duplicateUris) {
                if (dupUri != targetUri) {
                    runCatching { resolver.delete(dupUri, null, null) }
                }
            }
        }
    }

    fun restoreFromLocalBackupSources(context: Context, accountKey: String = "default"): PersonalBackupRestoreResult {
        val appCtx = context.applicationContext
        val internalCandidates = listOf(
            autoBackupZipFile(appCtx, accountKey),
            autoBackupZipFile(appCtx, "default")
        ).distinctBy { it.absolutePath }
        for (internalZip in internalCandidates) {
            if (internalZip.isFile && internalZip.length() > 22L) {
                val importRes = runCatching {
                    internalZip.inputStream().use { VoiceSubtitleEngine.importSubtitlesFromZipInputStream(appCtx, it) }
                }.getOrDefault(VoiceSubtitleEngine.BulkSubtitleImportResult(0, 0))
                val libJson = runCatching {
                    internalZip.inputStream().use { VoiceSubtitleEngine.readLibraryBackupJsonFromZipInputStream(it) }
                }.getOrNull()
                val lib = libJson?.let { decodeLibraryBackupJson(it) }
                if (importRes.importedCount > 0 || !isLibraryEffectivelyEmpty(lib)) {
                    return PersonalBackupRestoreResult(
                        importedCcCount = importRes.importedCount,
                        importedKeys = importRes.importedKeys,
                        restoredLibrary = lib.takeUnless { isLibraryEffectivelyEmpty(it) },
                        sourceLabel = "Auto-Backup"
                    )
                }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            for (downloadUri in findPublicDownloadsBackupUris(appCtx)) {
                val importRes = runCatching {
                    appCtx.contentResolver.openInputStream(downloadUri)?.use {
                        VoiceSubtitleEngine.importSubtitlesFromZipInputStream(appCtx, it)
                    }
                }.getOrNull() ?: VoiceSubtitleEngine.BulkSubtitleImportResult(0, 0)
                val libJson = runCatching {
                    appCtx.contentResolver.openInputStream(downloadUri)?.use {
                        VoiceSubtitleEngine.readLibraryBackupJsonFromZipInputStream(it)
                    }
                }.getOrNull()
                val lib = libJson?.let { decodeLibraryBackupJson(it) }
                if (importRes.importedCount > 0 || !isLibraryEffectivelyEmpty(lib)) {
                    return PersonalBackupRestoreResult(
                        importedCcCount = importRes.importedCount,
                        importedKeys = importRes.importedKeys,
                        restoredLibrary = lib.takeUnless { isLibraryEffectivelyEmpty(it) },
                        sourceLabel = "Downloads"
                    )
                }
            }
        }
        return PersonalBackupRestoreResult()
    }

    private fun findPublicDownloadsBackupUris(context: Context): List<Uri> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return emptyList()
        return runCatching {
            val resolver = context.contentResolver
            val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/AuraStream/"
            val backupName = publicDownloadsBackupFilename()
            val backupPattern = publicDownloadsBackupPattern()
            val out = mutableListOf<Uri>()
            resolver.query(
                collection,
                arrayOf(MediaStore.Downloads._ID),
                "(${MediaStore.MediaColumns.DISPLAY_NAME} = ? OR ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?) AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
                arrayOf(backupName, backupPattern, relativePath),
                "${MediaStore.MediaColumns.DATE_MODIFIED} DESC, ${MediaStore.Downloads._ID} DESC"
            )?.use { cursor ->
                while (cursor.moveToNext() && out.size < 8) {
                    out.add(Uri.withAppendedPath(collection, cursor.getLong(0).toString()))
                }
            }
            out
        }.getOrDefault(emptyList())
    }

    fun findInstalledTargetPackage(
        context: Context,
        target: BackupShareTarget,
        mimeType: String = "*/*"
    ): String? {
        val candidates = when (target) {
            BackupShareTarget.GOOGLE_DRIVE -> listOf(GOOGLE_DRIVE_PACKAGE)
            BackupShareTarget.TELEGRAM -> TELEGRAM_PACKAGES
            BackupShareTarget.ANY -> return null
        }
        val pm = context.applicationContext.packageManager
        for (pkg in candidates) {
            val canHandle = runCatching {
                pm.getPackageInfo(pkg, 0)
                val probe = Intent(Intent.ACTION_SEND).apply {
                    type = mimeType
                    setPackage(pkg)
                }
                pm.resolveActivity(probe, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY) != null
            }.getOrDefault(false)
            if (canHandle) return pkg
        }
        return null
    }

    fun shareFileWithTarget(
        context: Context,
        file: File,
        mimeType: String,
        title: String,
        target: BackupShareTarget = BackupShareTarget.ANY,
        subject: String = file.name
    ): Boolean {
        if (!file.isFile || file.length() <= 0L) return false
        return runCatching {
            val appCtx = context.applicationContext
            val authority = "${appCtx.packageName}.fileprovider"
            val contentUri = FileProvider.getUriForFile(appCtx, authority, file)
            val sharedClip = android.content.ClipData.newRawUri(subject, contentUri)
            val baseIntent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                clipData = sharedClip
                putExtra(Intent.EXTRA_STREAM, contentUri)
                putExtra(Intent.EXTRA_SUBJECT, subject)
                putExtra(Intent.EXTRA_TEXT, subject)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val targetPkg = findInstalledTargetPackage(appCtx, target, mimeType)
            val launchIntent = if (targetPkg != null) {
                baseIntent.setPackage(targetPkg).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            } else {
                Intent.createChooser(baseIntent, title).apply {
                    clipData = sharedClip
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            appCtx.startActivity(launchIntent)
            true
        }.getOrDefault(false)
    }
}
