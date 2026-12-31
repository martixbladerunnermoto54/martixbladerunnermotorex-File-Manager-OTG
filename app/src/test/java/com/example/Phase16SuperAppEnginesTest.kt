package com.example

import com.example.data.BatchRenameEntryInput
import com.example.data.BatchRenamePlanner
import com.example.data.BatchRenameRule
import com.example.data.CsvDelimiterMode
import com.example.data.FileHashes
import com.example.data.HashMatchResult
import com.example.data.NodeSource
import com.example.data.RenameCaseMode
import com.example.data.UnifiedNode
import com.example.data.compat.PlatformCompat
import com.example.data.media.SubtitleParser
import com.example.data.media.formatMediaDuration
import com.example.data.office.OfficeBlock
import com.example.data.office.OfficeDocumentParser
import com.example.data.office.ParsedOfficeDocument
import com.example.data.security.VaultCrypto
import com.example.data.tools.ChecksumCrc32Helper
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Pure-JVM regression suite covering the BladeRunner OTG Super-App engines:
 * - Android 8.0 (API 26) through Android 16/17 (API 36–37) compatibility guards
 * - UnifiedNode storage source inference & media/office/CSV classification
 * - SubtitleParser (.srt, .vtt, .ass) parsing, tag stripping, and timestamp lookup
 * - Offline Office Suite parser (DOCX, XLSX, PPTX, RFC-4180 CSV/TSV)
 * - AES-256-GCM Safe Vault crypto & PBKDF2-SHA256 PIN verification
 * - CRC32 checksum engine & FileHashes verification
 * - Enhanced BatchRenamePlanner template tokens & case modes
 */
class Phase16SuperAppEnginesTest {

    @Test
    fun platformCompat_coversAndroid8ThroughAndroid17Matrix() {
        // Android 8.0 (API 26)
        assertTrue(PlatformCompat.supportsNotificationChannels(26))
        assertTrue(PlatformCompat.supportsPictureInPicture(26))
        assertTrue(PlatformCompat.supportsKeyStoreAes256Gcm(26))
        assertTrue(PlatformCompat.usesLegacyStorageFlow(26))
        assertFalse(PlatformCompat.supportsAllFilesAccess(26))
        assertFalse(PlatformCompat.supportsMaterialYouDynamicColor(26))

        // Android 11 (API 30)
        assertTrue(PlatformCompat.supportsAllFilesAccess(30))
        assertFalse(PlatformCompat.supportsMaterialYouDynamicColor(30))

        // Android 12 (API 31)
        assertTrue(PlatformCompat.supportsMaterialYouDynamicColor(31))

        // Android 13 (API 33), 14 (API 34), 15 (API 35)
        assertTrue(PlatformCompat.requiresPostNotificationsRuntime(33))
        assertTrue(PlatformCompat.requiresTypedForegroundServices(34))
        assertTrue(PlatformCompat.enforcesEdgeToEdge(35))

        // Android 16 (API 36) & Android 17 (API 37)
        assertTrue(PlatformCompat.apiTierLabel(36).contains("Android 16"))
        assertTrue(PlatformCompat.apiTierLabel(37).contains("Android 17"))

        // Low-RAM memory budget caps safely
        val lowRam = PlatformCompat.computeMemoryBudget(isLowRamDevice = true, sdkInt = 28, requestedCacheMb = 256, requestedConcurrency = 4)
        assertTrue(lowRam.isLowRamProfile)
        assertEquals(32 * 1024, lowRam.streamBufferBytes)
        assertTrue(lowRam.thumbnailCacheMb <= 48)
        assertTrue(lowRam.maxConcurrentTransfers <= 2)
    }

    @Test
    fun unifiedNode_infersSourcesAndSuperAppFileTypes() {
        assertEquals(NodeSource.USB_OTG, UnifiedNode.inferSource("usb://1001/0/movies/demo.mkv"))
        assertEquals(NodeSource.SAF, UnifiedNode.inferSource("content://com.android.externalstorage.documents/tree/primary"))
        assertEquals(NodeSource.LOCAL, UnifiedNode.inferSource("file:///storage/emulated/0/Music/track.flac"))
        assertEquals(NodeSource.ARCHIVE, UnifiedNode.inferSource("file:///tmp/data.zip", archivePath = "docs/report.docx"))

        val mkv = UnifiedNode("otg://1/0/clip.mkv", "clip.mkv", 1024L, 0L, false, "video/x-matroska", NodeSource.USB_OTG)
        val flac = UnifiedNode("file:///music/song.flac", "song.flac", 2048L, 0L, false, "audio/flac", NodeSource.LOCAL)
        val docx = UnifiedNode("file:///docs/plan.docx", "plan.docx", 512L, 0L, false, "application/vnd.openxmlformats-officedocument.wordprocessingml.document", NodeSource.LOCAL)
        val csv = UnifiedNode("file:///docs/data.csv", "data.csv", 128L, 0L, false, "text/csv", NodeSource.LOCAL)
        val srt = UnifiedNode("file:///movies/clip.srt", "clip.srt", 64L, 0L, false, "text/plain", NodeSource.LOCAL)

        assertTrue(mkv.isVideoPlayable)
        assertTrue(flac.isAudioPlayable)
        assertTrue(docx.isOfficeDocument)
        assertTrue(csv.isCsvDocument)
        assertTrue(srt.isSubtitleFile)
    }

