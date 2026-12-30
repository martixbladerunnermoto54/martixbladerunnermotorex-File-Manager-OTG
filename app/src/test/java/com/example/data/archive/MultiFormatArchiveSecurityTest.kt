package com.example.data.archive

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream

class MultiFormatArchiveSecurityTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun tarSymbolicLinksAreRejectedInsteadOfMaterializedAsFiles() {
        val archive = File(temp.root, "link.tar")
        TarArchiveOutputStream(FileOutputStream(archive)).use { output ->
            val link = TarArchiveEntry("linked-file", TarConstants.LF_SYMLINK).apply {
                linkName = "../../outside.txt"
            }
            output.putArchiveEntry(link)
            output.closeArchiveEntry()
        }

        val destination = File(temp.root, "extract")
        assertThrows(ArchiveSecurityException::class.java) {
            MultiFormatArchiveEngine.extractTarBased(
                archiveFile = archive,
                destDir = destination,
                format = ArchiveFormat.TAR
            )
        }
    }

    @Test
    fun tarExtractionDoesNotReplaceExistingFileUntilEntryIsFullyStaged() {
        val archive = File(temp.root, "data.tar")
        TarArchiveOutputStream(FileOutputStream(archive)).use { output ->
            val payload = "complete-payload".toByteArray()
            val entry = TarArchiveEntry("report.txt").apply { size = payload.size.toLong() }
            output.putArchiveEntry(entry)
            output.write(payload)
            output.closeArchiveEntry()
        }

        val destination = File(temp.root, "extract")
        destination.mkdirs()
        File(destination, "report.txt").writeText("keep-existing")
        val result = MultiFormatArchiveEngine.extractTarBased(
            archiveFile = archive,
            destDir = destination,
            format = ArchiveFormat.TAR,
            conflict = ConflictResolution.OVERWRITE
        )

        org.junit.Assert.assertTrue(result.verified)
        org.junit.Assert.assertEquals("complete-payload", File(destination, "report.txt").readText())
    }
    @Test
    fun standaloneGzipRespectsExtractionSizeLimitAndPreservesExistingOutput() {
        val archive = File(temp.root, "payload.gz")
        java.util.zip.GZIPOutputStream(FileOutputStream(archive)).use { gzip ->
            gzip.write(ByteArray(1024) { 0x41 })
        }
        val destination = File(temp.root, "gzip-output")
        destination.mkdirs()
        val existing = File(destination, "payload")
        existing.writeText("keep-this-file")

        assertThrows(ArchiveSecurityException::class.java) {
            ArchiveEngine.extractArchive(
                archiveFile = archive,
                destinationDir = destination,
                policy = ArchiveSecurityPolicy(maxTotalExtractedBytes = 100L)
            )
        }
        org.junit.Assert.assertEquals("keep-this-file", existing.readText())
        org.junit.Assert.assertTrue(archive.exists())
    }

    @Test
    fun disablingArchiveVerificationNeverDeletesOriginalSources() {
        val source = File(temp.root, "important.txt").apply { writeText("keep-original") }
        val output = File(temp.root, "unverified.zip")

        val result = ArchiveEngine.compressToZip(
            sources = listOf(source),
            outputZipFile = output,
            deleteSourcesAfterVerify = true,
            verifyArchive = false
        )

        org.junit.Assert.assertTrue(output.isFile)
        org.junit.Assert.assertTrue(source.isFile)
        org.junit.Assert.assertFalse(result.verified)
        org.junit.Assert.assertEquals("keep-original", source.readText())
    }

    @Test
    fun xapkInspectionAppliesDecompressionLimitToNonApkEntriesToo() {
        val bundle = File(temp.root, "payload.xapk")
        java.util.zip.ZipOutputStream(FileOutputStream(bundle)).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("base.apk"))
            zip.write(byteArrayOf(1, 2, 3, 4))
            zip.closeEntry()
            zip.putNextEntry(java.util.zip.ZipEntry("unused-data.bin"))
            zip.write(ByteArray(2048) { 0x42 })
            zip.closeEntry()
        }
        val output = File(temp.root, "converted")

        assertThrows(ArchiveSecurityException::class.java) {
            com.example.data.apk.ApkXapkConverterEngine.convertLocalXapkToApks(
                xapkFile = bundle,
                outputDir = output,
                baseOutputName = "converted",
                policy = ArchiveSecurityPolicy(maxTotalExtractedBytes = 100L)
            )
        }
        org.junit.Assert.assertTrue(output.listFiles().isNullOrEmpty())
    }

}
