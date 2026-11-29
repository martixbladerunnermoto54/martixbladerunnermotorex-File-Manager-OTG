package com.example.data.analysis

import java.util.Locale
import kotlin.math.abs

/**
 * Pure-Kotlin comparable directory entry abstraction so directory comparison and
 * sync planning remain 100% unit-testable on the JVM without Android framework stubs.
 */
interface ComparableDirEntry {
    val name: String
    val uriString: String
    val sizeBytes: Long
    val lastModifiedMs: Long
    val isDirectory: Boolean
}

data class ComparableEntrySnapshot(
    override val name: String,
    override val uriString: String,
    override val sizeBytes: Long,
    override val lastModifiedMs: Long,
    override val isDirectory: Boolean
) : ComparableDirEntry

/**
 * Classification of a single filename compared across Left and Right directories.
 */
enum class DiffStatus(val label: String) {
    IDENTICAL("Identical"),
    ONLY_LEFT("Only Left"),
    ONLY_RIGHT("Only Right"),
    NEWER_LEFT("Newer Left"),
    NEWER_RIGHT("Newer Right"),
    SIZE_DIFFERS("Size Differs")
}

data class DirectoryDiffEntry(
    val name: String,
    val isDirectory: Boolean,
    val status: DiffStatus,
    val leftUriString: String?,
    val rightUriString: String?,
    val leftSizeBytes: Long?,
    val rightSizeBytes: Long?,
    val leftModifiedMs: Long?,
    val rightModifiedMs: Long?
)

data class DirectoryComparisonReport(
    val leftLabel: String,
    val rightLabel: String,
    val entries: List<DirectoryDiffEntry>
) {
    val identicalCount: Int get() = entries.count { it.status == DiffStatus.IDENTICAL }
    val onlyLeftCount: Int get() = entries.count { it.status == DiffStatus.ONLY_LEFT }
    val onlyRightCount: Int get() = entries.count { it.status == DiffStatus.ONLY_RIGHT }
    val newerLeftCount: Int get() = entries.count { it.status == DiffStatus.NEWER_LEFT }
    val newerRightCount: Int get() = entries.count { it.status == DiffStatus.NEWER_RIGHT }
    val sizeDiffersCount: Int get() = entries.count { it.status == DiffStatus.SIZE_DIFFERS }
    val differenceCount: Int get() = entries.size - identicalCount
}

enum class SyncDirection(val label: String, val shortLabel: String) {
    LEFT_TO_RIGHT("Left → Right", "L → R"),
    RIGHT_TO_LEFT("Right → Left", "R → L"),
    TWO_WAY_SAFE("Two-Way Safe (No Delete)", "2-Way")
}

enum class SyncActionType(val label: String) {
    COPY_LEFT_TO_RIGHT("Copy L → R"),
    UPDATE_LEFT_TO_RIGHT("Update L → R"),
    COPY_RIGHT_TO_LEFT("Copy R → L"),
    UPDATE_RIGHT_TO_LEFT("Update R → L"),
    DELETE_EXTRA_RIGHT("Delete on Right"),
    DELETE_EXTRA_LEFT("Delete on Left")
}

data class SyncPlanAction(
    val name: String,
    val isDirectory: Boolean,
    val type: SyncActionType,
    val sourceUriString: String?,
    val targetUriString: String?,
    val sizeBytes: Long,
    val reason: String
)

data class SafeSyncPlan(
    val direction: SyncDirection,
    val includeDeletions: Boolean,
    val actions: List<SyncPlanAction>,
    val skippedAmbiguousCount: Int,
    val estimatedCopyBytes: Long
) {
    val copyActions: List<SyncPlanAction>
        get() = actions.filter {
            it.type == SyncActionType.COPY_LEFT_TO_RIGHT || it.type == SyncActionType.COPY_RIGHT_TO_LEFT
        }
    val updateActions: List<SyncPlanAction>
        get() = actions.filter {
            it.type == SyncActionType.UPDATE_LEFT_TO_RIGHT || it.type == SyncActionType.UPDATE_RIGHT_TO_LEFT
        }
    val deleteActions: List<SyncPlanAction>
        get() = actions.filter {
            it.type == SyncActionType.DELETE_EXTRA_RIGHT || it.type == SyncActionType.DELETE_EXTRA_LEFT
        }
    val hasDestructiveDeletions: Boolean
        get() = deleteActions.isNotEmpty()
}

