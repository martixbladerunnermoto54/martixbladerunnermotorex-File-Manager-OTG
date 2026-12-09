package com.example.data.storage

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Real-time monitor for internal device storage and OS-mounted removable volumes
 * (SD cards, USB OTG drives, USB card readers).
 *
 * Uses both `StorageManager.StorageVolumeCallback` (Android 11–16+, ideal for Stock Android
 * instant USB OTG mount/unmount notifications) and `ACTION_MEDIA_*` broadcasts (Android 7–16+),
 * refreshing [DeviceStorageDiscovery] strictly on `Dispatchers.IO`.
 */
class StorageVolumeMonitor(
    private val context: Context,
    private val discovery: DeviceStorageDiscovery,
    private val scope: CoroutineScope
) {
    private val _internalStorage = MutableStateFlow<InternalDeviceStorageSummary?>(null)
    val internalStorage: StateFlow<InternalDeviceStorageSummary?> = _internalStorage.asStateFlow()

    private val _externalVolumes = MutableStateFlow<List<DiscoveredExternalVolume>>(emptyList())
    val externalVolumes: StateFlow<List<DiscoveredExternalVolume>> = _externalVolumes.asStateFlow()

    private var registered = false
    private var volumeCallback: StorageManager.StorageVolumeCallback? = null

    private val mediaReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            refreshNow()
        }
    }

    fun start() {
        refreshNow()
        if (registered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addDataScheme("file")
        }
        runCatching {
            ContextCompat.registerReceiver(
                context,
                mediaReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val storageManager = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
                if (storageManager != null) {
                    val cb = object : StorageManager.StorageVolumeCallback() {
                        override fun onStateChanged(volume: StorageVolume) {
                            refreshNow()
                        }
                    }
                    storageManager.registerStorageVolumeCallback(ContextCompat.getMainExecutor(context), cb)
                    volumeCallback = cb
                }
            }
        }
        registered = true
    }

    fun stop() {
        if (!registered) return
        try {
            context.unregisterReceiver(mediaReceiver)
        } catch (_: IllegalArgumentException) {
            // Already unregistered
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val cb = volumeCallback
            volumeCallback = null
            if (cb != null) {
                runCatching {
                    val storageManager = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
                    storageManager?.unregisterStorageVolumeCallback(cb)
                }
            }
        }
        registered = false
    }

    fun refreshNow() {
        scope.launch(Dispatchers.IO) {
            _internalStorage.value = discovery.inspectInternalStorage()
            _externalVolumes.value = discovery.discoverExternalVolumes()
        }
    }
}
