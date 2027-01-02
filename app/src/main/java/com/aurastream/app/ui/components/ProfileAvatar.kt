package com.aurastream.app.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.MovieFilter
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aurastream.app.R
import com.aurastream.app.ui.theme.LocalAuraColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

enum class ProfileAvatarColorPreset(
    val hex: String,
    val label: String,
    val ringColors: List<Color>,
    val fillColors: List<Color>
) {
    OCEAN(
        hex = "#2563EB",
        label = "Sapphire",
        ringColors = listOf(Color(0xFF60A5FA), Color(0xFF2563EB), Color(0xFF1E3A8A)),
        fillColors = listOf(Color(0xFF1D4ED8), Color(0xFF0F172A))
    ),
    VIOLET(
        hex = "#7C3AED",
        label = "Amethyst",
        ringColors = listOf(Color(0xFFC4B5FD), Color(0xFF7C3AED), Color(0xFF4C1D95)),
        fillColors = listOf(Color(0xFF6D28D9), Color(0xFF1E1B4B))
    ),
    EMERALD(
        hex = "#059669",
        label = "Emerald",
        ringColors = listOf(Color(0xFF6EE7B7), Color(0xFF059669), Color(0xFF064E3B)),
        fillColors = listOf(Color(0xFF047857), Color(0xFF022C22))
    ),
    CORAL(
        hex = "#EA580C",
        label = "Bronze",
        ringColors = listOf(Color(0xFFFDBA74), Color(0xFFEA580C), Color(0xFF7C2D12)),
        fillColors = listOf(Color(0xFFC2410C), Color(0xFF431407))
    ),
    AMBER(
        hex = "#D97706",
        label = "Gold",
        ringColors = listOf(Color(0xFFFDE68A), Color(0xFFD97706), Color(0xFF78350F)),
        fillColors = listOf(Color(0xFFB45309), Color(0xFF451A03))
    ),
    ROSE(
        hex = "#E11D48",
        label = "Crimson",
        ringColors = listOf(Color(0xFFFDA4AF), Color(0xFFE11D48), Color(0xFF881337)),
        fillColors = listOf(Color(0xFFBE123C), Color(0xFF4C0519))
    );

    companion object {
        fun fromHex(raw: String?): ProfileAvatarColorPreset {
            val cleaned = raw.orEmpty().trim()
            return entries.firstOrNull { it.hex.equals(cleaned, ignoreCase = true) }
                ?: when (cleaned.uppercase(Locale.ROOT)) {
                    "#2E7D32" -> EMERALD
                    "#1A73E8", "#0068E6" -> OCEAN
                    else -> OCEAN
                }
        }
    }
}

enum class ProfileAvatarPreset(
    val id: String,
    val label: String,
    val icon: ImageVector?
) {
    STUDIO("preset:studio", "Studio", null),
    INITIALS("preset:initials", "Monogram", null),
    CINEMA("preset:cinema", "Cinema", Icons.Default.MovieFilter),
    STAR("preset:star", "Spark", Icons.Default.AutoAwesome),
    HEADPHONES("preset:headphones", "Audio", Icons.Default.Headphones);

    companion object {
        fun fromAvatarValue(raw: String?): ProfileAvatarPreset? {
            val trimmed = raw.orEmpty().trim()
            if (trimmed.isEmpty()) return STUDIO
            return entries.firstOrNull { it.id.equals(trimmed, ignoreCase = true) }
        }
    }
}

internal fun extractAvatarMonogram(displayName: String): String {
    val words = displayName.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return "A"
    val cleanWords = words.map { word ->
        word.dropWhile { !it.isLetterOrDigit() }.ifEmpty { word }
    }
    return if (cleanWords.size >= 2) {
        "${cleanWords[0].first().uppercaseChar()}${cleanWords[1].first().uppercaseChar()}"
    } else {
        val single = cleanWords[0].filter { it.isLetterOrDigit() }.ifEmpty { cleanWords[0] }
        single.take(2).uppercase(Locale.ROOT)
    }
}

private val localAvatarMemoryCache = android.util.LruCache<String, Bitmap>(8)

