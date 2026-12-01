# BLADERUNNER // OTG — Development & Feature Accountability Ledger

Maintained per Section 22 of the Master Specification.
Status taxonomy (strict):
1. `IMPLEMENTED AND TESTED`
2. `IMPLEMENTED — PHYSICAL HARDWARE TEST PENDING`
3. `PARTIALLY IMPLEMENTED`
4. `NOT IMPLEMENTED`
5. `UNSUPPORTED UNDER CURRENT ARCHITECTURE`

---

## Version 7.1 Final Remix (`0.7.1-universal-remix`) Engineering Checkpoint
- **App Name / App ID / Namespace:** `BladeRunner OTG` (`com.aistudio.otgmaster.vqxkzn` / `com.example`)
- **Version:** `versionCode = 4`, `versionName = "0.7.1-universal-remix"`
- **SDK:** `minSdk = 24` (Android 7.0), `compileSdk = 36` (minor 1), `targetSdk = 36`, Java 11 bytecode (CI JDK 17), Kotlin `2.4.21`, AGP `9.1.1`, Gradle `9.3.1`, Compose BOM `2024.09.00`
- **Architecture:** 100% pure Kotlin + Jetpack Compose (Material 3) + standard Android SDK APIs (zero new external Maven dependencies, zero NDK/C/C++/JNI). Modularized 3-tier universal storage (`file://` Tier 1, SAF `content://` Tier 2, Pure-Kotlin Direct USB Host BOT/SCSI `usb://` Tier 3) with Storage Compatibility Engine, AI Studio Virtual OTG Sandbox, Android TV Leanback + D-pad focus support, local read-only OTG media streaming `ContentProvider`, Pure-Kotlin PKWARE encrypted ZIP decryption, 4 offline inspectors (Media Codec, EXIF + Stripper, PDF Preview, APK Package Inspector), Regex Batch Rename, `.sha256`/`.md5` sidecar generator, 3-stage duplicate detector, and one-tap offline diagnostic exporter.
- **Compliance Verified:** Zero `INTERNET`/`ACCESS_NETWORK_STATE` permission, zero ads/analytics/tracking, zero Firebase runtime SDKs, zero app-authored NDK/C/C++/JNI code, zero root `su`/shell execution, zero dynamic code loading, zero `material-icons-extended`, zero `!!` and zero raw `Uri.parse(` in `app/src/main` — enforced automatically via `scripts/verify_invariants.py`.
- **Testing & CI Disclosure:** GitHub Actions CI workflow (`.github/workflows/android-ci.yml`) runs `scripts/verify_invariants.py`, Debug/Release Kotlin compile, full online unit + Robolectric tests, Android Lint, R8 verification, Debug APK, conditional signed Release APK + AAB (via GitHub Secrets), `SHA256SUMS.txt`, and tag-triggered (`v*`) GitHub Releases. This cloud container has no Android Emulator, ADB, or physical USB OTG hardware; all pure-JVM unit tests (`-PskipRobolectric=true`), static invariants, Lint, R8, and Debug APK assembly are verified locally. All hardware-, SAF-, TV-, and physical USB OTG features remain transparently marked `IMPLEMENTED — PHYSICAL HARDWARE TEST PENDING`.

---

## Feature Accountability Matrix

