package id.web.shanev.space.util

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Small sanitized ring-buffer log at filesDir/latest.log.
 *
 * Only app-level events are recorded (start, renderer gone, page error
 * codes, SSL host, download failures) — never page content, cookies,
 * tokens, or full URLs with query strings. Every line still passes
 * [ErrorReporter.sanitize] as a second line of defence. The file is
 * capped and trimmed from the head, so it cannot grow unbounded.
 */
object AppLog {

    private const val MAX_BYTES = 512 * 1024
    private var file: File? = null

    @Synchronized
    fun init(context: Context) {
        if (file == null) {
            file = File(context.filesDir, "latest.log")
        }
    }

    fun file(context: Context): File {
        init(context)
        return file!!
    }

    @Synchronized
    fun log(tag: String, message: String) {
        val target = file ?: return
        runCatching {
            val stamp = SimpleDateFormat(
                "yyyy-MM-dd HH:mm:ss", Locale.US
            ).format(Date())
            val line = "$stamp [$tag] " +
                ErrorReporter.sanitize(message).replace('\n', ' ') + "\n"
            target.appendText(line)
            if (target.length() > MAX_BYTES) {
                val text = target.readText()
                target.writeText(text.takeLast(MAX_BYTES / 2)
                    .substringAfter('\n', ""))
            }
        }
    }

    @Synchronized
    fun read(context: Context): String =
        runCatching {
            file(context).takeIf { it.exists() }?.readText()
        }.getOrNull().orEmpty()

    /**
     * Export view: NEWEST tail first-class, never the head.
     * (Device symptom: exported log stopped at 18:15 while the
     * attempt was 19:43 -- buildReport took the first 12k chars
     * of a 256 KB file, i.e. the oldest lines.) Priority
     * [download]/[usage] lines from the whole buffer are kept
     * even when the chronological tail is truncated.
     */
    @Synchronized
    fun readForExport(context: Context): String =
        LogExportLogic.select(read(context))

    @Synchronized
    fun clear(context: Context) {
        runCatching { file(context).writeText("") }
    }
}


/** Pure export selection, unit-testable. */
object LogExportLogic {
    const val MAX_EXPORT_CHARS = 60_000
    private val PRIORITY = listOf("[download]", "[usage]")

    fun select(raw: String, maxChars: Int = MAX_EXPORT_CHARS): String {
        if (raw.length <= maxChars) return raw
        val lines = raw.lines().filter { it.isNotBlank() }
        val priority = lines.filter { line ->
            PRIORITY.any { line.contains(it) }
        }.takeLast(300)
        val header = "[export truncated: newest tail + " +
            "priority download/usage lines; full buffer " +
            "${raw.length} chars]\n"
        val priorityBlock = if (priority.isEmpty()) "" else
            "--- priority [download]/[usage] (newest last) ---\n" +
                priority.joinToString("\n") + "\n" +
                "--- chronological tail (newest last) ---\n"
        val tailBudget = (maxChars - header.length -
            priorityBlock.length).coerceAtLeast(1_000)
        // Tail by whole lines, newest last.
        val tailLines = ArrayDeque<String>()
        var used = 0
        for (line in lines.asReversed()) {
            if (used + line.length + 1 > tailBudget) break
            tailLines.addFirst(line)
            used += line.length + 1
        }
        return header + priorityBlock +
            tailLines.joinToString("\n") + "\n"
    }
}
