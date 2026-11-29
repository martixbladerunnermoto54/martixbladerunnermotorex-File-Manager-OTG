package com.example.data.storage

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import com.example.data.FileHashes
import com.example.data.FileItem
import com.example.data.FolderSizeStats
import com.example.data.SavedFolderRoot
import com.example.data.StorageUsageInfo
import com.example.data.TransferMode
import com.example.data.TransferProgressState

/**
 * Clean, UI-decoupled volume & storage abstraction for BLADERUNNER // OTG.
 *
 * Implementations:
 * - [SafStorageEngine]: Android Storage Access Framework (`content://` URIs)
 * - [LocalFileStorageEngine]: Direct OS-mounted local & removable volumes (`file://` URIs when permitted)
 * - [UniversalStorageRouter]: Transparently dispatches by URI scheme and handles cross-provider transfers
 */
interface OtgVolumeEngine {
    fun takePersistablePermission(treeUri: Uri): Boolean
    fun hasPersistedPermission(treeUri: Uri): Boolean
    suspend fun resolveSavedRoot(treeUri: Uri): SavedFolderRoot?
    suspend fun detectCapabilities(directoryUri: Uri): StorageCapabilities

    suspend fun listFiles(directoryUri: Uri): Result<List<FileItem>>
    suspend fun queryStorageUsage(treeUri: Uri, label: String): StorageUsageInfo?

    suspend fun createDirectory(parentUri: Uri, rawName: String): Result<String>
    suspend fun createFile(parentUri: Uri, rawName: String, initialContent: String = ""): Result<String>
    suspend fun rename(itemUri: Uri, newRawName: String): Result<Boolean>
    suspend fun batchRename(
        items: List<FileItem>,
        prefix: String,
        suffix: String,
        appendCounter: Boolean
    ): Result<Int>

    suspend fun delete(items: List<FileItem>): Result<Int>

    suspend fun copyFile(
        items: List<FileItem>,
        destinationDirUri: Uri,
        onProgress: (TransferProgressState) -> Unit
    ): Result<Int>

    suspend fun moveFile(
        items: List<FileItem>,
        destinationDirUri: Uri,
        onProgress: (TransferProgressState) -> Unit
    ): Result<Int>

    suspend fun transferItems(
        items: List<FileItem>,
        destinationDirUri: Uri,
        mode: TransferMode,
        onProgress: (TransferProgressState) -> Unit
    ): Result<Int>

    suspend fun compressToZip(
        items: List<FileItem>,
        destinationDirUri: Uri,
        archiveRawName: String,
        onProgress: (TransferProgressState) -> Unit
    ): Result<String>

    suspend fun extractZip(
        zipItem: FileItem,
        destinationDirUri: Uri,
        onProgress: (TransferProgressState) -> Unit
    ): Result<Int>

    suspend fun calculateFolderSize(dirUri: Uri): Result<FolderSizeStats>
    suspend fun computeChecksums(fileUri: Uri): Result<FileHashes>

    suspend fun loadDownsampledBitmap(uri: Uri, targetPx: Int = 160, useCache: Boolean = true): Bitmap?
    suspend fun readTextPreview(uri: Uri, maxBytes: Int = 2 * 1024 * 1024): Result<String>
    fun buildOpenFileIntent(item: FileItem): Intent
    fun buildShareFileIntent(item: FileItem): Intent
}
