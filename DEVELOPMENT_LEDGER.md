# BLADERUNNER // OTG — Development & Feature Accountability Ledger

Maintained per Section 22 of the Master Specification.
Status taxonomy (strict):
1. `IMPLEMENTED AND TESTED`
2. `IMPLEMENTED — PHYSICAL HARDWARE TEST PENDING`
3. `PARTIALLY IMPLEMENTED`
4. `NOT IMPLEMENTED`
5. `UNSUPPORTED UNDER CURRENT ARCHITECTURE`

---

## Post-Phase-9 Refinement & 100% Quality Audit Checkpoint
- **App Name / App ID / Namespace:** `BladeRunner OTG` (`com.aistudio.otgmaster.vqxkzn` / `com.example`)
- **Version:** `versionCode = 1`, `versionName = "0.5.4-forensic"`
- **SDK:** `minSdk = 24` (Android 7.0), `compileSdk = 36` (minor 1), `targetSdk = 36`, Java 11, Kotlin `2.4.21`, AGP `9.1.1`, Compose BOM `2024.09.00`
- **Architecture:** 100% pure Kotlin + Jetpack Compose (Material 3) + standard public Android SDK APIs; modularized into focused controllers (`ArchiveBrowserController`, `FileUtilitiesController`, `DualPaneController`) and UI shell modules (`AppChromeComponents`, `BrowserWorkspaceSection`), with `@Immutable` UI/data models and zero `!!` force-unwraps across `app/src/main`.
- **Compliance Verified:** Zero `INTERNET` permission, zero ads/analytics/tracking, zero Firebase/cloud runtime SDKs, zero app-authored NDK/C/C++/JNI code, zero root `su` / shell execution, zero dynamic code loading (`.dex`/`.jar`/`.so`), zero `material-icons-extended`. Play-compliant `dataSync` foreground service (`TransferForegroundService`) with optional Android 13+ `POST_NOTIFICATIONS` and Android 15+ `onTimeout` handling.
- **Testing Environment Disclosure:** This cloud build environment has no Android Emulator, no ADB, and no physical USB OTG hardware. Debug/Release compilation (0 Kotlin warnings), full Android Lint (`lintDebug`: 0 errors, 0 source/resource/manifest warnings), R8 minification, resource shrinking, `lintVitalRelease`, and **51 / 51** pure-JVM unit tests are verified locally; all hardware-, SAF-, and UI-runtime-dependent features remain honestly classified as `IMPLEMENTED — PHYSICAL HARDWARE TEST PENDING`.

---

## Feature Accountability Matrix

### 1. Home Screen & Storage Dashboard
- **Status:** `IMPLEMENTED — PHYSICAL HARDWARE TEST PENDING`
- **Source Files:** `ui/home/HomeDashboardScreen.kt`, `data/RecentLocationsTracker.kt`, `data/storage/DeviceStorageDiscovery.kt`, `data/storage/StorageVolumeMonitor.kt`, `data/analysis/StorageAnalyzer.kt`, `ui/FileManagerViewModel.kt`, `MainActivity.kt`
- **Dependencies:** AndroidX Compose Material 3, DataStore Preferences, Android `StatFs`, `StorageManager`
- **Android API & Storage Limitations:** Internal storage browsing without `MANAGE_EXTERNAL_STORAGE` relies on user-selected SAF folders; `/Android/data` and `/Android/obb` remain OS-restricted on Android 13+.
- **Test Results:** Compiles cleanly (0 warnings); formatting, categorization, recent-location history & duplicate-finder triggers verified via JVM unit tests (`CoreFileFormattingTest`, `Phase2BrowserAndSortTest`); physical multi-volume / SD / OTG mount verification pending real device.
- **Remaining Work:** Physical multi-volume & tablet/foldable verification on real Android hardware.

