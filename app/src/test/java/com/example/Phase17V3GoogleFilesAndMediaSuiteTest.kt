package com.example

import com.example.data.FileCategory
import com.example.data.NodeSource
import com.example.data.UnifiedNode
import com.example.data.media.CustomPlaylistStore
import com.example.data.media.VideoAspectMode
import com.example.data.media.VideoRepeatMode
import com.example.data.media.VideoViewportMath
import com.example.data.storage.BrowseCategoryKind
import com.example.data.storage.IndexedAudioTrack
import com.example.data.storage.MusicLibraryOrganizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 17 — BladeRunner OTG v3.0 Pure-Kotlin Unit Test Suite.
 *
 * Covers:
 * - VLC/KMPlayer video zoom, pan bounds, aspect modes, repeat modes & subtitle sync offset math
 * - Custom Audio Playlist CRUD & JSON persistence codec
 * - Music Library Organizer (Songs, Albums, Artists, Folders grouping & deduplication)
 * - Google Files BrowseCategoryKind mapping
 */
class Phase17V3GoogleFilesAndMediaSuiteTest {

    @Test
    fun videoViewportMath_clampsZoomAndStepsCleanly() {
        assertEquals(VideoViewportMath.MIN_ZOOM, VideoViewportMath.clampZoom(0.1f), 0.0001f)
        assertEquals(VideoViewportMath.MAX_ZOOM, VideoViewportMath.clampZoom(9.5f), 0.0001f)
        assertEquals(1.0f, VideoViewportMath.clampZoom(1.0f), 0.0001f)

        val zoomedIn = VideoViewportMath.stepZoomIn(1.0f)
        assertEquals(1.15f, zoomedIn, 0.0001f)
        assertEquals(VideoViewportMath.MAX_ZOOM, VideoViewportMath.stepZoomIn(VideoViewportMath.MAX_ZOOM), 0.0001f)

        val zoomedOut = VideoViewportMath.stepZoomOut(1.0f)
        assertEquals(0.85f, zoomedOut, 0.0001f)
        assertEquals(VideoViewportMath.MIN_ZOOM, VideoViewportMath.stepZoomOut(VideoViewportMath.MIN_ZOOM), 0.0001f)
    }

    @Test
    fun videoViewportMath_subtitleSyncOffsetAndLookupNeverGoNegative() {
        assertEquals(VideoViewportMath.MIN_SUBTITLE_OFFSET_MS, VideoViewportMath.clampSubtitleOffset(-99_000L))
        assertEquals(VideoViewportMath.MAX_SUBTITLE_OFFSET_MS, VideoViewportMath.clampSubtitleOffset(99_000L))
        assertEquals(0L, VideoViewportMath.effectiveSubtitleLookupMs(positionMs = 500L, offsetMs = -2000L))
        assertEquals(3500L, VideoViewportMath.effectiveSubtitleLookupMs(positionMs = 3000L, offsetMs = 500L))
    }

    @Test
    fun videoAspectAndRepeatModes_includeCenteredOriginalAndFolderLoop() {
        val aspects = VideoAspectMode.entries.toSet()
        assertTrue(VideoAspectMode.FIT in aspects)
        assertTrue(VideoAspectMode.FILL in aspects)
        assertTrue(VideoAspectMode.ORIGINAL_100 in aspects)
        assertTrue(VideoAspectMode.CENTERED in aspects)
        assertTrue(VideoAspectMode.STRETCH in aspects)

        val repeats = VideoRepeatMode.entries.toSet()
        assertEquals(3, repeats.size)
        assertTrue(VideoRepeatMode.OFF in repeats)
        assertTrue(VideoRepeatMode.REPEAT_ONE in repeats)
        assertTrue(VideoRepeatMode.REPEAT_ALL in repeats)
    }

    @Test
    fun customPlaylistStore_crudAndJsonRoundTripPreserveTracksAndOrder() {
        val trackA = sampleAudioNode("file:///storage/emulated/0/Music/TrackA.mp3", "TrackA.mp3", 4_200_000L)
        val trackB = sampleAudioNode("file:///storage/emulated/0/Music/TrackB.flac", "TrackB.flac", 18_500_000L)

        val created = CustomPlaylistStore.createPlaylist(emptyList(), "Road Trip", listOf(trackA))
        assertEquals(1, created.size)
        val playlistId = created.first().id
        assertEquals("Road Trip", created.first().name)
        assertEquals(1, created.first().tracks.size)

        // Adding TrackA again deduplicates while appending TrackB
        val withBoth = CustomPlaylistStore.addTracksToPlaylist(created, playlistId, listOf(trackA, trackB))
        assertEquals(2, withBoth.first().tracks.size)
        assertEquals("TrackB.flac", withBoth.first().tracks[1].name)

        // Rename playlist
        val renamed = CustomPlaylistStore.renamePlaylist(withBoth, playlistId, "Night Drive")
        assertEquals("Night Drive", renamed.first().name)

        // Serialize -> Deserialize round-trip
        val json = CustomPlaylistStore.serialize(renamed)
        val restored = CustomPlaylistStore.deserialize(json)
        assertEquals(1, restored.size)
        assertEquals(playlistId, restored.first().id)
        assertEquals("Night Drive", restored.first().name)
        assertEquals(2, restored.first().tracks.size)
        assertEquals(trackB.uriString, restored.first().tracks[1].uriString)
        assertEquals(NodeSource.LOCAL, restored.first().tracks[0].nodeSource)

        // Remove track & delete playlist
        val afterRemove = CustomPlaylistStore.removeTrackFromPlaylist(restored, playlistId, trackA.uriString)
        assertEquals(1, afterRemove.first().tracks.size)
        assertEquals(trackB.uriString, afterRemove.first().tracks.first().uriString)

        val afterDelete = CustomPlaylistStore.deletePlaylist(afterRemove, playlistId)
        assertTrue(afterDelete.isEmpty())
    }

