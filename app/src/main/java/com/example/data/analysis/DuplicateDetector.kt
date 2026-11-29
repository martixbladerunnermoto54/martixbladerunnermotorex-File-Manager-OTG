package com.example.data.analysis

import android.content.Context
import android.net.Uri
import com.example.data.FileItem
import com.example.data.storage.OtgVolumeEngine
import com.example.data.transfer.TransferVerifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import kotlin.coroutines.coroutineContext

/**
 * Pure-Kotlin candidate abstraction for two-pass duplicate detection.
 */
interface DuplicateCandidate {
    val id: String
    val name: String
    val sizeBytes: Long
}

data class DuplicateGroupCore<T : DuplicateCandidate>(
    val sha256: String,
    val sizeBytes: Long,
    val entries: List<T>
) {
    val wastedBytes: Long
        get() = sizeBytes * (entries.size - 1).coerceAtLeast(0)
}

/**
 * Pure-Kotlin two-pass duplicate detector:
 * - Pass 1: Groups non-empty files by exact byte size, eliminating all unique sizes with ZERO hashing I/O.
 * - Pass 2: Streams SHA-256 only across size-colliding candidates, grouping exact content duplicates
 *   ordered by highest reclaimable storage space.
 */
object DuplicateDetectorCore {

    suspend fun <T : DuplicateCandidate> findDuplicates(
        candidates: List<T>,
        openStream: suspend (T) -> InputStream?,
        onProgress: (hashedCount: Int, totalToHash: Int) -> Unit = { _, _ -> }
    ): List<DuplicateGroupCore<T>> {
        // Pass 1: Filter out empty files and unique sizes
        val sizeBuckets = candidates
            .filter { it.sizeBytes > 0L }
            .groupBy { it.sizeBytes }
            .filterValues { it.size >= 2 }

        val toHashCount = sizeBuckets.values.sumOf { it.size }
        var hashedCount = 0
        val duplicateGroups = mutableListOf<DuplicateGroupCore<T>>()

        // Pass 2: Stream SHA-256 only for size-colliding files
        for ((sizeBytes, bucket) in sizeBuckets) {
            coroutineContext.ensureActive()
            val byHash = LinkedHashMap<String, MutableList<T>>()
            for (entry in bucket) {
                coroutineContext.ensureActive()
                val hash = runCatching {
                    openStream(entry)?.use { stream ->
                        TransferVerifier.computeSha256(stream).first
                    }
                }.getOrNull()
                hashedCount++
                onProgress(hashedCount, toHashCount)
                if (!hash.isNullOrBlank()) {
                    byHash.getOrPut(hash) { mutableListOf() }.add(entry)
                }
            }
            for ((hash, matches) in byHash) {
                if (matches.size >= 2) {
                    duplicateGroups.add(
                        DuplicateGroupCore(
                            sha256 = hash,
                            sizeBytes = sizeBytes,
                            entries = matches
                        )
                    )
                }
            }
        }

        return duplicateGroups.sortedByDescending { it.wastedBytes }
    }
}

data class DuplicateFileEntry(
    val item: FileItem,
    val relativePath: String
) : DuplicateCandidate {
    override val id: String get() = item.uriString
    override val name: String get() = item.name
    override val sizeBytes: Long get() = item.sizeBytes
}

data class DuplicateScanReport(
    val rootLabel: String,
    val groups: List<DuplicateGroupCore<DuplicateFileEntry>>,
    val scannedFiles: Int,
    val hashedCandidates: Int,
    val truncated: Boolean
) {
    val totalDuplicateFiles: Int get() = groups.sumOf { it.entries.size }
    val totalReclaimableBytes: Long get() = groups.sumOf { it.wastedBytes }
}

/**
 * Android BFS volume scanner backed by [DuplicateDetectorCore].
 */
class DuplicateDetector(
    private val context: Context,
    private val volumeEngine: OtgVolumeEngine
) {
    private data class DirNode(val uri: Uri, val prefix: String, val depth: Int)

    suspend fun scanForDuplicates(
        rootUri: Uri,
        rootLabel: String,
        maxDepth: Int = 6,
        maxFiles: Int = 6_000,
        onProgress: (phaseLabel: String, progressCount: Int) -> Unit = { _, _ -> }
    ): Result<DuplicateScanReport> = withContext(Dispatchers.IO) {
        runCatching {
            val allFiles = mutableListOf<DuplicateFileEntry>()
            val queue = ArrayDeque<DirNode>()
            val visitedDirUris = HashSet<String>()
            queue.add(DirNode(rootUri, "", 0))
            visitedDirUris.add(rootUri.toString())
            var truncated = false

            while (queue.isNotEmpty()) {
                coroutineContext.ensureActive()
                val node = queue.removeFirst()
                val children = volumeEngine.listFiles(node.uri).getOrElse { emptyList() }
                for (child in children) {
                    coroutineContext.ensureActive()
                    if (allFiles.size >= maxFiles) {
                        truncated = true
                        break
                    }
                    val rel = if (node.prefix.isEmpty()) child.name else "${node.prefix}/${child.name}"
                    if (child.isDirectory) {
                        if (node.depth < maxDepth) {
                            if (visitedDirUris.add(child.uri.toString())) {
                                queue.add(DirNode(child.uri, rel, node.depth + 1))
                            }
                        } else {
                            truncated = true
                        }
                    } else if (child.sizeBytes > 0L) {
                        allFiles.add(DuplicateFileEntry(item = child, relativePath = rel))
                        if (allFiles.size % 50 == 0) {
                            onProgress("Scanning files…", allFiles.size)
                        }
                    }
                }
                if (allFiles.size >= maxFiles) break
            }

            var hashedTotal = 0
            val groups = DuplicateDetectorCore.findDuplicates(
                candidates = allFiles,
                openStream = { entry -> openInput(entry.item.uri) },
                onProgress = { hashed, total ->
                    hashedTotal = total
                    onProgress("Verifying SHA-256 ($hashed / $total)…", hashed)
                }
            )

            DuplicateScanReport(
                rootLabel = rootLabel,
                groups = groups,
                scannedFiles = allFiles.size,
                hashedCandidates = hashedTotal,
                truncated = truncated
            )
        }
    }

    private fun openInput(uri: Uri): InputStream? {
        return if (uri.scheme == "file") {
            val path = uri.path ?: return null
            FileInputStream(File(path))
        } else {
            context.contentResolver.openInputStream(uri)
        }
    }
}
