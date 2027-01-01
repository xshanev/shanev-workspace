package id.web.shanev.space.data.repository

import android.content.Context
import id.web.shanev.space.browser.profile.ProfileManager
import id.web.shanev.space.browser.session.WebViewPool
import id.web.shanev.space.data.database.AccountEntity
import id.web.shanev.space.data.database.BookmarkEntity
import id.web.shanev.space.data.database.NotificationEntity
import id.web.shanev.space.data.database.ShanevDatabase
import id.web.shanev.space.data.database.WebsiteEntity
import id.web.shanev.space.util.FaviconFetcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Single entry point for workspace data. Coordinates Room with the WebView
 * profile store so deleting an account/website also deletes its isolated
 * browser session, never just the database row.
 */
class SpaceRepository(private val context: Context) {

    private val db = ShanevDatabase.get(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val websites: Flow<List<WebsiteEntity>> = db.websiteDao().observeAll()
    val accounts: Flow<List<AccountEntity>> = db.accountDao().observeAll()
    val notifications: Flow<List<NotificationEntity>> = db.notificationDao().observeAll()
    val unreadCount: Flow<Int> = db.notificationDao().observeUnreadCount()
    val bookmarks: Flow<List<BookmarkEntity>> = db.bookmarkDao().observeAll()

    fun website(id: Long): Flow<WebsiteEntity?> = db.websiteDao().observeById(id)
    fun account(id: Long): Flow<AccountEntity?> = db.accountDao().observeById(id)
    fun accountsFor(websiteId: Long): Flow<List<AccountEntity>> =
        db.accountDao().observeForWebsite(websiteId)

    fun bookmarksFor(accountId: Long): Flow<List<BookmarkEntity>> =
        db.bookmarkDao().observeForAccount(accountId)

    // -- Websites ----------------------------------------------------------

    suspend fun addWebsite(
        name: String,
        url: String,
        description: String?,
        customIcon: String?
    ): Long {
        val id = db.websiteDao().insert(
            WebsiteEntity(
                name = name,
                url = url,
                description = description?.takeIf { it.isNotBlank() },
                customIcon = customIcon?.takeIf { it.isNotBlank() }
            )
        )
        refreshFavicon(id, url)
        return id
    }

    suspend fun updateWebsite(website: WebsiteEntity, urlChanged: Boolean) {
        db.websiteDao().update(website.copy(updatedAt = System.currentTimeMillis()))
        if (urlChanged) refreshFavicon(website.id, website.url)
    }

    fun refreshFavicon(websiteId: Long, url: String) {
        scope.launch {
            val path = FaviconFetcher.fetch(context, websiteId, url) ?: return@launch
            val current = db.websiteDao().getById(websiteId) ?: return@launch
            if (current.faviconPath != path) {
                db.websiteDao().update(
                    current.copy(faviconPath = path, updatedAt = System.currentTimeMillis())
                )
            }
        }
    }

    /** Deletes the website, its accounts, and every account's profile data. */
    suspend fun deleteWebsite(website: WebsiteEntity) {
        val accounts = db.accountDao().getForWebsite(website.id)
        withContext(Dispatchers.Main) {
            accounts.forEach { account ->
                WebViewPool.destroy(account.id)
                ProfileManager.deleteProfile(account.profileId)
            }
        }
        FaviconFetcher.delete(website.faviconPath)
        db.websiteDao().delete(website) // cascades accounts/notifications/bookmarks
    }

    // -- Accounts ----------------------------------------------------------

    /**
     * Creates an account row with a brand-new, unique profile id. The profile
     * itself is created lazily by [ProfileManager] when the WebView opens.
     */
    suspend fun addAccount(websiteId: Long, name: String): Long =
        db.accountDao().insert(
            AccountEntity(
                websiteId = websiteId,
                accountName = name,
                profileId = ProfileManager.newProfileId()
            )
        )

    suspend fun updateAccount(account: AccountEntity) = db.accountDao().update(account)

    /** Imports a backup file; returns websites/accounts created. */
    suspend fun importBackup(
        imported: List<id.web.shanev.space.util.BackupManager.ImportedWebsite>
    ): Pair<Int, Int> {
        var siteCount = 0
        var accountCount = 0
        imported.forEach { site ->
            val websiteId = addWebsite(
                site.name, site.url, site.description, site.customIcon
            )
            siteCount++
            site.accounts.forEach { account ->
                val accountId = addAccount(websiteId, account.name)
                accountCount++
                val created = db.accountDao().getById(accountId)
                if (created != null) {
                    db.accountDao().update(
                        created.copy(
                            customIcon = account.customIcon,
                            lastVisitedUrl = account.lastVisitedUrl,
                            notificationEnabled = account.notificationEnabled
                        )
                    )
                    withContext(Dispatchers.Main) {
                        id.web.shanev.space.util.BackupManager
                            .restoreCookies(
                                created.profileId, site.url, account.cookies
                            )
                    }
                }
                account.bookmarks.forEach { (title, url) ->
                    addBookmark(websiteId, accountId, title, url)
                }
            }
        }
        return siteCount to accountCount
    }

    suspend fun renameAccount(account: AccountEntity, newName: String) =
        db.accountDao().update(account.copy(accountName = newName))

    /** Removes the account and permanently deletes its browser profile. */
    suspend fun deleteAccount(account: AccountEntity) {
        withContext(Dispatchers.Main) {
            WebViewPool.destroy(account.id)
            ProfileManager.deleteProfile(account.profileId)
        }
        db.accountDao().delete(account)
    }

    /**
     * Clears cookies/storage/cache for one account only. The account row and
     * its (now empty) profile remain, so the user can log in again.
     */
    suspend fun clearAccountData(account: AccountEntity) {
        withContext(Dispatchers.Main) {
            WebViewPool.clearData(account.id)
            ProfileManager.clearProfileData(account.profileId)
        }
        db.accountDao().update(
            account.copy(lastVisitedUrl = null, lastBadgeCount = -1)
        )
    }

    suspend fun touchAccount(accountId: Long, url: String?) =
        db.accountDao().touch(accountId, System.currentTimeMillis(), url)

    // -- Notifications -----------------------------------------------------

    data class RecordedNotification(val id: Long, val isDuplicate: Boolean)

    /**
     * Insert, or collapse into the identical recent row: same
     * website + account + title + body inside the dedupe window
     * updates that row (fresh timestamp, unread again) instead of
     * stacking history entries. Different content always inserts.
     */
    suspend fun addNotificationDeduped(
        notification: NotificationEntity
    ): RecordedNotification {
        val dao = db.notificationDao()
        val existing = dao.findRecentDuplicate(
            notification.websiteId, notification.accountId,
            notification.title, notification.body,
            notification.receivedAt -
                id.web.shanev.space.browser.DownloadLogic
                    .NOTIFICATION_DEDUPE_WINDOW_MS
        )
        if (existing != null) {
            dao.touchDuplicate(
                existing.id, notification.receivedAt,
                notification.sourceUrl
            )
            return RecordedNotification(existing.id, true)
        }
        val id = dao.insert(notification)
        dao.prune()
        return RecordedNotification(id, false)
    }

    suspend fun addNotification(notification: NotificationEntity): Long =
        addNotificationDeduped(notification).id

    suspend fun markNotificationRead(id: Long) = db.notificationDao().markRead(id)
    suspend fun markAllNotificationsRead() = db.notificationDao().markAllRead()
    suspend fun deleteNotification(notification: NotificationEntity) =
        db.notificationDao().delete(notification)

    suspend fun clearNotifications() = db.notificationDao().clearAll()

    // -- Bookmarks ---------------------------------------------------------

    suspend fun addBookmark(websiteId: Long, accountId: Long, title: String, url: String) =
        db.bookmarkDao().insert(
            BookmarkEntity(
                websiteId = websiteId,
                accountId = accountId,
                title = title.ifBlank { url },
                url = url
            )
        )

    suspend fun deleteBookmark(bookmark: BookmarkEntity) = db.bookmarkDao().delete(bookmark)

    companion object {
        fun newAccountName(existing: List<AccountEntity>): String {
            var n = existing.size + 1
            val names = existing.map { it.accountName }.toSet()
            while ("Account $n" in names) n++
            return "Account $n"
        }

        /** Kept for tests/diagnostics: profile ids are random UUIDs. */
        fun randomProfileSuffix(): String = UUID.randomUUID().toString()
    }
}