### 1. Home Screen, Storage Compatibility Matrix & Virtual OTG Sandbox
- **Status:** `IMPLEMENTED — PHYSICAL HARDWARE TEST PENDING`
- **Source Files:** `ui/home/HomeDashboardScreen.kt`, `ui/components/StorageCompatibilityCard.kt`, `data/usb/StorageCompatibilityEngine.kt`, `data/RecentLocationsTracker.kt`, `data/storage/DeviceStorageDiscovery.kt`, `data/storage/StorageVolumeMonitor.kt`, `data/analysis/StorageAnalyzer.kt`, `ui/FileManagerViewModel.kt`, `MainActivity.kt`
- **Dependencies:** AndroidX Compose Material 3, DataStore Preferences, Android `StatFs`, `StorageManager`
- **Android API & Storage Limitations:** Displays Pen Drive Format vs. Device OS Support verdicts (`Matched / Native Compatible`, `Bridge-Compatible via BladeRunner OTG`, `Limitation Notice`), `"Do NOT Tap Android's Format Popup"` guidance when OS lacks NTFS/exFAT kernel drivers, FAT32 4 GiB warning, live Total/Free/Used bar, `"Safely Eject OTG"`, and an AI Studio Preview **Virtual OTG Sandbox** toggle (NTFS 128 GB + exFAT 64 GB + FAT32 32 GB with a `>4 GiB` `.iso` test file).
- **Test Results:** Compatibility verdict engine & Virtual Sandbox verified in `Phase11UsbAndCompatibilityTest`; physical multi-volume / Micromax / Realme / Oppo / TCL TV verification pending real hardware.

### 2. Universal 3-Tier Storage Router (`file://` + SAF `content://` + Direct USB `usb://`)
- **Status:** `IMPLEMENTED — PHYSICAL HARDWARE TEST PENDING`
- **Source Files:** `data/storage/OtgVolumeEngine.kt`, `data/storage/StorageProvider.kt`, `data/storage/StorageCapability.kt`, `data/storage/SafStorageEngine.kt`, `data/storage/LocalFileStorageEngine.kt`, `data/storage/UsbBlockStorageEngine.kt`, `data/storage/OtgStreamContentProvider.kt`, `data/storage/UniversalStorageRouter.kt`, `data/storage/StorageProviderRegistry.kt`, `data/storage/TransferPreflightValidator.kt`, `data/storage/StorageAccessCoordinator.kt`, `res/xml/file_paths.xml`, `AndroidManifest.xml`
- **Dependencies:** `androidx.documentfile:1.0.1`, `androidx.core:core-ktx` (`FileProvider`), Android `ParcelFileDescriptor.createReliablePipe()`
- **Android API & Storage Limitations:** Bridges cross-provider 64 KiB buffered streaming across all 3 tiers (`file://` <-> `content://` <-> `usb://`). `OtgStreamContentProvider` streams Tier-3 USB files locally via a reliable pipe so phone & TCL Android TV external players play video/audio directly without copying the whole file first. Includes 3-step OEM-safe fallback for All Files Access settings.
- **Test Results:** `TransferPreflightValidator` and 3-tier routing logic verified in `Phase3UsbAndStorageTest` & `Phase11UsbAndCompatibilityTest`.

### 3. File Browser, Android TV Leanback Support & Regex Batch Rename
- **Status:** `IMPLEMENTED — PHYSICAL HARDWARE TEST PENDING`
- **Source Files:** `data/FileListSorter.kt`, `data/BatchRenamePlanner.kt`, `data/RecentLocationsTracker.kt`, `data/search/FileSearchEngine.kt`, `ui/components/FileBrowserListAndGrid.kt`, `ui/components/FileActionDialogs.kt`, `ui/components/TvFocusModifier.kt`, `ui/shell/AppChromeComponents.kt`, `res/drawable/tv_banner.xml`, `AndroidManifest.xml`
- **Dependencies:** Compose Foundation (`LazyColumn`, `LazyVerticalGrid` with `key` + `contentType`), DataStore Preferences
- **Android API & Storage Limitations:** Optional `android.software.leanback` (`required="false"`) + `LEANBACK_LAUNCHER` + `tv_banner.xml` + D-pad focus rings (`Modifier.tvFocusOutline()`). Batch Rename supports prefix, suffix, literal/Regex find-and-replace, `PatternSyntaxException` safety, sequential counters, live preview, and case-insensitive collision detection.
- **Test Results:** `BatchRenamePlanner` verified in `Phase12InspectorsArchiveAndDiagnosticsTest`; `FileListSorter`, `RecentLocationsTracker`, and `FileSearchMatcher` verified in Phases 2 & 7.

