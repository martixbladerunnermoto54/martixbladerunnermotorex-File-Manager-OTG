package com.example.data.compat

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import androidx.compose.runtime.Immutable

/**
 * Centralized Android 8.0 (API 26) through Android 16/17 (API 36–37)
 * backward and forward compatibility guard layer.
 *
 * Pure-Kotlin helper methods accept an explicit [sdkInt] parameter so every
 * API branch can be unit-tested cleanly on the JVM without Robolectric.
 */
@Immutable
data class HardwareMemoryBudget(
    val isLowRamProfile: Boolean,
    val streamBufferBytes: Int,
    val thumbnailCacheMb: Int,
    val maxPdfBitmapDimensionPx: Int,
    val maxConcurrentTransfers: Int
)

@Immutable
data class PlatformCompatSnapshot(
    val sdkInt: Int,
    val apiTierLabel: String,
    val supportsNotificationChannels: Boolean,
    val supportsPictureInPicture: Boolean,
    val supportsKeyStoreAes256Gcm: Boolean,
    val usesLegacyStorageFlow: Boolean,
    val supportsAllFilesAccess: Boolean,
    val supportsMaterialYouDynamicColor: Boolean,
    val requiresPostNotificationsRuntime: Boolean,
    val requiresTypedForegroundServices: Boolean,
    val enforcesEdgeToEdge: Boolean,
    val is16KbPageAlignedPureKotlin: Boolean,
    val memoryBudget: HardwareMemoryBudget
)

object PlatformCompat {

    const val API_OREO_26 = 26
    const val API_Q_29 = 29
    const val API_R_30 = 30
    const val API_S_31 = 31
    const val API_TIRAMISU_33 = 33
    const val API_UPSIDE_DOWN_CAKE_34 = 34
    const val API_VANILLA_ICE_CREAM_35 = 35
    const val API_BAKLAVA_36 = 36
    const val API_ANDROID_17_37 = 37

    fun apiTierLabel(sdkInt: Int = Build.VERSION.SDK_INT): String = when {
        sdkInt >= API_ANDROID_17_37 -> "Android 17+ (API $sdkInt)"
        sdkInt == API_BAKLAVA_36 -> "Android 16 (API 36)"
        sdkInt in API_TIRAMISU_33..API_VANILLA_ICE_CREAM_35 -> "Android 13–15 (API $sdkInt)"
        sdkInt in API_R_30..32 -> "Android 11–12 (API $sdkInt)"
        sdkInt == API_Q_29 -> "Android 10 (API 29)"
        sdkInt in API_OREO_26..28 -> "Android 8–9 (API $sdkInt)"
        else -> "Android 7.x Legacy (API $sdkInt)"
    }

    fun supportsNotificationChannels(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
        sdkInt >= API_OREO_26

    fun supportsPictureInPicture(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
        sdkInt >= API_OREO_26

    fun supportsKeyStoreAes256Gcm(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
        sdkInt >= API_OREO_26

    fun usesLegacyStorageFlow(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
        sdkInt <= API_Q_29

    fun supportsAllFilesAccess(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
        sdkInt >= API_R_30

    fun supportsMaterialYouDynamicColor(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
        sdkInt >= API_S_31

    fun requiresPostNotificationsRuntime(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
        sdkInt >= API_TIRAMISU_33

    fun requiresTypedForegroundServices(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
        sdkInt >= API_UPSIDE_DOWN_CAKE_34

    fun enforcesEdgeToEdge(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
        sdkInt >= API_VANILLA_ICE_CREAM_35

    fun computeMemoryBudget(
        isLowRamDevice: Boolean,
        sdkInt: Int = Build.VERSION.SDK_INT,
        requestedCacheMb: Int = 64,
        requestedConcurrency: Int = 2
    ): HardwareMemoryBudget {
        val constrained = isLowRamDevice || sdkInt <= 28
        return if (constrained) {
            HardwareMemoryBudget(
                isLowRamProfile = true,
                streamBufferBytes = 32 * 1024,
                thumbnailCacheMb = requestedCacheMb.coerceIn(16, 48),
                maxPdfBitmapDimensionPx = 1440,
                maxConcurrentTransfers = requestedConcurrency.coerceIn(1, 2)
            )
        } else {
            HardwareMemoryBudget(
                isLowRamProfile = false,
                streamBufferBytes = 64 * 1024,
                thumbnailCacheMb = requestedCacheMb.coerceIn(32, 256),
                maxPdfBitmapDimensionPx = 2560,
                maxConcurrentTransfers = requestedConcurrency.coerceIn(1, 3)
            )
        }
    }

    fun inspect(
        context: Context,
        requestedCacheMb: Int = 64,
        requestedConcurrency: Int = 2
    ): PlatformCompatSnapshot {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val isLowRam = am?.isLowRamDevice == true
        return buildSnapshot(
            sdkInt = Build.VERSION.SDK_INT,
            isLowRamDevice = isLowRam,
            requestedCacheMb = requestedCacheMb,
            requestedConcurrency = requestedConcurrency
        )
    }

    fun buildSnapshot(
        sdkInt: Int,
        isLowRamDevice: Boolean,
        requestedCacheMb: Int = 64,
        requestedConcurrency: Int = 2
    ): PlatformCompatSnapshot = PlatformCompatSnapshot(
        sdkInt = sdkInt,
        apiTierLabel = apiTierLabel(sdkInt),
        supportsNotificationChannels = supportsNotificationChannels(sdkInt),
        supportsPictureInPicture = supportsPictureInPicture(sdkInt),
        supportsKeyStoreAes256Gcm = supportsKeyStoreAes256Gcm(sdkInt),
        usesLegacyStorageFlow = usesLegacyStorageFlow(sdkInt),
        supportsAllFilesAccess = supportsAllFilesAccess(sdkInt),
        supportsMaterialYouDynamicColor = supportsMaterialYouDynamicColor(sdkInt),
        requiresPostNotificationsRuntime = requiresPostNotificationsRuntime(sdkInt),
        requiresTypedForegroundServices = requiresTypedForegroundServices(sdkInt),
        enforcesEdgeToEdge = enforcesEdgeToEdge(sdkInt),
        is16KbPageAlignedPureKotlin = true,
        memoryBudget = computeMemoryBudget(
            isLowRamDevice = isLowRamDevice,
            sdkInt = sdkInt,
            requestedCacheMb = requestedCacheMb,
            requestedConcurrency = requestedConcurrency
        )
    )
}
