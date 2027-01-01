package id.web.shanev.space.notification

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import id.web.shanev.space.MainActivity
import id.web.shanev.space.R
import id.web.shanev.space.data.database.NotificationEntity
import id.web.shanev.space.data.preferences.AppSettings

/**
 * Posts Android notifications for website-account events.
 *
 * One notification channel per website (so users can mute a whole site in
 * system settings), grouped by account when grouping is enabled. Tapping a
 * notification opens Shanev Space on the exact account session, deep-linking
 * to the notification URL when the source provided one.
 */
object NotificationPoster {

    const val EXTRA_ACCOUNT_ID = "id.web.shanev.space.extra.ACCOUNT_ID"
    const val EXTRA_SOURCE_URL = "id.web.shanev.space.extra.SOURCE_URL"
    const val EXTRA_NOTIFICATION_ID = "id.web.shanev.space.extra.NOTIFICATION_ID"
    const val EXTRA_WEBSITE_ID = "id.web.shanev.space.extra.WEBSITE_ID"
    const val EXTRA_TITLE = "id.web.shanev.space.extra.TITLE"
    const val EXTRA_BODY = "id.web.shanev.space.extra.BODY"

    // Recent titles per account for the group summary inbox style.
    private val recentByAccount =
        java.util.concurrent.ConcurrentHashMap<String, ArrayDeque<String>>()

    // v2: earlier channels were IMPORTANCE_DEFAULT and may have been
    // created (or user/OEM-adjusted) at low importance, so notifications
    // never reached the status bar. A new id forces fresh creation at
    // HIGH importance; the old channel is deleted on first use.
    fun channelId(websiteId: Long): String = "website_${websiteId}_v2"

    private fun legacyChannelId(websiteId: Long): String = "website_$websiteId"

    fun ensureChannel(context: Context, websiteId: Long, websiteName: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        runCatching { manager.deleteNotificationChannel(legacyChannelId(websiteId)) }
        val channel = NotificationChannel(
            channelId(websiteId),
            websiteName,
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Notifications from $websiteName accounts in Shanev Space"
            enableVibration(true)
            enableLights(true)
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
        }
        manager.createNotificationChannel(channel)
    }