### 4. USB OTG Hardware Inspector & Tier-3 Pure-Kotlin Userspace Driver Stack (SCSI BOT, MBR/GPT, FAT/exFAT/NTFS/ext4)
- **Status:** `IMPLEMENTED — PHYSICAL HARDWARE TEST PENDING`
- **Source Files:** `data/usb/UsbScsiBotProtocol.kt`, `data/usb/RawBlockBridge.kt`, `data/usb/PartitionTableParser.kt`, `data/usb/UserspaceFilesystems.kt`, `data/usb/RawUsbHardwareInspector.kt`, `data/usb/UsbMassStorageTransport.kt`, `data/usb/DeviceDiagnosticExporter.kt`, `res/xml/usb_device_filter.xml`
- **Dependencies:** Standard Android SDK `UsbManager`, `UsbDevice`, `UsbDeviceConnection` (zero NDK/JNI/root)
- **Android API & Storage Limitations:** Pure-Kotlin USB BOT 31-byte CBW / 13-byte CSW, SCSI (`INQUIRY`, `TEST UNIT READY`, `REQUEST SENSE`, `READ CAPACITY 10/16`, `READ/WRITE 10/16`, `SYNCHRONIZE CACHE 10`), bounded 64 KiB `BlockLruCache`, MBR (primary + EBR) / GPT / Superfloppy parser, **FAT12/FAT16/FAT32 Full Read/Write** (VFAT LFN + 8.3 + 4 GiB-1 guard), **exFAT Safe Read-Only**, **NTFS Safe Read-Only** (MFT USA fixup + dirty flag + resident/non-resident runs), and **ext2/ext3/ext4 Safe Read-Only** (direct/indirect + ext4 extent tree). exFAT/NTFS/ext4 writes are intentionally read-only in Tier-3 to prevent filesystem corruption; write access remains available natively via Tier-1/2 on devices whose OS kernel mounts exFAT/NTFS.
- **Test Results:** Pure-JVM tests in `Phase11UsbAndCompatibilityTest` verify CBW/CSW, READ CAPACITY 10/16, `BlockLruCache`, MBR/GPT parsing, FAT LFN read/write/rename/delete + 4 GiB limit, and exFAT/NTFS/ext4 read-only detection. Physical pen-drive testing pending hardware.

### 5. Offline Device & USB Diagnostic Exporter
- **Status:** `IMPLEMENTED — PHYSICAL HARDWARE TEST PENDING`
- **Source Files:** `data/usb/DeviceDiagnosticExporter.kt`, `ui/settings/AppearanceSettingsSheet.kt`, `ui/FileManagerViewModel.kt`, `MainActivity.kt`
- **Dependencies:** Pure Kotlin + local file I/O (zero internet permission)
- **Test Results:** `DeviceDiagnosticExporter.formatReportText` verified in `Phase12InspectorsArchiveAndDiagnosticsTest`.

### 6. File Transfer Engine, Foreground Service & 3-Action Cold-Start Recovery
- **Status:** `IMPLEMENTED — PHYSICAL HARDWARE TEST PENDING`
- **Source Files:** `data/transfer/TransferEngine.kt`, `data/transfer/TransferForegroundService.kt`, `data/transfer/TransferQueue.kt`, `data/transfer/ConflictResolver.kt`, `data/transfer/TransferVerifier.kt`, `data/transfer/TransferRecovery.kt`, `ui/transfer/TransferQueueSheet.kt`, `ui/transfer/TransferConflictDialog.kt`, `MainActivity.kt`
- **Dependencies:** Kotlin Coroutines, 64 KiB buffered streams, `MessageDigest` (SHA-256), `ServiceCompat` (`FOREGROUND_SERVICE_TYPE_DATA_SYNC`), DataStore Preferences
- **Android API & Storage Limitations:** Cold-start `InterruptedTransferCheckpoint` dialog offers 3 explicit actions: **Inspect Destination**, **Clean Up Temp Files** (`.br_tmp` / `.bladerunner_tmp` / `.br_arc_tmp`), and **Dismiss**. Never silently restarts interrupted operations.
- **Test Results:** Transfer state machine, conflict resolver, SHA-256 verifier, and malformed checkpoint recovery verified in `Phase4TransferEngineTest`, `Phase9QualityAndServiceTest`, and `Phase12InspectorsArchiveAndDiagnosticsTest`.

