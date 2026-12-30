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

    private const val MAX_BYTES = 256 * 1024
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

    @Synchronized
    fun clear(context: Context) {
        runCatching { file(context).writeText("") }
    }
}