### 2. Universal Storage Router & Provider Capabilities (`file://` + `content://` SAF)
- **Status:** `IMPLEMENTED — PHYSICAL HARDWARE TEST PENDING`
- **Source Files:** `data/storage/OtgVolumeEngine.kt`, `data/storage/StorageProvider.kt`, `data/storage/StorageCapability.kt`, `data/storage/SafStorageEngine.kt`, `data/storage/LocalFileStorageEngine.kt`, `data/storage/UniversalStorageRouter.kt`, `data/storage/StorageProviderRegistry.kt`, `data/storage/TransferPreflightValidator.kt`, `data/storage/DeviceStorageDiscovery.kt`, `res/xml/file_paths.xml`, `AndroidManifest.xml`
- **Dependencies:** `androidx.documentfile:1.0.1`, `androidx.core:core-ktx` (`FileProvider`)
- **Android API & Storage Limitations:** Single-cursor `DocumentsContract.buildChildDocumentsUriUsingTree` optimization implemented for `listFiles()`, `calculateFolderSize()`, and `detectCapabilities()` with automatic `DocumentFile` fallback. Kernel mount-table (`/proc/self/mounts`) detection classifies OS-mounted filesystems (`FAT32`, `exFAT`, `NTFS`, `ext4`, `F2FS`) when SELinux permits read access and falls back cleanly without guessing on SAF URIs.
- **Test Results:** `TransferPreflightValidator` (exact FAT32 `4,294,967,295`-byte ceiling, multi-file folder aggregate safety, exFAT > 4 GB allowance, insufficient free space, read-only destination, `/proc/self/mounts` longest-prefix parser) verified in `Phase3UsbAndStorageTest` (5 tests passed).
- **Remaining Work:** Physical hardware verification on FAT32/exFAT/NTFS USB drives.

### 3. File Browser & Recursive Search (List/Grid, Sort, Filter, Multi-Select, Share, Favorites, Recent Locations, Read-Only Guards)
- **Status:** `IMPLEMENTED — PHYSICAL HARDWARE TEST PENDING`
- **Source Files:** `data/FileListSorter.kt`, `data/RecentLocationsTracker.kt`, `data/search/FileSearchEngine.kt`, `ui/browser/FileInspectorDialog.kt`, `ui/browser/BrowserSheets.kt`, `ui/utilities/Phase7UtilitySheets.kt`, `ui/components/FileBrowserListAndGrid.kt`, `ui/components/FileActionDialogs.kt`, `ui/FileManagerViewModel.kt`, `MainActivity.kt`
- **Dependencies:** Compose Foundation (`LazyColumn`, `LazyVerticalGrid`), `FileProvider`, DataStore Preferences
- **Android API & Storage Limitations:** Recursive search is bounded to depth 6 / 8,000 scanned entries / 400 results to preserve low-RAM responsiveness and is cancellable on `Dispatchers.IO`.
- **Test Results:** `FileListSorter`, `RecentLocationsTracker` (`Phase2BrowserAndSortTest`, 6 tests), and `FileSearchMatcher` (`Phase7UtilitiesAndSearchTest`) passed. Read-only capability guards enforced across UI & ViewModel.
- **Remaining Work:** Physical SAF deep-tree verification on real device.

### 4. USB OTG Hardware Detection, Classification & Recovery
- **Status:** `IMPLEMENTED — PHYSICAL HARDWARE TEST PENDING`
- **Source Files:** `data/usb/UsbMassStorageTransport.kt`, `data/usb/RawUsbHardwareInspector.kt`, `data/usb/RawBlockBridge.kt`, `res/xml/usb_device_filter.xml`, `ui/components/StorageDashboardHeader.kt`, `ui/FileManagerViewModel.kt`, `MainActivity.kt`
- **Dependencies:** Android SDK `UsbManager`, `UsbDevice`, `UsbInterface`, `UsbEndpoint`
- **Android API & Storage Limitations:** Classifies BOT, UAS, Card Readers, MTP, PTP, USB Hubs, HID, and CDC devices without misidentifying non-block devices as raw mass storage; uses `PendingIntent.FLAG_UPDATE_CURRENT` and surfaces actionable SAF/OTG disconnect & permission-revocation recovery banners with active-transfer cancellation.
- **Test Results:** `UsbDeviceClassifier` (BOT, UAS, Card Reader, MTP, PTP, Hub) verified in `Phase3UsbAndStorageTest`.
- **Remaining Work:** Physical USB OTG device matrix testing on real Android hardware.