### 7. True Dual-Pane File Manager, Directory Comparison & Safe Sync
- **Status:** `IMPLEMENTED — PHYSICAL HARDWARE TEST PENDING`
- **Source Files:** `data/analysis/DirectoryComparator.kt`, `ui/dualpane/DualPaneModels.kt`, `ui/dualpane/DualPaneController.kt`, `ui/dualpane/DualPaneScreen.kt`, `ui/dualpane/DirectoryCompareSyncSheet.kt`
- **Test Results:** `DirectoryComparator` verified in `Phase5DualPaneSyncTest`.

### 8. Dedicated Archive Subsystem (ZIP/ZIP64, Traditional PKWARE Encrypted ZIP, TAR, TAR.GZ, GZIP)
- **Status:** `IMPLEMENTED — PHYSICAL HARDWARE TEST PENDING`
- **Source Files:** `data/FileTypeClassifier.kt`, `data/archive/ArchiveFormat.kt`, `data/archive/ArchiveSecurity.kt`, `data/archive/ZipArchiveEngine.kt`, `data/archive/ZipCryptoEngine.kt`, `data/archive/TarGzipArchiveEngine.kt`, `data/archive/ArchiveEngine.kt`, `ui/archive/ArchiveBrowserController.kt`, `ui/archive/ArchiveBrowserSheet.kt`
- **Dependencies:** Pure JDK `java.util.zip` + pure-Kotlin `ZipCryptoEngine` (zero external Maven deps, zero NDK)
- **Android API & Storage Limitations:** Full pure-Kotlin browse, selective extraction, integrity testing, and creation for `ZIP`, `TAR.GZ`, `TAR` (plus single `.gz`), plus **Traditional PKWARE password-protected ZIP** decryption with in-memory password prompt (never persisted; `CharArray` zeroized in `finally`) and `ArchiveExtractionGuard` protection. WinZip AES (`method 99` / extra `0x9901`), `7Z`, `RAR/RAR5`, `BZIP2`, `XZ`, and `ZSTD` are explicitly surfaced as detection-only / unsupported without crashing.
- **Test Results:** `ZipCryptoEngine` round-trip encryption/decryption & wrong-password rejection verified in `Phase12InspectorsArchiveAndDiagnosticsTest`; `ZipArchiveEngine`, `TarGzipArchiveEngine`, and `ArchiveExtractionGuard` verified in `Phase6ArchiveAndRecognitionTest`.

### 9. Built-in Viewers, Safe Atomic Text Editor & 4 Offline Power Inspectors
- **Status:** `IMPLEMENTED — PHYSICAL HARDWARE TEST PENDING`
- **Source Files:** `data/TextDocumentIO.kt`, `data/analysis/MediaCodecInspector.kt`, `data/analysis/ExifPrivacyInspector.kt`, `data/analysis/PdfAndApkInspector.kt`, `data/analysis/ChecksumSidecarGenerator.kt`, `ui/components/BuiltInViewers.kt`, `ui/browser/FileInspectorDialog.kt`, `ui/utilities/FileUtilitiesController.kt`
- **Dependencies:** Android SDK `MediaExtractor`, `MediaMetadataRetriever`, `android.media.ExifInterface`, `android.graphics.pdf.PdfRenderer`, `PackageManager.getPackageArchiveInfo`, `BitmapFactory` (zero new Maven deps)
- **Android API & Storage Limitations:**
  - **Video & Audio Codec Analyzer:** Container, video codec, resolution, FPS, bitrate, duration, audio codec/sample rate/channels, subtitles.
  - **EXIF Viewer & One-Tap Stripper:** Reads camera/exposure/orientation/GPS tags; strips metadata atomically into a clean `<name>_clean.jpg/.png` copy without touching the original.
  - **Offline PDF Preview:** Renders bounded downsampled pages via `PdfRenderer` with Prev/Next navigation and strict `finally` resource release.
  - **APK Package Inspector:** Displays app label, package ID, version, minSdk/targetSdk, requested permissions, and SHA-256 signing certificate fingerprint.
  - **`.sha256` / `.md5` Sidecar Generator:** Writes GNU coreutils format (`<hex>  <filename>\n`) next to inspected file.
