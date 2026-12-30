package id.web.shanev.space.domain

import java.net.URLEncoder

/** Search engines offered for the Browser tab. */
enum class SearchEngine(
    val label: String,
    val homeUrl: String,
    private val searchTemplate: String
) {
    GOOGLE("Google", "https://www.google.com", "https://www.google.com/search?q=%s"),
    BING("Bing", "https://www.bing.com", "https://www.bing.com/search?q=%s"),
    DUCKDUCKGO(
        "DuckDuckGo", "https://duckduckgo.com", "https://duckduckgo.com/?q=%s"
    ),
    YANDEX("Yandex", "https://yandex.com", "https://yandex.com/search/?text=%s"),
    BRAVE("Brave", "https://search.brave.com", "https://search.brave.com/search?q=%s");

    fun searchUrl(query: String): String =
        searchTemplate.format(URLEncoder.encode(query, "UTF-8"))

    companion object {
        fun fromName(name: String): SearchEngine =
            entries.firstOrNull { it.name == name } ?: GOOGLE
    }
}

/** One start-page shortcut, persisted as "name\turl" lines. */
data class BrowserShortcut(val name: String, val url: String)

object BrowserDataCodec {
    val defaultShortcuts = listOf(
        BrowserShortcut("Google", "https://www.google.com"),
        BrowserShortcut("YouTube", "https://www.youtube.com"),
        BrowserShortcut("Wikipedia", "https://www.wikipedia.org"),
        BrowserShortcut("GitHub", "https://github.com")
    )

    fun encodeShortcuts(items: List<BrowserShortcut>): String =
        items.joinToString("\n") { "${it.name.replace('\t', ' ')}\t${it.url}" }

    fun decodeShortcuts(raw: String): List<BrowserShortcut> {
        if (raw.isBlank()) return defaultShortcuts
        return raw.lines().mapNotNull { line ->
            val parts = line.split("\t", limit = 2)
            if (parts.size == 2 && parts[1].isNotBlank()) {
                BrowserShortcut(parts[0], parts[1])
            } else null
        }
    }

    /** History entries are "title\turl" lines, newest first, capped. */
    fun encodeHistory(items: List<Pair<String, String>>): String =
        items.take(40).joinToString("\n") {
            "${it.first.replace('\t', ' ').replace('\n', ' ')}\t${it.second}"
        }

    fun decodeHistory(raw: String): List<Pair<String, String>> =
        raw.lines().mapNotNull { line ->
            val parts = line.split("\t", limit = 2)
            if (parts.size == 2 && parts[1].isNotBlank()) parts[0] to parts[1]
            else null
        }

    fun pushHistory(raw: String, title: String, url: String): String {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return raw
        val existing = decodeHistory(raw).filter { it.second != url }
        return encodeHistory(listOf(title.ifBlank { url } to url) + existing)
    }
}
