package com.aurastream.app.ui.components

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aurastream.app.data.AesImageDecryptor
import com.aurastream.app.data.AuraApiClient
import com.aurastream.app.data.RankItem
import com.aurastream.app.data.VideoCard
import com.aurastream.app.data.WatchProgress
import com.aurastream.app.ui.theme.JetBrainsMono
import com.aurastream.app.ui.theme.LocalAuraColors
import java.util.Locale
import kotlin.math.abs

private val POSTER_GRADIENTS_LIGHT = listOf(
    listOf(Color(0xFFE8F1FF), Color(0xFFD6E6FF), Color(0xFFC2DCFF)),
    listOf(Color(0xFFEEEBFF), Color(0xFFE0DAFF), Color(0xFFD0C7FF)),
    listOf(Color(0xFFE3F9F1), Color(0xFFC9F2E3), Color(0xFFB0E8D4)),
    listOf(Color(0xFFFFF0E5), Color(0xFFFFE2CC), Color(0xFFFFD1B3)),
    listOf(Color(0xFFFFEBF3), Color(0xFFFFD6E7), Color(0xFFFFC2DB)),
    listOf(Color(0xFFE5F6FF), Color(0xFFCCEBFD), Color(0xFFB3DFF9))
)

private val POSTER_GRADIENTS_DARK = listOf(
    listOf(Color(0xFF1A2A3A), Color(0xFF243B55), Color(0xFF16222E)),
    listOf(Color(0xFF231F3D), Color(0xFF352D63), Color(0xFF1C1830)),
    listOf(Color(0xFF19352B), Color(0xFF244C3D), Color(0xFF132620)),
    listOf(Color(0xFF381E2B), Color(0xFF54283E), Color(0xFF26141D))
)

@Composable
fun DecryptingCoverImage(
    coverUrl: String,
    title: String,
    modifier: Modifier = Modifier,
    seedId: Int = title.hashCode(),
    maxDecodeDimensionPx: Int = 480,
    showPlaceholderOverlay: Boolean = true
) {
    val resolvedUrl = remember(coverUrl, AuraApiClient.currentBase) {
        AuraApiClient.resolveMediaUrl(coverUrl)
    }
    var bitmap by remember(resolvedUrl) {
        mutableStateOf(AesImageDecryptor.getCachedBitmap(resolvedUrl))
    }
    var isLoading by remember(resolvedUrl) {
        mutableStateOf(bitmap == null && resolvedUrl.startsWith("http"))
    }

    LaunchedEffect(resolvedUrl, maxDecodeDimensionPx) {
        if (bitmap == null && resolvedUrl.startsWith("http")) {
            isLoading = true
            bitmap = AesImageDecryptor.loadBitmap(resolvedUrl, maxDecodeDimensionPx)
            isLoading = false
        } else {
            isLoading = false
        }
    }

    val imageBitmap = remember(bitmap) { bitmap?.asImageBitmap() }
    val auraColors = LocalAuraColors.current
    val gradientPool = if (auraColors.isDark) POSTER_GRADIENTS_DARK else POSTER_GRADIENTS_LIGHT
    val palette = gradientPool[abs(seedId) % gradientPool.size]

    Box(
        modifier = modifier.background(Brush.verticalGradient(palette))
    ) {
        if (imageBitmap != null) {
            Image(
                bitmap = imageBitmap,
                contentDescription = title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else if (showPlaceholderOverlay) {
            // Lightweight static cinema placeholder (avoids running N concurrent infinite animations during fast scrolling)
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(
                            if (auraColors.isDark) {
                                Color.White.copy(alpha = if (isLoading) 0.18f else 0.14f)
                            } else {
                                Color.White.copy(alpha = 0.82f)
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        tint = if (auraColors.isDark) Color.White.copy(alpha = 0.85f) else auraColors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = title.take(26),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (auraColors.isDark) Color.White.copy(alpha = 0.88f) else auraColors.textPrimary,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
fun ShimmerPosterSkeletonRow(
    count: Int = 3,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    val transition = rememberInfiniteTransition(label = "skeleton_pulse")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.72f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850),
            repeatMode = RepeatMode.Reverse
        ),
        label = "skeleton_alpha"
    )
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        repeat(count) {
            Column(modifier = Modifier.weight(1f)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(0.72f)
                        .clip(RoundedCornerShape(16.dp))
                        .background(auraColors.surface2.copy(alpha = alpha))
                )
                Spacer(modifier = Modifier.height(8.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.78f)
                        .height(12.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(auraColors.surface2.copy(alpha = alpha))
                )
                Spacer(modifier = Modifier.height(5.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.52f)
                        .height(10.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(auraColors.surface2.copy(alpha = alpha * 0.8f))
                )
            }
        }
    }
}

@Composable
fun ShimmerRankSkeletonList(
    count: Int = 5,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    val transition = rememberInfiniteTransition(label = "rank_skeleton_pulse")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.72f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850),
            repeatMode = RepeatMode.Reverse
        ),
        label = "rank_skeleton_alpha"
    )
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        repeat(count) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(auraColors.surface1)
                    .border(0.8.dp, auraColors.borderSubtle, RoundedCornerShape(14.dp))
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(auraColors.surface2.copy(alpha = alpha))
                )
                Spacer(modifier = Modifier.width(10.dp))
                Box(
                    modifier = Modifier
                        .width(54.dp)
                        .height(72.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(auraColors.surface2.copy(alpha = alpha))
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.75f)
                            .height(13.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(auraColors.surface2.copy(alpha = alpha))
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.50f)
                            .height(10.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(auraColors.surface2.copy(alpha = alpha * 0.85f))
                    )
                }
            }
        }
    }
}

