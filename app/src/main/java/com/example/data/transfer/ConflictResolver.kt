package com.example.data.transfer

import java.util.Locale

/**
 * User-configurable collision handling strategy for file transfers.
 */
enum class ConflictPolicy(val label: String, val shortLabel: String) {
    ASK_EVERY_TIME("Ask Every Time", "Ask"),
    KEEP_BOTH("Keep Both (Auto-Rename)", "Keep Both"),
    SKIP("Skip Existing", "Skip"),
    REPLACE("Replace Existing", "Replace")
}

/**
 * Concrete resolution chosen for a single colliding destination file.
 */
enum class ConflictAction {
    REPLACE,
    SKIP,
    KEEP_BOTH,
    CANCEL_TRANSFER
}

/**
 * Metadata surfaced to the user when a transfer encounters an existing destination file.
 */
data class ConflictPrompt(
    val jobId: String,
    val sourceName: String,
    val sourceSizeBytes: Long,
    val sourceModifiedMs: Long,
    val existingSizeBytes: Long,
    val existingModifiedMs: Long,
    val destinationLabel: String
)

/**
 * User's decision from a conflict prompt.
 */
data class ConflictResolution(
    val action: ConflictAction,
    val applyToAll: Boolean = false
)

/**
 * Pure-Kotlin per-transfer conflict session that honors the initial [ConflictPolicy]
 * and remembers "Apply to all" selections without re-prompting for subsequent collisions.
 */
class ConflictSession(initialPolicy: ConflictPolicy = ConflictPolicy.ASK_EVERY_TIME) {

    @Volatile
    private var activePolicy: ConflictPolicy = initialPolicy

    fun currentPolicy(): ConflictPolicy = activePolicy

    /**
     * Resolves a file collision either immediately (if a non-interactive policy is active)
     * or by suspending on [askUser] and recording the chosen policy if `applyToAll` is ticked.
     */
    suspend fun resolve(
        prompt: ConflictPrompt,
        askUser: suspend (ConflictPrompt) -> ConflictResolution
    ): ConflictAction {
        when (activePolicy) {
            ConflictPolicy.REPLACE -> return ConflictAction.REPLACE
            ConflictPolicy.SKIP -> return ConflictAction.SKIP
            ConflictPolicy.KEEP_BOTH -> return ConflictAction.KEEP_BOTH
            ConflictPolicy.ASK_EVERY_TIME -> Unit
        }

        val resolution = askUser(prompt)
        if (resolution.applyToAll) {
            activePolicy = when (resolution.action) {
                ConflictAction.REPLACE -> ConflictPolicy.REPLACE
                ConflictAction.SKIP -> ConflictPolicy.SKIP
                ConflictAction.KEEP_BOTH -> ConflictPolicy.KEEP_BOTH
                ConflictAction.CANCEL_TRANSFER -> ConflictPolicy.ASK_EVERY_TIME
            }
        }
        return resolution.action
    }
}

/**
 * Pure-Kotlin unique filename generator that handles dotfiles, compound archive extensions
 * (e.g. `.tar.gz`), and case-insensitive filesystems (FAT32 / exFAT / NTFS).
 */
object ConflictNameGenerator {

    private val COMPOUND_EXTENSIONS = listOf(
        ".tar.gz",
        ".tar.bz2",
        ".tar.xz",
        ".tar.zst"
    )

    fun generateUniqueName(
        desiredName: String,
        existingNames: Set<String>,
        caseInsensitive: Boolean = true,
        maxAttempts: Int = 999,
        fallbackTimestampMs: Long = System.currentTimeMillis()
    ): String {
        val lookup = if (caseInsensitive) {
            existingNames.mapTo(HashSet(existingNames.size)) { it.lowercase(Locale.ROOT) }
        } else {
            existingNames
        }

        fun exists(candidate: String): Boolean {
            val key = if (caseInsensitive) candidate.lowercase(Locale.ROOT) else candidate
            return key in lookup
        }

        if (!exists(desiredName)) return desiredName

        val (base, ext) = splitBaseAndExtension(desiredName)
        var counter = 1
        while (counter <= maxAttempts) {
            val candidate = "$base ($counter)$ext"
            if (!exists(candidate)) return candidate
            counter++
        }
        return "${base}_${fallbackTimestampMs}$ext"
    }

    internal fun splitBaseAndExtension(fileName: String): Pair<String, String> {
        val lower = fileName.lowercase(Locale.ROOT)
        for (compound in COMPOUND_EXTENSIONS) {
            if (lower.endsWith(compound) && fileName.length > compound.length) {
                val splitIdx = fileName.length - compound.length
                return fileName.substring(0, splitIdx) to fileName.substring(splitIdx)
            }
        }
        val dot = fileName.lastIndexOf('.')
        // Preserve leading dotfiles like ".bashrc" (dot == 0) as having no extension
        return if (dot > 0) {
            fileName.substring(0, dot) to fileName.substring(dot)
        } else {
            fileName to ""
        }
    }
}