    @Test
    fun subtitleParser_parsesSrtVttAssAndFindsActiveCue() {
        val srt = """
            1
            00:00:01,500 --> 00:00:04,000
            <i>Hello</i> <b>BladeRunner</b>!

            2
            00:00:05,000 --> 00:00:08,250
            USB OTG Streaming Ready
        """.trimIndent()

        val srtCues = SubtitleParser.parse(srt, "srt")
        assertEquals(2, srtCues.size)
        assertEquals("Hello BladeRunner!", srtCues[0].text)
        assertEquals(1500L, srtCues[0].startMs)
        assertEquals("USB OTG Streaming Ready", SubtitleParser.findCueAt(srtCues, 6000L)?.text)
        assertEquals(null, SubtitleParser.findCueAt(srtCues, 4500L))

        val vtt = """
            WEBVTT

            00:02.000 --> 00:05.500
            WebVTT Line 1
            Line 2
        """.trimIndent()
        val vttCues = SubtitleParser.parse(vtt, "vtt")
        assertEquals(1, vttCues.size)
        assertEquals(2000L, vttCues[0].startMs)
        assertTrue(vttCues[0].text.contains("Line 2"))

        val ass = """
            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 0,0:00:10.00,0:00:12.50,Default,,0,0,0,,{\i1}Styled ASS\NSecond Line
        """.trimIndent()
        val assCues = SubtitleParser.parse(ass, "ass")
        assertEquals(1, assCues.size)
        assertEquals(10_000L, assCues[0].startMs)
        assertEquals("Styled ASS\nSecond Line", assCues[0].text)
        assertEquals("01:05", formatMediaDuration(65_000L))
    }

    @Test
    fun officeDocumentParser_parsesDocxXlsxPptxAndCsvOffline() {
        // 1. Synthetic DOCX
        val docxBytes = buildZipBytes(
            "word/document.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:body>
                    <w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>Project Spec</w:t></w:r></w:p>
                    <w:p><w:r><w:t>Offline DOCX engine works cleanly.</w:t></w:r></w:p>
                  </w:body>
                </w:document>
            """.trimIndent()
        )
        val parsedDocx = OfficeDocumentParser.parseOfficeBytes("spec.docx", docxBytes).getOrThrow()
        assertTrue(parsedDocx is ParsedOfficeDocument.WordDoc)
        val wordDoc = parsedDocx as ParsedOfficeDocument.WordDoc
        assertTrue(wordDoc.blocks.any { it is OfficeBlock.Heading && it.text == "Project Spec" })
        assertTrue(wordDoc.blocks.any { it is OfficeBlock.Paragraph && it.text.contains("Offline DOCX") })

        // 2. Synthetic XLSX
        val xlsxBytes = buildZipBytes(
            "xl/workbook.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheets><sheet name="Budget" sheetId="1"/></sheets>
                </workbook>
            """.trimIndent(),
            "xl/sharedStrings.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <si><t>Item</t></si>
                  <si><t>USB SSD</t></si>
                </sst>
            """.trimIndent(),
            "xl/worksheets/sheet1.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    <row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1"><v>100</v></c></row>
                    <row r="2"><c r="A2" t="s"><v>1</v></c><c r="B2"><v>250</v></c></row>
                  </sheetData>
                </worksheet>
            """.trimIndent()
        )
        val parsedXlsx = OfficeDocumentParser.parseOfficeBytes("budget.xlsx", xlsxBytes).getOrThrow()
        assertTrue(parsedXlsx is ParsedOfficeDocument.SpreadsheetDoc)
        val sheetDoc = parsedXlsx as ParsedOfficeDocument.SpreadsheetDoc
        assertEquals(1, sheetDoc.sheets.size)
        assertEquals("Budget", sheetDoc.sheets[0].name)
        assertEquals("USB SSD", sheetDoc.sheets[0].rows[1][0])
        assertEquals("250", sheetDoc.sheets[0].rows[1][1])

        // 3. Synthetic PPTX
        val pptxBytes = buildZipBytes(
            "ppt/slides/slide1.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                       xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                  <p:cSld><p:spTree><p:sp><p:txBody>
                    <a:p><a:r><a:t>BladeRunner Keynote</a:t></a:r></a:p>
                    <a:p><a:r><a:t>100% Offline Pure Kotlin</a:t></a:r></a:p>
                  </p:txBody></p:sp></p:spTree></p:cSld>
                </p:sld>
            """.trimIndent(),
            "ppt/notesSlides/notesSlide1.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <p:notes xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                         xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                  <p:cSld><p:spTree><p:sp><p:txBody>
                    <a:p><a:r><a:t>Mention Android 8 to 17 compatibility.</a:t></a:r></a:p>
                  </p:txBody></p:sp></p:spTree></p:cSld>
                </p:notes>
            """.trimIndent()
        )
        val parsedPptx = OfficeDocumentParser.parseOfficeBytes("deck.pptx", pptxBytes).getOrThrow()
        assertTrue(parsedPptx is ParsedOfficeDocument.PresentationDoc)
        val deckDoc = parsedPptx as ParsedOfficeDocument.PresentationDoc
        assertEquals(1, deckDoc.slides.size)
        assertEquals("BladeRunner Keynote", deckDoc.slides[0].title)
        assertTrue(deckDoc.slides[0].speakerNotes.contains("Android 8 to 17"))

        // 4. Quoted RFC-4180 CSV & auto-delimiter
        val csvRows = OfficeDocumentParser.parseCsv("Name,Note\n\"Drive, USB\",\"OK \"\"Fast\"\"\"", CsvDelimiterMode.AUTO)
        assertEquals(2, csvRows.size)
        assertEquals("Drive, USB", csvRows[1][0])
        assertEquals("OK \"Fast\"", csvRows[1][1])
    }

