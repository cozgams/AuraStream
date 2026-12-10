package com.aurastream.app.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import androidx.compose.ui.draw.drawBehind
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

enum class ProfileAvatarColorPreset(
    val hex: String,
    val label: String,
    val ringColors: List<Color>,
    val fillColors: List<Color>
) {
    OCEAN(
        hex = "#2563EB",
        label = "Ocean",
        ringColors = listOf(Color(0xFF38BDF8), Color(0xFF2563EB), Color(0xFF6366F1)),
        fillColors = listOf(Color(0xFF0EA5E9), Color(0xFF2563EB))
    ),
    VIOLET(
        hex = "#7C3AED",
        label = "Violet",
        ringColors = listOf(Color(0xFFA78BFA), Color(0xFF7C3AED), Color(0xFFEC4899)),
        fillColors = listOf(Color(0xFF8B5CF6), Color(0xFFEC4899))
    ),
    EMERALD(
        hex = "#059669",
        label = "Emerald",
        ringColors = listOf(Color(0xFF34D399), Color(0xFF10B981), Color(0xFF0EA5E9)),
        fillColors = listOf(Color(0xFF10B981), Color(0xFF0D9488))
    ),
    CORAL(
        hex = "#EA580C",
        label = "Coral",
        ringColors = listOf(Color(0xFFFB923C), Color(0xFFF97316), Color(0xFFEC4899)),
        fillColors = listOf(Color(0xFFF97316), Color(0xFFE11D48))
    ),
    AMBER(
        hex = "#D97706",
        label = "Gold",
        ringColors = listOf(Color(0xFFFBBF24), Color(0xFFF59E0B), Color(0xFFEA580C)),
        fillColors = listOf(Color(0xFFF59E0B), Color(0xFFD97706))
    ),
    ROSE(
        hex = "#E11D48",
        label = "Rose",
        ringColors = listOf(Color(0xFFFB7185), Color(0xFFE11D48), Color(0xFF8B5CF6)),
        fillColors = listOf(Color(0xFFF43F5E), Color(0xFF8B5CF6))
    );

    companion object {
        fun fromHex(raw: String?): ProfileAvatarColorPreset {
            val cleaned = raw.orEmpty().trim()
            return entries.firstOrNull { it.hex.equals(cleaned, ignoreCase = true) }
                ?: when (cleaned.uppercase()) {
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
    STUDIO("preset:studio", "3D Studio", null),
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
    return if (words.size >= 2) {
        "${words[0].first().uppercaseChar()}${words[1].first().uppercaseChar()}"
    } else {
        words[0].take(2).uppercase()
    }
}

internal fun resolveLocalAvatarFile(avatarSpec: String?): File? {
    val raw = avatarSpec.orEmpty().trim()
    if (raw.isEmpty() || raw.startsWith("preset:", ignoreCase = true)) return null
    val path = raw.removePrefix("file://")
    val file = File(path)
    return file.takeIf { it.exists() && it.isFile && it.length() > 32L }
}

internal fun decodeLocalAvatarBitmap(file: File, maxSide: Int = 384): Bitmap? {
    if (!file.exists() || !file.isFile || file.length() <= 32L) return null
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
        BitmapFactory.decodeFile(file.absolutePath, opts)?.takeUnless { it.isRecycled }
    }.getOrNull()
}

suspend fun savePickedAvatarToLocalFile(
    context: Context,
    sourceUri: Uri,
    accountKey: String
): String? = withContext(Dispatchers.IO) {
    runCatching {
        val resolver = context.applicationContext.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(sourceUri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null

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
        val decoded = resolver.openInputStream(sourceUri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        } ?: return@runCatching null

        var square: Bitmap = decoded
        var scaled: Bitmap = decoded
        try {
            val minDim = minOf(decoded.width, decoded.height)
            if (minDim <= 0) return@runCatching null
            val startX = ((decoded.width - minDim) / 2).coerceAtLeast(0)
            val startY = ((decoded.height - minDim) / 2).coerceAtLeast(0)
            square = if (decoded.width != decoded.height) {
                Bitmap.createBitmap(decoded, startX, startY, minDim, minDim)
            } else {
                decoded
            }
            scaled = if (square.width > maxSide) {
                Bitmap.createScaledBitmap(square, maxSide, maxSide, true)
            } else {
                square
            }

            val dir = File(context.applicationContext.filesDir, "avatars").apply {
                if (exists() && !isDirectory) runCatching { delete() }
                if (!exists()) mkdirs()
            }
            val safeKey = accountKey.replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "user" }
            val prefix = "avatar_${safeKey}_"
            val targetFile = File(dir, "${prefix}${System.currentTimeMillis()}.jpg")
            val tempFile = File(dir, "${targetFile.name}.tmp")
            val compressedOk = FileOutputStream(tempFile).use { fos ->
                val ok = scaled.compress(Bitmap.CompressFormat.JPEG, 90, fos)
                fos.flush()
                ok
            }
            if (!compressedOk || !tempFile.isFile || tempFile.length() <= 32L) {
                runCatching { tempFile.delete() }
                return@runCatching null
            }
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                runCatching { tempFile.delete() }
            }
            if (!targetFile.isFile || targetFile.length() <= 32L) {
                runCatching { targetFile.delete() }
                return@runCatching null
            }

            // Remove older avatar images for this account only after the new file is safely committed
            dir.listFiles()?.forEach { existing ->
                if (existing.isFile && existing.name.startsWith(prefix) && existing.name != targetFile.name) {
                    runCatching { existing.delete() }
                }
            }
            "file://${targetFile.absolutePath}"
        } finally {
            if (scaled !== square && !scaled.isRecycled) scaled.recycle()
            if (square !== decoded && !square.isRecycled) square.recycle()
            if (!decoded.isRecycled) decoded.recycle()
        }
    }.getOrNull()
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

    var customBitmap by remember(avatarSpec) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(avatarSpec) {
        val localFile = resolveLocalAvatarFile(avatarSpec)
        customBitmap = if (localFile != null) {
            withContext(Dispatchers.IO) {
                decodeLocalAvatarBitmap(localFile)
            }
        } else {
            null
        }
    }

    val ringBrush = remember(palette) {
        Brush.sweepGradient(palette.ringColors + palette.ringColors.first())
    }
    val fillBrush = remember(palette) {
        Brush.linearGradient(palette.fillColors)
    }
    val ringPadding = if (size >= 64.dp) 3.dp else 2.2.dp
    val gapPadding = if (size >= 64.dp) 2.5.dp else 1.8.dp
    val badgeSize = if (size >= 64.dp) 24.dp else 20.dp

    Box(modifier = modifier.size(size)) {
        Surface(
            shape = CircleShape,
            color = Color.Transparent,
            shadowElevation = if (auraColors.isDark) 2.dp else 6.dp,
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape)
                    .background(ringBrush)
                    .padding(ringPadding)
                    .clip(CircleShape)
                    .background(if (auraColors.isDark) auraColors.background else Color.White)
                    .padding(gapPadding)
                    .clip(CircleShape),
                contentAlignment = Alignment.Center
            ) {
                val loadedPhoto = customBitmap?.takeUnless { it.isRecycled }
                when {
                    loadedPhoto != null -> {
                        Image(
                            bitmap = loadedPhoto.asImageBitmap(),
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
                                .drawBehind {
                                    // Subtle top-left specular glow for luminous depth
                                    val glowRadius = this.size.width * 0.65f
                                    if (glowRadius > 0f) {
                                        drawCircle(
                                            brush = Brush.radialGradient(
                                                colors = listOf(Color.White.copy(alpha = 0.34f), Color.Transparent),
                                                center = Offset(this.size.width * 0.28f, this.size.height * 0.24f),
                                                radius = glowRadius
                                            ),
                                            radius = glowRadius,
                                            center = Offset(this.size.width * 0.28f, this.size.height * 0.24f)
                                        )
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            val iconVec = preset.icon
                            if (iconVec != null) {
                                Icon(
                                    imageVector = iconVec,
                                    contentDescription = "$displayName avatar",
                                    tint = Color.White,
                                    modifier = Modifier.size(size * 0.42f)
                                )
                            } else {
                                Text(
                                    text = monogram,
                                    style = MaterialTheme.typography.titleLarge,
                                    fontSize = (size.value * 0.33f).sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    letterSpacing = 0.5.sp,
                                    color = Color.White
                                )
                            }
                        }
                    }
                }
            }
        }

        if (showEditBadge) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(badgeSize)
                    .clip(CircleShape)
                    .background(if (auraColors.isDark) auraColors.background else Color.White)
                    .padding(2.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(CircleShape)
                        .background(palette.fillColors.first())
                        .border(0.5.dp, Color.White.copy(alpha = 0.45f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (useCameraBadgeIcon) Icons.Default.CameraAlt else Icons.Default.Edit,
                        contentDescription = "Customize avatar",
                        tint = Color.White,
                        modifier = Modifier.size(badgeSize * 0.50f)
                    )
                }
            }
        }
    }
}