private fun localAvatarCacheKey(file: File): String = "${file.absolutePath}:${file.lastModified()}"

internal fun getCachedLocalAvatarBitmap(file: File): Bitmap? {
    val cached = localAvatarMemoryCache.get(localAvatarCacheKey(file))
    return cached?.takeUnless { it.isRecycled }
}

internal fun resolveLocalAvatarFile(avatarSpec: String?): File? {
    val raw = avatarSpec.orEmpty().trim()
    if (raw.isEmpty() || raw.startsWith("preset:", ignoreCase = true)) return null
    val path = raw.removePrefix("file://")
    if (path.split('/', '\\').any { it == ".." }) return null
    val resolved = if (raw.startsWith("file:", ignoreCase = true)) {
        com.aurastream.app.data.AuraRepository.resolveLocalFile(raw)
    } else null
    if (resolved != null) {
        if (resolved.path.split('/', '\\').any { it == ".." }) return null
        return resolved.takeIf { it.exists() && it.isFile && it.length() > 32L }
    }
    val file = File(path)
    return file.takeIf { it.exists() && it.isFile && it.length() > 32L }
}

internal fun decodeLocalAvatarBitmap(file: File, maxSide: Int = 384): Bitmap? {
    if (!file.exists() || !file.isFile || file.length() <= 32L) return null
    val cacheKey = localAvatarCacheKey(file)
    localAvatarMemoryCache.get(cacheKey)?.takeUnless { it.isRecycled }?.let { return it }
    return runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null

        var sampleSize = 1
        val largest = maxOf(bounds.outWidth, bounds.outHeight)
        while ((largest / sampleSize) > maxSide * 2) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        BitmapFactory.decodeFile(file.absolutePath, opts)
            ?.takeUnless { it.isRecycled }
            ?.also { bmp -> localAvatarMemoryCache.put(cacheKey, bmp) }
    }.getOrNull()
}

internal fun applyExifOrientationTransform(bitmap: Bitmap, orientation: Int): Bitmap {
    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
            matrix.setRotate(180f)
            matrix.postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_TRANSPOSE -> {
            matrix.setRotate(90f)
            matrix.postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> {
            matrix.setRotate(-90f)
            matrix.postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(270f)
        else -> return bitmap
    }
    return runCatching {
        Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }.getOrDefault(bitmap)
}

internal fun pruneUnusedAvatarFiles(
    context: Context,
    accountKey: String,
    keepAvatarSpec: String?
) {
    val dir = File(context.applicationContext.filesDir, "avatars")
    if (!dir.exists() || !dir.isDirectory) return
    val safeKey = accountKey.replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "user" }
    val prefix = "avatar_${safeKey}_"
    val keepName = resolveLocalAvatarFile(keepAvatarSpec)?.name
    dir.listFiles()?.forEach { existing ->
        if (existing.isFile && existing.name.startsWith(prefix) && existing.name != keepName) {
            runCatching { existing.delete() }
        }
    }
}

