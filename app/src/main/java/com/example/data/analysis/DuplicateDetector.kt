package com.example.data.analysis

import android.content.Context
import android.net.Uri
import com.example.data.FileItem
import com.example.data.storage.OtgVolumeEngine
import com.example.data.storage.UniversalStorageRouter
import com.example.data.transfer.TransferVerifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import kotlin.coroutines.coroutineContext

/**
 * Pure-Kotlin candidate abstraction for 3-stage fast duplicate detection.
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
 * Pure-Kotlin 3-stage fast duplicate detector:
 * - **Stage 1 (Exact Byte Size):** Eliminates empty files and unique sizes with ZERO I/O.
 * - **Stage 2 (Partial 64 KiB Head + 64 KiB Tail Fingerprint):** For files larger than 128 KiB,
 *   hashes only the first 64 KiB and last 64 KiB (using a bounded 64 KiB sliding tail window) so
 *   non-matching large videos/ISOs are eliminated without full SHA-256 hashing.
 *   For files <= 128 KiB, Stage 2 hashes the entire file directly in a single pass.
 * - **Stage 3 (Full Streaming SHA-256):** Runs only on Stage-2 survivors larger than 128 KiB to
 *   guarantee cryptographic exactness before declaring duplicates.
 */
object DuplicateDetectorCore {

    const val PARTIAL_CHUNK_BYTES = 64 * 1024
    const val PARTIAL_THRESHOLD_BYTES = PARTIAL_CHUNK_BYTES * 2L // 128 KiB

    /**
     * Computes a partial head+tail fingerprint for streams larger than [PARTIAL_THRESHOLD_BYTES].
     * For streams <= [PARTIAL_THRESHOLD_BYTES], returns `Pair(fullSha256, true)` so Stage 3 can be skipped!
     */
    internal fun computePartialOrFullFingerprint(
        stream: InputStream,
        expectedSizeBytes: Long,
        skipTailBytes: ((InputStream, Long) -> Boolean)? = null
    ): Pair<String, Boolean> {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(PARTIAL_CHUNK_BYTES)

        if (expectedSizeBytes <= PARTIAL_THRESHOLD_BYTES) {
            var read = stream.read(buf)
            while (read >= 0) {
                if (read > 0) md.update(buf, 0, read)
                read = stream.read(buf)
            }
            return toHex(md.digest()) to true
        }

        // Read first 64 KiB (head)
        var headRead = 0
        while (headRead < PARTIAL_CHUNK_BYTES) {
            val n = stream.read(buf, headRead, PARTIAL_CHUNK_BYTES - headRead)
            if (n < 0) break
            headRead += n
        }
        md.update(buf, 0, headRead)
        md.update(longToLeBytes(expectedSizeBytes))

        val middleToSkip = (expectedSizeBytes - headRead - PARTIAL_CHUNK_BYTES).coerceAtLeast(0L)
        if (middleToSkip > 0L) {
            val customSkipped = skipTailBytes?.invoke(stream, middleToSkip) ?: false
            if (!customSkipped) {
                skipExact(stream, middleToSkip, buf)
            }
        }

        // Read last 64 KiB (tail)
        var tailRead = 0
        while (tailRead < PARTIAL_CHUNK_BYTES) {
            val n = stream.read(buf, tailRead, PARTIAL_CHUNK_BYTES - tailRead)
            if (n < 0) break
            tailRead += n
        }
        if (tailRead > 0) {
            md.update(buf, 0, tailRead)
        }
        return toHex(md.digest()) to false
    }

