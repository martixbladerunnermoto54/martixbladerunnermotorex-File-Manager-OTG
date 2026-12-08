# ==============================================================================
# BladeRunner OTG — Production R8 / ProGuard Rules
# ==============================================================================
# Strict offline, pure-Kotlin Android OTG File Manager.
# Guarantees safe shrinking & obfuscation (`isMinifyEnabled = true`,
# `isShrinkResources = true`) without runtime reflection or enum-name breakage.

# Preserve readable stack traces without exposing build machine source paths
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
-keepattributes Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations

# Keep Android entry points declared in AndroidManifest.xml
-keep public class com.example.MainActivity { *; }
-keep public class com.example.data.transfer.TransferForegroundService { *; }
-keep public class com.example.data.media.PlaybackMediaService { *; }
-keep public class com.example.data.storage.OtgStreamContentProvider { *; }

# Keep Parcelable implementations & CREATOR fields
-keepclassmembers class * implements android.os.Parcelable {
    public static final ** CREATOR;
}

# Keep Kotlin Enum names & values for enums serialized by `.name` into DataStore
# (TransferRecoveryStore, AppPreferencesRepository, ArchiveFormat, etc.)
-keepclassmembers enum com.example.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keep enum com.example.data.TransferMode { *; }
-keep enum com.example.data.SortField { *; }
-keep enum com.example.data.SortDirection { *; }
-keep enum com.example.data.ViewMode { *; }
-keep enum com.example.data.AppMode { *; }
-keep enum com.example.data.TextEncoding { *; }
-keep enum com.example.data.WorkspaceTab { *; }
-keep enum com.example.data.ListDensity { *; }
-keep enum com.example.data.DecoderPreference { *; }
-keep enum com.example.data.EqualizerPreset { *; }
-keep enum com.example.data.CsvDelimiterMode { *; }
-keep enum com.example.data.PdfRenderQuality { *; }
-keep enum com.example.data.RenameCaseMode { *; }
-keep enum com.example.data.NodeSource { *; }
-keep enum com.example.data.media.VideoAspectMode { *; }
-keep enum com.example.data.media.VideoRepeatMode { *; }
-keep enum com.example.data.media.AudioRepeatMode { *; }
-keep enum com.example.data.storage.BrowseCategoryKind { *; }
-keep enum com.example.data.transfer.TransferJobStatus { *; }
-keep enum com.example.data.transfer.ConflictPolicy { *; }
-keep enum com.example.data.archive.ArchiveFormat { *; }
-keep enum com.example.data.archive.CompressionLevel { *; }
-keep enum com.example.data.usb.UserspaceFsType { *; }
-keep enum com.example.data.usb.PartitionScheme { *; }
-keep enum com.example.data.usb.UsbDeviceRole { *; }
-keep enum com.example.data.usb.NtfsMountMode { *; }
-keep enum com.example.data.usb.NtfsSafetyFlag { *; }
-keep enum com.example.data.storage.WriteRouteKind { *; }
-keep enum com.example.data.storage.WriteRecoveryAction { *; }
-keep enum com.example.data.storage.StorageTargetKind { *; }
-keep enum com.example.data.storage.StorageErrorCode { *; }
-keep enum com.example.data.diagnostics.HealthCheckStatus { *; }
-keep enum com.example.ui.theme.ThemeMode { *; }
-keep enum com.example.ui.theme.AppearanceMode { *; }
-keep enum com.example.ui.dualpane.PaneSide { *; }

# Kotlin Coroutines (ServiceLoader & volatile atomic updaters)
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}
-dontwarn kotlinx.coroutines.flow.**

# AndroidX DataStore Preferences, DocumentFile, and Media3 ExoPlayer/MediaSession
-keep class androidx.datastore.preferences.** { *; }
-keep class androidx.documentfile.provider.** { *; }
-dontwarn androidx.media3.**

# Strip debug/verbose Log calls in release builds if any transitive library emits them
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