suspend fun savePickedAvatarToLocalFile(
    context: Context,
    sourceUri: Uri,
    accountKey: String,
    preserveAvatarSpec: String? = null
): String? = withContext(Dispatchers.IO) {
    var stagedSourceFile: File? = null
    try {
        val resolver = context.applicationContext.contentResolver
        val dir = File(context.applicationContext.filesDir, "avatars").apply {
            if (exists() && !isDirectory) runCatching { delete() }
            if (!exists()) mkdirs()
        }
        val safeKey = accountKey.replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "user" }
        val prefix = "avatar_${safeKey}_"

        // Copy picked content once into a temporary staging file so EXIF inspection, bounds, and decode share a reliable seekable file
        val maxPickedBytes = 24L * 1024L * 1024L
        val tempIn = File(dir, "${prefix}src_${System.nanoTime()}.tmp")
        stagedSourceFile = tempIn
        val copiedOk = resolver.openInputStream(sourceUri)?.use { input ->
            FileOutputStream(tempIn).use { output ->
                val buf = ByteArray(8192)
                var total = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buf)
                    if (read < 0) break
                    if (read == 0) continue
                    total += read
                    if (total > maxPickedBytes) return@use false
                    output.write(buf, 0, read)
                }
                output.flush()
                total > 32L
            }
        } ?: false
        if (!copiedOk || !tempIn.isFile) return@withContext null

        val orientation = runCatching {
            ExifInterface(tempIn.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(tempIn.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null

        val maxSide = 384
        var sampleSize = 1
        val largest = maxOf(bounds.outWidth, bounds.outHeight)
        while ((largest / sampleSize) > maxSide * 2) {
            sampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(tempIn.absolutePath, decodeOpts)
            ?: return@withContext null

        var oriented: Bitmap = decoded
        var square: Bitmap = decoded
        var scaled: Bitmap = decoded
        try {
            oriented = applyExifOrientationTransform(decoded, orientation)
            val minDim = minOf(oriented.width, oriented.height)
            if (minDim <= 0) return@withContext null
            val startX = ((oriented.width - minDim) / 2).coerceAtLeast(0)
            val startY = ((oriented.height - minDim) / 2).coerceAtLeast(0)
            square = if (oriented.width != oriented.height) {
                Bitmap.createBitmap(oriented, startX, startY, minDim, minDim)
            } else {
                oriented
            }
            scaled = if (square.width > maxSide) {
                Bitmap.createScaledBitmap(square, maxSide, maxSide, true)
            } else {
                square
            }

            val targetFile = File(dir, "${prefix}${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(6)}.jpg")
            val tempFile = File(dir, "${targetFile.name}.tmp")
            val compressedOk = FileOutputStream(tempFile).use { fos ->
                val ok = scaled.compress(Bitmap.CompressFormat.JPEG, 90, fos)
                fos.flush()
                ok
            }
            if (!compressedOk || !tempFile.isFile || tempFile.length() <= 32L) {
                runCatching { tempFile.delete() }
                return@withContext null
            }
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                runCatching { tempFile.delete() }
            }
            if (!targetFile.isFile || targetFile.length() <= 32L) {
                runCatching { targetFile.delete() }
                return@withContext null
            }

            // Preserve the committed avatar while the user is previewing in the sheet so Cancel never blanks out their existing photo
            val preservedFileName = resolveLocalAvatarFile(preserveAvatarSpec)?.name
            dir.listFiles()?.forEach { existing ->
                if (existing.isFile &&
                    existing.name.startsWith(prefix) &&
                    existing.name != targetFile.name &&
                    existing.name != preservedFileName &&
                    !existing.name.endsWith(".tmp")
                ) {
                    runCatching { existing.delete() }
                }
            }
            "file://${targetFile.absolutePath}"
        } finally {
            if (scaled !== square && !scaled.isRecycled) scaled.recycle()
            if (square !== oriented && !square.isRecycled) square.recycle()
            if (oriented !== decoded && !oriented.isRecycled) oriented.recycle()
            if (!decoded.isRecycled) decoded.recycle()
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        null
    } finally {
        stagedSourceFile?.let { file -> runCatching { file.delete() } }
    }
}

@Composable
fun AuraProfileAvatar(
    displayName: String,
    avatarSpec: String,
    avatarColorHex: String,
    modifier: Modifier = Modifier,
    size: Dp = 74.dp,
    showEditBadge: Boolean = false,
    useCameraBadgeIcon: Boolean = false
) {
    val auraColors = LocalAuraColors.current
    val palette = remember(avatarColorHex) { ProfileAvatarColorPreset.fromHex(avatarColorHex) }
    val preset = remember(avatarSpec) { ProfileAvatarPreset.fromAvatarValue(avatarSpec) }
    val monogram = remember(displayName) { extractAvatarMonogram(displayName) }

    val resolvedLocalFile = remember(avatarSpec) { resolveLocalAvatarFile(avatarSpec) }
    var customBitmap by remember(avatarSpec) {
        mutableStateOf<Bitmap?>(resolvedLocalFile?.let { getCachedLocalAvatarBitmap(it) })
    }
    LaunchedEffect(avatarSpec, resolvedLocalFile) {
        val localFile = resolvedLocalFile
        if (localFile != null) {
            val cached = getCachedLocalAvatarBitmap(localFile)
            customBitmap = cached ?: withContext(Dispatchers.IO) {
                decodeLocalAvatarBitmap(localFile)
            }
        } else {
            customBitmap = null
        }
    }

    val ringBrush = remember(palette) {
        Brush.sweepGradient(palette.ringColors + palette.ringColors.first())
    }
    val fillBrush = remember(palette) {
        Brush.linearGradient(palette.fillColors)
    }
    val ringPadding = when {
        size >= 80.dp -> 2.8.dp
        size >= 64.dp -> 2.4.dp
        else -> 1.8.dp
    }
    val gapPadding = when {
        size >= 80.dp -> 2.6.dp
        size >= 64.dp -> 2.2.dp
        else -> 1.6.dp
    }
    val badgeSize = when {
        size >= 80.dp -> 28.dp
        size >= 64.dp -> 24.dp
        else -> 20.dp
    }
    val innerRimColor = Color.White.copy(alpha = if (auraColors.isDark) 0.14f else 0.45f)

    Box(modifier = modifier.size(size)) {
        Surface(
            shape = CircleShape,
            color = Color.Transparent,
            shadowElevation = if (auraColors.isDark) 4.dp else 8.dp,
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape)
                    .background(ringBrush)
                    .padding(ringPadding)
                    .clip(CircleShape)
                    .background(if (auraColors.isDark) auraColors.surface1 else Color.White)
                    .padding(gapPadding)
                    .clip(CircleShape)
                    .border(0.7.dp, innerRimColor, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                val loadedPhoto = customBitmap?.takeUnless { it.isRecycled }
                val loadedImageBitmap = remember(loadedPhoto) { loadedPhoto?.asImageBitmap() }
                when {
                    loadedImageBitmap != null -> {
                        Image(
                            bitmap = loadedImageBitmap,
                            contentDescription = "$displayName avatar",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    preset == ProfileAvatarPreset.STUDIO || preset == null -> {
                        Image(
                            painter = painterResource(id = R.drawable.img_profile_avatar),
                            contentDescription = "$displayName avatar",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    else -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(fillBrush)
                                .drawWithCache {
                                    // Subtle soft top studio sheen for refined depth
                                    val glowRadius = this.size.width * 0.72f
                                    val centerOffset = Offset(this.size.width * 0.30f, this.size.height * 0.20f)
                                    val brush = if (glowRadius > 0f) {
                                        Brush.radialGradient(
                                            colors = listOf(Color.White.copy(alpha = 0.24f), Color.Transparent),
                                            center = centerOffset,
                                            radius = glowRadius
                                        )
                                    } else null
                                    onDrawBehind {
                                        if (brush != null && glowRadius > 0f) {
                                            drawCircle(
                                                brush = brush,
                                                radius = glowRadius,
                                                center = centerOffset
                                            )
                                        }
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            val iconVec = preset.icon
                            if (iconVec != null) {
                                Icon(
                                    imageVector = iconVec,
                                    contentDescription = "$displayName avatar",
                                    tint = Color.White.copy(alpha = 0.96f),
                                    modifier = Modifier.size(size * 0.40f)
                                )
                            } else {
                                Text(
                                    text = monogram,
                                    style = MaterialTheme.typography.titleLarge,
                                    fontSize = (size.value * 0.31f).sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.2.sp,
                                    color = Color.White.copy(alpha = 0.98f)
                                )
                            }
                        }
                    }
                }
            }
        }

        if (showEditBadge) {
            Surface(
                shape = CircleShape,
                color = if (auraColors.isDark) auraColors.surface1 else Color.White,
                shadowElevation = if (auraColors.isDark) 2.dp else 4.dp,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(badgeSize)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(2.dp)
                        .clip(CircleShape)
                        .background(palette.ringColors[1])
                        .border(0.6.dp, Color.White.copy(alpha = 0.40f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (useCameraBadgeIcon) Icons.Default.CameraAlt else Icons.Default.Edit,
                        contentDescription = "Customize avatar",
                        tint = Color.White,
                        modifier = Modifier.size(badgeSize * 0.46f)
                    )
                }
            }
        }
    }
}
