package com.example

import com.example.data.analysis.ComparableEntrySnapshot
import com.example.data.analysis.DiffStatus
import com.example.data.analysis.DirectoryComparator
import com.example.data.analysis.SyncActionType
import com.example.data.analysis.SyncDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase5DualPaneSyncTest {

    private fun file(name: String, size: Long, mtime: Long, uri: String = "content://test/$name") =
        ComparableEntrySnapshot(name = name, uriString = uri, sizeBytes = size, lastModifiedMs = mtime, isDirectory = false)

    private fun dir(name: String, uri: String = "content://test/$name") =
        ComparableEntrySnapshot(name = name, uriString = uri, sizeBytes = 0L, lastModifiedMs = 0L, isDirectory = true)

    @Test
    fun directoryComparator_classifiesAllDiffStatusesWithFat32Tolerance() {
        val baseTime = 1_700_000_000_000L
        val left = listOf(
            file("same.txt", 500L, baseTime, "L/same"),
            file("Fat32Match.JPG", 2048L, baseTime + 1_500L, "L/fat32"), // within 2s FAT32 tolerance
            file("newer_left.bin", 1000L, baseTime + 10_000L, "L/nl"),
            file("newer_right.bin", 1000L, baseTime, "L/nr"),
            file("size_diff.dat", 4096L, baseTime, "L/sd"),
            file("only_left.pdf", 8192L, baseTime, "L/ol"),
            dir("SharedDir", "L/dir")
        )
        val right = listOf(
            file("same.txt", 500L, baseTime, "R/same"),
            file("fat32match.jpg", 2048L, baseTime, "R/fat32"),
            file("newer_left.bin", 1000L, baseTime, "R/nl"),
            file("newer_right.bin", 1000L, baseTime + 12_000L, "R/nr"),
            file("size_diff.dat", 2048L, baseTime + 500L, "R/sd"),
            file("only_right.mp4", 16384L, baseTime, "R/or"),
            dir("SharedDir", "R/dir")
        )

        val report = DirectoryComparator.compare("Internal", "USB OTG", left, right)
        val byName = report.entries.associateBy { it.name.lowercase() }

        assertEquals(DiffStatus.IDENTICAL, byName["same.txt"]?.status)
        assertEquals(DiffStatus.IDENTICAL, byName["fat32match.jpg"]?.status)
        assertEquals(DiffStatus.IDENTICAL, byName["shareddir"]?.status)
        assertEquals(DiffStatus.NEWER_LEFT, byName["newer_left.bin"]?.status)
        assertEquals(DiffStatus.NEWER_RIGHT, byName["newer_right.bin"]?.status)
        assertEquals(DiffStatus.SIZE_DIFFERS, byName["size_diff.dat"]?.status)
        assertEquals(DiffStatus.ONLY_LEFT, byName["only_left.pdf"]?.status)
        assertEquals(DiffStatus.ONLY_RIGHT, byName["only_right.mp4"]?.status)

        assertEquals(3, report.identicalCount)
        assertEquals(5, report.differenceCount)
        assertEquals(1, report.onlyLeftCount)
        assertEquals(1, report.onlyRightCount)
        assertEquals(1, report.newerLeftCount)
        assertEquals(1, report.newerRightCount)
        assertEquals(1, report.sizeDiffersCount)
    }

    @Test
    fun syncPlan_leftToRight_defaultsToNonDestructiveAndOptInDeletes() {
        val t = 1_700_000_000_000L
        val report = DirectoryComparator.compare(
            leftLabel = "Local",
            rightLabel = "OTG",
            leftItems = listOf(
                file("only_l.txt", 100L, t, "L/only_l"),
                file("updated.txt", 300L, t + 5_000L, "L/upd"),
                file("size_mismatch.bin", 400L, t, "L/sm")
            ),
            rightItems = listOf(
                file("only_r.txt", 200L, t, "R/only_r"),
                file("updated.txt", 250L, t, "R/upd"),
                file("size_mismatch.bin", 350L, t, "R/sm")
            )
        )

        val safePlan = DirectoryComparator.buildSyncPlan(report, SyncDirection.LEFT_TO_RIGHT, includeDeletions = false)
        assertFalse(safePlan.hasDestructiveDeletions)
        assertEquals(1, safePlan.copyActions.size)
        assertEquals(2, safePlan.updateActions.size)
        assertEquals(0, safePlan.deleteActions.size)
        assertEquals(800L, safePlan.estimatedCopyBytes)

        val mirrorPlan = DirectoryComparator.buildSyncPlan(report, SyncDirection.LEFT_TO_RIGHT, includeDeletions = true)
        assertTrue(mirrorPlan.hasDestructiveDeletions)
        assertEquals(1, mirrorPlan.deleteActions.size)
        assertEquals(SyncActionType.DELETE_EXTRA_RIGHT, mirrorPlan.deleteActions.first().type)
        assertEquals("only_r.txt", mirrorPlan.deleteActions.first().name)
    }

    @Test
    fun syncPlan_twoWaySafe_neverDeletesAndSkipsAmbiguousSizeCollisions() {
        val t = 1_700_000_000_000L
        val report = DirectoryComparator.compare(
            leftLabel = "Local",
            rightLabel = "OTG",
            leftItems = listOf(
                file("left_only.txt", 100L, t, "L/1"),
                file("newer_l.txt", 200L, t + 10_000L, "L/2"),
                file("newer_r.txt", 200L, t, "L/3"),
                file("ambiguous.dat", 500L, t, "L/4")
            ),
            rightItems = listOf(
                file("right_only.txt", 150L, t, "R/1"),
                file("newer_l.txt", 180L, t, "R/2"),
                file("newer_r.txt", 220L, t + 10_000L, "R/3"),
                file("ambiguous.dat", 600L, t + 500L, "R/4")
            )
        )

        // Even if includeDeletions = true is passed, TWO_WAY_SAFE strictly refuses deletions
        val plan = DirectoryComparator.buildSyncPlan(report, SyncDirection.TWO_WAY_SAFE, includeDeletions = true)
        assertFalse(plan.includeDeletions)
        assertFalse(plan.hasDestructiveDeletions)
        assertEquals(0, plan.deleteActions.size)
        assertEquals(1, plan.skippedAmbiguousCount)
        assertEquals(2, plan.copyActions.size)
        assertEquals(2, plan.updateActions.size)
        assertEquals(100L + 150L + 200L + 220L, plan.estimatedCopyBytes)
    }

    @Test
    fun syncPlan_rightToLeft_generatesExpectedActions() {
        val t = 1_700_000_000_000L
        val report = DirectoryComparator.compare(
            leftLabel = "Local",
            rightLabel = "OTG",
            leftItems = listOf(
                file("extra_left.txt", 50L, t, "L/extra"),
                file("doc.txt", 100L, t, "L/doc")
            ),
            rightItems = listOf(
                file("from_otg.txt", 500L, t, "R/from_otg"),
                file("doc.txt", 150L, t + 8_000L, "R/doc")
            )
        )

        val plan = DirectoryComparator.buildSyncPlan(report, SyncDirection.RIGHT_TO_LEFT, includeDeletions = true)
        assertEquals(1, plan.copyActions.size)
        assertEquals(SyncActionType.COPY_RIGHT_TO_LEFT, plan.copyActions.first().type)
        assertEquals(1, plan.updateActions.size)
        assertEquals(SyncActionType.UPDATE_RIGHT_TO_LEFT, plan.updateActions.first().type)
        assertEquals(1, plan.deleteActions.size)
        assertEquals(SyncActionType.DELETE_EXTRA_LEFT, plan.deleteActions.first().type)
    }
}
