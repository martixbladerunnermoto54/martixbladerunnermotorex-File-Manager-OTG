package com.example

import com.example.data.storage.DeviceStorageDiscovery
import com.example.data.storage.PersistedSafGrantDescriptor
import com.example.data.storage.WriteRecoveryAction
import com.example.data.storage.WriteRouteKind
import com.example.data.storage.WriteRouteResolution
import com.example.data.storage.WriteRouteResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM regression suite for Stock Android (Android 8–16+) compatibility fixes:
 * - SAF subfolder grant base-path extraction & non-duplicating relative subpath routing
 * - Deepest-grant precedence and sibling-folder isolation (no misrouting into unrelated SAF folders)
 * - Android 8–10 removable volume directory resolution from app-specific external paths
 */
class Phase21StockAndroidCompatibilityTest {

    @Test
    fun extractSafVolumeAndBasePath_handlesRootSubfolderAndDocumentUris() {
        val rootGrant = WriteRouteResolver.extractSafVolumeAndBasePath(
            "content://com.android.externalstorage.documents/tree/1A2B-3C4D%3A"
        )
        assertEquals("1A2B-3C4D" to "", rootGrant)

        val subfolderGrant = WriteRouteResolver.extractSafVolumeAndBasePath(
            "content://com.android.externalstorage.documents/tree/1A2B-3C4D%3AMovies%2F4K"
        )
        assertEquals("1A2B-3C4D" to "Movies/4K", subfolderGrant)

        val nestedDocUri = WriteRouteResolver.extractSafVolumeAndBasePath(
            "content://com.android.externalstorage.documents/tree/1A2B-3C4D%3AMovies/document/1A2B-3C4D%3AMovies%2FAction"
        )
        assertEquals("1A2B-3C4D" to "Movies", nestedDocUri)

        val primaryDownloads = WriteRouteResolver.extractSafVolumeAndBasePath(
            "content://com.android.externalstorage.documents/tree/primary%3ADownload"
        )
        assertEquals("primary" to "Download", primaryDownloads)
    }

    @Test
    fun computeRelativeSubpathForGrant_preventsDuplicationAndSiblingPrefixCollisions() {
        // Root grant covers all subpaths verbatim
        assertEquals("Movies/Action", WriteRouteResolver.computeRelativeSubpathForGrant("Movies/Action", ""))
        assertEquals("", WriteRouteResolver.computeRelativeSubpathForGrant("", ""))

        // Subfolder grant strips its own base prefix cleanly
        assertEquals("", WriteRouteResolver.computeRelativeSubpathForGrant("Movies", "Movies"))
        assertEquals("Action/2026", WriteRouteResolver.computeRelativeSubpathForGrant("Movies/Action/2026", "Movies"))
        assertEquals("4K", WriteRouteResolver.computeRelativeSubpathForGrant("movies/4K", "Movies"))

        // Sibling folders and prefix-sharing names MUST NOT match
        assertNull(WriteRouteResolver.computeRelativeSubpathForGrant("DCIM", "Movies"))
        assertNull(WriteRouteResolver.computeRelativeSubpathForGrant("MoviesExtra/Clip", "Movies"))
        assertNull(WriteRouteResolver.computeRelativeSubpathForGrant("", "Movies"))
    }

