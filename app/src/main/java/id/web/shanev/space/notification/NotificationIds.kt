package id.web.shanev.space.notification

/**
 * Namespaced notification identities. Android identifies a notification
 * by (tag, id); using a unique tag per logical notification means a
 * site notification can never collide with a download, update or
 * permission notification that happens to share a numeric id, and
 * cancel() always hits exactly one notification.
 */
object NotificationIds {
    const val ID_SITE = 11
    const val ID_SITE_SUMMARY = 12
    const val ID_PERMISSION = 13
    const val ID_UPDATE = 14

    fun siteTag(notificationId: Long) = "shanev:site:$notificationId"
    fun summaryTag(websiteId: Long, accountId: Long) =
        "shanev:summary:$websiteId:$accountId"
    fun permissionTag(key: String) = "shanev:permission:$key"
    const val UPDATE_TAG = "shanev:update"

    fun groupKey(websiteId: Long, accountId: Long) =
        "shanev_group_${websiteId}_$accountId"

    /** Pre-tag numeric id, only for cleaning up already-posted ones. */
    fun legacySiteId(notificationId: Long): Int =
        notificationId.toInt().takeIf { it != 0 } ?: 1

    fun legacySummaryId(accountId: Long): Int =
        ("shanev_account_$accountId").hashCode()

    const val LEGACY_UPDATE_ID = 777_001
}
