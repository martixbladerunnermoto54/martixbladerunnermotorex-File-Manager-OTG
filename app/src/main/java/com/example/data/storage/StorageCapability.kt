package com.example.data.storage

/**
 * Dynamically detected capabilities for a storage volume or document provider.
 * Never assumes every provider supports identical operations.
 */
data class StorageCapabilities(
    val providerName: String,
    val canRead: Boolean = true,
    val canWrite: Boolean = true,
    val canCreate: Boolean = true,
    val canRename: Boolean = true,
    val canDelete: Boolean = true,
    val supportsCapacityQuery: Boolean = true,
    val filesystemHint: String = "OS-Managed",
    val maxSingleFileBytes: Long? = null // e.g., FAT32_MAX_FILE_BYTES (4 GiB - 1 byte) when FAT32 is detected
) {
    companion object {
        /** Exact FAT32 maximum single-file size: 2^32 - 1 = 4,294,967,295 bytes (4 GiB - 1 byte). */
        const val FAT32_MAX_FILE_BYTES: Long = 0xFFFFFFFFL
    }
}
