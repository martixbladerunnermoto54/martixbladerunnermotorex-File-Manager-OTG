package com.example.data.search

import android.net.Uri
import android.os.SystemClock
import com.example.data.FileCategory
import com.example.data.FileItem
import com.example.data.storage.OtgVolumeEngine
import com.example.data.storage.StorageSafetyHelpers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.coroutines.coroutineContext

data class SearchQuerySpec(
    val query: String = "",
    val extensionFilter: String = "",
    val category: FileCategory = FileCategory.ALL,
    val minSizeBytes: Long = 0L,
    val maxSizeBytes: Long? = null,
    val modifiedWithinDays: Int? = null,
    val includeHidden: Boolean = false,
    val maxDepth: Int = 6,
    val maxResults: Int = 400,
    val maxScannedEntries: Int = 8_000
)

data class SearchResultEntry(
    val item: FileItem,
    val relativePath: String
)

data class SearchReport(
    val rootLabel: String,
    val results: List<SearchResultEntry>,
    val scannedEntries: Int,
    val truncatedByLimit: Boolean,
    val elapsedMs: Long
)

/**
 * Pure-Kotlin predicate matcher for recursive file search (100% JVM unit-testable).
 */
object FileSearchMatcher {

    fun matches(
        name: String,
        extension: String,
        category: FileCategory,
        sizeBytes: Long,
        lastModifiedMs: Long,
        isDirectory: Boolean,
        spec: SearchQuerySpec,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (!spec.includeHidden && name.startsWith(".")) return false

        val q = spec.query.trim()
        if (q.isNotEmpty() && !name.contains(q, ignoreCase = true)) {
            return false
        }

        val extFilter = spec.extensionFilter.trim().trimStart('.').lowercase(Locale.ROOT)
        if (extFilter.isNotEmpty()) {
            if (isDirectory || extension.lowercase(Locale.ROOT) != extFilter) return false
        }

        if (spec.category != FileCategory.ALL) {
            if (isDirectory) return false
            if (spec.category == FileCategory.LARGE_FILES) {
                if (sizeBytes < FileItem.LARGE_FILE_THRESHOLD_BYTES) return false
            } else if (category != spec.category) {
                return false
            }
        }

        if (spec.minSizeBytes > 0L) {
            if (isDirectory || sizeBytes < spec.minSizeBytes) return false
        }

        val maxBytes = spec.maxSizeBytes
        if (maxBytes != null && maxBytes > 0L) {
            if (isDirectory || sizeBytes > maxBytes) return false
        }

        val days = spec.modifiedWithinDays
        if (days != null && days > 0) {
            val cutoffMs = nowMs - (days.toLong() * 86_400_000L)
            if (lastModifiedMs <= 0L || lastModifiedMs < cutoffMs) return false
        }

        return true
    }
}

/**
 * Cancellable, depth-bounded recursive file search engine working transparently across
 * both `file://` local volumes and SAF `content://` OTG drives.
 */
class FileSearchEngine(
    private val volumeEngine: OtgVolumeEngine
) {
    private data class DirNode(val uri: Uri, val relativePrefix: String, val depth: Int)

    suspend fun search(
        rootUri: Uri,
        rootLabel: String,
        spec: SearchQuerySpec,
        onProgress: (scannedCount: Int, matchedCount: Int) -> Unit = { _, _ -> }
    ): Result<SearchReport> = withContext(Dispatchers.IO) {
        StorageSafetyHelpers.runSuspendCatching {
            val startMs = SystemClock.elapsedRealtime()
            val nowMs = System.currentTimeMillis()
            val results = mutableListOf<SearchResultEntry>()
            val queue = ArrayDeque<DirNode>()
            val visitedDirUris = HashSet<String>()
            queue.add(DirNode(rootUri, "", 0))
            visitedDirUris.add(rootUri.toString())

            var scanned = 0
            var truncated = false

            while (queue.isNotEmpty()) {
                coroutineContext.ensureActive()
                val node = queue.removeFirst()
                val children = volumeEngine.listFiles(node.uri).getOrElse { emptyList() }

                for (child in children) {
                    coroutineContext.ensureActive()
                    if (scanned >= spec.maxScannedEntries || results.size >= spec.maxResults) {
                        truncated = true
                        break
                    }
                    if (!spec.includeHidden && child.isHidden) continue

                    scanned++
                    val relPath = if (node.relativePrefix.isEmpty()) {
                        child.name
                    } else {
                        "${node.relativePrefix}/${child.name}"
                    }

                    if (FileSearchMatcher.matches(
                            name = child.name,
                            extension = child.extension,
                            category = child.category,
                            sizeBytes = child.sizeBytes,
                            lastModifiedMs = child.lastModifiedMs,
                            isDirectory = child.isDirectory,
                            spec = spec,
                            nowMs = nowMs
                        )
                    ) {
                        results.add(SearchResultEntry(item = child, relativePath = relPath))
                    }

                    if (child.isDirectory) {
                        if (node.depth < spec.maxDepth) {
                            if (visitedDirUris.add(child.uri.toString())) {
                                queue.add(DirNode(child.uri, relPath, node.depth + 1))
                            }
                        } else {
                            truncated = true
                        }
                    }

                    if (scanned % 40 == 0) {
                        onProgress(scanned, results.size)
                    }
                }
                if (truncated && (scanned >= spec.maxScannedEntries || results.size >= spec.maxResults)) {
                    break
                }
            }

            onProgress(scanned, results.size)
            SearchReport(
                rootLabel = rootLabel,
                results = results.sortedWith(compareBy<SearchResultEntry>({ !it.item.isDirectory }, { it.item.name.lowercase(Locale.ROOT) })),
                scannedEntries = scanned,
                truncatedByLimit = truncated,
                elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
            )
        }
    }
}
