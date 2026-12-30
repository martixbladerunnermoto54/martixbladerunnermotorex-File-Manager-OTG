package com.example

import com.example.data.analysis.FileAnalysisTools
import com.example.data.archive.ArchiveEngine
import com.example.data.archive.ZipCompressionLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ArchiveAtomicReplaceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun compressToZip_withDeleteSource_verifiesAndDeletesOriginal() {
        val dir = tempFolder.newFolder("comp_del")
        val source = File(dir, "notes.txt").apply {
            writeText("BladeRunner OTG atomic compress & delete verification payload!\n".repeat(40))
        }
        val outZip = File(dir, "notes.zip")

        val result = ArchiveEngine.compressToZip(
            sources = listOf(source),
            outputZipFile = outZip,
            level = ZipCompressionLevel.MAX,
            deleteSourcesAfterVerify = true,
            verifyArchive = true
        )

        assertTrue(result.verified)
        assertTrue(outZip.exists() && outZip.length() > 0L)
        assertFalse("Original file must be deleted after verified compression", source.exists())
        assertEquals(1, result.deletedSourcesCount)
    }

    @Test
    fun extractArchive_withDeleteSourceAndSameBaseName_verifiesAndDeletesOldZip() {
        val dir = tempFolder.newFolder("ext_del")
        val originalPayload = "Exact restored data 1234567890"
        val src = File(dir, "report.txt").apply { writeText(originalPayload) }
        val archive = File(dir, "MyRenamedReport.zip")

        ArchiveEngine.compressToZip(listOf(src), archive, deleteSourcesAfterVerify = true, verifyArchive = true)
        assertFalse(src.exists())

        val outDir = File(dir, "out")
        val extractResult = ArchiveEngine.extractArchive(
            archiveFile = archive,
            destinationDir = outDir,
            deleteArchiveAfterVerify = true,
            verifyAfterExtract = true,
            preserveSameBaseName = true
        )

        assertTrue(extractResult.verified)
        assertFalse("Old archive must be deleted after verified extraction", archive.exists())
        assertEquals(1, extractResult.deletedSourcesCount)
        val restored = File(outDir, "MyRenamedReport.txt")
        assertTrue(restored.exists())
        assertEquals(originalPayload, restored.readText())
    }

    @Test
    fun compressToZip_selfProtectsParentFolderContainingOutputArchive() {
        val parent = tempFolder.newFolder("parent_folder")
        File(parent, "inside.txt").writeText("keep me safe")
        val outZip = File(parent, "backup.zip")

        val result = ArchiveEngine.compressToZip(
            sources = listOf(parent),
            outputZipFile = outZip,
            deleteSourcesAfterVerify = true,
            verifyArchive = true
        )

        assertTrue(outZip.exists())
        assertTrue("Parent folder containing destination archive must NOT be deleted", parent.exists())
        assertEquals(0, result.deletedSourcesCount)
        assertTrue(result.failedDeletions.isNotEmpty())
    }

    @Test
    fun splitAndJoin_roundTripWithDeleteSourcePreservesBytes() {
        val dir = tempFolder.newFolder("split_join")
        val original = File(dir, "blob.bin")
        val bytes = ByteArray(10_500) { ((it * 31 + 7) and 0xFF).toByte() }
        original.writeBytes(bytes)

        val partsDir = File(dir, "parts")
        val parts = FileAnalysisTools.splitFile(original, partsDir, chunkBytes = 4096L, deleteSourceAfterVerify = true)
        assertEquals(3, parts.size)
        assertFalse(original.exists())

        val joined = File(dir, "blob_restored.bin")
        FileAnalysisTools.joinParts(parts.first(), joined, deletePartsAfterVerify = true)
        assertTrue(joined.exists())
        assertEquals(bytes.toList(), joined.readBytes().toList())
        assertTrue(parts.none { it.exists() })
    }

    @Test
    fun batchRenamePlanner_appliesPrefixSuffixFindReplaceAndNumbering() {
        val plan = FileAnalysisTools.planBatchRename(
            names = listOf("IMG draft 1.jpg", "IMG draft 2.jpg"),
            prefix = "BR_",
            suffix = "_FINAL",
            findText = "draft ",
            replaceText = "",
            addNumbers = true
        )
        assertEquals("BR_IMG 1_FINAL_001.jpg", plan[0].second)
        assertEquals("BR_IMG 2_FINAL_002.jpg", plan[1].second)
    }
}
