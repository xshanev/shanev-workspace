package id.web.shanev.space.data.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        WebsiteEntity::class,
        AccountEntity::class,
        NotificationEntity::class,
        BookmarkEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class ShanevDatabase : RoomDatabase() {
    abstract fun websiteDao(): WebsiteDao
    abstract fun accountDao(): AccountDao
    abstract fun notificationDao(): NotificationDao
    abstract fun bookmarkDao(): BookmarkDao

    companion object {
        @Volatile
        private var instance: ShanevDatabase? = null

        fun get(context: Context): ShanevDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    ShanevDatabase::class.java,
                    "shanev-space.db"
                ).build().also { instance = it }
            }
    }
}