@Composable
fun DramaPosterCard(
    video: VideoCard,
    isSaved: Boolean,
    onClick: () -> Unit,
    onToggleSave: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    Column(
        modifier = modifier
            .clickable(onClick = onClick)
            .testTag("poster_card_${video.id}")
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.72f)
                .clip(RoundedCornerShape(16.dp))
                .background(auraColors.surface1)
                .border(0.8.dp, auraColors.borderSubtle, RoundedCornerShape(16.dp))
        ) {
            DecryptingCoverImage(
                coverUrl = video.cover,
                title = video.title,
                seedId = video.id,
                modifier = Modifier.fillMaxSize()
            )

            // Cinema top & bottom depth scrims only in Dark Theme; Light Theme keeps posters bright and unshadowed
            if (auraColors.isDark) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(46.dp)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Black.copy(alpha = 0.42f), Color.Transparent)
                            )
                        )
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(64.dp)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.62f))
                            )
                        )
                )
            }

            val badgeBg = if (auraColors.isDark) Color(0xB8090C12) else Color(0xF2FFFFFF)
            val badgeBorder = if (auraColors.isDark) Color.White.copy(alpha = 0.18f) else auraColors.borderSubtle
            val badgeFg = if (auraColors.isDark) Color.White else auraColors.textPrimary

            // Top-left frosted pill: Episode count
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(7.dp)
                    .clip(RoundedCornerShape(50))
                    .background(badgeBg)
                    .border(0.6.dp, badgeBorder, RoundedCornerShape(50))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(
                    text = "${video.episodeCount} Eps",
                    fontFamily = JetBrainsMono,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = badgeFg
                )
            }

            // Top-right frosted pill: Save star + real Score (only shown when upstream supplies score > 0)
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(7.dp)
                    .clip(RoundedCornerShape(50))
                    .background(if (isSaved) auraColors.accent else badgeBg)
                    .border(
                        0.6.dp,
                        if (isSaved) auraColors.accent else badgeBorder,
                        RoundedCornerShape(50)
                    )
                    .clickable(enabled = onToggleSave != null) { onToggleSave?.invoke() }
                    .padding(horizontal = 7.dp, vertical = 3.dp)
                    .testTag("save_poster_${video.id}"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Icon(
                    imageVector = if (isSaved) Icons.Default.Star else Icons.Outlined.StarBorder,
                    contentDescription = if (isSaved) "Saved" else "Save",
                    tint = if (isSaved) Color(0xFFFFE57F) else Color(0xFFD97706),
                    modifier = Modifier.size(12.dp)
                )
                if (video.score > 0.0) {
                    Text(
                        text = String.format(Locale.US, "%.1f", video.score),
                        fontFamily = JetBrainsMono,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isSaved) Color.White else badgeFg
                    )
                }
            }

            // Subtle bottom-right play badge
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp)
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(if (auraColors.isDark) Color(0x9E090C12) else Color(0xF2FFFFFF))
                    .border(
                        0.7.dp,
                        if (auraColors.isDark) Color.White.copy(alpha = 0.28f) else auraColors.borderSubtle,
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = null,
                    tint = if (auraColors.isDark) Color.White else auraColors.accent,
                    modifier = Modifier.size(15.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = video.title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = auraColors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = video.tags.take(2).joinToString(" · ").ifBlank { "Short Drama" },
            style = MaterialTheme.typography.bodySmall,
            color = auraColors.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun RankRowItem(
    item: RankItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    val badgeBg = when (item.rank) {
        1 -> Color(0x28F59E0B)
        2 -> Color(0x2464748B)
        3 -> Color(0x24D97706)
        else -> auraColors.surface2
    }
    val badgeFg = when (item.rank) {
        1 -> Color(0xFFD97706)
        2 -> if (auraColors.isDark) Color(0xFFCBD5E1) else Color(0xFF475569)
        3 -> Color(0xFFB45309)
        else -> auraColors.textSecondary
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(auraColors.surface1)
            .border(0.8.dp, auraColors.borderSubtle, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(10.dp)
            .testTag("rank_row_${item.videoId}"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(26.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(badgeBg),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = item.rank.toString(),
                fontFamily = JetBrainsMono,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
                color = badgeFg
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        DecryptingCoverImage(
            coverUrl = item.cover,
            title = item.title,
            seedId = item.videoId,
            modifier = Modifier
                .width(54.dp)
                .height(72.dp)
                .clip(RoundedCornerShape(9.dp))
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleMedium,
                color = auraColors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = "${item.cateName} · ${item.episodeCount} Episodes",
                style = MaterialTheme.typography.bodySmall,
                color = auraColors.textSecondary
            )
            Spacer(modifier = Modifier.height(5.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Row(
                    modifier = Modifier.weight(1f, fill = false),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    item.tags.take(2).forEach { tag ->
                        Text(
                            text = "#$tag",
                            style = MaterialTheme.typography.labelSmall,
                            color = auraColors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .clip(RoundedCornerShape(5.dp))
                                .background(auraColors.surface2)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                if (item.score > 0.0) {
                    Text(
                        text = String.format(Locale.US, "%.1f", item.score),
                        fontFamily = JetBrainsMono,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                        color = Color.White,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(auraColors.accent)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
        }
        val metricCount = if (item.metricValue > 0) item.metricValue else item.playCount
        if (metricCount > 0) {
            Spacer(modifier = Modifier.width(8.dp))
            val metricLabel = when {
                metricCount >= 1_000_000 -> String.format(Locale.US, "%.1fM", metricCount / 1_000_000.0)
                metricCount >= 1_000 -> "${metricCount / 1_000}K"
                else -> metricCount.toString()
            }
            Text(
                text = metricLabel,
                fontFamily = JetBrainsMono,
                fontSize = 11.sp,
                color = auraColors.textMuted
            )
        }
    }
}

@Composable
fun ContinueWatchingBar(
    history: List<WatchProgress>,
    onResume: (WatchProgress) -> Unit,
    modifier: Modifier = Modifier
) {
    if (history.isEmpty()) return
    val latest = history.first()
    val auraColors = LocalAuraColors.current
    val pct = ((latest.t.toFloat() / latest.dur.coerceAtLeast(1).toFloat()) * 100f).toInt().coerceIn(5, 98)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(auraColors.surface1)
            .border(0.8.dp, auraColors.borderSubtle, RoundedCornerShape(14.dp))
            .clickable { onResume(latest) }
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag("continue_watching_bar"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        DecryptingCoverImage(
            coverUrl = latest.cover,
            title = latest.title,
            seedId = latest.id,
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(9.dp))
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Continue Watching · Ep ${latest.ep}",
                style = MaterialTheme.typography.labelMedium,
                color = auraColors.accent
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = latest.title,
                style = MaterialTheme.typography.titleSmall,
                color = auraColors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(5.dp))
            LinearProgressIndicator(
                progress = { pct / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp)),
                color = auraColors.accent,
                trackColor = auraColors.surface3
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(auraColors.accent),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.PlayArrow,
                contentDescription = "Resume",
                tint = Color.White,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
fun EmptyStateBox(
    icon: ImageVector,
    title: String,
    subtitle: String,
    ctaLabel: String? = null,
    onCtaClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(auraColors.surface2),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = auraColors.textMuted,
                modifier = Modifier.size(26.dp)
            )
        }
        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = auraColors.textPrimary,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = auraColors.textMuted,
            textAlign = TextAlign.Center
        )
        if (ctaLabel != null && onCtaClick != null) {
            Spacer(modifier = Modifier.height(16.dp))
            Button(
                onClick = onCtaClick,
                shape = RoundedCornerShape(50),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp)
            ) {
                Text(ctaLabel)
            }
        }
    }
}

@Composable
fun ToastOverlay(
    message: String?,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    AnimatedVisibility(
        visible = !message.isNullOrBlank(),
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier
    ) {
        val toastBg = if (auraColors.isDark) Color(0xEB10141E) else Color(0xFAFFFFFF)
        val toastBorder = if (auraColors.isDark) Color.White.copy(alpha = 0.18f) else auraColors.accent.copy(alpha = 0.28f)
        val toastFg = if (auraColors.isDark) Color.White else auraColors.textPrimary
        Box(
            modifier = Modifier
                .padding(horizontal = 24.dp, vertical = 18.dp)
                .clip(RoundedCornerShape(50))
                .background(toastBg)
                .border(0.9.dp, toastBorder, RoundedCornerShape(50))
                .padding(horizontal = 18.dp, vertical = 9.dp)
        ) {
            Text(
                text = message.orEmpty(),
                style = MaterialTheme.typography.labelLarge,
                color = toastFg
            )
        }
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val mb = bytes.toDouble() / (1024.0 * 1024.0)
    return if (mb >= 1024.0) {
        String.format(Locale.US, "%.2f GB", mb / 1024.0)
    } else {
        String.format(Locale.US, "%.1f MB", mb.coerceAtLeast(0.1))
    }
}

fun formatDurationSec(seconds: Int): String {
    val clean = seconds.coerceAtLeast(0)
    val mins = clean / 60
    val secs = clean % 60
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}
