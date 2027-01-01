package id.web.shanev.space

import id.web.shanev.space.notification.NotificationIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class NotificationIdsTest {

    @Test
    fun siteTagsAreUniquePerNotification() {
        assertNotEquals(
            NotificationIds.siteTag(1), NotificationIds.siteTag(2)
        )
        // Long ids that truncate to the same Int stay distinct.
        assertNotEquals(
            NotificationIds.siteTag(5),
            NotificationIds.siteTag(5 + (1L shl 32))
        )
    }

    @Test
    fun namespacesNeverCollide() {
        val tags = setOf(
            NotificationIds.siteTag(14),
            NotificationIds.summaryTag(1, 14),
            NotificationIds.permissionTag("viewer:14"),
            NotificationIds.UPDATE_TAG
        )
        assertEquals(4, tags.size)
    }

    @Test
    fun summaryAndGroupArePerWebsiteAndAccount() {
        assertNotEquals(
            NotificationIds.summaryTag(1, 2),
            NotificationIds.summaryTag(2, 2)
        )
        assertNotEquals(
            NotificationIds.groupKey(1, 2),
            NotificationIds.groupKey(1, 3)
        )
    }

    @Test
    fun legacyIdsMatchOldSchemeForCleanup() {
        assertEquals(42, NotificationIds.legacySiteId(42))
        assertEquals(1, NotificationIds.legacySiteId(0))
        assertEquals(
            "shanev_account_7".hashCode(),
            NotificationIds.legacySummaryId(7)
        )
        assertEquals(777_001, NotificationIds.LEGACY_UPDATE_ID)
    }

    @Test
    fun identicalSiteNotificationsShareContentTag() {
        val a = NotificationIds.siteContentTag(
            1, 2, "ichi membutuhkan persetujuan", "Setujui?"
        )
        // Same content (whitespace/case noise) -> same shade entry.
        assertEquals(
            a,
            NotificationIds.siteContentTag(
                1, 2, "  ichi   membutuhkan persetujuan ", "setujui?"
            )
        )
        // Different content/account/website -> different entry.
        assertNotEquals(
            a,
            NotificationIds.siteContentTag(
                1, 2, "ichi membutuhkan persetujuan", "Lain"
            )
        )
        assertNotEquals(
            a,
            NotificationIds.siteContentTag(
                1, 3, "ichi membutuhkan persetujuan", "Setujui?"
            )
        )
        assertNotEquals(
            a,
            NotificationIds.siteContentTag(
                9, 2, "ichi membutuhkan persetujuan", "Setujui?"
            )
        )
    }
}
