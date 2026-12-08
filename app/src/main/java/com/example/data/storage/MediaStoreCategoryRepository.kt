package com.example.data.storage

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.runtime.Immutable
import com.example.data.FileCategory
import com.example.data.FileFormatting
import com.example.data.FileItem
import com.example.data.NodeSource
import com.example.data.UnifiedNode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

enum class BrowseCategoryKind(val label: String, val subtitle: String) {
    DOWNLOADS("Downloads", "Saved files"),
    IMAGES("Images", "Photos & screenshots"),
    VIDEOS("Videos", "Movies & clips"),
    AUDIO("Audio", "Music & recordings"),
    DOCUMENTS("Documents", "PDF, Office & text"),
    ARCHIVES("Archives", "ZIP, TAR & packages"),
    APKS("Apps (APKs)", "Android installers"),
    RECENT("Recent", "Latest modified"),
    LARGE_FILES("Large Files", "Over 50 MB");

    companion object {
        fun fromFileCategory(category: FileCategory): BrowseCategoryKind = when (category) {
            FileCategory.IMAGES -> IMAGES
            FileCategory.VIDEOS -> VIDEOS
            FileCategory.AUDIO -> AUDIO
            FileCategory.DOCUMENTS -> DOCUMENTS
            FileCategory.ARCHIVES -> ARCHIVES
            FileCategory.APKS -> APKS
            FileCategory.LARGE_FILES -> LARGE_FILES
            FileCategory.ALL -> RECENT
        }
    }
}

@Immutable
data class CategoryOverviewMetric(
    val kind: BrowseCategoryKind,
    val itemCount: Int,
    val totalBytes: Long
)

@Immutable
data class DeviceBrowseSnapshot(
    val categoryMetrics: Map<BrowseCategoryKind, CategoryOverviewMetric> = emptyMap(),
    val recentFiles: List<FileItem> = emptyList(),
    val isIndexed: Boolean = false
)

@Immutable
data class IndexedAudioTrack(
    val id: String,
    val node: UnifiedNode,
    val title: String,
    val artist: String,
    val album: String,
    val folderName: String,
    val durationMs: Long
)

@Immutable
data class AudioAlbumGroup(
    val albumName: String,
    val artistName: String,
    val tracks: List<IndexedAudioTrack>
)

@Immutable
data class AudioArtistGroup(
    val artistName: String,
    val albumCount: Int,
    val tracks: List<IndexedAudioTrack>
)

@Immutable
data class AudioFolderBucket(
    val folderName: String,
    val sourceLabel: String,
    val tracks: List<IndexedAudioTrack>
)

@Immutable
data class MusicLibrarySnapshot(
    val songs: List<IndexedAudioTrack> = emptyList(),
    val albums: List<AudioAlbumGroup> = emptyList(),
    val artists: List<AudioArtistGroup> = emptyList(),
    val folders: List<AudioFolderBucket> = emptyList()
)

/**
 * Pure-Kotlin helper for grouping indexed tracks into Albums, Artists, and Folders
 * (100% JVM unit-testable without Android framework dependencies).
 */
