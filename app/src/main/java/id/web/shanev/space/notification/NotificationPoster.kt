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

    private const val GROUP_PREFIX = "shanev_account_"

    fun channelId(websiteId: Long): String = "website_$websiteId"

    fun ensureChannel(context: Context, websiteId: Long, websiteName: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            channelId(websiteId),
            websiteName,
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Notifications from $websiteName accounts in Shanev Space"
            enableVibration(true)
        }
        manager.createNotificationChannel(channel)
    }

    fun deleteChannel(context: Context, websiteId: Long) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.deleteNotificationChannel(channelId(websiteId))
    }

    fun canPost(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 33) return true
        return ContextCompat.checkSelfPermission(
            context, Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun post(
        context: Context,
        notification: NotificationEntity,
        websiteName: String,
        accountName: String,
        settings: AppSettings
    ) {
        if (!settings.notificationsEnabled || !canPost(context)) return
        ensureChannel(context, notification.websiteId, websiteName)

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_ACCOUNT_ID, notification.accountId)
            putExtra(EXTRA_SOURCE_URL, notification.sourceUrl)
            putExtra(EXTRA_NOTIFICATION_ID, notification.id)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            notification.id.toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, channelId(notification.websiteId))
            .setSmallIcon(R.drawable.ic_bell_ring)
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
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setWhen(notification.receivedAt)
            .setShowWhen(true)

        if (settings.notificationSound) {
            builder.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
        } else {
            builder.setSilent(true)
        }
        if (settings.notificationVibration) {
            builder.setVibrate(longArrayOf(0, 120, 60, 120))
        }
        if (settings.notificationGrouping) {
            builder.setGroup(GROUP_PREFIX + notification.accountId)
        }

        val manager = NotificationManagerCompat.from(context)
        runCatching { manager.notify(notification.id.toInt(), builder.build()) }

        if (settings.notificationGrouping) {
            val summary = NotificationCompat.Builder(context, channelId(notification.websiteId))
                .setSmallIcon(R.drawable.ic_bell_ring)
                .setContentTitle("$websiteName · $accountName")
                .setContentText("New activity")
                .setGroup(GROUP_PREFIX + notification.accountId)
                .setGroupSummary(true)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build()
            runCatching {
                manager.notify(
                    (GROUP_PREFIX + notification.accountId).hashCode(),
                    summary
                )
            }
        }
    }
}