    private fun skipExact(stream: InputStream, bytesToSkip: Long, scratch: ByteArray) {
        var remaining = bytesToSkip
        while (remaining > 0L) {
            val skipped = stream.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val n = stream.read(scratch, 0, minOf(scratch.size.toLong(), remaining).toInt())
                if (n < 0) break
                remaining -= n
            }
        }
    }

    suspend fun <T : DuplicateCandidate> findDuplicates(
        candidates: List<T>,
        openStream: suspend (T) -> InputStream?,
        onProgress: (hashedCount: Int, totalToHash: Int) -> Unit = { _, _ -> },
        onFullHashAttempt: ((T) -> Unit)? = null
    ): List<DuplicateGroupCore<T>> {
        // Stage 1: Exact byte size buckets (zero I/O)
        val sizeBuckets = candidates
            .filter { it.sizeBytes > 0L }
            .groupBy { it.sizeBytes }
            .filterValues { it.size >= 2 }

        val toInspectCount = sizeBuckets.values.sumOf { it.size }
        var processedCount = 0
        val duplicateGroups = mutableListOf<DuplicateGroupCore<T>>()

        for ((sizeBytes, bucket) in sizeBuckets) {
            coroutineContext.ensureActive()

            // Stage 2: Partial 64 KiB head + 64 KiB tail fingerprint (or full hash for <= 128 KiB files)
            val byPartial = LinkedHashMap<String, MutableList<Pair<T, Boolean>>>()
            for (entry in bucket) {
                coroutineContext.ensureActive()
                val fpResult = try {
                    openStream(entry)?.use { stream ->
                        computePartialOrFullFingerprint(stream, sizeBytes)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
                processedCount++
                onProgress(processedCount, toInspectCount)
                if (fpResult != null) {
                    byPartial.getOrPut(fpResult.first) { mutableListOf() }.add(entry to fpResult.second)
                }
            }

            // Stage 3: Full streaming SHA-256 ONLY for Stage-2 survivors larger than 128 KiB
            for ((partialHash, survivors) in byPartial) {
                if (survivors.size < 2) continue
                val alreadyFull = survivors.all { it.second }
                if (alreadyFull) {
                    duplicateGroups.add(
                        DuplicateGroupCore(
                            sha256 = partialHash,
                            sizeBytes = sizeBytes,
                            entries = survivors.map { it.first }
                        )
                    )
                } else {
                    val byFullHash = LinkedHashMap<String, MutableList<T>>()
                    for ((entry, _) in survivors) {
                        coroutineContext.ensureActive()
                        onFullHashAttempt?.invoke(entry)
                        val fullHash = try {
                            openStream(entry)?.use { stream ->
                                TransferVerifier.computeSha256(stream).first
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            null
                        }
                        if (!fullHash.isNullOrBlank()) {
                            byFullHash.getOrPut(fullHash) { mutableListOf() }.add(entry)
                        }
                    }
                    for ((hash, matches) in byFullHash) {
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
            }
        }

        return duplicateGroups.sortedByDescending { it.wastedBytes }
    }

    private fun toHex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            sb.append(String.format(Locale.US, "%02x", b.toInt() and 0xFF))
        }
        return sb.toString()
    }

    private fun longToLeBytes(v: Long): ByteArray = ByteArray(8) { i -> ((v ushr (i * 8)) and 0xFFL).toByte() }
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
 * Android BFS volume scanner backed by 3-stage [DuplicateDetectorCore].
 * Supports Tier-1 (`file://`), Tier-2 (`content://`), and Tier-3 (`usb://`) volumes.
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
        try {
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
                    onProgress("3-stage check ($hashed / $total)…", hashed)
                }
            )

            Result.success(
                DuplicateScanReport(
                    rootLabel = rootLabel,
                    groups = groups,
                    scannedFiles = allFiles.size,
                    hashedCandidates = hashedTotal,
                    truncated = truncated
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private fun openInput(uri: Uri): InputStream? {
        val router = volumeEngine as? UniversalStorageRouter
        if (router != null) return router.openInputStream(uri)
        return if (uri.scheme == "file") {
            val path = uri.path ?: return null
            FileInputStream(File(path))
        } else {
            context.contentResolver.openInputStream(uri)
        }
    }
}