object MusicLibraryOrganizer {
    fun buildSnapshot(tracks: List<IndexedAudioTrack>): MusicLibrarySnapshot {
        if (tracks.isEmpty()) return MusicLibrarySnapshot()
        val sortedSongs = tracks
            .distinctBy { it.node.uriString }
            .sortedBy { it.title.lowercase(Locale.ROOT) }

        val albums = sortedSongs
            .groupBy { it.album.ifBlank { "Unknown Album" } }
            .entries
            .map { (albumName, albumTracks) ->
                val primaryArtist = albumTracks
                    .groupingBy { it.artist.ifBlank { "Unknown Artist" } }
                    .eachCount()
                    .maxByOrNull { it.value }
                    ?.key
                    ?: "Unknown Artist"
                AudioAlbumGroup(
                    albumName = albumName,
                    artistName = primaryArtist,
                    tracks = albumTracks
                )
            }
            .sortedBy { it.albumName.lowercase(Locale.ROOT) }

        val artists = sortedSongs
            .groupBy { it.artist.ifBlank { "Unknown Artist" } }
            .entries
            .map { (artistName, artistTracks) ->
                val albumCount = artistTracks.map { it.album.ifBlank { "Unknown Album" } }.distinct().size
                AudioArtistGroup(
                    artistName = artistName,
                    albumCount = albumCount,
                    tracks = artistTracks
                )
            }
            .sortedBy { it.artistName.lowercase(Locale.ROOT) }

        val folders = sortedSongs
            .groupBy { "${it.folderName.ifBlank { "Music" }}|${it.node.nodeSource.label}" }
            .entries
            .map { (compositeKey, folderTracks) ->
                val folderName = compositeKey.substringBefore('|')
                val sourceLabel = compositeKey.substringAfter('|', "Internal Storage")
                AudioFolderBucket(
                    folderName = folderName,
                    sourceLabel = sourceLabel,
                    tracks = folderTracks
                )
            }
            .sortedByDescending { it.tracks.size }

        return MusicLibrarySnapshot(
            songs = sortedSongs,
            albums = albums,
            artists = artists,
            folders = folders
        )
    }
}

/**
 * Google Files-style device-wide indexer combining Android MediaStore queries with
 * direct filesystem scanning (when All Files Access or legacy storage access is active).
 * Lists Downloads, Images, Videos, Audio, Documents, Archives, APKs, and Recent files
 * directly inside the app without forcing repeated SAF folder pickers.
 */
