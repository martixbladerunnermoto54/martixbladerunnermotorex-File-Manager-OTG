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
}
