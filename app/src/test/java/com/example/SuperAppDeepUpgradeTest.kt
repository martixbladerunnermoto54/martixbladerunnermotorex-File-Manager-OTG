package com.example

import com.example.data.archive.ArchiveSecurityPolicy
import com.example.data.media.AbLoopMath
import com.example.data.media.LrcLyricsParser
import com.example.data.media.VideoAspectMode
import com.example.ui.office.HexDumpFormatter
import com.example.ui.settings.GithubReleaseLinkHelper
import com.example.ui.theme.AnimationStyle
import com.example.ui.theme.CornerStyle
import com.example.ui.theme.CustomThemeJsonCodec
import com.example.ui.theme.CustomThemePresets
import com.example.ui.theme.ThemeAppearanceResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SuperAppDeepUpgradeTest {

    @Test
    fun themeBlurAndAnimationScalingAreBounded() {
        assertEquals(0f, ThemeAppearanceResolver.backdropBlurRadiusDp(-0.5f), 0.001f)
        assertEquals(34f, ThemeAppearanceResolver.backdropBlurRadiusDp(1.5f), 0.001f)
        assertTrue(
            ThemeAppearanceResolver.glassSurfaceAlpha(isDark = true, blurIntensity = 0f) >
                ThemeAppearanceResolver.glassSurfaceAlpha(isDark = true, blurIntensity = 1f)
        )
        assertEquals(300, ThemeAppearanceResolver.scaledAnimationDurationMs(300, AnimationStyle.SMOOTH))
        assertEquals(150, ThemeAppearanceResolver.scaledAnimationDurationMs(300, AnimationStyle.SNAPPY))
        assertEquals(0, ThemeAppearanceResolver.scaledAnimationDurationMs(300, AnimationStyle.REDUCED))
        assertTrue(ThemeAppearanceResolver.prefersDarkInkOnAccent(0xFF00E5FFL))
        assertFalse(ThemeAppearanceResolver.prefersDarkInkOnAccent(0xFF2979FFL))
        assertEquals(CornerStyle.ROUNDED, CornerStyle.fromKey("rounded"))
    }

    @Test
    fun abLoopStateMachineCyclesAndLoopsAccurately() {
        val (a1, b1) = AbLoopMath.nextState(currentPosMs = 5_000L, startMs = null, endMs = null)
        assertEquals(5_000L, a1)
        assertNull(b1)

        val (a2, b2) = AbLoopMath.nextState(currentPosMs = 15_000L, startMs = a1, endMs = b1)
        assertEquals(5_000L, a2)
        assertEquals(15_000L, b2)
        assertFalse(AbLoopMath.shouldLoopBack(14_900L, a2, b2))
        assertTrue(AbLoopMath.shouldLoopBack(15_000L, a2, b2))

        val (a3, b3) = AbLoopMath.nextState(currentPosMs = 10_000L, startMs = a2, endMs = b2)
        assertNull(a3)
        assertNull(b3)
    }

    @Test
    fun githubReleaseLinkNormalizerHandlesSlugsAndUrls() {
        assertEquals(
            "https://github.com/octocat/bladerunner-otg/releases",
            GithubReleaseLinkHelper.normalizeReleasesUrl("octocat/bladerunner-otg")
        )
        assertEquals(
            "https://github.com/octocat/bladerunner-otg/releases",
            GithubReleaseLinkHelper.normalizeReleasesUrl("https://github.com/octocat/bladerunner-otg/")
        )
        assertEquals(
            "https://github.com/octocat/bladerunner-otg/releases/latest",
            GithubReleaseLinkHelper.normalizeReleasesUrl("https://github.com/octocat/bladerunner-otg/releases/latest")
        )
        assertEquals(
            GithubReleaseLinkHelper.DEFAULT_RELEASES_HOME,
            GithubReleaseLinkHelper.normalizeReleasesUrl("   ")
        )
    }

    @Test
    fun archiveSecurityDefaultSupportsMultiGigabyteArchives() {
        val policy = ArchiveSecurityPolicy()
        assertTrue(policy.maxTotalExtractedBytes >= 128L * 1024L * 1024L * 1024L)
        assertTrue(policy.maxEntryCount >= 200_000)
        assertTrue(policy.rejectSymlinks)
    }

    @Test
    fun lrcLyricsParserParsesTimestampsAndFindsActiveLine() {
        val lrc = """
            [ti:BladeRunner Theme]
            [ar:Offline Synth]
            [00:05.50]First line begins
            [00:12.00][01:00.25]Chorus repeats twice
            [00:20.000]Verse two
        """.trimIndent()
        val lines = LrcLyricsParser.parse(lrc)
        assertEquals(4, lines.size)
        assertEquals(5_500L, lines[0].timestampMs)
        assertEquals("First line begins", lines[0].text)
        assertEquals(12_000L, lines[1].timestampMs)
        assertEquals(20_000L, lines[2].timestampMs)
        assertEquals(60_250L, lines[3].timestampMs)

        assertEquals(-1, LrcLyricsParser.activeLineIndex(lines, 1_000L))
        assertEquals(0, LrcLyricsParser.activeLineIndex(lines, 6_000L))
        assertEquals(1, LrcLyricsParser.activeLineIndex(lines, 19_999L))
        assertEquals(2, LrcLyricsParser.activeLineIndex(lines, 25_000L))
        assertEquals(3, LrcLyricsParser.activeLineIndex(lines, 75_000L))
    }

    @Test
    fun hexDumpFormatterFormatsOffsetsHexAsciiAndTruncation() {
        val sample = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00, 0x41, 0x7A)
        val rows = HexDumpFormatter.format(sample, maxBytes = 64, bytesPerRow = 16)
        assertEquals(1, rows.size)
        assertTrue(rows[0].startsWith("00000000: 50 4B 03 04 00 41 7A"))
        assertTrue(rows[0].contains("| PK...Az"))

        val truncated = HexDumpFormatter.format(ByteArray(100) { 0x42 }, maxBytes = 32, bytesPerRow = 16)
        assertEquals(3, truncated.size)
        assertTrue(truncated.last().contains("truncated"))
        assertEquals(listOf("00000000: (empty)"), HexDumpFormatter.format(ByteArray(0)))
    }

    @Test
    fun customThemeJsonCodecRoundTripsAndRejectsCorruptInput() {
        val encoded = CustomThemeJsonCodec.encode(
            primaryArgb = 0xFF00E5FFL,
            secondaryArgb = 0xFF9D4EDDL,
            glassBlurIntensity = 0.85f,
            cornerStyle = CornerStyle.ROUNDED,
            animationStyle = AnimationStyle.SNAPPY,
            name = "Neon Glass"
        )
        val decoded = CustomThemeJsonCodec.decode(encoded)
        assertNotNull(decoded)
        assertEquals("Neon Glass", decoded?.name)
        assertEquals(0xFF00E5FFL, decoded?.primaryArgb)
        assertEquals(0xFF9D4EDDL, decoded?.secondaryArgb)
        assertEquals(0.85f, decoded?.glassBlurIntensity ?: -1f, 0.01f)
        assertEquals(CornerStyle.ROUNDED, decoded?.cornerStyle)
        assertEquals(AnimationStyle.SNAPPY, decoded?.animationStyle)

        val shortHexDecoded = CustomThemeJsonCodec.decode("""{"primary":"#FF9100","blur":1.9}""")
        assertNotNull(shortHexDecoded)
        assertEquals(0xFFFF9100L, shortHexDecoded?.primaryArgb)
        assertEquals(1.0f, shortHexDecoded?.glassBlurIntensity ?: -1f, 0.001f)

        assertNull(CustomThemeJsonCodec.decode("not valid json"))
        assertNull(CustomThemeJsonCodec.decode("{}"))
        assertTrue(CustomThemePresets.profiles.size >= 5)
    }

    @Test
    fun videoAspectModesIncludeCinemaRatioPresets() {
        val names = VideoAspectMode.entries.map { it.name }.toSet()
        assertTrue(names.contains("RATIO_16_9"))
        assertTrue(names.contains("RATIO_4_3"))
        assertTrue(names.contains("RATIO_21_9"))
    }
}
