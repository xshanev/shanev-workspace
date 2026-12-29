package id.web.shanev.space.domain

/**
 * Extracts an unread-count badge from a page <title>, the pattern many sites
 * use, e.g. "(3) GitHub", "Inbox (12) - Mail", "• 4 notifications".
 * Returns null when no badge is present.
 */
object BadgeParser {

    private val parenthesised = Regex("""\((\d{1,4})\+?\)""")
    private val labelled = Regex(
        """(\d{1,4})\+?\s+(?:new\s+)?(?:notifications?|messages?|unread)""",
        RegexOption.IGNORE_CASE
    )

    fun parseTitle(title: String?): Int? {
        if (title.isNullOrBlank()) return null
        parenthesised.find(title)?.groupValues?.get(1)?.toIntOrNull()?.let { return it }
        labelled.find(title)?.groupValues?.get(1)?.toIntOrNull()?.let { return it }
        return null
    }

    /** Extracts the <title> text from raw HTML without a full parser. */
    fun extractTitle(html: String): String? {
        val match = Regex(
            "<title[^>]*>(.*?)</title>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        ).find(html) ?: return null
        return match.groupValues[1]
            .replace(Regex("<[^>]+>"), "")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&#39;", "'")
            .replace("&quot;", "\"")
            .trim()
            .takeIf { it.isNotEmpty() }
    }
}
