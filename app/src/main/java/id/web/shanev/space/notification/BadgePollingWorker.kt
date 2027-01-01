package id.web.shanev.space.notification

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import id.web.shanev.space.browser.profile.ProfileManager
import id.web.shanev.space.data.database.NotificationEntity
import id.web.shanev.space.data.database.ShanevDatabase
import id.web.shanev.space.data.preferences.SettingsStore
import id.web.shanev.space.domain.BadgeParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/**
 * Optional per-account badge polling.
 *
 * For each account that opted in, fetches the website's home page using that
 * account profile's own cookies and reads the unread badge from the page
 * title, e.g. "(3) GitHub". When the count grows, a notification is stored
 * and posted. This is deliberately gentle: WorkManager periodic work with a
 * network constraint, one request per account, no retries on HTTP errors,
 * and a capped response read. It is not real-time and the UI says so.
 */
class BadgePollingWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val settings = SettingsStore(applicationContext).settings.first()
        if (!settings.notificationsEnabled) return Result.success()

        val db = ShanevDatabase.get(applicationContext)
        val accounts = db.accountDao().getPollingAccounts()
        if (accounts.isEmpty()) return Result.success()

        for (account in accounts) {
            val website = db.websiteDao().getById(account.websiteId) ?: continue
            if (!website.notificationEnabled) continue
            val targetUrl = account.lastVisitedUrl ?: website.url
            val title = fetchTitle(targetUrl, account.profileId) ?: continue
            val badge = BadgeParser.parseTitle(title)
            val previous = account.lastBadgeCount
            when {
                badge == null -> {
                    if (previous > 0) db.accountDao().setBadgeCount(account.id, 0)
                }
                previous < 0 -> {
                    // First measurement: record silently, do not notify for
                    // activity that predates enabling polling.
                    db.accountDao().setBadgeCount(account.id, badge)
                }
                badge > previous -> {
                    db.accountDao().setBadgeCount(account.id, badge)
                    val newCount = badge - previous
                    val notification = NotificationEntity(
                        websiteId = website.id,
                        accountId = account.id,
                        title = if (newCount == 1) {
                            "1 new notification"
                        } else {
                            "$newCount new notifications"
                        },
                        body = title,
                        sourceUrl = targetUrl,
                        source = PollingNotificationSource.id
                    )
                    val dao = db.notificationDao()
                    val existing = dao.findRecentDuplicate(
                        notification.websiteId, notification.accountId,
                        notification.title, notification.body,
                        notification.receivedAt -
                            id.web.shanev.space.browser.DownloadLogic
                                .NOTIFICATION_DEDUPE_WINDOW_MS
                    )
                    val recordedId: Long
                    if (existing != null) {
                        dao.touchDuplicate(
                            existing.id, notification.receivedAt,
                            notification.sourceUrl
                        )
                        recordedId = existing.id
                    } else {
                        recordedId = dao.insert(notification)
                        dao.prune()
                    }
                    NotificationPoster.post(
                        context = applicationContext,
                        notification = notification.copy(id = recordedId),
                        websiteName = website.name,
                        accountName = account.accountName,
                        settings = settings,
                        isDuplicateUpdate = existing != null
                    )
                }
                badge != previous -> db.accountDao().setBadgeCount(account.id, badge)
            }
        }
        return Result.success()
    }

    private suspend fun fetchTitle(url: String, profileId: String): String? =
        withContext(Dispatchers.IO) {
            runCatching {
                val connection = URL(url).openConnection() as HttpURLConnection
                try {
                    connection.connectTimeout = 10_000
                    connection.readTimeout = 10_000
                    connection.instanceFollowRedirects = true
                    connection.setRequestProperty(
                        "User-Agent",
                        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
                            "(KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36"
                    )
                    // The account profile's own cookies — never another
                    // account's, and never logged.
                    val cookies = withContext(Dispatchers.Main) {
                        ProfileManager.cookieManagerFor(profileId).getCookie(url)
                    }
                    if (!cookies.isNullOrBlank()) {
                        connection.setRequestProperty("Cookie", cookies)
                    }
                    if (connection.responseCode !in 200..299) return@runCatching null
                    val html = connection.inputStream.use { input ->
                        val buffer = ByteArray(128 * 1024)
                        var read = 0
                        while (read < buffer.size) {
                            val n = input.read(buffer, read, buffer.size - read)
                            if (n == -1) break
                            read += n
                        }
                        String(buffer, 0, read, Charsets.UTF_8)
                    }
                    BadgeParser.extractTitle(html)
                } finally {
                    connection.disconnect()
                }
            }.getOrNull()
        }

    companion object {
        private const val PERIODIC_WORK = "shanev_badge_polling"
        private const val ONE_TIME_WORK = "shanev_badge_polling_now"

        fun schedule(context: Context, intervalMinutes: Int) {
            val request = PeriodicWorkRequestBuilder<BadgePollingWorker>(
                intervalMinutes.coerceAtLeast(15).toLong(), TimeUnit.MINUTES
            )
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC_WORK,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }

        fun checkNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<BadgePollingWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                ONE_TIME_WORK,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_WORK)
        }
    }
}