    @Test
    fun vaultCrypto_hashesPinAndRoundTripsAes256Gcm() {
        val salt = VaultCrypto.generateSaltHex()
        val hash = VaultCrypto.hashPin("2049", salt)
        assertTrue(VaultCrypto.verifyPin("2049", salt, hash))
        assertFalse(VaultCrypto.verifyPin("0000", salt, hash))

        val key = VaultCrypto.generateRawAes256Key()
        val secretPayload = "BladeRunner OTG AES-256-GCM Secret Document".toByteArray(Charsets.UTF_8)
        val encrypted = VaultCrypto.encryptBytes(key, secretPayload)
        val decrypted = VaultCrypto.decryptBytes(key, encrypted)
        assertArrayEquals(secretPayload, decrypted)

        // Tamper detection (GCM authentication tag must reject modified ciphertext)
        val tampered = encrypted.copyOf()
        tampered[tampered.lastIndex] = (tampered[tampered.lastIndex].toInt() xor 0xFF).toByte()
        val tamperResult = runCatching { VaultCrypto.decryptBytes(key, tampered) }
        assertTrue(tamperResult.isFailure)
    }

    @Test
    fun crc32Helper_andBatchRenameTemplates_workDeterministically() {
        // Known standard IEEE 802.3 CRC32 for "123456789" is cbf43926
        val crc = ChecksumCrc32Helper.computeCrc32Hex("123456789".toByteArray(Charsets.US_ASCII))
        assertEquals("cbf43926", crc)

        val hashes = FileHashes(md5 = "a", sha1 = "b", sha256 = "c", crc32 = crc)
        assertEquals(HashMatchResult.MATCH_CRC32, hashes.verifyExpectedHash("CBF43926"))

        val inputs = listOf(
            BatchRenameEntryInput("1", "summer photo.jpg", isDirectory = false),
            BatchRenameEntryInput("2", "beach clip.jpg", isDirectory = false)
        )
        val plan = BatchRenamePlanner.buildPlan(
            inputs = inputs,
            rule = BatchRenameRule(
                templatePattern = "{name}_{counter:03}",
                caseMode = RenameCaseMode.TITLE,
                startNumber = 1
            ),
            nowMs = 1_700_000_000_000L
        )
        assertTrue(plan.canApply)
        assertNotNull(plan.items.firstOrNull())
        assertEquals("Summer_Photo_001.jpg", plan.items[0].targetName)
        assertEquals("Beach_Clip_002.jpg", plan.items[1].targetName)
    }

    private fun buildZipBytes(vararg entries: Pair<String, String>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((path, content) in entries) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }
}