### 5. User-Space NTFS / exFAT / ext4 Raw Block Mounting
- **Status:** `UNSUPPORTED UNDER CURRENT ARCHITECTURE`
- **Source Files:** `data/usb/RawBlockBridge.kt` (clean extension boundary only)
- **Dependencies:** None (prohibited NDK/C++/JNI native drivers `ntfs-3g`/`exfat-fuse` intentionally omitted)
- **Android API & Storage Limitations:** Zero-NDK/JNI/root architectural rule prohibits native block-level filesystem drivers. OS-mounted FAT32, exFAT, and NTFS drives remain accessible via Android kernel + SAF (`ExternalStorageProvider`).
- **Test Results:** N/A (capability explicitly marked unsupported in UI & code).
- **Remaining Work:** None under current pure-Kotlin architecture.

### 6. File Transfer Engine & Foreground Service (Queue, Ongoing Notification, Conflict Resolution, SHA-256 Verification, Recovery & History)
- **Status:** `IMPLEMENTED — PHYSICAL HARDWARE TEST PENDING`
- **Source Files:** `data/transfer/TransferEngine.kt`, `data/transfer/TransferForegroundService.kt`, `data/transfer/TransferQueue.kt`, `data/transfer/ConflictResolver.kt`, `data/transfer/TransferVerifier.kt`, `data/transfer/TransferRecovery.kt`, `ui/transfer/TransferQueueSheet.kt`, `ui/transfer/TransferConflictDialog.kt`, `data/AppPreferences.kt`, `ui/components/FileActionDialogs.kt`, `ui/FileManagerViewModel.kt`, `MainActivity.kt`
- **Dependencies:** Kotlin Coroutines (`Dispatchers.IO`), 64 KB buffered streams, `java.security.MessageDigest` (SHA-256), `ServiceCompat` (`FOREGROUND_SERVICE_TYPE_DATA_SYNC`), `NotificationCompat`, DataStore Preferences
- **Android API & Storage Limitations:** Runs a Play-policy-compliant `dataSync` foreground service (`TransferForegroundService`) during active transfers with throttled (~350 ms) progress notifications, Pause/Resume and Cancel notification actions, Android 15+ `onTimeout()` clean shutdown, and graceful fallback when Android 13+ `POST_NOTIFICATIONS` is declined or background FGS launch is restricted. Interrupted runs are persisted in transfer history without silent destructive retries.
- **Test Results:** `ConflictSession`, `ConflictNameGenerator`, `TransferVerifier`, `TransferQueueStateMachine`, `TransferRecoveryStore` (`Phase4TransferEngineTest`, 5 tests), and `TransferNotificationFormatter` (`Phase9QualityAndServiceTest`, 3 tests) passed.
- **Remaining Work:** Physical USB OTG multi-GB transfer, background notification controls, and mid-transfer unplug hardware verification.

### 7. True Dual-Pane File Manager, Directory Comparison & Sync
- **Status:** `IMPLEMENTED — PHYSICAL HARDWARE TEST PENDING`
- **Source Files:** `data/analysis/DirectoryComparator.kt`, `ui/dualpane/DualPaneModels.kt`, `ui/dualpane/DualPaneController.kt`, `ui/dualpane/DualPaneScreen.kt`, `ui/dualpane/DirectoryCompareSyncSheet.kt`, `ui/icons/CyberIcons.kt`, `ui/FileManagerViewModel.kt`, `MainActivity.kt`
- **Dependencies:** Compose adaptive layout (`BoxWithConstraints`), `TransferEngine`
- **Android API & Storage Limitations:** Directory comparison operates on the currently open Left and Right directories (single-level comparison with 2-second FAT32 timestamp tolerance); Two-Way Safe mode intentionally skips ambiguous same-timestamp size mismatches and never deletes.
- **Test Results:** `DirectoryComparator.compare()` and `DirectoryComparator.buildSyncPlan()` verified in `Phase5DualPaneSyncTest` (4 tests passed).
- **Remaining Work:** Physical tablet/foldable & USB OTG sync hardware verification.

