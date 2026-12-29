package id.web.shanev.space

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import id.web.shanev.space.data.database.AccountEntity
import id.web.shanev.space.data.database.NotificationEntity
import id.web.shanev.space.data.database.ShanevDatabase
import id.web.shanev.space.data.database.WebsiteEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DatabaseTest {

    private lateinit var db: ShanevDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            ShanevDatabase::class.java
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun websiteAccountsAndNotificationsCascade() = runBlocking {
        val websiteId = db.websiteDao().insert(
            WebsiteEntity(name = "GitHub", url = "https://github.com/")
        )
        val accountId = db.accountDao().insert(
            AccountEntity(
                websiteId = websiteId,
                accountName = "shanev",
                profileId = "shanev_test_profile"
            )
        )
        db.notificationDao().insert(
            NotificationEntity(
                websiteId = websiteId,
                accountId = accountId,
                title = "New activity",
                body = "Someone starred your repo"
            )
        )
        assertEquals(1, db.accountDao().observeAll().first().size)
        assertEquals(1, db.notificationDao().observeUnreadCount().first())

        db.notificationDao().markAllRead()
        assertEquals(0, db.notificationDao().observeUnreadCount().first())

        val website = db.websiteDao().getById(websiteId)!!
        db.websiteDao().delete(website)
        assertTrue(db.accountDao().observeAll().first().isEmpty())
        assertTrue(db.notificationDao().observeAll().first().isEmpty())
    }

    @Test
    fun profileIdsAreUniquePerAccount() = runBlocking {
        val websiteId = db.websiteDao().insert(
            WebsiteEntity(name = "Discord", url = "https://discord.com/")
        )
        db.accountDao().insert(
            AccountEntity(
                websiteId = websiteId,
                accountName = "Personal",
                profileId = "shanev_same"
            )
        )
        var failed = false
        try {
            db.accountDao().insert(
                AccountEntity(
                    websiteId = websiteId,
                    accountName = "Community",
                    profileId = "shanev_same"
                )
            )
        } catch (e: Exception) {
            failed = true
        }
        assertTrue("duplicate profileId must be rejected", failed)
    }
}
