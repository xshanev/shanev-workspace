package id.web.shanev.space.data.database

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface WebsiteDao {
    @Query("SELECT * FROM websites ORDER BY sortOrder ASC, createdAt ASC")
    fun observeAll(): Flow<List<WebsiteEntity>>

    @Query("SELECT * FROM websites WHERE id = :id")
    fun observeById(id: Long): Flow<WebsiteEntity?>

    @Query("SELECT * FROM websites WHERE id = :id")
    suspend fun getById(id: Long): WebsiteEntity?

    @Insert
    suspend fun insert(website: WebsiteEntity): Long

    @Update
    suspend fun update(website: WebsiteEntity)

    @Delete
    suspend fun delete(website: WebsiteEntity)
}

@Dao
interface AccountDao {
    @Query("SELECT * FROM accounts ORDER BY lastAccessedAt DESC, createdAt ASC")
    fun observeAll(): Flow<List<AccountEntity>>

    @Query("SELECT * FROM accounts WHERE websiteId = :websiteId ORDER BY createdAt ASC")
    fun observeForWebsite(websiteId: Long): Flow<List<AccountEntity>>

    @Query("SELECT * FROM accounts WHERE id = :id")
    fun observeById(id: Long): Flow<AccountEntity?>

    @Query("SELECT * FROM accounts WHERE id = :id")
    suspend fun getById(id: Long): AccountEntity?

    @Query("SELECT * FROM accounts WHERE websiteId = :websiteId")
    suspend fun getForWebsite(websiteId: Long): List<AccountEntity>

    @Query("SELECT * FROM accounts WHERE pollingEnabled = 1 AND notificationEnabled = 1")
    suspend fun getPollingAccounts(): List<AccountEntity>

    @Insert
    suspend fun insert(account: AccountEntity): Long

    @Update
    suspend fun update(account: AccountEntity)

    @Delete
    suspend fun delete(account: AccountEntity)

    @Query(
        "UPDATE accounts SET lastAccessedAt = :at, lastVisitedUrl = :url WHERE id = :id"
    )
    suspend fun touch(id: Long, at: Long, url: String?)

    @Query("UPDATE accounts SET lastBadgeCount = :count WHERE id = :id")
    suspend fun setBadgeCount(id: Long, count: Int)
}

@Dao
interface NotificationDao {
    @Query("SELECT * FROM notifications ORDER BY receivedAt DESC LIMIT 500")
    fun observeAll(): Flow<List<NotificationEntity>>

    @Query("SELECT COUNT(*) FROM notifications WHERE isRead = 0")
    fun observeUnreadCount(): Flow<Int>

    @Insert
    suspend fun insert(notification: NotificationEntity): Long

    /** Newest identical notification for dedupe (same site/account/text). */
    @Query(
        "SELECT * FROM notifications WHERE websiteId = :websiteId " +
            "AND accountId = :accountId AND title = :title " +
            "AND body = :body AND receivedAt >= :since " +
            "ORDER BY receivedAt DESC LIMIT 1"
    )
    suspend fun findRecentDuplicate(
        websiteId: Long, accountId: Long, title: String,
        body: String, since: Long
    ): NotificationEntity?

    @Query(
        "UPDATE notifications SET receivedAt = :at, isRead = 0, " +
            "sourceUrl = :sourceUrl WHERE id = :id"
    )
    suspend fun touchDuplicate(id: Long, at: Long, sourceUrl: String?)

    @Query("UPDATE notifications SET isRead = 1 WHERE id = :id")
    suspend fun markRead(id: Long)

    @Query("UPDATE notifications SET isRead = 1 WHERE isRead = 0")
    suspend fun markAllRead()

    @Delete
    suspend fun delete(notification: NotificationEntity)

    @Query("DELETE FROM notifications")
    suspend fun clearAll()

    /** Keep history bounded so the database cannot grow without limit. */
    @Query(
        "DELETE FROM notifications WHERE id NOT IN " +
            "(SELECT id FROM notifications ORDER BY receivedAt DESC LIMIT 500)"
    )
    suspend fun prune()
}

@Dao
interface BookmarkDao {
    @Query("SELECT * FROM bookmarks ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<BookmarkEntity>>

    @Query("SELECT * FROM bookmarks WHERE accountId = :accountId ORDER BY createdAt DESC")
    fun observeForAccount(accountId: Long): Flow<List<BookmarkEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(bookmark: BookmarkEntity): Long

    @Delete
    suspend fun delete(bookmark: BookmarkEntity)
}