/**
 * Pure-Kotlin directory comparison and previewed Safe Sync planner.
 *
 * Uses a 2-second default mtime tolerance to prevent false timestamp diffs between
 * FAT32 USB drives (2-second mtime resolution) and ext4/F2FS internal storage.
 */
object DirectoryComparator {

    const val DEFAULT_MTIME_TOLERANCE_MS = 2_000L

    fun compare(
        leftLabel: String,
        rightLabel: String,
        leftItems: List<ComparableDirEntry>,
        rightItems: List<ComparableDirEntry>,
        caseInsensitive: Boolean = true,
        timestampToleranceMs: Long = DEFAULT_MTIME_TOLERANCE_MS
    ): DirectoryComparisonReport {
        fun keyOf(name: String): String = if (caseInsensitive) name.lowercase(Locale.ROOT) else name

        val leftMap = leftItems.associateBy { keyOf(it.name) }
        val rightMap = rightItems.associateBy { keyOf(it.name) }
        val allKeys = (leftMap.keys + rightMap.keys).sorted()

        val diffs = allKeys.mapNotNull { key ->
            val left = leftMap[key]
            val right = rightMap[key]
            when {
                left != null && right == null -> DirectoryDiffEntry(
                    name = left.name,
                    isDirectory = left.isDirectory,
                    status = DiffStatus.ONLY_LEFT,
                    leftUriString = left.uriString,
                    rightUriString = null,
                    leftSizeBytes = if (left.isDirectory) null else left.sizeBytes,
                    rightSizeBytes = null,
                    leftModifiedMs = left.lastModifiedMs,
                    rightModifiedMs = null
                )

                left == null && right != null -> DirectoryDiffEntry(
                    name = right.name,
                    isDirectory = right.isDirectory,
                    status = DiffStatus.ONLY_RIGHT,
                    leftUriString = null,
                    rightUriString = right.uriString,
                    leftSizeBytes = null,
                    rightSizeBytes = if (right.isDirectory) null else right.sizeBytes,
                    leftModifiedMs = null,
                    rightModifiedMs = right.lastModifiedMs
                )

                left != null && right != null -> {
                    val status = classifyPair(left, right, timestampToleranceMs)
                    DirectoryDiffEntry(
                        name = left.name,
                        isDirectory = left.isDirectory && right.isDirectory,
                        status = status,
                        leftUriString = left.uriString,
                        rightUriString = right.uriString,
                        leftSizeBytes = if (left.isDirectory) null else left.sizeBytes,
                        rightSizeBytes = if (right.isDirectory) null else right.sizeBytes,
                        leftModifiedMs = left.lastModifiedMs,
                        rightModifiedMs = right.lastModifiedMs
                    )
                }

                else -> null
            }
        }.sortedWith(
            compareBy<DirectoryDiffEntry> { it.status == DiffStatus.IDENTICAL }
                .thenByDescending { it.isDirectory }
                .thenBy { it.name.lowercase(Locale.ROOT) }
        )

        return DirectoryComparisonReport(
            leftLabel = leftLabel,
            rightLabel = rightLabel,
            entries = diffs
        )
    }

