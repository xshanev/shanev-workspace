package id.web.shanev.space

import id.web.shanev.space.util.LogExportLogic
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLogExportTest {
    @Test
    fun exportKeepsNewestTailAndPriorityLines() {
        val old = (1..2000).joinToString("\n") {
            "2027-01-01 18:15:00 [diag] shadow-root x$it"
        }
        val raw = old + "\n" +
            "2027-01-01 19:43:00 [download] detected click\n" +
            "2027-01-01 19:43:20 [usage] host=muse.ai stage=done\n" +
            "2027-01-01 19:44:00 [app] newest"
        val out = LogExportLogic.select(raw, maxChars = 4_000)
        assertTrue(out.contains("19:43:00 [download]"))
        assertTrue(out.contains("19:43:20 [usage]"))
        assertTrue(out.contains("19:44:00 [app] newest"))
        assertFalse(out.contains("shadow-root x1\n"))
        assertTrue(out.length <= 4_200)
    }

    @Test
    fun shortLogUnchanged() {
        val raw = "a\nb\n"
        assertTrue(LogExportLogic.select(raw) == raw)
    }
}