class MediaStoreCategoryRepository(
    private val context: Context,
    private val accessCoordinator: StorageAccessCoordinator
) {

    suspend fun loadBrowseOverview(maxRecent: Int = 24): DeviceBrowseSnapshot = withContext(Dispatchers.IO) {
        val allItems = collectDeviceFiles(maxPerBucket = 600)
        val metrics = LinkedHashMap<BrowseCategoryKind, CategoryOverviewMetric>()

        BrowseCategoryKind.entries.forEach { kind ->
            val matching = filterItemsForKind(allItems, kind)
            metrics[kind] = CategoryOverviewMetric(
                kind = kind,
                itemCount = matching.size,
                totalBytes = matching.sumOf { it.sizeBytes.coerceAtLeast(0L) }
            )
        }

        val recent = allItems
            .asSequence()
            .filter { !it.isDirectory && !it.isHidden }
            .sortedByDescending { it.lastModifiedMs }
            .take(maxRecent)
            .toList()

        DeviceBrowseSnapshot(
            categoryMetrics = metrics,
            recentFiles = recent,
            isIndexed = true
        )
    }

    suspend fun loadFilesForCategory(
        kind: BrowseCategoryKind,
        extraExternalItems: List<FileItem> = emptyList()
    ): List<FileItem> = withContext(Dispatchers.IO) {
        val deviceItems = when (kind) {
            BrowseCategoryKind.IMAGES -> queryTypedMediaStore(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, FileCategory.IMAGES, "image/*")
            BrowseCategoryKind.VIDEOS -> queryTypedMediaStore(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, FileCategory.VIDEOS, "video/*")
            BrowseCategoryKind.AUDIO -> queryTypedMediaStore(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, FileCategory.AUDIO, "audio/*")
            BrowseCategoryKind.DOWNLOADS -> collectDownloadsFiles()
            else -> filterItemsForKind(collectDeviceFiles(maxPerBucket = 1000), kind)
        }

        val merged = LinkedHashMap<String, FileItem>()
        deviceItems.forEach { merged[dedupeKey(it)] = it }
        // Supplement with direct filesystem scan if All Files Access is granted (captures non-indexed files too)
        if (accessCoordinator.currentSnapshot().isEnhancedStorageGranted &&
            kind != BrowseCategoryKind.DOWNLOADS
        ) {
            filterItemsForKind(scanPublicFoldersDirect(maxFiles = 1200), kind).forEach { item ->
                val key = dedupeKey(item)
                if (!merged.containsKey(key)) merged[key] = item
            }
        }
        filterItemsForKind(extraExternalItems, kind).forEach { item ->
            merged.putIfAbsent(dedupeKey(item), item)
        }

        merged.values.sortedByDescending { it.lastModifiedMs }
    }

    suspend fun loadMusicLibrary(
        extraUsbAudioNodes: List<UnifiedNode> = emptyList()
    ): MusicLibrarySnapshot = withContext(Dispatchers.IO) {
        val tracks = LinkedHashMap<String, IndexedAudioTrack>()

        // 1. Query Android MediaStore.Audio for instant Song/Album/Artist/Duration metadata
        val audioProjection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.MIME_TYPE,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Audio.Media.BUCKET_DISPLAY_NAME
            } else {
                MediaStore.Audio.Media.DISPLAY_NAME
            }
        )
        runCatching {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                audioProjection,
                "${MediaStore.Audio.Media.SIZE} > 0",
                null,
                "${MediaStore.Audio.Media.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(MediaStore.Audio.Media._ID)
                val nameIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                val titleIdx = cursor.getColumnIndex(MediaStore.Audio.Media.TITLE)
                val artistIdx = cursor.getColumnIndex(MediaStore.Audio.Media.ARTIST)
                val albumIdx = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM)
                val durIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DURATION)
                val sizeIdx = cursor.getColumnIndex(MediaStore.Audio.Media.SIZE)
                val modIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_MODIFIED)
                val mimeIdx = cursor.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
                val bucketIdx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.Audio.Media.BUCKET_DISPLAY_NAME)
                } else {
                    -1
                }

                var count = 0
                while (cursor.moveToNext() && count < 1500) {
                    val id = if (idIdx >= 0) cursor.getLong(idIdx) else continue
                    val displayName = (if (nameIdx >= 0) cursor.getString(nameIdx) else null).orEmpty()
                    if (displayName.isBlank()) continue
                    val contentUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                    val title = (if (titleIdx >= 0) cursor.getString(titleIdx) else null)
                        ?.takeIf { it.isNotBlank() }
                        ?: displayName.substringBeforeLast('.')
                    val rawArtist = (if (artistIdx >= 0) cursor.getString(artistIdx) else null).orEmpty()
                    val artist = if (rawArtist.isBlank() || rawArtist == "<unknown>") "Unknown Artist" else rawArtist
                    val rawAlbum = (if (albumIdx >= 0) cursor.getString(albumIdx) else null).orEmpty()
                    val album = if (rawAlbum.isBlank() || rawAlbum == "<unknown>") "Unknown Album" else rawAlbum
                    val durationMs = (if (durIdx >= 0) cursor.getLong(durIdx) else 0L).coerceAtLeast(0L)
                    val sizeBytes = (if (sizeIdx >= 0) cursor.getLong(sizeIdx) else 0L).coerceAtLeast(0L)
                    val modifiedMs = (if (modIdx >= 0) cursor.getLong(modIdx) * 1000L else 0L).coerceAtLeast(0L)
                    val mime = (if (mimeIdx >= 0) cursor.getString(mimeIdx) else null).orEmpty().ifBlank { "audio/*" }
                    val folder = (if (bucketIdx >= 0) cursor.getString(bucketIdx) else null)
                        ?.takeIf { it.isNotBlank() }
                        ?: "Music"

                    val node = UnifiedNode(
                        uriString = contentUri.toString(),
                        name = displayName,
                        sizeBytes = sizeBytes,
                        lastModifiedMs = modifiedMs,
                        isDirectory = false,
                        mimeType = mime,
                        nodeSource = NodeSource.SAF,
                        canRead = true,
                        canWrite = false
                    )
                    val key = "${displayName.lowercase(Locale.ROOT)}|$sizeBytes"
                    tracks[key] = IndexedAudioTrack(
                        id = contentUri.toString(),
                        node = node,
                        title = title,
                        artist = artist,
                        album = album,
                        folderName = folder,
                        durationMs = durationMs
                    )
                    count++
                }
            }
        }

        // 2. Supplement with direct local filesystem scan (captures folders skipped by .nomedia or fresh downloads)
        if (accessCoordinator.currentSnapshot().isEnhancedStorageGranted) {
            val musicDirs = listOfNotNull(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PODCASTS),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_AUDIOBOOKS)
                } else {
                    Environment.getExternalStorageDirectory()?.let { File(it, "Audiobooks") }
                },
                Environment.getExternalStorageDirectory()?.let { File(it, "Recordings") }
            ).distinctBy { it.absolutePath }

            for (dir in musicDirs) {
                if (!dir.exists() || !dir.canRead()) continue
                dir.walkTopDown()
                    .maxDepth(4)
                    .onEnter { sub -> !sub.name.startsWith(".") }
                    .forEach { file ->
                        if (!file.isFile) return@forEach
                        val ext = file.extension.lowercase(Locale.ROOT)
                        if (ext !in UnifiedNode.AUDIO_EXTENSIONS) return@forEach
                        val key = "${file.name.lowercase(Locale.ROOT)}|${file.length()}"
                        if (tracks.containsKey(key)) return@forEach
                        val uriStr = Uri.fromFile(file).toString()
                        val node = UnifiedNode(
                            uriString = uriStr,
                            name = file.name,
                            sizeBytes = file.length(),
                            lastModifiedMs = file.lastModified(),
                            isDirectory = false,
                            mimeType = "audio/*",
                            nodeSource = NodeSource.LOCAL,
                            canRead = file.canRead(),
                            canWrite = file.canWrite()
                        )
                        tracks[key] = IndexedAudioTrack(
                            id = uriStr,
                            node = node,
                            title = file.nameWithoutExtension,
                            artist = file.parentFile?.name ?: "Local Audio",
                            album = file.parentFile?.name ?: "Local Folder",
                            folderName = file.parentFile?.name ?: "Music",
                            durationMs = 0L
                        )
                    }
            }
        }

        // 3. Merge mounted USB OTG audio tracks
        extraUsbAudioNodes.forEach { usbNode ->
            val key = "${usbNode.name.lowercase(Locale.ROOT)}|${usbNode.sizeBytes}|usb"
            tracks.putIfAbsent(
                key,
                IndexedAudioTrack(
                    id = usbNode.uriString,
                    node = usbNode,
                    title = usbNode.name.substringBeforeLast('.'),
                    artist = "USB OTG Drive",
                    album = "USB OTG",
                    folderName = "USB OTG",
                    durationMs = 0L
                )
            )
        }

        MusicLibraryOrganizer.buildSnapshot(tracks.values.toList())
    }

    suspend fun loadVideoLibrary(
        extraUsbVideoNodes: List<UnifiedNode> = emptyList()
    ): List<UnifiedNode> = withContext(Dispatchers.IO) {
        val items = loadFilesForCategory(BrowseCategoryKind.VIDEOS)
        val merged = LinkedHashMap<String, UnifiedNode>()
        items.forEach { item ->
            val source = if (item.uri.scheme == "file") NodeSource.LOCAL else NodeSource.SAF
            merged[item.uriString] = UnifiedNode(
                uriString = item.uriString,
                name = item.name,
                sizeBytes = item.sizeBytes,
                lastModifiedMs = item.lastModifiedMs,
                isDirectory = false,
                mimeType = item.mimeType,
                nodeSource = source,
                canRead = item.canRead,
                canWrite = item.canWrite
            )
        }
        extraUsbVideoNodes.forEach { usbNode ->
            merged.putIfAbsent(usbNode.uriString, usbNode)
        }
        merged.values.sortedByDescending { it.lastModifiedMs }
    }

    private fun collectDownloadsFiles(): List<FileItem> {
        val merged = LinkedHashMap<String, FileItem>()

        // 1. Direct Download directory if readable
        val dlDir = runCatching {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        }.getOrNull()
        if (dlDir != null && dlDir.exists() && dlDir.canRead()) {
            dlDir.listFiles()?.forEach { child ->
                if (!child.name.startsWith(".")) {
                    val item = fileToFileItem(child)
                    merged[dedupeKey(item)] = item
                }
            }
        }

        // 2. MediaStore.Downloads (API 29+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            queryTypedMediaStore(
                contentUri = MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                forcedCategory = null,
                fallbackMime = "application/octet-stream"
            ).forEach { item ->
                merged.putIfAbsent(dedupeKey(item), item)
            }
        }

        return merged.values.sortedByDescending { it.lastModifiedMs }
    }

    private fun collectDeviceFiles(maxPerBucket: Int): List<FileItem> {
        val merged = LinkedHashMap<String, FileItem>()

        if (accessCoordinator.currentSnapshot().isEnhancedStorageGranted) {
            scanPublicFoldersDirect(maxFiles = maxPerBucket * 2).forEach { item ->
                merged[dedupeKey(item)] = item
            }
        }

        // MediaStore tables work reliably even before All Files Access is granted
        queryTypedMediaStore(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, FileCategory.IMAGES, "image/*", maxPerBucket)
            .forEach { merged.putIfAbsent(dedupeKey(it), it) }
        queryTypedMediaStore(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, FileCategory.VIDEOS, "video/*", maxPerBucket)
            .forEach { merged.putIfAbsent(dedupeKey(it), it) }
        queryTypedMediaStore(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, FileCategory.AUDIO, "audio/*", maxPerBucket)
            .forEach { merged.putIfAbsent(dedupeKey(it), it) }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            queryTypedMediaStore(MediaStore.Downloads.EXTERNAL_CONTENT_URI, null, "application/octet-stream", maxPerBucket)
                .forEach { merged.putIfAbsent(dedupeKey(it), it) }
        }

        // Also query MediaStore.Files for Documents, Archives, APKs
        queryTypedMediaStore(MediaStore.Files.getContentUri("external"), null, "application/octet-stream", maxPerBucket)
            .forEach { merged.putIfAbsent(dedupeKey(it), it) }

        return merged.values.toList()
    }

    private fun queryTypedMediaStore(
        contentUri: Uri,
        forcedCategory: FileCategory?,
        fallbackMime: String,
        limit: Int = 800
    ): List<FileItem> {
        val results = mutableListOf<FileItem>()
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED
        )
        runCatching {
            context.contentResolver.query(
                contentUri,
                projection,
                "${MediaStore.MediaColumns.SIZE} > 0",
                null,
                "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
                val nameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
                val sizeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                val modIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)

                var fetched = 0
                while (cursor.moveToNext() && fetched < limit) {
                    val id = if (idIdx >= 0) cursor.getLong(idIdx) else continue
                    val name = (if (nameIdx >= 0) cursor.getString(nameIdx) else null).orEmpty()
                    if (name.isBlank() || name.startsWith(".")) continue
                    val mime = (if (mimeIdx >= 0) cursor.getString(mimeIdx) else null).orEmpty().ifBlank { fallbackMime }
                    val size = (if (sizeIdx >= 0) cursor.getLong(sizeIdx) else 0L).coerceAtLeast(0L)
                    val modifiedMs = (if (modIdx >= 0) cursor.getLong(modIdx) * 1000L else 0L).coerceAtLeast(0L)
                    val itemUri = ContentUris.withAppendedId(contentUri, id)
                    val category = forcedCategory ?: FileFormatting.classifyCategory(name, mime, isDirectory = false)

                    results.add(
                        FileItem(
                            uri = itemUri,
                            uriString = itemUri.toString(),
                            name = name,
                            mimeType = mime,
                            sizeBytes = size,
                            lastModifiedMs = modifiedMs,
                            isDirectory = false,
                            category = category,
                            canRead = true,
                            canWrite = false
                        )
                    )
                    fetched++
                }
            }
        }
        return results
    }

    private fun scanPublicFoldersDirect(maxFiles: Int): List<FileItem> {
        val out = mutableListOf<FileItem>()
        val extRoot = runCatching { Environment.getExternalStorageDirectory() }.getOrNull() ?: return out
        if (!extRoot.exists() || !extRoot.canRead()) return out

        val targetDirs = listOf(
            Environment.DIRECTORY_DOWNLOADS,
            Environment.DIRECTORY_DCIM,
            Environment.DIRECTORY_PICTURES,
            Environment.DIRECTORY_MOVIES,
            Environment.DIRECTORY_MUSIC,
            Environment.DIRECTORY_DOCUMENTS
        ).map { File(extRoot, it) }.filter { it.exists() && it.canRead() }

        for (dir in targetDirs) {
            if (out.size >= maxFiles) break
            dir.walkTopDown()
                .maxDepth(4)
                .onEnter { sub -> !sub.name.startsWith(".") && sub.name != "Android" }
                .forEach { file ->
                    if (out.size >= maxFiles) return@forEach
                    if (file.isFile && !file.name.startsWith(".")) {
                        out.add(fileToFileItem(file))
                    }
                }
        }
        return out
    }

    private fun fileToFileItem(file: File): FileItem {
        val uri = Uri.fromFile(file)
        val mime = guessMime(file.name, file.isDirectory)
        return FileItem(
            uri = uri,
            uriString = uri.toString(),
            name = file.name,
            mimeType = mime,
            sizeBytes = if (file.isDirectory) 0L else file.length().coerceAtLeast(0L),
            lastModifiedMs = file.lastModified(),
            isDirectory = file.isDirectory,
            category = FileFormatting.classifyCategory(file.name, mime, file.isDirectory),
            canRead = file.canRead(),
            canWrite = file.canWrite()
        )
    }

    private fun filterItemsForKind(items: List<FileItem>, kind: BrowseCategoryKind): List<FileItem> {
        return when (kind) {
            BrowseCategoryKind.DOWNLOADS -> items.filter {
                it.uriString.contains("/Download", ignoreCase = true) ||
                    it.uriString.contains("downloads", ignoreCase = true)
            }
            BrowseCategoryKind.IMAGES -> items.filter { !it.isDirectory && it.category == FileCategory.IMAGES }
            BrowseCategoryKind.VIDEOS -> items.filter { !it.isDirectory && it.category == FileCategory.VIDEOS }
            BrowseCategoryKind.AUDIO -> items.filter { !it.isDirectory && it.category == FileCategory.AUDIO }
            BrowseCategoryKind.DOCUMENTS -> items.filter { !it.isDirectory && it.category == FileCategory.DOCUMENTS }
            BrowseCategoryKind.ARCHIVES -> items.filter { !it.isDirectory && it.category == FileCategory.ARCHIVES }
            BrowseCategoryKind.APKS -> items.filter { !it.isDirectory && it.category == FileCategory.APKS }
            BrowseCategoryKind.LARGE_FILES -> items.filter { !it.isDirectory && it.isLargeFile }
            BrowseCategoryKind.RECENT -> items.filter { !it.isDirectory && !it.isHidden }
                .sortedByDescending { it.lastModifiedMs }
                .take(80)
        }
    }

    private fun dedupeKey(item: FileItem): String =
        "${item.name.lowercase(Locale.ROOT)}|${item.sizeBytes}|${item.isDirectory}"

    private fun guessMime(name: String, isDirectory: Boolean): String {
        if (isDirectory) return "vnd.android.document/directory"
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (ext) {
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "mov" -> "video/quicktime"
            "avi" -> "video/x-msvideo"
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            "flac" -> "audio/flac"
            "m4a", "aac" -> "audio/mp4"
            "ogg", "opus" -> "audio/ogg"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "pdf" -> "application/pdf"
            "zip" -> "application/zip"
            "apk" -> "application/vnd.android.package-archive"
            "txt", "log", "md" -> "text/plain"
            "csv" -> "text/csv"
            else -> "application/octet-stream"
        }
    }
}