### 8. Dedicated Archive Subsystem (ZIP/ZIP64, TAR, TAR.GZ, GZIP, Archive Browser, Magic-Byte Recognition & Security)
- **Status:** `IMPLEMENTED — PHYSICAL HARDWARE TEST PENDING`
- **Source Files:** `data/FileTypeClassifier.kt`, `data/archive/ArchiveFormat.kt`, `data/archive/ArchiveSecurity.kt`, `data/archive/ZipArchiveEngine.kt`, `data/archive/TarGzipArchiveEngine.kt`, `data/archive/ArchiveEngine.kt`, `ui/archive/ArchiveBrowserSheet.kt`, `ui/browser/FileInspectorDialog.kt`, `data/OtgFileModels.kt`, `ui/components/FileBrowserListAndGrid.kt`, `ui/FileManagerViewModel.kt`, `MainActivity.kt`
- **Dependencies:** Pure JDK `java.util.zip` (`ZipInputStream`, `ZipOutputStream`, `GZIPInputStream`, `GZIPOutputStream`), pure-Kotlin POSIX USTAR / GNU-LongName / PAX TAR parser & writer
- **Android API & Storage Limitations:** Full pure-Kotlin browse (without extracting), selective extraction, CRC-32/USTAR integrity testing, and creation for `ZIP`, `TAR.GZ`, and `TAR` (plus single-file `.gz` inspect/test/extract), with `ArchiveExtractionGuard` (Zip-Slip `..`, absolute paths, Windows drive prefixes, null bytes, symlinks/hardlinks, max depth, entry count, total byte limit, and compression-ratio bomb checks). `7Z`, `RAR/RAR5`, `BZIP2`, `XZ`, and `ZSTD` are explicitly marked as detection-only (`UNSUPPORTED UNDER CURRENT ARCHITECTURE` for browse/extract/create) in `ArchiveCapabilityRegistry` and in the Archive Browser capability UI. Password-encrypted ZIP decryption is unsupported without a third-party AES/ZipCrypto library.
- **Test Results:** `FileTypeClassifier`, `ArchiveCapabilityRegistry`, `ArchiveExtractionGuard`, `ZipArchiveEngine`, and `TarGzipArchiveEngine` verified in `Phase6ArchiveAndRecognitionTest` (5 tests passed).
- **Remaining Work:** Physical USB OTG & SAF large-archive verification on real Android hardware.

### 9. Built-in Viewers & Safe Atomic Text Editor
- **Status:** `IMPLEMENTED — PHYSICAL HARDWARE TEST PENDING`
- **Source Files:** `data/TextDocumentIO.kt`, `ui/components/BuiltInViewers.kt`, `ui/FileManagerViewModel.kt`, `MainActivity.kt`
- **Dependencies:** Android `BitmapFactory` (16 MB RGB_565 LRU cache), Compose `LazyColumn` line virtualization
- **Android API & Storage Limitations:** Image viewer supports pinch-to-zoom, pan, double-tap reset, 90° rotation, prev/next folder sibling navigation, decoded pixel dimensions, Share, and Open External. Text viewer/editor caps preview/edit at 2 MB to avoid OOM on low-RAM phones, uses `LazyColumn` line virtualization, supports in-file search with match jumping, `UTF-8`/`ISO-8859-1`/`UTF-16` charset reload, atomic save (`.otg_edit_tmp` rename on `file://`, `"wt"` stream on SAF), and unsaved-changes discard guard.
- **Test Results:** `TextSearchHelper` verified in `Phase7UtilitiesAndSearchTest`.
- **Remaining Work:** Physical SAF text save & large-image viewer test on real Android device.

### 10. Advanced File Utilities (MD5/SHA-1/SHA-256 + Hash Verifier, Duplicate Detector, Split/Join, Operation History)
- **Status:** `IMPLEMENTED — PHYSICAL HARDWARE TEST PENDING`
- **Source Files:** `data/OtgFileModels.kt`, `data/analysis/DuplicateDetector.kt`, `data/storage/FileSplitJoinEngine.kt`, `data/storage/SafStorageEngine.kt`, `data/storage/LocalFileStorageEngine.kt`, `ui/browser/FileInspectorDialog.kt`, `ui/utilities/Phase7UtilitySheets.kt`, `ui/home/HomeDashboardScreen.kt`, `ui/FileManagerViewModel.kt`, `MainActivity.kt`
- **Dependencies:** `java.security.MessageDigest` (MD5, SHA-1, SHA-256), 64 KB buffered streaming I/O, DataStore Preferences
- **Android API & Storage Limitations:** Duplicate detector uses two-pass size-bucket + SHA-256 verification bounded to depth 6 / 6,000 files and warns before deleting all copies in any group. File Split/Join streams `.part001` chunks (including 3.9 GB FAT32-safe preset) with partial-file cleanup on cancel/error.
- **Test Results:** `DuplicateDetectorCore`, `FileSplitJoinCore` round-trip, and `FileHashes.verifyExpectedHash` verified in `Phase7UtilitiesAndSearchTest` (5 tests passed).
- **Remaining Work:** Physical >4 GB FAT32 USB OTG split/join & duplicate-cleanup test on real Android hardware.