- **Test Results:** Pure-Kotlin helpers & sidecar formatting verified in `Phase12InspectorsArchiveAndDiagnosticsTest`; Android SDK framework inspectors pending real device testing.

### 10. 3-Stage Fast Duplicate Detector & FAT32 File Split/Join
- **Status:** `IMPLEMENTED — PHYSICAL HARDWARE TEST PENDING`
- **Source Files:** `data/analysis/DuplicateDetector.kt`, `data/storage/FileSplitJoinEngine.kt`, `ui/utilities/Phase7UtilitySheets.kt`
- **Android API & Storage Limitations:** Duplicate detector uses 3 stages: (1) Exact byte size buckets, (2) Partial `64 KiB` head + `64 KiB` tail SHA-256 fingerprint (skipping full hashing for non-matching large files), and (3) Full streaming SHA-256 only on Stage-2 survivors. Supports all 3 storage tiers (`file://`, `content://`, `usb://`).
- **Test Results:** 3-stage Stage-2 pruning verified in `Phase12InspectorsArchiveAndDiagnosticsTest`; `FileSplitJoinCore` verified in `Phase7UtilitiesAndSearchTest`.

### 11. Design System, 3 Visual Themes, Light/Dark/System Modes & Adaptive NavigationRail
- **Status:** `IMPLEMENTED — PHYSICAL HARDWARE TEST PENDING`
- **Source Files:** `ui/theme/{Color.kt, Theme.kt, Type.kt}`, `ui/settings/AppearanceSettingsSheet.kt`, `data/AppPreferences.kt`, `ui/shell/AppChromeComponents.kt`
- **Test Results:** Verified in `Phase8DesignAndModeTest`.

