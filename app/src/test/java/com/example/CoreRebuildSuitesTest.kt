package com.example

import com.example.data.archive.ArchiveFormat
import com.example.data.archive.ConflictResolution
import com.example.data.archive.MultiFormatArchiveEngine
import com.example.data.archive.SmartArchiveSettings
import com.example.data.network.DownloadManagerEngine
import com.example.data.network.WebDavClient
import com.example.data.productivity.OfficeReaderEngine
import com.example.data.security.SecurityVaultEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class CoreRebuildSuitesTest {

    @Test
    fun multiFormatArchiveRoundTripTarGzAndBzip2AndSmartReplace() {
        val tempDir = Files.createTempDirectory("br_multi_arc").toFile()
        try {
            val src = File(tempDir, "notes.txt").apply { writeText("BladeRunner OTG Core Rebuild Test") }

            // TAR.GZ compress & extract with delete original archive toggle
            val tarGz = File(tempDir, "bundle.tar.gz")
            val compRes = MultiFormatArchiveEngine.compress(
                sources = listOf(src),
                outputFile = tarGz,
                format = ArchiveFormat.TAR_GZ,
                smartSettings = SmartArchiveSettings(
                    smartReplacementEnabled = true,
                    replaceExistingArchiveAfterCompress = true,
                    deleteOriginalArchiveAfterExtract = false,
                    preserveOriginalFiles = true
                )
            )
            assertTrue(tarGz.exists())
            assertTrue(src.exists()) // preserved because preserveOriginalFiles = true
            assertEquals(1, compRes.entryCount)

            val outDir = File(tempDir, "extracted_tgz")
            val extRes = MultiFormatArchiveEngine.extractTarBased(
                archiveFile = tarGz,
                destDir = outDir,
                format = ArchiveFormat.TAR_GZ,
                conflict = ConflictResolution.RENAME,
                smartSettings = SmartArchiveSettings(
                    smartReplacementEnabled = true,
                    deleteOriginalArchiveAfterExtract = true
                )
            )
            assertEquals(1, extRes.entryCount)
            assertEquals(1, extRes.deletedSourcesCount)
            assertTrue(!tarGz.exists())
            assertEquals("BladeRunner OTG Core Rebuild Test", File(outDir, "notes.txt").readText())

            // TAR.BZ2 compress & extract
            val tarBz2 = File(tempDir, "bundle.tar.bz2")
            MultiFormatArchiveEngine.compress(listOf(src), tarBz2, ArchiveFormat.BZIP2)
            assertTrue(tarBz2.exists())
            val outBz2 = File(tempDir, "extracted_bz2")
            val extBz2 = MultiFormatArchiveEngine.extractTarBased(tarBz2, outBz2, ArchiveFormat.BZIP2)
            assertEquals(1, extBz2.entryCount)
            assertEquals("BladeRunner OTG Core Rebuild Test", File(outBz2, "notes.txt").readText())

            // ZIP64 roundtrip
            val z64 = File(tempDir, "big.zip")
            MultiFormatArchiveEngine.compress(listOf(src), z64, ArchiveFormat.ZIP64)
            assertTrue(z64.exists() && z64.length() > 0L)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun unsupportedArchiveFormatsAreReportedHonestly() {
        assertNotNull(MultiFormatArchiveEngine.unsupportedFormatNote("backup.7z"))
        assertNotNull(MultiFormatArchiveEngine.unsupportedFormatNote("movie.rar"))
        assertNotNull(MultiFormatArchiveEngine.unsupportedFormatNote("logs.tar.xz"))
        assertNull(MultiFormatArchiveEngine.unsupportedFormatNote("safe.zip"))
    }

    @Test
    fun securityMagicBytesAndDoubleExtensionWarnings() {
        assertEquals("PDF Document", SecurityVaultEngine.classifyMagicBytes(byteArrayOf(0x25, 0x50, 0x44, 0x46, 0x2D)))
        assertEquals("PNG Image", SecurityVaultEngine.classifyMagicBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)))
        assertNotNull(SecurityVaultEngine.detectSuspiciousExtension("invoice.pdf.apk", "ZIP / APK / DOCX / XLSX / PPTX container"))
        assertNull(SecurityVaultEngine.detectSuspiciousExtension("notes.txt", "Unknown / Plain Text"))
    }

    @Test
    fun webDavOfflineGuardAndXmlParsing() {
        val blocked = WebDavClient.testConnection("https://example.com/dav", "u", "p", offlineOnlyMode = true)
        assertTrue(blocked.isFailure)
        val xml = """
            <D:multistatus xmlns:D="DAV:">
              <D:response><D:href>/dav/</D:href><D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat></D:response>
              <D:response><D:href>/dav/report.pdf</D:href><D:propstat><D:prop><D:getcontentlength>4096</D:getcontentlength></D:prop></D:propstat></D:response>
            </D:multistatus>
        """.trimIndent()
        val parsed = WebDavClient.parsePropfindResponse(xml, "https://example.com/dav")
        assertEquals(1, parsed.size)
        assertEquals("report.pdf", parsed[0].name)
        assertEquals(4096L, parsed[0].sizeBytes)
    }

    @Test
    fun downloadManagerOfflineGuardAndUniqueNaming() {
        val tempDir = Files.createTempDirectory("br_dl_test").toFile()
        try {
            File(tempDir, "app.apk").writeText("existing")
            val unique = DownloadManagerEngine.resolveUniqueTarget(tempDir, "app.apk")
            assertEquals("app_1.apk", unique.name)
            assertEquals("archive.zip", DownloadManagerEngine.inferFileNameFromUrl("https://host.org/files/archive.zip?token=1"))
            val blocked = DownloadManagerEngine.downloadWithResume("https://example.com/a.bin", unique, true, { false }) { _, _, _ -> }
            assertTrue(blocked.isFailure)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun officeReaderExtractsDocxTextHonestly() {
        val tempDir = Files.createTempDirectory("br_office_test").toFile()
        try {
            val docx = File(tempDir, "sample.docx")
            ZipOutputStream(FileOutputStream(docx)).use { zos ->
                zos.putNextEntry(ZipEntry("word/document.xml"))
                zos.write("<w:document><w:body><w:p><w:r><w:t>Hello BladeRunner</w:t></w:r></w:p></w:body></w:document>".toByteArray())
                zos.closeEntry()
            }
            val preview = OfficeReaderEngine.extractReadablePreview(docx).getOrThrow()
            assertTrue(preview.contains("READ-ONLY PREVIEW"))
            assertTrue(preview.contains("Hello BladeRunner"))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