### 11. Design System, 3 Visual Themes, Light/Dark/System Modes, Adaptive NavigationRail & Simple/Advanced Mode
- **Status:** `IMPLEMENTED — PHYSICAL HARDWARE TEST PENDING`
- **Source Files:** `ui/theme/{Color.kt, Theme.kt, Type.kt}`, `ui/settings/AppearanceSettingsSheet.kt`, `data/AppPreferences.kt`, `ui/home/HomeDashboardScreen.kt`, `ui/components/FileBrowserListAndGrid.kt`, `ui/FileManagerViewModel.kt`, `MainActivity.kt`
- **Dependencies:** Compose Material 3 (`NavigationBar`, `NavigationRail`, `dynamicDarkColorScheme`/`dynamicLightColorScheme`), DataStore Preferences, local bundled `.ttf` fonts
- **Android API & Storage Limitations:** Supports explicit `System`, `Dark`, and `Light` appearance modes across all 3 palettes (`Matrix Cyber-Noir`, `BladeRunner 2049`, `Minimal Material You`, with Android 12+ dynamic color), adaptive `NavigationRail` on expanded widths (`>= 840.dp`), `AppModeCapabilities` workspace gating, and 48dp minimum interactive touch targets.
- **Test Results:** `ThemeAppearanceResolver`, `AppearanceMode`/`ThemeMode` key round-trips, and `AppModeCapabilities` verified in `Phase8DesignAndModeTest` (4 tests passed).
- **Remaining Work:** Physical tablet/foldable & TalkBack hardware verification.

### 12. Automated Tests, Static Lint & Release Packaging
- **Status:** `PARTIALLY IMPLEMENTED`
- **Source Files:** `app/src/test/java/com/example/{ExampleUnitTest, CoreFileFormattingTest, Phase2BrowserAndSortTest, Phase3UsbAndStorageTest, Phase4TransferEngineTest, Phase5DualPaneSyncTest, Phase6ArchiveAndRecognitionTest, Phase7UtilitiesAndSearchTest, Phase8DesignAndModeTest, Phase9QualityAndServiceTest}.kt`, `app/build.gradle.kts`, `app/proguard-rules.pro`
- **Dependencies:** JUnit 4
- **Android API & Storage Limitations:** `ExampleRobolectricTest` cannot execute in this offline container (attempts HTTP Maven download of Robolectric Android SDK 36 jar). No Android instrumentation/emulator available in cloud environment. `:app:packageRelease` requires the user's private upload keystore (`my-upload-key.jks` or `KEYSTORE_PATH` / `STORE_PASSWORD` / `KEY_PASSWORD` env vars).
- **Test Results:** All **51 / 51** pure-JVM unit tests PASSED; `compile_applet` (Debug APK) PASSED; `lint_applet` (`:app:lintDebug`) PASSED with **0 errors and 0 source/resource/manifest warnings**; `:app:compileReleaseKotlin` (0 warnings), `:app:minifyReleaseWithR8`, `:app:optimizeReleaseResources`, and `:app:lintVitalRelease` PASSED.
- **Remaining Work:** Supply production upload keystore to sign final release APK/AAB; execute physical Android & USB OTG test matrix.

---

## Section 22 / 24 Final Release-Readiness Report

