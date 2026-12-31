package com.example.data.storage

import android.net.Uri

/**
 * Clean storage provider contract extending [OtgVolumeEngine] so SAF providers,
 * OS-mounted direct volumes, and future user-space block drivers share a single abstraction.
 */
interface StorageProvider : OtgVolumeEngine {
    val providerId: String
    fun supportsUri(uri: Uri): Boolean
}
