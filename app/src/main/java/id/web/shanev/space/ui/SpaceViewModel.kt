package id.web.shanev.space.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import id.web.shanev.space.browser.profile.ProfileManager
import id.web.shanev.space.data.database.AccountEntity
import id.web.shanev.space.data.database.BookmarkEntity
import id.web.shanev.space.data.database.NotificationEntity
import id.web.shanev.space.data.database.WebsiteEntity
import id.web.shanev.space.data.preferences.AppSettings
import id.web.shanev.space.data.preferences.SettingsStore
import id.web.shanev.space.data.repository.SpaceRepository
import id.web.shanev.space.notification.BadgePollingWorker
import id.web.shanev.space.notification.NotificationPoster
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SpaceViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = SpaceRepository(application)
    private val settingsStore = SettingsStore(application)

    val websites: StateFlow<List<WebsiteEntity>> = repository.websites
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val accounts: StateFlow<List<AccountEntity>> = repository.accounts
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val notifications: StateFlow<List<NotificationEntity>> = repository.notifications
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val unreadCount: StateFlow<Int> = repository.unreadCount
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)
    val bookmarks: StateFlow<List<BookmarkEntity>> = repository.bookmarks
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val settings: StateFlow<AppSettings> = settingsStore.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

    /** False until DataStore has emitted, so the app lock never flashes open. */
    val settingsReady: StateFlow<Boolean> = settingsStore.settings
        .let { flow ->
            kotlinx.coroutines.flow.flow {
                flow.collect { emit(true) }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** True when the installed WebView supports genuine profile isolation. */
    val profileIsolationSupported: Boolean get() = ProfileManager.isSupported

    fun website(id: Long): Flow<WebsiteEntity?> = repository.website(id)
    fun account(id: Long): Flow<AccountEntity?> = repository.account(id)
    fun accountsFor(websiteId: Long): Flow<List<AccountEntity>> =
        repository.accountsFor(websiteId)

    fun bookmarksFor(accountId: Long): Flow<List<BookmarkEntity>> =
        repository.bookmarksFor(accountId)

    // -- Websites ----------------------------------------------------------

    fun addWebsite(
        name: String,
        url: String,
        description: String?,
        customIcon: String?,
        onDone: (Long) -> Unit
    ) {
        viewModelScope.launch {
            val id = repository.addWebsite(name, url, description, customIcon)
            onDone(id)
        }
    }

    fun updateWebsite(website: WebsiteEntity, urlChanged: Boolean) {
        viewModelScope.launch { repository.updateWebsite(website, urlChanged) }
    }

    fun refreshFavicon(website: WebsiteEntity) =
        repository.refreshFavicon(website.id, website.url)

    fun deleteWebsite(website: WebsiteEntity) {
        viewModelScope.launch {
            notifications.value.filter { it.websiteId == website.id }
                .let {
                    NotificationPoster.cancelAllSite(getApplication(), it)
                }
            repository.deleteWebsite(website)
            NotificationPoster.deleteChannel(getApplication(), website.id)
        }
    }

    // -- Accounts ----------------------------------------------------------

    fun addAccount(websiteId: Long, name: String, onDone: (Long) -> Unit) {
        viewModelScope.launch {
            val id = repository.addAccount(websiteId, name)
            onDone(id)
        }
    }

    fun updateAccount(account: AccountEntity) {
        viewModelScope.launch { repository.updateAccount(account) }
    }

    fun renameAccount(account: AccountEntity, newName: String) {
        viewModelScope.launch { repository.renameAccount(account, newName) }
    }

    fun deleteAccount(account: AccountEntity) {
        viewModelScope.launch { repository.deleteAccount(account) }
    }

    fun clearAccountData(account: AccountEntity) {
        viewModelScope.launch { repository.clearAccountData(account) }
    }

    fun touchAccount(accountId: Long, url: String?) {
        viewModelScope.launch { repository.touchAccount(accountId, url) }
    }

    // -- Notifications -----------------------------------------------------

    fun recordNotification(
        notification: NotificationEntity,
        websiteName: String,
        accountName: String
    ) {
        viewModelScope.launch {
            val recorded =
                repository.addNotificationDeduped(notification)
            NotificationPoster.post(
                context = getApplication(),
                notification = notification.copy(id = recorded.id),
                websiteName = websiteName,
                accountName = accountName,
                settings = settings.value,
                isDuplicateUpdate = recorded.isDuplicate
            )
        }
    }

    fun markNotificationRead(id: Long) {
        if (settings.value.clearNotificationAfterOpening) {
            notifications.value.firstOrNull { it.id == id }?.let {
                NotificationPoster.cancelSite(getApplication(), it)
            } ?: NotificationPoster.cancelSite(getApplication(), id)
        }
        viewModelScope.launch { repository.markNotificationRead(id) }
    }

    fun markAllNotificationsRead() {
        NotificationPoster.cancelAllSite(
            getApplication(), notifications.value
        )
        viewModelScope.launch { repository.markAllNotificationsRead() }
    }

    fun deleteNotification(notification: NotificationEntity) {
        NotificationPoster.cancelSite(getApplication(), notification)
        viewModelScope.launch { repository.deleteNotification(notification) }
    }

    fun clearNotifications() {
        // Clear all also clears the status bar, not just history.
        NotificationPoster.cancelAllSite(
            getApplication(), notifications.value
        )
        viewModelScope.launch { repository.clearNotifications() }
    }

    fun checkNotificationsNow() = BadgePollingWorker.checkNow(getApplication())

    // -- Bookmarks ---------------------------------------------------------

    fun addBookmark(websiteId: Long, accountId: Long, title: String, url: String) {
        viewModelScope.launch { repository.addBookmark(websiteId, accountId, title, url) }
    }

    fun deleteBookmark(bookmark: BookmarkEntity) {
        viewModelScope.launch { repository.deleteBookmark(bookmark) }
    }

    // -- Settings ----------------------------------------------------------

    fun exportBackup(): String =
        id.web.shanev.space.util.BackupManager.export(
            websites.value, accounts.value, bookmarks.value
        )

    fun importBackup(json: String, onDone: (String) -> Unit) {
        viewModelScope.launch {
            val message = runCatching {
                val imported =
                    id.web.shanev.space.util.BackupManager.parse(json)
                val (sites, accountsCount) = repository.importBackup(imported)
                "Imported $sites websites and $accountsCount accounts"
            }.getOrElse { "Import failed: ${it.message}" }
            onDone(message)
        }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch {
            settingsStore.update(transform)
            val updated = transform(settings.value)
            BadgePollingWorker.schedule(
                getApplication(),
                updated.pollingIntervalMinutes
            )
        }
    }
}
