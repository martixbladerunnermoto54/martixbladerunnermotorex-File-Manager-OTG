package com.example.data.storage

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
 * Listens for Android `ACTION_MEDIA_MOUNTED`, `ACTION_MEDIA_UNMOUNTED`, `ACTION_MEDIA_EJECT`,
 * and `ACTION_MEDIA_REMOVED` broadcasts and refreshes [DeviceStorageDiscovery] strictly on `Dispatchers.IO`.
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
        ContextCompat.registerReceiver(
            context,
            mediaReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        registered = true
    }

    fun stop() {
        if (!registered) return
        try {
            context.unregisterReceiver(mediaReceiver)
        } catch (_: IllegalArgumentException) {
            // Already unregistered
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