    private fun classifyPair(
        left: ComparableDirEntry,
        right: ComparableDirEntry,
        toleranceMs: Long
    ): DiffStatus {
        if (left.isDirectory != right.isDirectory) return DiffStatus.SIZE_DIFFERS
        if (left.isDirectory && right.isDirectory) return DiffStatus.IDENTICAL

        val timeDelta = left.lastModifiedMs - right.lastModifiedMs
        val sameTime = abs(timeDelta) <= toleranceMs
        val sameSize = left.sizeBytes == right.sizeBytes

        return when {
            sameSize && sameTime -> DiffStatus.IDENTICAL
            !sameTime && timeDelta > 0L -> DiffStatus.NEWER_LEFT
            !sameTime && timeDelta < 0L -> DiffStatus.NEWER_RIGHT
            else -> DiffStatus.SIZE_DIFFERS
        }
    }

    /**
     * Generates a transparent, previewable sync action plan.
     *
     * Safety guarantees:
     * - Deletions are strictly opt-in (`includeDeletions = false` by default).
     * - [SyncDirection.TWO_WAY_SAFE] never emits deletions and skips ambiguous [DiffStatus.SIZE_DIFFERS]
     *   collisions rather than guessing which copy should win.
     */
    fun buildSyncPlan(
        report: DirectoryComparisonReport,
        direction: SyncDirection,
        includeDeletions: Boolean = false
    ): SafeSyncPlan {
        val actions = mutableListOf<SyncPlanAction>()
        var skippedAmbiguous = 0
        var copyBytes = 0L

        val allowDelete = includeDeletions && direction != SyncDirection.TWO_WAY_SAFE

        for (entry in report.entries) {
            when (direction) {
                SyncDirection.LEFT_TO_RIGHT -> when (entry.status) {
                    DiffStatus.ONLY_LEFT -> {
                        val sz = entry.leftSizeBytes ?: 0L
                        copyBytes += sz
                        actions.add(
                            SyncPlanAction(
                                name = entry.name,
                                isDirectory = entry.isDirectory,
                                type = SyncActionType.COPY_LEFT_TO_RIGHT,
                                sourceUriString = entry.leftUriString,
                                targetUriString = null,
                                sizeBytes = sz,
                                reason = "Missing on right pane"
                            )
                        )
                    }
                    DiffStatus.NEWER_LEFT, DiffStatus.SIZE_DIFFERS -> {
                        val sz = entry.leftSizeBytes ?: 0L
                        copyBytes += sz
                        actions.add(
                            SyncPlanAction(
                                name = entry.name,
                                isDirectory = entry.isDirectory,
                                type = SyncActionType.UPDATE_LEFT_TO_RIGHT,
                                sourceUriString = entry.leftUriString,
                                targetUriString = entry.rightUriString,
                                sizeBytes = sz,
                                reason = if (entry.status == DiffStatus.NEWER_LEFT) "Newer on left pane" else "Size differs; updating from left"
                            )
                        )
                    }
                    DiffStatus.ONLY_RIGHT -> if (allowDelete) {
                        actions.add(
                            SyncPlanAction(
                                name = entry.name,
                                isDirectory = entry.isDirectory,
                                type = SyncActionType.DELETE_EXTRA_RIGHT,
                                sourceUriString = null,
                                targetUriString = entry.rightUriString,
                                sizeBytes = entry.rightSizeBytes ?: 0L,
                                reason = "Extra item not present on left pane"
                            )
                        )
                    }
                    DiffStatus.IDENTICAL, DiffStatus.NEWER_RIGHT -> Unit
                }

                SyncDirection.RIGHT_TO_LEFT -> when (entry.status) {
                    DiffStatus.ONLY_RIGHT -> {
                        val sz = entry.rightSizeBytes ?: 0L
                        copyBytes += sz
                        actions.add(
                            SyncPlanAction(
                                name = entry.name,
                                isDirectory = entry.isDirectory,
                                type = SyncActionType.COPY_RIGHT_TO_LEFT,
                                sourceUriString = entry.rightUriString,
                                targetUriString = null,
                                sizeBytes = sz,
                                reason = "Missing on left pane"
                            )
                        )
                    }
                    DiffStatus.NEWER_RIGHT, DiffStatus.SIZE_DIFFERS -> {
                        val sz = entry.rightSizeBytes ?: 0L
                        copyBytes += sz
                        actions.add(
                            SyncPlanAction(
                                name = entry.name,
                                isDirectory = entry.isDirectory,
                                type = SyncActionType.UPDATE_RIGHT_TO_LEFT,
                                sourceUriString = entry.rightUriString,
                                targetUriString = entry.leftUriString,
                                sizeBytes = sz,
                                reason = if (entry.status == DiffStatus.NEWER_RIGHT) "Newer on right pane" else "Size differs; updating from right"
                            )
                        )
                    }
                    DiffStatus.ONLY_LEFT -> if (allowDelete) {
                        actions.add(
                            SyncPlanAction(
                                name = entry.name,
                                isDirectory = entry.isDirectory,
                                type = SyncActionType.DELETE_EXTRA_LEFT,
                                sourceUriString = null,
                                targetUriString = entry.leftUriString,
                                sizeBytes = entry.leftSizeBytes ?: 0L,
                                reason = "Extra item not present on right pane"
                            )
                        )
                    }
                    DiffStatus.IDENTICAL, DiffStatus.NEWER_LEFT -> Unit
                }

                SyncDirection.TWO_WAY_SAFE -> when (entry.status) {
                    DiffStatus.ONLY_LEFT -> {
                        val sz = entry.leftSizeBytes ?: 0L
                        copyBytes += sz
                        actions.add(
                            SyncPlanAction(
                                name = entry.name,
                                isDirectory = entry.isDirectory,
                                type = SyncActionType.COPY_LEFT_TO_RIGHT,
                                sourceUriString = entry.leftUriString,
                                targetUriString = null,
                                sizeBytes = sz,
                                reason = "Copy missing item to right pane"
                            )
                        )
                    }
                    DiffStatus.ONLY_RIGHT -> {
                        val sz = entry.rightSizeBytes ?: 0L
                        copyBytes += sz
                        actions.add(
                            SyncPlanAction(
                                name = entry.name,
                                isDirectory = entry.isDirectory,
                                type = SyncActionType.COPY_RIGHT_TO_LEFT,
                                sourceUriString = entry.rightUriString,
                                targetUriString = null,
                                sizeBytes = sz,
                                reason = "Copy missing item to left pane"
                            )
                        )
                    }
                    DiffStatus.NEWER_LEFT -> {
                        val sz = entry.leftSizeBytes ?: 0L
                        copyBytes += sz
                        actions.add(
                            SyncPlanAction(
                                name = entry.name,
                                isDirectory = entry.isDirectory,
                                type = SyncActionType.UPDATE_LEFT_TO_RIGHT,
                                sourceUriString = entry.leftUriString,
                                targetUriString = entry.rightUriString,
                                sizeBytes = sz,
                                reason = "Update older right copy from left"
                            )
                        )
                    }
                    DiffStatus.NEWER_RIGHT -> {
                        val sz = entry.rightSizeBytes ?: 0L
                        copyBytes += sz
                        actions.add(
                            SyncPlanAction(
                                name = entry.name,
                                isDirectory = entry.isDirectory,
                                type = SyncActionType.UPDATE_RIGHT_TO_LEFT,
                                sourceUriString = entry.rightUriString,
                                targetUriString = entry.leftUriString,
                                sizeBytes = sz,
                                reason = "Update older left copy from right"
                            )
                        )
                    }
                    DiffStatus.SIZE_DIFFERS -> {
                        // Timestamps match within tolerance but sizes differ — never guess which wins in 2-way mode
                        skippedAmbiguous++
                    }
                    DiffStatus.IDENTICAL -> Unit
                }
            }
        }

        return SafeSyncPlan(
            direction = direction,
            includeDeletions = allowDelete,
            actions = actions,
            skippedAmbiguousCount = skippedAmbiguous,
            estimatedCopyBytes = copyBytes
        )
    }
}
