package com.aurastream.app.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.aurastream.app.MainActivity
import com.aurastream.app.R

/**
 * Local notification helper for newly released episodes on dramas the user subscribed to.
 * Strictly zero emojis, zero background polling services, and Play-policy compliant.
 */
object EpisodeReleaseNotifier {

    const val CHANNEL_ID: String = "aurastream_episode_releases"
    const val NOTIFICATION_ID: Int = 5207
    const val EXTRA_OPEN_REMINDER_VIDEO_ID: String = "extra_open_reminder_video_id"

    internal data class ReleaseNotificationCopy(
        val title: String,
        val body: String,
        val targetVideoId: Int
    )

    internal fun buildNotificationCopy(updatedReminders: List<EpisodeReminder>): ReleaseNotificationCopy? {
        val withUpdates = updatedReminders
            .filter { it.hasNewEpisodes }
            .sortedByDescending { it.lastNewEpisodeAt }
        if (withUpdates.isEmpty()) return null
        if (withUpdates.size == 1) {
            val item = withUpdates.first()
            val delta = item.newEpisodeCount.coerceAtLeast(1)
            val latestEp = item.lastKnownEpisodeCount.coerceAtLeast(1)
            val nextEp = (item.latestSeenEpisodeCount.coerceAtLeast(0) + 1).coerceIn(1, latestEp)
            val dramaTitle = item.title.trim().ifBlank { "Reminded Drama" }
            val title = if (delta == 1) {
                "New Episode Released"
            } else {
                "$delta New Episodes Released"
            }
            val body = if (delta == 1 || nextEp >= latestEp) {
                "$dramaTitle · Episode $nextEp is ready to watch"
            } else {
                "$dramaTitle · Episodes $nextEp-$latestEp are ready to watch"
            }
            return ReleaseNotificationCopy(
                title = title,
                body = body,
                targetVideoId = item.videoId
            )
        }
        val totalNew = withUpdates.sumOf { it.newEpisodeCount.coerceAtLeast(1) }
        val lead = withUpdates.first()
        val leadTitle = lead.title.trim().ifBlank { "Reminded Drama" }
        val others = withUpdates.size - 1
        val title = "$totalNew New Episodes Available"
        val body = "$leadTitle and $others more reminded ${if (others == 1) "drama" else "dramas"} updated"
        return ReleaseNotificationCopy(
            title = title,
            body = body,
            targetVideoId = lead.videoId
        )
    }

    fun hasNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Episode Release Reminders",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Alerts when dramas you follow release new episodes"
            setShowBadge(true)
        }
        nm.createNotificationChannel(channel)
    }

    fun notifyNewEpisodes(
        context: Context?,
        updatedReminders: List<EpisodeReminder>
    ): Boolean {
        val appCtx = context?.applicationContext ?: return false
        val copy = buildNotificationCopy(updatedReminders) ?: return false
        if (!hasNotificationPermission(appCtx)) return false
        return runCatching {
            ensureChannel(appCtx)
            val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return false
            val launchIntent = Intent(appCtx, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_REMINDER_VIDEO_ID, copy.targetVideoId)
            }
            val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val contentIntent = PendingIntent.getActivity(
                appCtx,
                NOTIFICATION_ID,
                launchIntent,
                pendingFlags
            )
            val notification = NotificationCompat.Builder(appCtx, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_aurastream)
                .setContentTitle(copy.title)
                .setContentText(copy.body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(copy.body))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(contentIntent)
                .build()
            nm.notify(NOTIFICATION_ID, notification)
            true
        }.getOrDefault(false)
    }

    fun cancel(context: Context?) {
        val appCtx = context?.applicationContext ?: return
        runCatching {
            val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            nm.cancel(NOTIFICATION_ID)
        }
    }
}
