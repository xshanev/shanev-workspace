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
