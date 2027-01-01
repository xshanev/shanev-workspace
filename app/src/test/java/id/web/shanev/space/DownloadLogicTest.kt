package id.web.shanev.space

import id.web.shanev.space.browser.DownloadLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadLogicTest {

    @Test
    fun blobIntentPreviewByDefault() {
        val preview = DownloadLogic.BlobIntent.PREVIEW
        // Plain blob anchor / navigation / window.open / location:
        // the site is showing a preview, not saving a file.
        assertEquals(preview, DownloadLogic.classifyBlobIntent(
            "click").intent)
        assertEquals(preview, DownloadLogic.classifyBlobIntent(
            "navigation").intent)
        assertEquals(preview, DownloadLogic.classifyBlobIntent(
            "window-open").intent)
        assertEquals(preview, DownloadLogic.classifyBlobIntent(
            "location").intent)
        assertEquals(preview, DownloadLogic.classifyBlobIntent(
            "anchor-click").intent)
        assertEquals(preview, DownloadLogic.classifyBlobIntent(
            "dispatch").intent)
        // Iframe src blob is the site's preview frame, even right
        // after an explicit download tap elsewhere.
        assertEquals(preview, DownloadLogic.classifyBlobIntent(
            "iframe-src", isSubframe = true,
            recentExplicitDownload = true).intent)
        assertEquals(preview, DownloadLogic.classifyBlobIntent(
            "navigation", isSubframe = true).intent)
        // Preview/view controls and target=_blank open, not save.
        assertEquals(preview, DownloadLogic.classifyBlobIntent(
            "click", label = "Preview").intent)
        assertEquals(preview, DownloadLogic.classifyBlobIntent(
            "click", label = "Lihat pratinjau").intent)
        assertEquals(preview, DownloadLogic.classifyBlobIntent(
            "click", target = "_blank").intent)
        assertEquals(preview, DownloadLogic.classifyBlobIntent(
            "click", label = "artifact.png").intent)
    }

    @Test
    fun requestBlobGateRejectsPlainNavigation() {
        // Device 20:50: blob navigation name=file reached
        // requestBlob with no intent line and auto-downloaded.
        assertFalse(DownloadLogic.isExplicitDownloadReason(
            "navigation"))
        assertFalse(DownloadLogic.isExplicitDownloadReason(
            "plain-navigation"))
        assertFalse(DownloadLogic.isExplicitDownloadReason(
            "download-listener"))
        assertFalse(DownloadLogic.isExplicitDownloadReason(null))
        assertTrue(DownloadLogic.isExplicitDownloadReason(
            "recent-explicit-download"))
        assertTrue(DownloadLogic.isExplicitDownloadReason("retry"))
        assertTrue(DownloadLogic.isExplicitDownloadReason(
            "content-disposition-attachment"))
    }

    @Test
    fun blobIntentDownloadOnlyOnExplicitSignal() {
        val download = DownloadLogic.BlobIntent.DOWNLOAD
        assertEquals(download, DownloadLogic.classifyBlobIntent(
            "click", hasDownloadAttribute = true).intent)
        // Download attribute beats a preview-ish label/target.
        assertEquals(download, DownloadLogic.classifyBlobIntent(
            "click", hasDownloadAttribute = true,
            label = "Preview", target = "_blank").intent)
        assertEquals(download, DownloadLogic.classifyBlobIntent(
            "click", label = "Download").intent)
        assertEquals(download, DownloadLogic.classifyBlobIntent(
            "click", label = "Simpan file").intent)
        assertEquals(download, DownloadLogic.classifyBlobIntent(
            "click", label = "Export as PDF").intent)
        // Async save flow: bare anchor/navigation shortly after an
        // explicit download tap still downloads.
        assertEquals(download, DownloadLogic.classifyBlobIntent(
            "anchor-click", recentExplicitDownload = true).intent)
        assertEquals(download, DownloadLogic.classifyBlobIntent(
            "navigation", recentExplicitDownload = true).intent)
        // Attachment disposition and user choice always download.
        assertEquals(download, DownloadLogic.classifyBlobIntent(
            "navigation",
            contentDisposition =
                "attachment; filename=\"a.zip\"").intent)
        assertEquals(download, DownloadLogic.classifyBlobIntent(
            "click", userChoseDownload = true).intent)
        assertEquals(download, DownloadLogic.classifyBlobIntent(
            "save-picker").intent)
        assertEquals(download, DownloadLogic.classifyBlobIntent(
            "retry").intent)
        // WebView could not display it inline: listener fallback.
        assertEquals(download, DownloadLogic.classifyBlobIntent(
            "download-listener").intent)
        // Inline disposition is not attachment.
        assertFalse(DownloadLogic.isAttachmentDisposition(
            "inline; filename=\"a.pdf\""))
        assertTrue(DownloadLogic.isPreviewableMime(
            "application/pdf"))
        assertFalse(DownloadLogic.isPreviewableMime(
            "application/zip"))
    }

    @Test
    fun contentDispositionFilename() {
        assertEquals(
            "report.pdf",
            DownloadLogic.parseContentDisposition(
                "attachment; filename=\"report.pdf\""
            )
        )
        assertEquals(
            "data.zip",
            DownloadLogic.parseContentDisposition(
                "attachment; filename=data.zip; size=10"
            )
        )
    }

    @Test
    fun contentDispositionRfc5987Wins() {
        assertEquals(
            "laporan akhir.pdf",
            DownloadLogic.parseContentDisposition(
                "attachment; filename=\"fallback.pdf\"; " +
                    "filename*=UTF-8''laporan%20akhir.pdf"
            )
        )
    }

    @Test
    fun blobGenericNameGetsMimeExtension() {
        assertEquals(
            "download.pdf",
            DownloadLogic.sanitiseFileName("downloadfile.bin", "application/pdf")
        )
        assertEquals(
            "download.zip",
            DownloadLogic.sanitiseFileName(null, "application/zip")
        )
        assertEquals(
            "photo.jpg",
            DownloadLogic.sanitiseFileName("photo.bin", "image/jpeg")
        )
    }

    @Test
    fun siteChosenNameAndExtensionKept() {
        assertEquals(
            "export-2027.csv",
            DownloadLogic.sanitiseFileName("export-2027.csv", "text/csv")
        )
        assertEquals(
            "archive.tar.gz",
            DownloadLogic.sanitiseFileName("archive.tar.gz", "application/gzip")
        )
    }

    @Test
    fun pathTraversalStripped() {
        assertEquals(
            "evil.pdf",
            DownloadLogic.sanitiseFileName("../../evil.pdf", "application/pdf")
        )
        assertEquals(
            "evil.pdf",
            DownloadLogic.sanitiseFileName("..\\..\\evil.pdf", "application/pdf")
        )
    }

    @Test
    fun fileNameFromUrl() {
        assertEquals(
            "my file.zip",
            DownloadLogic.fileNameFromUrl(
                "https://example.com/files/my%20file.zip?token=secret"
            )
        )
        assertEquals(
            null,
            DownloadLogic.fileNameFromUrl("https://example.com/download?id=3")
        )
    }

    @Test
    fun authHeadersOnlySameOrigin() {
        assertTrue(
            DownloadLogic.mayForwardAuthHeaders(
                "https://example.com/export",
                "https://example.com/export?x=1"
            )
        )
        assertFalse(
            DownloadLogic.mayForwardAuthHeaders(
                "https://example.com/export",
                "https://cdn.other.com/file.zip"
            )
        )
        assertFalse(
            DownloadLogic.mayForwardAuthHeaders(
                "https://example.com/export",
                "http://example.com/export"
            )
        )
        assertFalse(
            DownloadLogic.mayForwardAuthHeaders(
                "https://example.com:8443/export",
                "https://example.com/export"
            )
        )
    }

    @Test
    fun multipartEnctypeDetection() {
        assertTrue(DownloadLogic.isMultipartEnctype("multipart/form-data"))
        assertTrue(
            DownloadLogic.isMultipartEnctype(
                " Multipart/Form-Data ; boundary=x"
            )
        )
        assertFalse(
            DownloadLogic.isMultipartEnctype(
                "application/x-www-form-urlencoded"
            )
        )
        assertFalse(DownloadLogic.isMultipartEnctype(null))
        assertFalse(DownloadLogic.isMultipartEnctype(""))
    }

    @Test
    fun multipartCaptureCap() {
        val cap = DownloadLogic.MULTIPART_CAPTURE_CAP_BYTES
        assertEquals(32L * 1024 * 1024, cap)
        assertTrue(DownloadLogic.multipartCaptureAllowed(0))
        assertTrue(DownloadLogic.multipartCaptureAllowed(cap))
        assertFalse(DownloadLogic.multipartCaptureAllowed(cap + 1))
        assertFalse(DownloadLogic.multipartCaptureAllowed(-1))
    }

    @Test
    fun multipartChunkFitsDeclaredAndCap() {
        // Within declared part size and total cap.
        assertTrue(
            DownloadLogic.multipartChunkFits(0, 100, 100, 0)
        )
        // Beyond the part's declared size: page streamed extra.
        assertFalse(
            DownloadLogic.multipartChunkFits(90, 20, 100, 90)
        )
        // Within part, beyond total cap.
        val cap = DownloadLogic.MULTIPART_CAPTURE_CAP_BYTES
        assertFalse(
            DownloadLogic.multipartChunkFits(0, 10, cap + 10, cap - 5)
        )
        assertFalse(
            DownloadLogic.multipartChunkFits(0, -1, 100, 0)
        )
    }

    @Test
    fun multipartFileNameSanitisedButBlankStaysBlank() {
        // No file selected: browser sends filename="" and servers
        // distinguish it, so blank must survive.
        assertEquals("", DownloadLogic.sanitiseMultipartFileName(""))
        assertEquals("", DownloadLogic.sanitiseMultipartFileName(null))
        assertEquals(
            "photo.jpg",
            DownloadLogic.sanitiseMultipartFileName(
                "C:\\fakepath\\photo.jpg"
            )
        )
        assertEquals(
            "evil.pdf",
            DownloadLogic.sanitiseMultipartFileName("../../evil.pdf")
        )
        // Quote/CR/LF can never break the disposition header.
        val cleaned = DownloadLogic.sanitiseMultipartFileName(
            "a\"b\r\nc.txt"
        )
        assertFalse(cleaned.contains('"'))
        assertFalse(cleaned.contains('\r'))
        assertFalse(cleaned.contains('\n'))
    }

    @Test
    fun multipartAttachmentSummaryNamesFilesAndSizes() {
        val summary = DownloadLogic.multipartAttachmentSummary(
            listOf(
                DownloadLogic.CapturedFilePart("laporan.pdf", 1536),
                DownloadLogic.CapturedFilePart("", 0),
                DownloadLogic.CapturedFilePart(
                    "foto.png", 2 * 1024 * 1024
                )
            )
        )
        assertTrue(summary.contains("laporan.pdf (1.5 KB)"))
        assertTrue(summary.contains("foto.png (2.0 MB)"))
        assertTrue(summary.contains("1 empty file field(s)"))
        // Long lists collapse instead of flooding the dialog.
        val many = DownloadLogic.multipartAttachmentSummary(
            (1..8).map {
                DownloadLogic.CapturedFilePart("f$it.txt", 10)
            }
        )
        assertTrue(many.contains("f5.txt"))
        assertFalse(many.contains("f6.txt"))
        assertTrue(many.contains("3 more file(s)"))
        assertEquals(
            "",
            DownloadLogic.multipartAttachmentSummary(emptyList())
        )
    }

    @Test
    fun resolvePrefersContentDisposition() {
        assertEquals(
            "from-header.pdf",
            DownloadLogic.resolveFileName(
                "suggested.pdf",
                "https://example.com/from-url.pdf",
                "attachment; filename=\"from-header.pdf\"",
                "application/pdf"
            )
        )
    }

    @Test
    fun saveAttemptsLayeredFallbacks() {
        val auto = DownloadLogic.saveAttempts("AUTO", false, false)
        assertEquals(
            listOf(
                DownloadLogic.SaveAttempt.MEDIASTORE_DOWNLOADS,
                DownloadLogic.SaveAttempt.APP_EXTERNAL_DOWNLOADS,
                DownloadLogic.SaveAttempt.ASK_USER
            ), auto
        )
        assertEquals(
            DownloadLogic.SaveAttempt.ASK_USER,
            DownloadLogic.saveAttempts("ASK", false, false).first()
        )
        assertEquals(
            DownloadLogic.SaveAttempt.CHOSEN_FOLDER,
            DownloadLogic.saveAttempts("FOLDER", false, true).first()
        )
        // Folder mode without a folder falls back to automatic.
        assertEquals(
            DownloadLogic.SaveAttempt.MEDIASTORE_DOWNLOADS,
            DownloadLogic.saveAttempts("FOLDER", false, false).first()
        )
        assertEquals(
            DownloadLogic.SaveAttempt.CHOSEN_DOCUMENT,
            DownloadLogic.saveAttempts("AUTO", true, false).first()
        )
    }

    @Test
    fun mediaStoreMimeCleaned() {
        assertEquals(
            "application/zip",
            DownloadLogic.mediaStoreMime("application/zip; charset=binary")
        )
        assertEquals(
            "application/octet-stream",
            DownloadLogic.mediaStoreMime("*/*")
        )
        assertEquals(
            "application/octet-stream",
            DownloadLogic.mediaStoreMime(null)
        )
    }

    @Test
    fun duplicateNotificationWindow() {
        val now = 1_000_000L
        assertTrue(
            DownloadLogic.isDuplicateNotification(now - 60_000, now)
        )
        assertFalse(
            DownloadLogic.isDuplicateNotification(
                now - DownloadLogic.NOTIFICATION_DEDUPE_WINDOW_MS - 1,
                now
            )
        )
        assertFalse(DownloadLogic.isDuplicateNotification(0, now))
    }

    @Test
    fun downloadNotificationThrottleAndDedupe() {
        // Identical signature never re-posts, even forced.
        assertFalse(
            DownloadLogic.shouldPostDownloadNotification(
                "a", "a", 0, 10_000, force = true
            )
        )
        // Progress inside throttle window is held.
        assertFalse(
            DownloadLogic.shouldPostDownloadNotification(
                "a", "b", 10_000, 10_500, force = false
            )
        )
        // After throttle, or forced transition, it posts.
        assertTrue(
            DownloadLogic.shouldPostDownloadNotification(
                "a", "b", 10_000, 12_000, force = false
            )
        )
        assertTrue(
            DownloadLogic.shouldPostDownloadNotification(
                "a", "done", 10_000, 10_100, force = true
            )
        )
    }

    // REMOVE-AFTER-PROOF: strategy race arbitration.
    @Test
    fun strategyRaceFinalFailureOnlyWhenAllFailed() {
        val expected = DownloadLogic.parseStrategies("A,B,C,D,E") - "E"
        assertEquals(setOf("A", "B", "C", "D"), expected)
        assertFalse(
            DownloadLogic.allStrategiesFailed(
                expected, setOf("A", "B"), 1, false
            )
        )
        assertFalse(
            DownloadLogic.allStrategiesFailed(
                expected, setOf("A", "B", "C", "D"), 0, true
            )
        )
        assertTrue(
            DownloadLogic.allStrategiesFailed(
                expected, setOf("A", "B", "C", "D"), 0, false
            )
        )
        assertEquals(
            setOf("B", "C"), DownloadLogic.parseStrategies("x,,")
        )
    }
}
