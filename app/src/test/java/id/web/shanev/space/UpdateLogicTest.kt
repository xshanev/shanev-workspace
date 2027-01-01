package id.web.shanev.space

import id.web.shanev.space.util.ChangelogKind
import id.web.shanev.space.util.UpdateInfoFormat
import id.web.shanev.space.util.UpdateLogic
import id.web.shanev.space.util.UpdateDownloadSize
import id.web.shanev.space.util.UpdateMeta
import id.web.shanev.space.util.parseChangelog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateLogicTest {

    @Test
    fun firstInstallShowsNothing() {
        assertEquals(
            UpdateLogic.WhatsNewAction.RECORD_ONLY,
            UpdateLogic.whatsNewAction(0, 24, onboardingDone = false)
        )
    }

    @Test
    fun legacyUpgradeShowsOnce() {
        // Existing user, dialog never existed before: lastSeen = 0
        // but onboarding was finished on an older build.
        assertEquals(
            UpdateLogic.WhatsNewAction.SHOW,
            UpdateLogic.whatsNewAction(0, 24, onboardingDone = true)
        )
    }

    @Test
    fun upgradeShows() {
        assertEquals(
            UpdateLogic.WhatsNewAction.SHOW,
            UpdateLogic.whatsNewAction(23, 24, onboardingDone = true)
        )
    }

    @Test
    fun sameVersionShowsNothing() {
        assertEquals(
            UpdateLogic.WhatsNewAction.NONE,
            UpdateLogic.whatsNewAction(24, 24, onboardingDone = true)
        )
        assertEquals(
            UpdateLogic.WhatsNewAction.NONE,
            UpdateLogic.whatsNewAction(25, 24, onboardingDone = true)
        )
    }

    @Test
    fun notifyOncePerVersion() {
        assertTrue(
            UpdateLogic.shouldNotifyUpdate("1.0.24", "", "1.0.23")
        )
        assertFalse(
            UpdateLogic.shouldNotifyUpdate("1.0.24", "", "1.0.24")
        )
        assertFalse(
            UpdateLogic.shouldNotifyUpdate("1.0.24", "1.0.24", "")
        )
        assertFalse(UpdateLogic.shouldNotifyUpdate("", "", ""))
    }

    @Test
    fun changelogSections() {
        val log = parseChangelog(
            """
            Date: 2027-01-01
            ## What's new
            - **Download** indicator
            ## Fixed
            - Blob stall
            [Removed] Old tour
            Random line
            """.trimIndent()
        )
        assertEquals("2027-01-01", log.date)
        assertEquals(
            listOf(
                ChangelogKind.NEW, ChangelogKind.FIXED,
                ChangelogKind.REMOVED, ChangelogKind.OTHER
            ),
            log.sections.map { it.kind }
        )
        assertEquals("Download indicator", log.sections[0].items[0])
    }

    @Test
    fun changelogAllCategories() {
        val log = parseChangelog(
            """
            stray
            ## What's new
            - A
            ## Improved
            - B
            [Fixed] C
            Performance: D
            ## UI
            - E
            ## Security
            - F
            ## Breaking changes
            - G
            ## Removed
            - H
            """.trimIndent()
        )
        assertEquals(
            listOf(
                ChangelogKind.NEW, ChangelogKind.IMPROVED,
                ChangelogKind.FIXED, ChangelogKind.PERFORMANCE,
                ChangelogKind.UI, ChangelogKind.SECURITY,
                ChangelogKind.BREAKING, ChangelogKind.REMOVED,
                ChangelogKind.OTHER
            ),
            log.sections.map { it.kind }
        )
        assertEquals(listOf("stray"), log.sections.last().items)
    }

    @Test
    fun changelogAliases() {
        val log = parseChangelog(
            "## Bug fixes\n- x\n## Design\n- y\n" +
                "## Privacy\n- z\n[Perf] fast\n"
        )
        assertEquals(
            listOf(
                ChangelogKind.FIXED, ChangelogKind.PERFORMANCE,
                ChangelogKind.UI, ChangelogKind.SECURITY
            ),
            log.sections.map { it.kind }
        )
    }

    @Test
    fun changelogPlainNotesKept() {
        val log = parseChangelog("Just one line of notes.")
        assertEquals(1, log.sections.size)
        assertEquals(ChangelogKind.OTHER, log.sections[0].kind)
    }

    @org.junit.Test
    fun updateMetaDeltaSummary() {
        val meta = UpdateMeta(
            versionName = "1.0.26", fromVersion = "1.0.25",
            publishedAt = "2027-01-01T10:00:00Z",
            apkSizeBytes = 27_000_000, deltaSizeBytes = 2_100_000
        )
        org.junit.Assert.assertTrue(meta.isDelta)
        org.junit.Assert.assertEquals(2_100_000, meta.downloadSizeBytes)
        org.junit.Assert.assertEquals(24_900_000, meta.savedBytes)
        org.junit.Assert.assertEquals(meta, UpdateMeta.decode(meta.encode()))
        val lines = UpdateInfoFormat.summaryLines(meta).toMap()
        org.junit.Assert.assertEquals("1.0.25 \u2192 1.0.26", lines["Version"])
        org.junit.Assert.assertTrue(lines["Download"]!!.contains("delta"))
        org.junit.Assert.assertEquals("1 Jan 2027",
            UpdateInfoFormat.date(meta.publishedAt).let {
                // Zone-dependent day; only shape is asserted.
                it.replace(Regex("^\\d+"), "1")
            })
    }

    @Test
    fun downloadSizeNeverFlickersFromFullToDelta() {
        // Delta present: first frame already shows the patch size,
        // and the HTTP Content-Length cannot change it.
        val initial = UpdateDownloadSize.initial(
            apkSizeBytes = 27_000_000, deltaSizeBytes = 2_100_000
        )
        assertEquals(2_100_000, initial)
        assertEquals(
            initial,
            UpdateDownloadSize.confirmed(initial, 2_100_000)
        )
        assertEquals(
            initial,
            UpdateDownloadSize.confirmed(initial, 27_000_000)
        )
        // No delta: full APK size from the first frame.
        assertEquals(
            27_000_000,
            UpdateDownloadSize.initial(27_000_000, 0)
        )
        // No metadata: unknown -> skeleton, Content-Length fills in.
        assertEquals(0, UpdateDownloadSize.initial(0, 0))
        assertFalse(UpdateDownloadSize.isKnown(0))
        assertEquals(
            2_100_000,
            UpdateDownloadSize.confirmed(0, 2_100_000)
        )
        assertTrue(UpdateDownloadSize.isKnown(2_100_000))
    }
}