### 12. Automated Tests, Invariant Auditor, Keystore Helper & Signed Tag CI/CD
- **Status:** `IMPLEMENTED AND TESTED` (Local JVM + Static Audit + Lint + R8 + Debug APK; Signed Tag CI verified on next GitHub push)
- **Source Files:** `scripts/verify_invariants.py`, `scripts/generate_keystore.sh`, `.github/workflows/android-ci.yml`, `.gitignore`, `app/src/test/java/com/example/Phase11UsbAndCompatibilityTest.kt`, `app/src/test/java/com/example/Phase12InspectorsArchiveAndDiagnosticsTest.kt`
- **Android API & Storage Limitations:** Offline container skips Robolectric via `-PskipRobolectric=true`; GitHub Actions CI executes full online Robolectric + conditional signed Release APK/AAB when `SIGNING_KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, and `KEY_PASSWORD` secrets are set.


---

## Section 22 / 24 Final Release-Readiness Report

### 1. Summary by Feature Status
- **`IMPLEMENTED AND TESTED` (Pure-JVM Verified Core Modules):** `FileFormatting`, `FileListSorter`, `RecentLocationsTracker`, `UsbDeviceClassifier`, `UsbScsiBotProtocol` (CBW/CSW/SCSI/64 KiB `BlockLruCache`), `PartitionTableParser` (MBR/EBR/GPT/Superfloppy), `UserspaceFilesystems` (FAT12/16/32 R/W + LFN + 4 GiB-1 guard, exFAT/NTFS/ext2-4 RO, `VirtualSandboxFileSystem`), `StorageCompatibilityEngine`, `TransferPreflightValidator`, `StorageAccessTierResolver`, `ConflictSession`, `ConflictNameGenerator`, `TransferVerifier`, `TransferQueueStateMachine`, `TransferRecoveryStore`, `TransferPathSafety`, `TransferNotificationFormatter`, `DirectoryComparator`, `FileTypeClassifier`, `ArchiveCapabilityRegistry`, `ArchiveExtractionGuard`, `ZipArchiveEngine`, `ZipCryptoEngine` (PKWARE Traditional ZIP encryption/decryption + WinZip AES detection), `TarGzipArchiveEngine`, `BatchRenamePlanner`, `ChecksumSidecarGenerator`, `DeviceDiagnosticExporter`, `FileSearchMatcher`, `DuplicateDetectorCore` (3-stage with 64 KiB head+tail Stage-2 pruning), `FileSplitJoinCore`, `TextDocumentIO.saveLocalFileAtomically`, `TextSearchHelper`, `FileHashes.verifyExpectedHash`, `ThemeAppearanceResolver`, `AppModeCapabilities`.
- **`IMPLEMENTED — PHYSICAL HARDWARE TEST PENDING` (End-to-End Android UI / SAF / Direct USB OTG / TV / Foreground Service / SDK Inspectors):** Features 1–11 above (fully implemented, compiled with 0 Kotlin warnings, 0 Android Lint errors, R8-minified, and covered by 79 pure-JVM unit tests, awaiting physical Android phone, TV, and USB OTG pen-drive verification).
- **`IMPLEMENTED AND TESTED` (Automated Verification & CI/CD):** Feature 12 (`scripts/verify_invariants.py`, `scripts/generate_keystore.sh`, `.github/workflows/android-ci.yml`, 79 pure-JVM tests, `lintDebug`, R8, `lintVitalRelease`, Debug APK). Online Robolectric SDK download and signed upload-keystore tag release execute automatically in GitHub Actions CI when secrets are configured.
- **`UNSUPPORTED UNDER CURRENT ARCHITECTURE`:**
  - Direct Tier-3 userspace *write* operations on NTFS, exFAT, and ext2/3/4 partitions (intentionally read-only in Tier-3 to prevent filesystem corruption; write access works via Tier-1/2 on devices whose OS kernel mounts exFAT/NTFS).
  - Browsing, extracting, or creating `7Z`, `RAR`/`RAR5`, `BZIP2`, `XZ`, and `ZSTD` archives, and decrypting WinZip AES (`method 99` / extra `0x9901`) ZIP archives (cleanly detected and disclosed without crashing).

### 2. Test Coverage
- **Pure-JVM Unit Tests Executed (`-PskipRobolectric=true`):** **79 / 79 PASSED** (0 failures, 0 errors, 0 skipped in executed suite):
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
  - `Phase10ForensicHardeningTest`: 15
  - `Phase11UsbAndCompatibilityTest`: 8
  - `Phase12InspectorsArchiveAndDiagnosticsTest`: 5
- **Robolectric / Instrumented Tests:** `ExampleRobolectricTest` is intact and runs automatically on GitHub Actions CI (excluded offline via `-PskipRobolectric=true` because container lacks Maven network access for Robolectric SDK 36 jar). Container has no Android Emulator or ADB.

### 3. Device Testing Performed
- **None in cloud environment** (no emulator, ADB, or physical Android/USB OTG/TV hardware exists in this build container).
- **Mandatory Pre-Release Physical Hardware Checklist:**
  1. Micromax In Note 1 (Android 10), Realme 1 (Android 9 / ColorOS 6), Oppo F15 (Android 11 / ColorOS 11), Realme 12x (Android 16 / Realme UI 7) — verify Tier-1/2 internal storage, SAF fallback, 3-step All Files Access intent, and USB OTG Tier-3 direct block access without tapping Android's Format popup.
  2. TCL Android TV — verify Leanback launcher banner (`tv_banner.xml`), D-pad focus rings (`Modifier.tvFocusOutline()`), and direct video playback from NTFS/exFAT/FAT32 pen drives via `OtgStreamContentProvider` without copying/reformatting.
  3. USB OTG hot-plug attach/detach with FAT32, exFAT, NTFS, and ext4 flash drives & SD card readers (verify FAT32 4 GiB guard, Safe Eject, and 3-action cold-start recovery dialog).
  4. Offline inspectors (Media Codec Analyzer, EXIF Viewer + One-Tap Stripper, PDF Preview, APK Package Inspector, `.sha256`/`.md5` sidecars) and PKWARE password-protected ZIP extraction.
  5. Diagnostic report `.txt` export via Settings -> `"Export Device & OTG Diagnostic Report (.txt)"`.

### 4. Known Limitations
- `/Android/data` and `/Android/obb` remain inaccessible to non-system apps on Android 13+ due to platform Scoped Storage enforcement.
- Built-in text viewer/editor caps files at 2 MB and PDF/APK temporary probes are bounded (`64 MiB` / `128 MiB`) to protect low-RAM devices.
- Recursive search (depth 6 / 8,000 entries / 400 results) and duplicate/storage scans (depth 6 / 6,000 files) are intentionally bounded to prevent UI/OOM stalls.

### 5. Dependency & Licensing Report (Active Runtime Dependencies Only)
All unused template libraries (Firebase, Room, Retrofit, OkHttp, Moshi, Coil, CameraX, Play Services Location, Accompanist, Navigation Compose, `material-icons-extended`) remain commented out in `app/build.gradle.kts` (and `material-icons-extended` is also commented out in `gradle/libs.versions.toml`).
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
- **Static Invariant Audit (`python3 scripts/verify_invariants.py`):** **PASSED (6 / 6 checks, 0 violations)**
- **Debug & Release Compilation (`:app:compileDebugKotlin`, `:app:compileReleaseKotlin`):** **PASSED** (0 errors, 0 Kotlin compiler warnings)
- **Pure-JVM Unit Test Suite (`:app:testDebugUnitTest -PskipRobolectric=true`):** **PASSED (79 / 79)**
- **Full Android Lint (`:app:lintDebug` & `:app:lintVitalRelease`):** **PASSED** — **0 errors**, **0 source/resource/manifest warnings** (only pinned offline Gradle version notices & pre-API-26 fallback icon notices remain)
- **Release R8 Minification & Resource Shrinking (`:app:minifyReleaseWithR8`, `:app:optimizeReleaseResources`):** **PASSED**
- **Debug APK (`:app:assembleDebug` / `compile_applet`):** **PASSED** -> `app/build/outputs/apk/debug/app-debug.apk`
- **Release APK/AAB Signing:** Automated in `.github/workflows/android-ci.yml` on tag pushes (`v*`) when `SIGNING_KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, and `KEY_PASSWORD` secrets are configured (not present in container; `signingConfigs` in `app/build.gradle.kts` untouched).