    fun deleteChannel(context: Context, websiteId: Long) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.deleteNotificationChannel(channelId(websiteId))
        manager.deleteNotificationChannel(legacyChannelId(websiteId))
    }

    enum class PostResult { POSTED, PERMISSION_MISSING, DISABLED, FAILED }

    fun hasPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 33) return true
        return ContextCompat.checkSelfPermission(
            context, Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    /** Permission granted AND notifications not switched off for the app. */
    fun canPost(context: Context): Boolean =
        hasPermission(context) &&
            NotificationManagerCompat.from(context).areNotificationsEnabled()

    fun channelImportance(context: Context, websiteId: Long): Int? {
        val manager = context.getSystemService(NotificationManager::class.java)
            ?: return null
        return manager.getNotificationChannel(channelId(websiteId))?.importance
    }

    fun post(
        context: Context,
        notification: NotificationEntity,
        websiteName: String,
        accountName: String,
        settings: AppSettings,
        isDuplicateUpdate: Boolean = false
    ): PostResult {
        if (!settings.notificationsEnabled) return PostResult.DISABLED
        if (!hasPermission(context)) return PostResult.PERMISSION_MISSING
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            return PostResult.DISABLED
        }
        ensureChannel(context, notification.websiteId, websiteName)

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_ACCOUNT_ID, notification.accountId)
            putExtra(EXTRA_SOURCE_URL, notification.sourceUrl)
            putExtra(EXTRA_NOTIFICATION_ID, notification.id)
            putExtra(EXTRA_WEBSITE_ID, notification.websiteId)
            putExtra(EXTRA_TITLE, notification.title)
            putExtra(EXTRA_BODY, notification.body)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            notification.id.toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, channelId(notification.websiteId))
            .setSmallIcon(R.drawable.ic_stat_shanev)
            .setContentTitle("$websiteName · $accountName")
            .setContentText(notification.title)
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText(
                        listOf(notification.title, notification.body)
                            .filter { it.isNotBlank() }
                            .joinToString("\n")
                    )
            )
            .setSubText(notification.title.takeIf { it.isNotBlank() })
            .setAutoCancel(settings.clearNotificationAfterOpening)
            .setOnlyAlertOnce(true)
            .setContentIntent(pendingIntent)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setWhen(notification.receivedAt)
            .setShowWhen(true)

        if (isDuplicateUpdate) {
            // Repeat of an identical notification: update the
            // existing shade entry silently, never re-alert.
            builder.setSilent(true)
        } else if (settings.notificationSound) {
            builder.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
        } else {
            builder.setSilent(true)
        }
        if (settings.notificationVibration) {
            builder.setVibrate(longArrayOf(0, 120, 60, 120))
        }
        if (settings.notificationGrouping) {
            builder.setGroup(
                NotificationIds.groupKey(
                    notification.websiteId, notification.accountId
                )
            )
        }

        val manager = NotificationManagerCompat.from(context)
        val posted = runCatching {
            manager.notify(
                NotificationIds.siteContentTag(
                    notification.websiteId, notification.accountId,
                    notification.title, notification.body
                ),
                NotificationIds.ID_SITE, builder.build()
            )
        }.isSuccess

        if (settings.notificationGrouping) {
            val key = "${notification.websiteId}:${notification.accountId}"
            val recent = recentByAccount.getOrPut(key) { ArrayDeque() }
            synchronized(recent) {
                val line =
                    notification.title.ifBlank { "New activity" }
                // Identical repeats move to front, never stack.
                recent.remove(line)
                recent.addFirst(line)
                while (recent.size > 5) recent.removeLast()
            }
            val lines = synchronized(recent) { recent.toList() }
            val inbox = NotificationCompat.InboxStyle()
                .setBigContentTitle("$websiteName · $accountName")
                .setSummaryText("${lines.size} new")
            lines.forEach { inbox.addLine(it) }
            val summary = NotificationCompat.Builder(
                context, channelId(notification.websiteId)
            )
                .setSmallIcon(R.drawable.ic_stat_shanev)
                .setContentTitle("$websiteName · $accountName")
                .setContentText("${lines.size} new notifications")
                .setStyle(inbox)
                .setGroup(
                    NotificationIds.groupKey(
                        notification.websiteId, notification.accountId
                    )
                )
                .setGroupSummary(true)
                .setOnlyAlertOnce(true)
                .setSilent(isDuplicateUpdate)
                .setAutoCancel(settings.clearNotificationAfterOpening)
                .setContentIntent(pendingIntent)
                .build()
            runCatching {
                manager.notify(
                    NotificationIds.summaryTag(
                        notification.websiteId, notification.accountId
                    ),
                    NotificationIds.ID_SITE_SUMMARY, summary
                )
            }
        }
        return if (posted) PostResult.POSTED else PostResult.FAILED
    }

    // v2 at HIGH importance: the v1 DEFAULT channel never produced
    // a heads-up/status-bar alert on the user's device.
    private const val UPDATE_CHANNEL_ID = "app_updates_v2"

    /**
     * System notification for an available app update. Caller dedupes
     * per version; this only respects the notification permission.
     */
    fun postUpdateAvailable(context: Context, versionName: String): PostResult {
        if (!hasPermission(context)) return PostResult.PERMISSION_MISSING
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            return PostResult.DISABLED
        }
        val manager = context.getSystemService(NotificationManager::class.java)
            ?: return PostResult.FAILED
        runCatching { manager.deleteNotificationChannel("app_updates") }
        manager.createNotificationChannel(
            NotificationChannel(
                UPDATE_CHANNEL_ID,
                "App updates",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "New Shanev Space versions"
                enableVibration(true)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            }
        )
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            NotificationIds.ID_UPDATE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, UPDATE_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_shanev)
            .setContentTitle("Shanev Space $versionName available")
            .setContentText("Tap to open Shanev Space and update.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
        return runCatching {
            NotificationManagerCompat.from(context).notify(
                NotificationIds.UPDATE_TAG,
                NotificationIds.ID_UPDATE, notification
            )
            PostResult.POSTED
        }.getOrDefault(PostResult.FAILED)
    }

    /** Cancel by entity: content tag + per-id tag + legacy twin. */
    fun cancelSite(context: Context, notification: NotificationEntity) {
        val manager = NotificationManagerCompat.from(context)
        runCatching {
            manager.cancel(
                NotificationIds.siteContentTag(
                    notification.websiteId, notification.accountId,
                    notification.title, notification.body
                ),
                NotificationIds.ID_SITE
            )
        }
        cancelSite(context, notification.id)
    }

    /** Cancel exactly one site notification (+ legacy untagged twin). */
    fun cancelSite(context: Context, notificationId: Long) {
        val manager = NotificationManagerCompat.from(context)
        runCatching {
            manager.cancel(
                NotificationIds.siteTag(notificationId),
                NotificationIds.ID_SITE
            )
        }
        runCatching {
            manager.cancel(NotificationIds.legacySiteId(notificationId))
        }
    }

    fun cancelSummary(context: Context, websiteId: Long, accountId: Long) {
        val manager = NotificationManagerCompat.from(context)
        runCatching {
            manager.cancel(
                NotificationIds.summaryTag(websiteId, accountId),
                NotificationIds.ID_SITE_SUMMARY
            )
        }
        runCatching {
            manager.cancel(NotificationIds.legacySummaryId(accountId))
        }
        recentByAccount.remove("$websiteId:$accountId")
    }

    /**
     * Clear every site notification in the status bar for the given
     * rows, plus their group summaries. Downloads, permission and
     * update notifications are untouched.
     */
    fun cancelAllSite(
        context: Context,
        notifications: List<NotificationEntity>
    ) {
        notifications.forEach { cancelSite(context, it) }
        notifications.map { it.websiteId to it.accountId }.distinct()
            .forEach { (w, a) -> cancelSummary(context, w, a) }
    }

    fun cancelUpdate(context: Context) {
        val manager = NotificationManagerCompat.from(context)
        runCatching {
            manager.cancel(
                NotificationIds.UPDATE_TAG, NotificationIds.ID_UPDATE
            )
        }
        runCatching { manager.cancel(NotificationIds.LEGACY_UPDATE_ID) }
    }

    private const val PERMISSION_CHANNEL_ID = "permission_requests"

    /**
     * Heads-up that a site is asking for camera/mic/location/
     * notifications. Auto-expires after 60s and must be cancelled by
     * the caller as soon as the user allows, denies or dismisses, so
     * it never piles up in the shade after being answered.
     */
    fun postPermissionRequest(context: Context, key: String, label: String) {
        if (!canPost(context)) return
        val manager = context.getSystemService(NotificationManager::class.java)
            ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                PERMISSION_CHANNEL_ID, "Permission requests",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Websites asking for camera, microphone, " +
                    "location or notifications"
            }
        )
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pending = PendingIntent.getActivity(
            context, NotificationIds.ID_PERMISSION, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(
            context, PERMISSION_CHANNEL_ID
        )
            .setSmallIcon(R.drawable.ic_stat_shanev)
            .setContentTitle("Permission requested")
            .setContentText(label)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setTimeoutAfter(60_000)
            .setContentIntent(pending)
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(
                NotificationIds.permissionTag(key),
                NotificationIds.ID_PERMISSION, notification
            )
        }
    }

    fun cancelPermissionRequest(context: Context, key: String) {
        runCatching {
            NotificationManagerCompat.from(context).cancel(
                NotificationIds.permissionTag(key),
                NotificationIds.ID_PERMISSION
            )
        }
    }
}
