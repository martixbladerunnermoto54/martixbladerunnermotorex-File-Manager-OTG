package com.example.data.storage

import android.content.Context
import android.net.Uri

/**
 * Registry of active storage providers (`SafStorageEngine` for `content://` SAF trees,
 * `LocalFileStorageEngine` for `file://` OS-mounted internal/removable volumes).
 *
 * Delegates unified operations and cross-provider streaming transfers through [UniversalStorageRouter].
 */
class StorageProviderRegistry(context: Context) {

    val router: UniversalStorageRouter = UniversalStorageRouter(context)

    fun providerLabelFor(uri: Uri): String = when (uri.scheme) {
        "file" -> "Android OS Volume (Tier 1)"
        "content" -> "Android SAF Provider (Tier 2)"
        UsbBlockStorageEngine.USB_SCHEME -> "Pure-Kotlin Direct USB OTG (Tier 3)"
        else -> "Storage Provider"
    }
}
