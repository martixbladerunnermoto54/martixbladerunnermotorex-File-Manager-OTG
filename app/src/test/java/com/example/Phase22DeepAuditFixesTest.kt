package com.example

import com.example.data.StartupPreferencesCodec
import com.example.data.TextDocumentIO
import com.example.data.apk.ApkXapkConverterEngine
import com.example.data.apk.XapkManifestInfo
import com.example.data.apk.XapkSplitEntry
import com.example.data.office.OfficeBlock
import com.example.data.office.OfficeDocumentParser
import com.example.data.office.ParsedOfficeDocument
import com.example.data.storage.StorageDiagnosticMapper
import com.example.data.storage.StorageErrorCode
import com.example.ui.office.HexDumpFormatter
import com.example.ui.theme.AppearanceMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Pure-JVM regression tests for Phase 22 deep-audit fixes across:
 * - XAPK manifest parsing with varied key orders & extra properties
 * - ODT/ODP document order preservation & ODS repeated-cell/row expansion + blank-run skipping
 * - Locale.US safety under Turkish default locale
 * - HexDumpFormatter & atomic text save helper
 */
class Phase22DeepAuditFixesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parseXapkManifest_handlesReversedKeyOrderAndExtraFields() {
        val json = """
            {
              "xapk_version": 2,
              "package_name": "com.example.game",
              "name": "Star \"Runner\"",
              "version_code": "42",
              "version_name": "2.4.0",
              "total_size": 123456,
              "split_apks": [
                {"id": "base", "size": 1000, "file": "base.apk"},
                {"file": "config.arm64_v8a.apk", "id": "config.arm64_v8a", "abi": "arm64"}
              ]
            }
        """.trimIndent()

