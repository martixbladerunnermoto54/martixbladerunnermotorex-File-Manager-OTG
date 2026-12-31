package com.example.ui.media

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.FileFormatting
import com.example.data.UnifiedNode
import com.example.data.media.CustomPlaylist
import com.example.data.media.MediaPlaybackUiState
import com.example.data.media.formatMediaDuration
import com.example.data.storage.IndexedAudioTrack
import com.example.data.storage.MusicLibrarySnapshot
import com.example.ui.components.tvFocusOutline
import com.example.ui.icons.CyberIcons
import com.example.ui.theme.CategoryAudioTint
import com.example.ui.theme.CategoryVideoTint
import com.example.ui.theme.GlassCard
import com.example.ui.theme.TelemetryMonoSmall

enum class MediaHubFilter(val label: String) {
    SONGS("Songs"),
    ALBUMS("Albums"),
    ARTISTS("Artists"),
    FOLDERS("Folders"),
    PLAYLISTS("Playlists"),
    VIDEOS("Videos"),
    QUEUE("Queue")
}

data class MediaFolderGroup(
    val folderName: String,
    val sourceLabel: String,
    val items: List<UnifiedNode>
)

/**
 * BladeRunner OTG v3.0 Full-Featured Music & Video Hub:
 * - Complete Music Library tabs: Songs, Albums, Artists, Folders, and Custom Playlists
 * - Queue Management, Shuffle All, Play Next, 5-Band Equalizer & Bass Boost
 * - Full HD / 4K Media3 Video Library (Internal Storage + MediaStore + USB OTG)
 * - Lock-screen & notification controls synced via Media3 MediaSessionService
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MediaHubScreen(
    mediaState: MediaPlaybackUiState,
    musicLibrary: MusicLibrarySnapshot,
    playlists: List<CustomPlaylist>,
    videoItems: List<UnifiedNode>,
    isScanning: Boolean,
    selectedFilter: MediaHubFilter = MediaHubFilter.VIDEOS,
    onSelectFilter: (MediaHubFilter) -> Unit = {},
    onRefreshScan: () -> Unit,
    onPlayVideo: (UnifiedNode, List<UnifiedNode>) -> Unit,
    onPickVideoFile: () -> Unit = {},
    onPickAudioFile: () -> Unit = {},
    onPlayAudioQueue: (List<UnifiedNode>, Int, Boolean) -> Unit,
    onPlayNextAudio: (UnifiedNode) -> Unit,
    onCreatePlaylist: (String, List<UnifiedNode>) -> Unit,
    onDeletePlaylist: (String) -> Unit,
    onAddTrackToPlaylist: (String, UnifiedNode) -> Unit,
    onRemoveTrackFromPlaylist: (String, String) -> Unit,
    onOpenFullAudioPlayer: () -> Unit,
    onOpenEqualizer: () -> Unit,
    onBrowseVideosInExplorer: () -> Unit,
    onBrowseAudioInExplorer: () -> Unit,
    modifier: Modifier = Modifier
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showCreatePlaylistDialog by rememberSaveable { mutableStateOf(false) }
    var newPlaylistName by rememberSaveable { mutableStateOf("") }
    var trackPendingPlaylist by remember { mutableStateOf<UnifiedNode?>(null) }

    val filteredSongs = remember(musicLibrary.songs, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) musicLibrary.songs
        else musicLibrary.songs.filter {
            it.title.contains(q, ignoreCase = true) ||
                it.artist.contains(q, ignoreCase = true) ||
                it.album.contains(q, ignoreCase = true)
        }
    }

    val filteredAlbums = remember(musicLibrary.albums, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) musicLibrary.albums
        else musicLibrary.albums.filter {
            it.albumName.contains(q, ignoreCase = true) ||
                it.artistName.contains(q, ignoreCase = true)
        }
    }

    val filteredArtists = remember(musicLibrary.artists, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) musicLibrary.artists
        else musicLibrary.artists.filter { it.artistName.contains(q, ignoreCase = true) }
    }

    val filteredFolders = remember(musicLibrary.folders, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) musicLibrary.folders
        else musicLibrary.folders.filter {
            it.folderName.contains(q, ignoreCase = true) ||
                it.sourceLabel.contains(q, ignoreCase = true)
        }
    }

    val filteredPlaylists = remember(playlists, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) playlists
        else playlists.filter { pl ->
            pl.name.contains(q, ignoreCase = true) ||
                pl.tracks.any { it.name.contains(q, ignoreCase = true) }
        }
    }

    val filteredVideos = remember(videoItems, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) videoItems
        else videoItems.filter { it.name.contains(q, ignoreCase = true) }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("media_hub_screen"),
        contentPadding = PaddingValues(top = 6.dp, bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "media_hub_header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Video & Music Player",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "VLC / KMPlayer Video • Musicolet Music • 5-Band EQ & Subtitles",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = onRefreshScan,
                    modifier = Modifier.tvFocusOutline().testTag("media_hub_refresh_btn")
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Rescan music and video libraries")
                }
            }
        }

        item(key = "media_hub_search") {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Filter songs, artists, albums, or videos…") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear media filter")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("media_hub_search_input")
            )
        }

        // Scrollable Category Tabs: Songs | Albums | Artists | Folders | Playlists | Videos | Queue
        item(key = "media_hub_tabs") {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(MediaHubFilter.entries, key = { it.name }) { filter ->
                    val countBadge = when (filter) {
                        MediaHubFilter.SONGS -> musicLibrary.songs.size
                        MediaHubFilter.ALBUMS -> musicLibrary.albums.size
                        MediaHubFilter.ARTISTS -> musicLibrary.artists.size
                        MediaHubFilter.FOLDERS -> musicLibrary.folders.size
                        MediaHubFilter.PLAYLISTS -> playlists.size
                        MediaHubFilter.VIDEOS -> videoItems.size
                        MediaHubFilter.QUEUE -> mediaState.audioQueue.size
                    }
                    FilterChip(
                        selected = selectedFilter == filter,
                        onClick = { onSelectFilter(filter) },
                        label = { Text("${filter.label} ($countBadge)") },
                        modifier = Modifier
                            .tvFocusOutline()
                            .testTag("media_filter_${filter.name.lowercase(java.util.Locale.US)}")
                    )
                }
            }
        }

        // Quick Action Row: Open Video | Open Audio | Shuffle Songs | Equalizer | Now Playing | Playlist
        item(key = "media_hub_quick_tools") {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Button(
                    onClick = onPickVideoFile,
                    modifier = Modifier.height(48.dp).tvFocusOutline().testTag("media_hub_open_video_btn")
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("Open Video…")
                }
                FilledTonalButton(
                    onClick = onPickAudioFile,
                    modifier = Modifier.height(48.dp).tvFocusOutline().testTag("media_hub_open_audio_btn")
                ) {
                    Text("Open Audio…")
                }
                if (musicLibrary.songs.isNotEmpty()) {
                    FilledTonalButton(
                        onClick = {
                            val shuffled = musicLibrary.songs.map { it.node }.shuffled()
                            onPlayAudioQueue(shuffled, 0, true)
                        },
                        modifier = Modifier.height(48.dp).tvFocusOutline().testTag("media_hub_shuffle_all_btn")
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("Shuffle Songs")
                    }
                }
                FilledTonalButton(
                    onClick = onOpenEqualizer,
                    modifier = Modifier.height(48.dp).tvFocusOutline().testTag("media_hub_eq_btn")
                ) {
                    Text("EQ (${mediaState.equalizerPreset.label})")
                }
                if (mediaState.hasActiveAudioSession) {
                    OutlinedButton(
                        onClick = onOpenFullAudioPlayer,
                        modifier = Modifier.height(48.dp).tvFocusOutline().testTag("media_hub_now_playing_btn")
                    ) {
                        Text("Now Playing")
                    }
                }
                OutlinedButton(
                    onClick = { showCreatePlaylistDialog = true },
                    modifier = Modifier.height(48.dp).tvFocusOutline().testTag("media_hub_new_playlist_btn")
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("Playlist")
                }
            }
        }

        if (isScanning) {
            item(key = "media_hub_loading") {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("Indexing device & USB OTG audio and video libraries…", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }

        when (selectedFilter) {
            MediaHubFilter.SONGS -> {
                if (filteredSongs.isEmpty() && !isScanning) {
                    item(key = "empty_songs") {
                        MediaEmptyStateCard(
                            title = "No songs found yet",
                            subtitle = "Grant storage access or browse your Music / Downloads / USB OTG folders to play MP3, FLAC, M4A, WAV, and OPUS tracks with lock-screen controls.",
                            actionLabel = "Browse Audio Files",
                            onAction = onBrowseAudioInExplorer
                        )
                    }
                } else {
                    val allSongNodes = filteredSongs.map { it.node }
                    itemsIndexed(filteredSongs, key = { idx, t -> "song_${idx}_${t.id}" }) { idx, track ->
                        AudioTrackRowCard(
                            track = track,
                            isActive = mediaState.activeAudioNode?.uriString == track.node.uriString,
                            onPlay = { onPlayAudioQueue(allSongNodes, idx, true) },
                            onPlayNext = { onPlayNextAudio(track.node) },
                            onAddToPlaylist = { trackPendingPlaylist = track.node }
                        )
                    }
                }
            }

            MediaHubFilter.ALBUMS -> {
                if (filteredAlbums.isEmpty() && !isScanning) {
                    item(key = "empty_albums") {
                        MediaEmptyStateCard(
                            title = if (searchQuery.isBlank()) "No albums indexed yet" else "No matching albums",
                            subtitle = "Albums are automatically grouped from your device's audio library and metadata tags.",
                            actionLabel = "Rescan Library",
                            onAction = onRefreshScan
                        )
                    }
                } else {
                    itemsIndexed(filteredAlbums, key = { idx, it -> "album_${idx}_${it.albumName}_${it.artistName}" }) { _, album ->
                        GlassCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .tvFocusOutline(RoundedCornerShape(16.dp))
                                .clickable { onPlayAudioQueue(album.tracks.map { it.node }, 0, true) },
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(14.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = CategoryAudioTint.copy(alpha = 0.16f),
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(CyberIcons.AudioFile, contentDescription = null, tint = CategoryAudioTint, modifier = Modifier.size(24.dp))
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = album.albumName,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${album.artistName} • ${album.tracks.size} track(s)",
                                        style = TelemetryMonoSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                FilledTonalButton(
                                    onClick = { onPlayAudioQueue(album.tracks.map { it.node }, 0, true) },
                                    modifier = Modifier.tvFocusOutline()
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Text("Play")
                                }
                            }
                        }
                    }
                }
            }

            MediaHubFilter.ARTISTS -> {
                if (filteredArtists.isEmpty() && !isScanning) {
                    item(key = "empty_artists") {
                        MediaEmptyStateCard(
                            title = if (searchQuery.isBlank()) "No artists indexed yet" else "No matching artists",
                            subtitle = "Artists are automatically grouped from your songs across internal storage and USB drives.",
                            actionLabel = "Rescan Library",
                            onAction = onRefreshScan
                        )
                    }
                } else {
                    itemsIndexed(filteredArtists, key = { idx, it -> "artist_${idx}_${it.artistName}" }) { _, artist ->
                        GlassCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .tvFocusOutline(RoundedCornerShape(16.dp))
                                .clickable { onPlayAudioQueue(artist.tracks.map { it.node }, 0, true) },
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = artist.artistName,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${artist.albumCount} album(s) • ${artist.tracks.size} song(s)",
                                        style = TelemetryMonoSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                FilledTonalButton(
                                    onClick = { onPlayAudioQueue(artist.tracks.map { it.node }, 0, true) },
                                    modifier = Modifier.tvFocusOutline()
                                ) {
                                    Text("Play All")
                                }
                            }
                        }
                    }
                }
            }

            MediaHubFilter.FOLDERS -> {
                if (filteredFolders.isEmpty() && !isScanning) {
                    item(key = "empty_folders") {
                        MediaEmptyStateCard(
                            title = if (searchQuery.isBlank()) "No audio folders indexed yet" else "No matching folders",
                            subtitle = "Browse music folders on internal storage or USB OTG drives and play any folder as a queue.",
                            actionLabel = "Browse Audio Folders",
                            onAction = onBrowseAudioInExplorer
                        )
                    }
                } else {
                    itemsIndexed(filteredFolders, key = { idx, it -> "folder_${idx}_${it.folderName}_${it.sourceLabel}" }) { _, bucket ->
                        val bucketNodes = bucket.tracks.map { it.node }
                        GlassCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = bucket.folderName,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${bucket.tracks.size} tracks • ${bucket.sourceLabel}",
                                            style = TelemetryMonoSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    FilledTonalButton(
                                        onClick = { onPlayAudioQueue(bucketNodes, 0, true) },
                                        modifier = Modifier.tvFocusOutline()
                                    ) {
                                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Text("Play All")
                                    }
                                }
                                bucket.tracks.take(4).forEachIndexed { idx, track ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .tvFocusOutline(RoundedCornerShape(10.dp))
                                            .clickable { onPlayAudioQueue(bucketNodes, idx, true) }
                                            .padding(horizontal = 8.dp, vertical = 6.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = track.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            text = if (track.durationMs > 0L) formatMediaDuration(track.durationMs)
                                            else FileFormatting.formatFileSize(track.node.sizeBytes),
                                            style = TelemetryMonoSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            MediaHubFilter.PLAYLISTS -> {
                if (filteredPlaylists.isEmpty()) {
                    item(key = "empty_playlists") {
                        MediaEmptyStateCard(
                            title = if (searchQuery.isBlank()) "No playlists created yet" else "No matching playlists",
                            subtitle = "Create custom offline playlists and add songs from Internal Storage, Downloads, or USB OTG drives.",
                            actionLabel = "Create First Playlist",
                            onAction = { showCreatePlaylistDialog = true }
                        )
                    }
                } else {
                    itemsIndexed(filteredPlaylists, key = { idx, it -> "pl_${idx}_${it.id}" }) { _, playlist ->
                        GlassCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = playlist.name,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            text = "${playlist.tracks.size} track(s)",
                                            style = TelemetryMonoSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        if (playlist.tracks.isNotEmpty()) {
                                            FilledTonalButton(
                                                onClick = { onPlayAudioQueue(playlist.tracks, 0, true) },
                                                modifier = Modifier.tvFocusOutline()
                                            ) {
                                                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                                Text("Play")
                                            }
                                        }
                                        IconButton(
                                            onClick = { onDeletePlaylist(playlist.id) },
                                            modifier = Modifier.tvFocusOutline()
                                        ) {
                                            Icon(Icons.Rounded.Delete, contentDescription = "Delete playlist ${playlist.name}")
                                        }
                                    }
                                }
                                playlist.tracks.forEachIndexed { idx, track ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable { onPlayAudioQueue(playlist.tracks, idx, true) }
                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "${idx + 1}. ${track.name.substringBeforeLast('.')}",
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        IconButton(
                                            onClick = { onRemoveTrackFromPlaylist(playlist.id, track.uriString) }
                                        ) {
                                            Icon(Icons.Rounded.Close, contentDescription = "Remove track from playlist", modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            MediaHubFilter.VIDEOS -> {
                item(key = "video_player_capabilities_card") {
                    GlassCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "VLC / KMPlayer Engine Ready (Offline)",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "MP4 • MKV • WebM • AVI • HEVC • Pinch Zoom (50%–400%) • Gestures (Brightness/Vol/Seek) • Subtitles (.SRT/.VTT/.ASS) • Multi-Audio • Speed 0.25x–4x • PiP & Background Play",
                                style = TelemetryMonoSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                if (filteredVideos.isEmpty() && !isScanning) {
                    item(key = "empty_videos") {
                        MediaEmptyStateCard(
                            title = "No local or USB videos indexed yet",
                            subtitle = "Tap \"Open Video…\" above to play any video from Internal Storage or USB OTG right now, or browse your Videos category.",
                            actionLabel = "Browse Videos",
                            onAction = onBrowseVideosInExplorer
                        )
                    }
                } else {
                    itemsIndexed(filteredVideos, key = { idx, it -> "vid_${idx}_${it.uriString}" }) { _, node ->
                        MediaNodeRowCard(
                            node = node,
                            tint = CategoryVideoTint,
                            actionHint = "PLAY HD",
                            onClick = { onPlayVideo(node, filteredVideos) }
                        )
                    }
                }
            }

            MediaHubFilter.QUEUE -> {
                if (mediaState.audioQueue.isEmpty()) {
                    item(key = "empty_queue") {
                        MediaEmptyStateCard(
                            title = "Playback queue is empty",
                            subtitle = "Play any song, album, artist, folder, or playlist to manage your Up Next queue here.",
                            actionLabel = "Browse Songs",
                            onAction = { onSelectFilter(MediaHubFilter.SONGS) }
                        )
                    }
                } else {
                    itemsIndexed(mediaState.audioQueue, key = { idx, item -> "q_${idx}_${item.uriString}" }) { idx, node ->
                        val isCurrent = idx == mediaState.audioQueueIndex
                        GlassCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .tvFocusOutline(RoundedCornerShape(14.dp))
                                .clickable { onPlayAudioQueue(mediaState.audioQueue, idx, true) },
                            highlighted = isCurrent
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${idx + 1}.",
                                    style = TelemetryMonoSmall,
                                    color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = FontWeight.Bold
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = node.name.substringBeforeLast('.'),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${node.nodeSource.label} • ${FileFormatting.formatFileSize(node.sizeBytes)}",
                                        style = TelemetryMonoSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (isCurrent) {
                                    Text(
                                        text = if (mediaState.isAudioPlaying) "PLAYING" else "PAUSED",
                                        style = TelemetryMonoSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        item(key = "media_hub_spacer") {
            Spacer(Modifier.height(12.dp))
        }
    }

    if (showCreatePlaylistDialog) {
        AlertDialog(
            onDismissRequest = { showCreatePlaylistDialog = false },
            title = { Text("New Playlist") },
            text = {
                OutlinedTextField(
                    value = newPlaylistName,
                    onValueChange = { newPlaylistName = it },
                    label = { Text("Playlist name") },
                    placeholder = { Text("Road Trip, Favorites, Workout…") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("new_playlist_name_input")
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val trimmed = newPlaylistName.trim()
                        if (trimmed.isNotEmpty()) {
                            onCreatePlaylist(trimmed, emptyList())
                            newPlaylistName = ""
                            showCreatePlaylistDialog = false
                        }
                    },
                    enabled = newPlaylistName.isNotBlank(),
                    modifier = Modifier.testTag("confirm_create_playlist_btn")
                ) {
                    Text("Create")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreatePlaylistDialog = false }) { Text("Cancel") }
            }
        )
    }

    trackPendingPlaylist?.let { pendingNode ->
        AlertDialog(
            onDismissRequest = { trackPendingPlaylist = null },
            title = { Text("Add to Playlist") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = pendingNode.name,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (playlists.isEmpty()) {
                        Text("No playlists yet. Create a new playlist with this song:")
                        Button(
                            onClick = {
                                onCreatePlaylist("Favorites", listOf(pendingNode))
                                trackPendingPlaylist = null
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Create \"Favorites\" & Add")
                        }
                    } else {
                        playlists.forEach { pl ->
                            OutlinedButton(
                                onClick = {
                                    onAddTrackToPlaylist(pl.id, pendingNode)
                                    trackPendingPlaylist = null
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("${pl.name} (${pl.tracks.size})")
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { trackPendingPlaylist = null }) { Text("Close") }
            }
        )
    }
}

@Composable
private fun AudioTrackRowCard(
    track: IndexedAudioTrack,
    isActive: Boolean,
    onPlay: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToPlaylist: () -> Unit
) {
    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .tvFocusOutline(RoundedCornerShape(14.dp))
            .clickable(onClick = onPlay),
        shape = RoundedCornerShape(14.dp),
        highlighted = isActive
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = CategoryAudioTint.copy(alpha = 0.14f),
                modifier = Modifier.size(42.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = CyberIcons.AudioFile,
                        contentDescription = null,
                        tint = CategoryAudioTint,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (isActive) FontWeight.Bold else FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val durText = if (track.durationMs > 0L) " • ${formatMediaDuration(track.durationMs)}" else ""
                Text(
                    text = "${track.artist} • ${track.album}$durText",
                    style = TelemetryMonoSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            OutlinedButton(onClick = onPlayNext, modifier = Modifier.tvFocusOutline()) {
                Text("Next")
            }
            IconButton(onClick = onAddToPlaylist, modifier = Modifier.tvFocusOutline()) {
                Icon(Icons.Rounded.Add, contentDescription = "Add ${track.title} to playlist")
            }
        }
    }
}

@Composable
private fun MediaNodeRowCard(
    node: UnifiedNode,
    tint: androidx.compose.ui.graphics.Color,
    actionHint: String,
    onClick: () -> Unit
) {
    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .tvFocusOutline(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = tint.copy(alpha = 0.14f),
                modifier = Modifier.size(42.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (node.isVideoPlayable) CyberIcons.VideoFile else CyberIcons.AudioFile,
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = node.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${node.nodeSource.label} • ${node.extension.uppercase(java.util.Locale.US)} • ${FileFormatting.formatFileSize(node.sizeBytes)}",
                    style = TelemetryMonoSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Text(
                    text = actionHint,
                    style = TelemetryMonoSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun MediaEmptyStateCard(
    title: String,
    subtitle: String,
    actionLabel: String,
    onAction: () -> Unit
) {
    GlassCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(text = title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FilledTonalButton(
                onClick = onAction,
                modifier = Modifier.height(48.dp).tvFocusOutline()
            ) {
                Text(actionLabel)
            }
        }
    }
}
