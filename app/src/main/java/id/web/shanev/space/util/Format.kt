package id.web.shanev.space.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Format {
    fun relativeTime(timestamp: Long?, now: Long = System.currentTimeMillis()): String {
        if (timestamp == null) return "Never opened"
        val diff = now - timestamp
        return when {
            diff < 60_000 -> "Just now"
            diff < 3_600_000 -> "${diff / 60_000}m ago"
            diff < 86_400_000 -> "${diff / 3_600_000}h ago"
            diff < 7 * 86_400_000 -> "${diff / 86_400_000}d ago"
            else -> SimpleDateFormat("d MMM yyyy", Locale.getDefault())
                .format(Date(timestamp))
        }
    }

    fun dateTime(timestamp: Long): String =
        SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()).format(Date(timestamp))

    fun initials(name: String): String =
        name.trim().split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
            .take(2)
            .joinToString("") { it.first().uppercaseChar().toString() }
            .ifEmpty { "?" }
}