    @Test
    fun resolveRemovableFallback_subfolderSafGrantStripsPrefixAndDoesNotMisrouteSibling() {
        val moviesGrant = PersistedSafGrantDescriptor(
            treeUriString = "content://com.android.externalstorage.documents/tree/4F12-9A01%3AMovies",
            volumeUuid = "4F12-9A01",
            displayName = "USB Movies",
            isWritable = true,
            treeBasePath = "Movies"
        )

        val capturedMappings = mutableListOf<Pair<String, String>>()
        val insideGrant = WriteRouteResolver.resolveRemovableFallback(
            rawFilePath = "/storage/4F12-9A01/Movies/Action",
            originalUri = null,
            safGrants = listOf(moviesGrant),
            usbPartitions = emptyList(),
            hasPhysicalUsbAttached = false,
            safSubpathMapper = { tree, rel ->
                capturedMappings += tree to rel
                null to "$tree::$rel"
            },
            usbSubpathBuilder = { _, _, _ -> null to "" }
        )

        assertTrue(insideGrant is WriteRouteResolution.Resolved)
        val resolved = insideGrant as WriteRouteResolution.Resolved
        assertEquals(WriteRouteKind.SAF_DOCUMENT_TREE, resolved.routeKind)
        assertEquals(listOf(moviesGrant.treeUriString to "Action"), capturedMappings)

        // Writing to sibling folder /DCIM must NOT route into /Movies/DCIM!
        val siblingResult = WriteRouteResolver.resolveRemovableFallback(
            rawFilePath = "/storage/4F12-9A01/DCIM",
            originalUri = null,
            safGrants = listOf(moviesGrant),
            usbPartitions = emptyList(),
            hasPhysicalUsbAttached = true,
            safSubpathMapper = { tree, rel -> null to "$tree::$rel" },
            usbSubpathBuilder = { _, _, _ -> null to "" }
        )

        assertTrue(siblingResult is WriteRouteResolution.NeedsUserAction)
        val prompt = siblingResult as WriteRouteResolution.NeedsUserAction
        assertEquals(WriteRecoveryAction.REQUEST_SAF_FOLDER, prompt.primaryAction)
        assertEquals("4F12-9A01", prompt.volumeHint)
    }

    @Test
    fun resolveRemovableFallback_prefersDeepestMatchingGrantAndFallsBackToRootGrant() {
        val rootGrant = PersistedSafGrantDescriptor(
            treeUriString = "content://com.android.externalstorage.documents/tree/9E8D-7C6B%3A",
            volumeUuid = "9E8D-7C6B",
            displayName = "USB Root",
            isWritable = true,
            treeBasePath = ""
        )
        val moviesGrant = PersistedSafGrantDescriptor(
            treeUriString = "content://com.android.externalstorage.documents/tree/9E8D-7C6B%3AMovies",
            volumeUuid = "9E8D-7C6B",
            displayName = "USB Movies",
            isWritable = true,
            treeBasePath = "Movies"
        )

        var chosenTree = ""
        var chosenRel = ""
        WriteRouteResolver.resolveRemovableFallback(
            rawFilePath = "/storage/9E8D-7C6B/Movies/4K",
            originalUri = null,
            safGrants = listOf(rootGrant, moviesGrant),
            usbPartitions = emptyList(),
            hasPhysicalUsbAttached = false,
            safSubpathMapper = { tree, rel ->
                chosenTree = tree
                chosenRel = rel
                null to "$tree::$rel"
            },
            usbSubpathBuilder = { _, _, _ -> null to "" }
        )
        assertEquals(moviesGrant.treeUriString, chosenTree)
        assertEquals("4K", chosenRel)

        WriteRouteResolver.resolveRemovableFallback(
            rawFilePath = "/storage/9E8D-7C6B/DCIM/Camera",
            originalUri = null,
            safGrants = listOf(rootGrant, moviesGrant),
            usbPartitions = emptyList(),
            hasPhysicalUsbAttached = false,
            safSubpathMapper = { tree, rel ->
                chosenTree = tree
                chosenRel = rel
                null to "$tree::$rel"
            },
            usbSubpathBuilder = { _, _, _ -> null to "" }
        )
        assertEquals(rootGrant.treeUriString, chosenTree)
        assertEquals("DCIM/Camera", chosenRel)
    }

    @Test
    fun extractRemovableRootFromAppExternalDir_supportsAndroid8To10AndFiltersEmulated() {
        val extracted = DeviceStorageDiscovery.extractRemovableRootFromAppExternalDir(
            appExternalDirPath = "/storage/4A3B-9C1D/Android/data/com.aistudio.otgmaster.vqxkzn/files",
            expectedUuid = "4a3b-9c1d"
        )
        assertEquals("/storage/4A3B-9C1D", extracted)

        // Internal emulated storage must never be classified as removable
        val emulated = DeviceStorageDiscovery.extractRemovableRootFromAppExternalDir(
            appExternalDirPath = "/storage/emulated/0/Android/data/com.aistudio.otgmaster.vqxkzn/files",
            expectedUuid = null
        )
        assertNull(emulated)

        // Mismatched UUID must return null
        val wrongUuid = DeviceStorageDiscovery.extractRemovableRootFromAppExternalDir(
            appExternalDirPath = "/storage/4A3B-9C1D/Android/data/com.aistudio.otgmaster.vqxkzn/files",
            expectedUuid = "FFFF-0000"
        )
        assertNull(wrongUuid)
    }
}