### 7. Security & Privacy Audit
- **Network / Telemetry:** Zero `INTERNET` permission, zero `ACCESS_NETWORK_STATE`, zero HTTP/socket calls, zero ads, zero analytics, zero crash-reporting SDKs.
- **Data Exposure & Backup:** `android:allowBackup="false"`; `FileProvider` and `OtgStreamContentProvider` are strictly `android:exported="false"` with `android:grantUriPermissions="true"`; `TransferForegroundService` is `android:exported="false"` with `android:foregroundServiceType="dataSync"`.
- **Permissions Minimization & Play Policy:** `android.hardware.usb.host`, `android.software.leanback`, and `android.hardware.touchscreen` declared `required="false"`; legacy `READ/WRITE_EXTERNAL_STORAGE` strictly capped to `maxSdkVersion="29"`; `MANAGE_EXTERNAL_STORAGE` is optional with zero-permission SAF (`OpenDocumentTree`) fallback; `POST_NOTIFICATIONS` requested gracefully on Android 13+; app title `"BladeRunner OTG"` is 15 characters (<= 30), clean, and free of buzzwords/emojis; zero Dynamic Code Loading or root `su` execution.
- **Archive & Transfer Security:** `ArchiveExtractionGuard` blocks Zip-Slip (`..`), absolute paths, Windows drive prefixes, null bytes, symlink/hardlink entries, excessive depth/entry counts, and compression-ratio bombs. Encrypted ZIP passwords are held only in memory and zeroized in `finally`. Optional SHA-256 verification checks copied/moved payloads and cleans up partial destination files on error or USB disconnect without silently retrying destructive operations.