        val parsed = ApkXapkConverterEngine.parseXapkManifestJson(json)
        assertNotNull(parsed)
        assertEquals("com.example.game", parsed!!.packageName)
        assertEquals("Star \"Runner\"", parsed.appName)
        assertEquals(42L, parsed.versionCode)
        assertEquals(2, parsed.splitApks.size)
        assertEquals(XapkSplitEntry("base.apk", "base"), parsed.splitApks[0])
        assertEquals(XapkSplitEntry("config.arm64_v8a.apk", "config.arm64_v8a"), parsed.splitApks[1])
    }

    @Test
    fun buildAndParseXapkManifest_roundTripsCleanly() {
        val original = XapkManifestInfo(
            xapkVersion = 2,
            packageName = "com.test.suite",
            appName = "BladeRunner \"Pro\"",
            versionCode = 100L,
            versionName = "3.1.0",
            minSdkVersion = 24,
            targetSdkVersion = 36,
            totalSizeBytes = 999_999L,
            splitApks = listOf(
                XapkSplitEntry("base.apk", "base"),
                XapkSplitEntry("config.en.apk", "config.en")
            )
        )
        val json = ApkXapkConverterEngine.buildXapkManifestJson(original)
        val reparsed = ApkXapkConverterEngine.parseXapkManifestJson(json)
        assertEquals(original, reparsed)
    }

    @Test
    fun parseOdt_preservesHeadingAndParagraphOrder() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <office:document-content
                xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0">
              <office:body>
                <office:text>
                  <text:h text:outline-level="1">Chapter 1</text:h>
                  <text:p>Intro paragraph</text:p>
                  <text:h text:outline-level="2">Section 1.1</text:h>
                  <text:p>Follow-up details</text:p>
                </office:text>
              </office:body>
            </office:document-content>
        """.trimIndent()
        val zipBytes = createZipWithContentXml(xml)
        val doc = OfficeDocumentParser.parseOfficeBytes("notes.odt", zipBytes).getOrThrow()
        assertTrue(doc is ParsedOfficeDocument.WordDoc)
        val blocks = (doc as ParsedOfficeDocument.WordDoc).blocks
        assertEquals(4, blocks.size)
        assertEquals(OfficeBlock.Heading("Chapter 1", 1), blocks[0])
        assertEquals(OfficeBlock.Paragraph("Intro paragraph"), blocks[1])
        assertEquals(OfficeBlock.Heading("Section 1.1", 2), blocks[2])
        assertEquals(OfficeBlock.Paragraph("Follow-up details"), blocks[3])
    }

    @Test
    fun parseOds_expandsSmallRepeatsAndSkipsHugeTrailingEmptyRuns() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <office:document-content
                xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0"
                xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0">
              <office:body>
                <office:spreadsheet>
                  <table:table table:name="Inventory">
                    <table:table-row>
                      <table:table-cell><text:p>A</text:p></table:table-cell>
                      <table:table-cell table:number-columns-repeated="2"><text:p>B</text:p></table:table-cell>
                      <table:table-cell table:number-columns-repeated="16380"/>
                    </table:table-row>
                    <table:table-row table:number-rows-repeated="2">
                      <table:table-cell><text:p>Item</text:p></table:table-cell>
                      <table:table-cell><text:p>10</text:p></table:table-cell>
                      <table:table-cell><text:p>OK</text:p></table:table-cell>
                    </table:table-row>
                    <table:table-row table:number-rows-repeated="5000">
                      <table:table-cell table:number-columns-repeated="16384"/>
                    </table:table-row>
                  </table:table>
                </office:spreadsheet>
              </office:body>
            </office:document-content>
        """.trimIndent()
        val zipBytes = createZipWithContentXml(xml)
        val doc = OfficeDocumentParser.parseOfficeBytes("sheet.ods", zipBytes).getOrThrow()
        assertTrue(doc is ParsedOfficeDocument.SpreadsheetDoc)
        val sheet = (doc as ParsedOfficeDocument.SpreadsheetDoc).sheets.single()
        assertEquals("Inventory", sheet.name)
        assertEquals(3, sheet.rows.size)
        assertEquals(listOf("A", "B", "B"), sheet.rows[0])
        assertEquals(listOf("Item", "10", "OK"), sheet.rows[1])
        assertEquals(listOf("Item", "10", "OK"), sheet.rows[2])
    }

    @Test
    fun parseOdp_preservesHeadingAndParagraphOrder() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <office:document-content
                xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"
                xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0">
              <office:body>
                <office:presentation>
                  <draw:page draw:name="page1">
                    <text:h>Deck Title</text:h>
                    <text:p>Point One</text:p>
                    <text:p>Point Two</text:p>
                  </draw:page>
                </office:presentation>
              </office:body>
            </office:document-content>
        """.trimIndent()
        val zipBytes = createZipWithContentXml(xml)
        val doc = OfficeDocumentParser.parseOfficeBytes("deck.odp", zipBytes).getOrThrow()
        assertTrue(doc is ParsedOfficeDocument.PresentationDoc)
        val slide = (doc as ParsedOfficeDocument.PresentationDoc).slides.single()
        assertEquals("Deck Title", slide.title)
        assertEquals(listOf("Point One", "Point Two"), slide.bodyLines)
    }

    @Test
    fun localeSensitiveCodecs_remainSafeUnderTurkishLocale() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals(AppearanceMode.LIGHT, StartupPreferencesCodec.appearanceFromKey("LIGHT"))
            val diag = StorageDiagnosticMapper.classify(IOException("INSUFFICIENT SPACE on target"))
            assertEquals(StorageErrorCode.INSUFFICIENT_SPACE, diag.code)
            val hexRows = HexDumpFormatter.format("Hi".toByteArray(Charsets.US_ASCII))
            assertTrue(hexRows.first().startsWith("00000000: 48 69 "))
            assertTrue(hexRows.first().endsWith("| Hi              "))
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun saveLocalFileAtomically_replacesFileWithoutLeavingTempFiles() {
        val dir = tempFolder.newFolder("atomic_edit")
        val target = File(dir, "notes.txt")
        target.writeText("old content", Charsets.UTF_8)

        val payload = "updated content".toByteArray(Charsets.UTF_8)
        TextDocumentIO.saveLocalFileAtomically(target, payload)

        assertEquals("updated content", target.readText(Charsets.UTF_8))
        assertEquals(listOf("notes.txt"), dir.list()?.toList().orEmpty())
    }

    private fun createZipWithContentXml(xml: String): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zos ->
            zos.putNextEntry(ZipEntry("content.xml"))
            zos.write(xml.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        return bos.toByteArray()
    }
}
