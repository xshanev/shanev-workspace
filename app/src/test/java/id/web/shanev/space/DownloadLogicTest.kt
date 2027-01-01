package id.web.shanev.space

import id.web.shanev.space.browser.DownloadLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadLogicTest {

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
}
