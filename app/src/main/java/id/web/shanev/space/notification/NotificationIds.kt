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

    /**
     * Stable identity for one logical site notification: same
     * website + account + title + body always maps to the same
     * (tag, id), so repeats UPDATE the shade entry in place
     * instead of stacking identical notifications (device
     * screenshot: five identical "needs approval" entries).
     * Whitespace/case differences in title/body still collapse;
     * any real content difference produces a different tag.
     */
    fun siteContentTag(
        websiteId: Long, accountId: Long, title: String, body: String
    ): String {
        fun norm(v: String) = v.trim().lowercase()
            .replace(Regex("\\s+"), " ")
        val raw = "$websiteId|$accountId|${norm(title)}|${norm(body)}"
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
        val hex = digest.take(12).joinToString("") {
            "%02x".format(it)
        }
        return "shanev:site-content:$hex"
    }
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