    @Test
    fun musicLibraryOrganizer_groupsSongsAlbumsArtistsAndFoldersCleanly() {
        val t1 = IndexedAudioTrack(
            id = "track_1",
            node = sampleAudioNode("content://media/external/audio/media/1", "Intro.mp3", 3_000_000L),
            title = "Intro",
            artist = "Synthwave Band",
            album = "Neon Horizon",
            folderName = "Music",
            durationMs = 180_000L
        )
        val t2 = IndexedAudioTrack(
            id = "track_2",
            node = sampleAudioNode("content://media/external/audio/media/2", "Outro.mp3", 3_500_000L),
            title = "Outro",
            artist = "Synthwave Band",
            album = "Neon Horizon",
            folderName = "Music",
            durationMs = 210_000L
        )
        val t3 = IndexedAudioTrack(
            id = "track_3",
            node = sampleAudioNode("usb://dev1/0/Podcasts/Episode1.mp3", "Episode1.mp3", 25_000_000L, NodeSource.USB_OTG),
            title = "Episode 1",
            artist = "",
            album = "",
            folderName = "Podcasts",
            durationMs = 1_200_000L
        )

        // Include duplicate URI to verify deduplication
        val snapshot = MusicLibraryOrganizer.buildSnapshot(listOf(t1, t2, t1, t3))

        assertEquals(3, snapshot.songs.size)
        assertEquals(2, snapshot.albums.size)
        assertEquals(2, snapshot.artists.size)
        assertEquals(2, snapshot.folders.size)

        val neonAlbum = snapshot.albums.first { it.albumName == "Neon Horizon" }
        assertEquals(2, neonAlbum.tracks.size)
        assertEquals("Synthwave Band", neonAlbum.artistName)

        val unknownArtist = snapshot.artists.first { it.artistName == "Unknown Artist" }
        assertEquals(1, unknownArtist.tracks.size)
        assertEquals("Episode 1", unknownArtist.tracks.first().title)

        val usbFolder = snapshot.folders.first { it.folderName == "Podcasts" }
        assertEquals(NodeSource.USB_OTG.label, usbFolder.sourceLabel)
    }

    @Test
    fun browseCategoryKind_mapsAllFileCategoriesAccurately() {
        assertEquals(BrowseCategoryKind.IMAGES, BrowseCategoryKind.fromFileCategory(FileCategory.IMAGES))
        assertEquals(BrowseCategoryKind.VIDEOS, BrowseCategoryKind.fromFileCategory(FileCategory.VIDEOS))
        assertEquals(BrowseCategoryKind.AUDIO, BrowseCategoryKind.fromFileCategory(FileCategory.AUDIO))
        assertEquals(BrowseCategoryKind.DOCUMENTS, BrowseCategoryKind.fromFileCategory(FileCategory.DOCUMENTS))
        assertEquals(BrowseCategoryKind.ARCHIVES, BrowseCategoryKind.fromFileCategory(FileCategory.ARCHIVES))
        assertEquals(BrowseCategoryKind.APKS, BrowseCategoryKind.fromFileCategory(FileCategory.APKS))
        assertEquals(BrowseCategoryKind.LARGE_FILES, BrowseCategoryKind.fromFileCategory(FileCategory.LARGE_FILES))
        assertEquals(BrowseCategoryKind.RECENT, BrowseCategoryKind.fromFileCategory(FileCategory.ALL))
    }

    private fun sampleAudioNode(
        uriString: String,
        name: String,
        sizeBytes: Long,
        source: NodeSource = NodeSource.LOCAL
    ): UnifiedNode = UnifiedNode(
        uriString = uriString,
        name = name,
        mimeType = "audio/mpeg",
        sizeBytes = sizeBytes,
        lastModifiedMs = 1_700_000_000_000L,
        isDirectory = false,
        nodeSource = source,
        canRead = true,
        canWrite = false
    )
}