### 1. Summary by Feature Status
- **`IMPLEMENTED AND TESTED` (Pure-JVM Verified Core Modules):** `FileFormatting`, `FileListSorter`, `RecentLocationsTracker`, `UsbDeviceClassifier`, `TransferPreflightValidator` + `/proc/self/mounts` parser, `StorageAccessTierResolver`, `ConflictSession`, `ConflictNameGenerator`, `TransferVerifier`, `TransferQueueStateMachine`, `TransferRecoveryStore`, `TransferNotificationFormatter`, `DirectoryComparator`, `FileTypeClassifier`, `ArchiveCapabilityRegistry`, `ArchiveExtractionGuard`, `ZipArchiveEngine`, `TarGzipArchiveEngine`, `FileSearchMatcher`, `DuplicateDetectorCore`, `FileSplitJoinCore`, `TextSearchHelper`, `FileHashes.verifyExpectedHash`, `ThemeAppearanceResolver`, `AppModeCapabilities`.
- **`IMPLEMENTED — PHYSICAL HARDWARE TEST PENDING` (End-to-End Android UI / SAF / USB / Foreground Service Integration):** Features 1, 2, 3, 4, 6, 7, 8, 9, 10, and 11 above (10 major user-facing feature groups — fully implemented, compiled with 0 warnings, 0 Android Lint errors, R8-minified, and covered by 51 JVM logic tests, awaiting physical Android device & USB OTG verification).
- **`PARTIALLY IMPLEMENTED`:** Feature 12 (Automated Tests & Release Packaging — 51 pure-JVM tests, `lintDebug`, R8, and `lintVitalRelease` verified; Robolectric offline jar download, Android instrumentation tests, and signed upload-keystore packaging require local/CI environment).
- **`UNSUPPORTED UNDER CURRENT ARCHITECTURE`:**
  - User-space NTFS / exFAT / ext4 raw block-device mounting (no NDK/C++/JNI/root drivers).
  - Browsing, extracting, or creating `7Z`, `RAR`/`RAR5`, `BZIP2`, `XZ`, and `ZSTD` archives (magic-byte detection & clear capability disclosure only).
  - Decrypting password-protected / AES-encrypted ZIP archives.

### 2. Test Coverage
- **Pure-JVM Unit Tests Executed:** **51 / 51 PASSED** (0 failures, 0 errors, 0 skipped):
  - `ExampleUnitTest`: 1
  - `CoreFileFormattingTest`: 6
  - `Phase2BrowserAndSortTest`: 6
  - `Phase3UsbAndStorageTest`: 5
  - `Phase4TransferEngineTest`: 5
  - `Phase5DualPaneSyncTest`: 4
  - `Phase6ArchiveAndRecognitionTest`: 5
  - `Phase7UtilitiesAndSearchTest`: 5
  - `Phase8DesignAndModeTest`: 4
  - `Phase9QualityAndServiceTest`: 10
- **Robolectric / Instrumented Tests:** Not executed in this container (`ExampleRobolectricTest` requires network download of Robolectric Android SDK 36; container has no Android Emulator or ADB).

### 3. Device Testing Performed
- **None in cloud environment** (no emulator, ADB, or physical Android/USB OTG hardware exists in this build container).
- **Mandatory Pre-Release Physical Hardware Checklist:**
  1. Android 7–10 (legacy permissions) & Android 11–16 (SAF + optional `MANAGE_EXTERNAL_STORAGE`) internal storage browsing, create/rename/delete, and `FileProvider` Share/Open With.
  2. USB OTG hot-plug attach/detach with FAT32, exFAT, and NTFS flash drives & SD card readers (verify FAT32 4 GB preflight guard and mid-transfer disconnect recovery).
  3. Long-running background copy/move with `TransferForegroundService` (`dataSync` ongoing notification, Pause/Resume/Cancel actions, Android 13+ notification prompt opt-in/opt-out).
  4. Large archive create/browse/selective extract/integrity test (`ZIP`, `TAR.GZ`, `TAR`) on SAF and local storage.
  5. Tablet / foldable width `>= 840.dp` `NavigationRail` + Dual-Pane side-by-side layout and TalkBack accessibility pass.

### 4. Known Limitations
- `/Android/data` and `/Android/obb` remain inaccessible to non-system apps on Android 13+ due to platform Scoped Storage enforcement.
- Filesystem identification on SAF-only trees where `/proc/self/mounts` is SELinux-restricted cannot be guaranteed by Android APIs and is reported honestly as `"OS-Mounted (SAF / Kernel)"`.
- Built-in text viewer/editor caps files at 2 MB to protect low-RAM devices.
- Recursive search (depth 6 / 8,000 entries / 400 results) and duplicate/storage scans (depth 6 / 6,000 files) are intentionally bounded to prevent UI/OOM stalls.

