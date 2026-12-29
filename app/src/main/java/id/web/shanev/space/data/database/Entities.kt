package id.web.shanev.space.data.database

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A website workspace. [faviconPath] points to an app-private file with the
 * downloaded favicon, or null when no favicon could be retrieved.
 * [customIcon] is an optional single letter/symbol chosen by the user.
 */
@Entity(tableName = "websites")
data class WebsiteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val url: String,
    val faviconPath: String? = null,
    val customIcon: String? = null,
    val description: String? = null,
    val notificationEnabled: Boolean = true,
    val sortOrder: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

/**
 * One account session inside a website workspace.
 *
 * [profileId] is the AndroidX WebKit profile name that owns this account's
 * cookies, DOM storage, IndexedDB and cache. It is generated once, is unique
 * per account, and is never reused for another account.
 */
@Entity(
    tableName = "accounts",
    foreignKeys = [
        ForeignKey(
            entity = WebsiteEntity::class,
            parentColumns = ["id"],
            childColumns = ["websiteId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("websiteId"), Index(value = ["profileId"], unique = true)]
)
data class AccountEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val websiteId: Long,
    val accountName: String,
    val profileId: String,
    val customIcon: String? = null,
    val lastAccessedAt: Long? = null,
    val lastVisitedUrl: String? = null,
    val notificationEnabled: Boolean = true,
    /** Optional title-badge polling for this account (see README). */
    val pollingEnabled: Boolean = false,
    /** Last badge count seen by polling; -1 means "not measured yet". */
    val lastBadgeCount: Int = -1,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "notifications",
    foreignKeys = [
        ForeignKey(
            entity = WebsiteEntity::class,
            parentColumns = ["id"],
            childColumns = ["websiteId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = AccountEntity::class,
            parentColumns = ["id"],
            childColumns = ["accountId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("websiteId"), Index("accountId"), Index("receivedAt")]
)
data class NotificationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val websiteId: Long,
    val accountId: Long,
    val title: String,
    val body: String,
    val sourceUrl: String? = null,
    /** "web" (in-page Notification API), "polling" (badge) or "system". */
    val source: String = "web",
    val receivedAt: Long = System.currentTimeMillis(),
    val isRead: Boolean = false
)

@Entity(
    tableName = "bookmarks",
    foreignKeys = [
        ForeignKey(
            entity = WebsiteEntity::class,
            parentColumns = ["id"],
            childColumns = ["websiteId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = AccountEntity::class,
            parentColumns = ["id"],
            childColumns = ["accountId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("websiteId"), Index("accountId")]
)
data class BookmarkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val websiteId: Long,
    val accountId: Long,
    val title: String,
    val url: String,
    val createdAt: Long = System.currentTimeMillis()
)
