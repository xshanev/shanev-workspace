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
    fun stallKindDistinguishesChunkFlow() {
        val now = 100_000L
        // No chunk ever arrived.
        assertEquals(
            DownloadStateLogic.StallKind.NO_CHUNKS,
            DownloadStateLogic.stallKind(
                entry(lastProgressAt = 0), now
            )
        )
        // Chunks flowed, then stopped.
        assertEquals(
            DownloadStateLogic.StallKind.CHUNKS_STOPPED,
            DownloadStateLogic.stallKind(
                entry(downloaded = 500, lastProgressAt = 0)
                    .copy(chunkCount = 2, lastChunkAt = 0),
                now
            )
        )
        // Chunks still arriving but progress figure stale:
        // not a stall, a store/UI problem.
        val flowing = entry(downloaded = 500, lastProgressAt = 0)
            .copy(chunkCount = 9, lastChunkAt = now - 1_000)
        assertEquals(
            DownloadStateLogic.StallKind.FLOWING_UI_STALE,
            DownloadStateLogic.stallKind(flowing, now)
        )
        assertFalse(DownloadStateLogic.isStalled(flowing, now))
        // Saving phase stall is its own kind.
        assertEquals(
            DownloadStateLogic.StallKind.SAVING_STALLED,
            DownloadStateLogic.stallKind(
                entry(DownloadStatus.SAVING, lastProgressAt = 0),
                now
            )
        )
        // Healthy / waiting entries: no kind.
        assertEquals(
            DownloadStateLogic.StallKind.NONE,
            DownloadStateLogic.stallKind(
                entry(lastProgressAt = now), now
            )
        )
        assertEquals(
            DownloadStateLogic.StallKind.NONE,
            DownloadStateLogic.stallKind(
                entry(DownloadStatus.WAITING, lastProgressAt = 0),
                now
            )
        )
    }

    @Test
    fun waitingWatchdogBoundsAt20Seconds() {
        val waiting = entry(DownloadStatus.WAITING)
            .copy(
                stage = "waiting",
                waitingFor = "page to send the file",
                waitingSince = 1_000
            )
        assertFalse(
            DownloadStateLogic.waitingTimedOut(waiting, 20_999)
        )
        assertTrue(
            DownloadStateLogic.waitingTimedOut(waiting, 21_000)
        )
        // Detected-only entries expire quietly at 6 s instead.
        assertFalse(
            DownloadStateLogic.waitingTimedOut(
                waiting.copy(stage = "detected"), 999_999
            )
        )
        // Finished/downloading never time out as waiting.
        assertFalse(
            DownloadStateLogic.waitingTimedOut(
                waiting.copy(status = DownloadStatus.DOWNLOADING),
                999_999
            )
        )
        assertEquals(
            "Waiting for page to send the file · 7s",
            DownloadStateLogic.waitingLabel(
                waiting.copy(waitingElapsedSec = 7)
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