### 5. Dependency & Licensing Report (Active Runtime Dependencies Only)
All unused template libraries (Firebase, Room, Retrofit, OkHttp, Moshi, Coil, CameraX, Play Services Location, Accompanist, Navigation Compose, `material-icons-extended`) remain commented out in `app/build.gradle.kts`.
- `androidx.compose:compose-bom:2024.09.00` (`ui`, `ui-graphics`, `ui-tooling-preview`, `material3`, `material-icons-core`) — **Apache-2.0**
- `androidx.activity:activity-compose:1.10.1` — **Apache-2.0**
- `androidx.core:core-ktx:1.18.0` — **Apache-2.0**
- `androidx.datastore:datastore-preferences:1.1.7` — **Apache-2.0**
- `androidx.documentfile:documentfile:1.0.1` — **Apache-2.0**
- `androidx.lifecycle:{runtime-ktx, runtime-compose, viewmodel-compose}:2.8.7` — **Apache-2.0**
- `org.jetbrains.kotlinx:kotlinx-coroutines-{core, android}:1.10.2` — **Apache-2.0**
- **Test-Only:** `junit:4.13.2` (**EPL-1.0**), `kotlinx-coroutines-test:1.10.2`, `androidx.test.*`, `robolectric:4.16.1` (**MIT**).
- **Native Libraries Note:** Zero app-authored NDK/C/C++/JNI libraries. Standard Jetpack dependencies transitively include two small AndroidX utility libraries (`libandroidx.graphics.path.so`, `libdatastore_shared_counter.so`).

### 6. Build & Artifact Results
- **Debug Build (`compile_applet`):** **PASSED** -> `app/build/outputs/apk/debug/app-debug.apk`
- **Full Android Lint (`lint_applet` / `:app:lintDebug`):** **PASSED** — **0 errors**, **0 source/resource/manifest warnings** (only pinned offline Gradle version notices & pre-API-26 fallback icon notices remain).
- **Release Compilation (`:app:compileReleaseKotlin`):** **PASSED** (0 errors, 0 warnings)
- **Release R8 Minification & Resource Shrinking (`:app:minifyReleaseWithR8`, `:app:optimizeReleaseResources`):** **PASSED** — compiles into a single minified `classes.dex` and shrunk resource package.
- **Release Lint (`:app:lintVitalRelease`):** **PASSED** (0 fatal issues)
- **Release APK Signing (`:app:packageRelease`):** **BLOCKED ON MISSING UPLOAD KEYSTORE ONLY** — `app/build.gradle.kts` references `KEYSTORE_PATH` / `my-upload-key.jks` (not present in container and intentionally not modified). Supplying the upload keystore signs and emits the final release APK/AAB directly.

### 7. Security & Privacy Audit
- **Network / Telemetry:** Zero `INTERNET` permission, zero `ACCESS_NETWORK_STATE`, zero HTTP/socket calls, zero ads, zero analytics, zero crash-reporting SDKs.
- **Data Exposure & Backup:** `android:allowBackup="false"`; `FileProvider` is strictly `android:exported="false"` with `android:grantUriPermissions="true"` scoped via `res/xml/file_paths.xml`; `TransferForegroundService` is `android:exported="false"` with `android:foregroundServiceType="dataSync"`.
- **Permissions Minimization & Play Policy:** `android.hardware.usb.host` declared `required="false"`; legacy `READ/WRITE_EXTERNAL_STORAGE` strictly capped to `maxSdkVersion="29"`; `MANAGE_EXTERNAL_STORAGE` is optional for full file-manager capability with zero-permission SAF (`OpenDocumentTree`) as the primary fallback; `POST_NOTIFICATIONS` is requested gracefully on Android 13+ when a transfer begins; app title `"BladeRunner OTG"` is 15 characters (<= 30), clean, and free of buzzwords/emojis; zero Dynamic Code Loading or root `su` execution.
- **Archive & Transfer Security:** `ArchiveExtractionGuard` blocks Zip-Slip (`..`), absolute paths, Windows drive prefixes, null bytes, symlink/hardlink entries, excessive depth/entry counts, and compression-ratio bombs. Optional SHA-256 verification checks copied/moved payloads and cleans up partial destination files on error or USB disconnect without silently retrying destructive operations.
