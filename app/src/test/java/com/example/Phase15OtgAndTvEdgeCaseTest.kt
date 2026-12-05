package com.example

import com.example.data.storage.UsbBlockStorageEngine
import com.example.data.usb.UserspaceFsType
import com.example.data.usb.UserspaceVolumeInfo
import com.example.data.usb.VirtualSandboxFileSystem
import com.example.ui.components.TvFocusPolicy
import com.example.ui.storage.UsbPendingMountResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class Phase15OtgAndTvEdgeCaseTest {

    @Test
    fun tvFocusPolicy_preventsDoubleFocusOnClickableControlsAndDelegatedCards() {
        // Material 3 buttons, chips, nav items, and clickable surfaces already provide focus targets
        assertFalse(TvFocusPolicy.shouldAttachFocusable(isAlreadyClickable = true, hasInteractiveChild = false))
        assertFalse(TvFocusPolicy.shouldAttachFocusable(isAlreadyClickable = true, hasInteractiveChild = true))
        // Health Check cards with an inline "Grant USB Permission" button delegate focus to the button
        assertFalse(TvFocusPolicy.shouldAttachFocusable(isAlreadyClickable = false, hasInteractiveChild = true))
        // Non-clickable diagnostic cards with no child button remain focusable for TV D-Pad scrolling
        assertTrue(TvFocusPolicy.shouldAttachFocusable(isAlreadyClickable = false, hasInteractiveChild = false))
    }

    @Test
    fun usbPendingMountResolver_clearsPendingOnlyOnMatchingOrGlobalDetach() {
        assertNull(UsbPendingMountResolver.onDeviceDetached(pendingDeviceId = 1001, detachedDeviceId = 1001))
        assertEquals(1001, UsbPendingMountResolver.onDeviceDetached(pendingDeviceId = 1001, detachedDeviceId = 2002))
        assertNull(UsbPendingMountResolver.onDeviceDetached(pendingDeviceId = 1001, detachedDeviceId = null))
        assertNull(UsbPendingMountResolver.onDeviceDetached(pendingDeviceId = null, detachedDeviceId = 1001))
    }

    @Test
    fun usbPendingMountResolver_matchesPermissionBroadcastByDeviceId() {
        // Unrelated device permission must not clobber or trigger pending mount for device 1001
        val (stillPending, noAutoMount) = UsbPendingMountResolver.onPermissionResult(
            pendingDeviceId = 1001,
            resolvedDeviceId = 2002,
            granted = true
        )
        assertEquals(1001, stillPending)
        assertNull(noAutoMount)

        // Declining permission for pending device clears pending state cleanly
        val (afterDenyPending, afterDenyMount) = UsbPendingMountResolver.onPermissionResult(
            pendingDeviceId = 1001,
            resolvedDeviceId = 1001,
            granted = false
        )
        assertNull(afterDenyPending)
        assertNull(afterDenyMount)

        // Matching device grant clears pending state and triggers auto-mount
        val (afterGrantPending, afterGrantMount) = UsbPendingMountResolver.onPermissionResult(
            pendingDeviceId = 1001,
            resolvedDeviceId = 1001,
            granted = true
        )
        assertNull(afterGrantPending)
        assertEquals(1001, afterGrantMount)

        // Legacy OS broadcast without EXTRA_DEVICE still auto-mounts pending device when granted
        val (legacyPending, legacyMount) = UsbPendingMountResolver.onPermissionResult(
            pendingDeviceId = 1001,
            resolvedDeviceId = null,
            granted = true
        )
        assertNull(legacyPending)
        assertEquals(1001, legacyMount)
    }

    @Test
    fun readOnlyFeedback_formatsClearActionableMessagesForExFatNtfsAndExt4() {
        val ntfsZipMsg = UsbBlockStorageEngine.buildReadOnlyMessage(UserspaceFsType.NTFS, "creating ZIP archives")
        assertTrue(ntfsZipMsg.contains("NTFS"))
        assertTrue(ntfsZipMsg.contains("Read-Only"))
        assertTrue(ntfsZipMsg.contains("creating ZIP archives"))
        assertTrue(ntfsZipMsg.contains("FAT32"))

        val exfatExtractMsg = UsbBlockStorageEngine.buildReadOnlyMessage(UserspaceFsType.EXFAT, "extracting ZIP archives")
        assertTrue(exfatExtractMsg.contains("exFAT"))
        assertTrue(exfatExtractMsg.contains("extracting ZIP archives"))

        val ext4DeleteMsg = UsbBlockStorageEngine.buildReadOnlyMessage(UserspaceFsType.EXT4, "deleting items")
        assertTrue(ext4DeleteMsg.contains("ext4"))
        assertTrue(ext4DeleteMsg.contains("deleting items"))
    }

    @Test
    fun readOnlyUserspaceFs_rejectsAllMutationsAndPreservesExistingFiles() {
        val fs = VirtualSandboxFileSystem(
            volumeInfo = UserspaceVolumeInfo(
                fsType = UserspaceFsType.NTFS,
                volumeLabel = "READONLY_NTFS",
                totalBytes = 1024L * 1024L,
                freeBytes = 512L * 1024L,
                isReadOnly = true,
                maxSingleFileBytes = null
            ),
            initialFiles = mapOf("/important.txt" to ("preserved".toByteArray() to 9L))
        )

        var createDirFailed = false
        try {
            fs.createDirectory("/", "new_folder")
        } catch (_: UnsupportedOperationException) {
            createDirFailed = true
        }
        assertTrue(createDirFailed)

        var writeFailed = false
        try {
            fs.writeFile("/", "blocked.txt", ByteArrayInputStream("data".toByteArray()), 4L)
        } catch (_: UnsupportedOperationException) {
            writeFailed = true
        }
        assertTrue(writeFailed)

        var renameFailed = false
        try {
            fs.rename("/important.txt", "renamed.txt")
        } catch (_: UnsupportedOperationException) {
            renameFailed = true
        }
        assertTrue(renameFailed)

        var deleteFailed = false
        try {
            fs.delete("/important.txt")
        } catch (_: UnsupportedOperationException) {
            deleteFailed = true
        }
        assertTrue(deleteFailed)

        // Original content remains untouched
        val entries = fs.listDirectory("/")
        assertEquals(1, entries.size)
        assertEquals("important.txt", entries.first().name)
    }
}
