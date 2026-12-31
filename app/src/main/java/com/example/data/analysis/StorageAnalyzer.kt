package com.example.data.analysis

import android.net.Uri
import com.example.data.FileCategory
import com.example.data.FileItem
import com.example.data.storage.OtgVolumeEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

data class CategoryBreakdown(
    val category: FileCategory,
    val totalBytes: Long,
    val fileCount: Int
)

data class StorageAnalysisReport(
    val rootLabel: String,
    val scannedFiles: Int,
    val scannedFolders: Int,
    val totalScannedBytes: Long,
    val categories: List<CategoryBreakdown>,
    val largestFiles: List<FileItem>,
    val recentFiles: List<FileItem>,
    val emptyFoldersCount: Int,
    val truncatedByDepthOrLimit: Boolean
)

/**
 * Pure-Kotlin real storage analyzer running strictly on `Dispatchers.IO`.
 * Scans an authorized root (SAF or OS-mounted local volume) with bounded depth and item caps
 * so low-RAM devices stay smooth while surfacing genuine category distribution, largest files,
 * recent files, and empty folder counts.
 */
class StorageAnalyzer(private val engine: OtgVolumeEngine) {

    suspend fun analyzeVolume(
        rootUri: Uri,
        rootLabel: String,
        maxDepth: Int = 6,
        maxVisitedEntries: Int = 6000
    ): Result<StorageAnalysisReport> = withContext(Dispatchers.IO) {
        runCatching {
            val categoryBytes = mutableMapOf<FileCategory, Long>()
            val categoryCounts = mutableMapOf<FileCategory, Int>()
            val largestBuffer = mutableListOf<FileItem>()
            val recentBuffer = mutableListOf<FileItem>()
            var scannedFiles = 0
            var scannedFolders = 0
            var totalBytes = 0L
            var emptyFolders = 0
            var visited = 0
            var truncated = false
            val visitedDirUris = HashSet<String>()

            suspend fun walk(dirUri: Uri, depth: Int) {
                coroutineContext.ensureActive()
                if (!visitedDirUris.add(dirUri.toString())) return
                if (depth > maxDepth || visited >= maxVisitedEntries) {
                    truncated = true
                    return
                }
                val entries = engine.listFiles(dirUri).getOrElse { return }
                if (entries.isEmpty() && depth > 0) {
                    emptyFolders++
                    return
                }

                for (entry in entries) {
                    coroutineContext.ensureActive()
                    if (visited >= maxVisitedEntries) {
                        truncated = true
                        return
                    }
                    visited++
                    if (entry.isDirectory) {
                        scannedFolders++
                        walk(entry.uri, depth + 1)
                    } else {
                        scannedFiles++
                        val sz = entry.sizeBytes.coerceAtLeast(0L)
                        totalBytes += sz
                        val cat = entry.category
                        categoryBytes[cat] = (categoryBytes[cat] ?: 0L) + sz
                        categoryCounts[cat] = (categoryCounts[cat] ?: 0) + 1

                        largestBuffer.add(entry)
                        if (largestBuffer.size > 40) {
                            largestBuffer.sortByDescending { it.sizeBytes }
                            while (largestBuffer.size > 12) largestBuffer.removeAt(largestBuffer.lastIndex)
                        }

                        if (entry.lastModifiedMs > 0L) {
                            recentBuffer.add(entry)
                            if (recentBuffer.size > 40) {
                                recentBuffer.sortByDescending { it.lastModifiedMs }
                                while (recentBuffer.size > 15) recentBuffer.removeAt(recentBuffer.lastIndex)
                            }
                        }
                    }
                }
            }

            walk(rootUri, 0)

            val breakdowns = categoryBytes.entries
                .map { (cat, bytes) ->
                    CategoryBreakdown(
                        category = cat,
                        totalBytes = bytes,
                        fileCount = categoryCounts[cat] ?: 0
                    )
                }
                .sortedByDescending { it.totalBytes }

            StorageAnalysisReport(
                rootLabel = rootLabel,
                scannedFiles = scannedFiles,
                scannedFolders = scannedFolders,
                totalScannedBytes = totalBytes,
                categories = breakdowns,
                largestFiles = largestBuffer.sortedByDescending { it.sizeBytes }.take(10),
                recentFiles = recentBuffer.sortedByDescending { it.lastModifiedMs }.take(12),
                emptyFoldersCount = emptyFolders,
                truncatedByDepthOrLimit = truncated
            )
        }
    }
}
