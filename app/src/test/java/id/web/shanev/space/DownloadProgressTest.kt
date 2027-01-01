package id.web.shanev.space

import id.web.shanev.space.browser.DownloadEntry
import id.web.shanev.space.browser.DownloadStateLogic
import id.web.shanev.space.browser.DownloadStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadProgressTest {

    private fun entry(
        status: DownloadStatus = DownloadStatus.DOWNLOADING,
        downloaded: Long = 0,
        total: Long = 1000,
        lastProgressAt: Long = 0
    ) = DownloadEntry(
        id = 1, name = "file.pdf", status = status,
        downloadedBytes = downloaded, totalBytes = total,
        lastProgressAt = lastProgressAt
    )

    @Test
    fun percentNeedsKnownTotal() {
        assertEquals(25, entry(downloaded = 250).percent)
        assertNull(entry(downloaded = 250, total = -1).percent)
        assertEquals(100, entry(downloaded = 5000).percent)
    }

    @Test
    fun stallAfter15SecondsWithoutProgress() {
        val e = entry(lastProgressAt = 1_000)
        assertFalse(DownloadStateLogic.isStalled(e, 1_000 + 14_999))
        assertTrue(DownloadStateLogic.isStalled(e, 1_000 + 15_000))
        // Finished entries never stall.
        assertFalse(
            DownloadStateLogic.isStalled(
                entry(DownloadStatus.DONE, lastProgressAt = 0), 999_999
            )
        )
        // Already-stalled does not re-trigger.
        assertFalse(
            DownloadStateLogic.isStalled(
                entry(DownloadStatus.STALLED, lastProgressAt = 0), 999_999
            )
        )
    }

    @Test
    fun waitingNeverStalls() {
        // Approval/dialog waiting is not a byte stall; the ack
        // watchdog owns that path.
        assertFalse(
            DownloadStateLogic.isStalled(
                entry(DownloadStatus.WAITING, lastProgressAt = 0),
                999_999
            )
        )
        assertTrue(
            DownloadStateLogic.isStalled(
                entry(DownloadStatus.SAVING, lastProgressAt = 0),
                999_999
            )
        )
    }

    @Test
    fun speedFromSamples() {
        val prev = entry(downloaded = 0, lastProgressAt = 0)
        assertEquals(1000L, DownloadStateLogic.speed(prev, 1000, 1000))
        // No growth -> 0, never negative.
        assertEquals(0L, DownloadStateLogic.speed(prev, 0, 1000))
    }

    @Test
    fun formatBytesHuman() {
        assertEquals("512 B", DownloadStateLogic.formatBytes(512))
        assertEquals("1.5 KB", DownloadStateLogic.formatBytes(1536))
        assertEquals("?", DownloadStateLogic.formatBytes(-1))
    }

    @Test
    fun activeStatuses() {
        assertTrue(DownloadStatus.WAITING.active)
        assertTrue(DownloadStatus.STALLED.active)
        assertFalse(DownloadStatus.DONE.active)
        assertFalse(DownloadStatus.ERROR.active)
    }
}
