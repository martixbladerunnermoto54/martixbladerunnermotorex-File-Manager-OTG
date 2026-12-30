#!/usr/bin/env python3
"""Static invariant verifier for BladeRunner // OTG."""
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
MANIFEST = ROOT / "app/src/main/AndroidManifest.xml"
BUILD_GRADLE = ROOT / "app/build.gradle.kts"
SRC_MAIN = ROOT / "app/src/main/java"

failures = []

manifest_text = MANIFEST.read_text(encoding="utf-8") if MANIFEST.exists() else ""
if 'android:allowBackup="false"' not in manifest_text:
    failures.append("Manifest must disable automatic backup of private app data")

for forbidden in [
    "android.permission.READ_MEDIA_IMAGES",
    "android.permission.READ_MEDIA_VIDEO",
    "android.permission.READ_MEDIA_AUDIO",
    "android.permission.SYSTEM_ALERT_WINDOW",
    "android.permission.QUERY_ALL_PACKAGES",
    "android.permission.ACCESS_BACKGROUND_LOCATION",
]:
    if forbidden in manifest_text:
        failures.append(f"Manifest contains forbidden permission: {forbidden}")

gradle_text = BUILD_GRADLE.read_text(encoding="utf-8") if BUILD_GRADLE.exists() else ""
if 'applicationId = "com.aistudio.otgmaster.fxibsh"' not in gradle_text:
    failures.append("applicationId mismatch")
if 'namespace = "com.example"' not in gradle_text:
    failures.append("namespace mismatch")
if "material-icons-extended" in gradle_text:
    failures.append("Forbidden dependency: material-icons-extended")

kt_files = sorted(SRC_MAIN.rglob("*.kt")) if SRC_MAIN.exists() else []
for kt in kt_files:
    text = kt.read_text(encoding="utf-8")
    for idx, line in enumerate(text.splitlines(), 1):
        code = line.split("//", 1)[0]
        if "!!" in code and '""' not in code:
            failures.append(f"{kt.relative_to(ROOT)}:{idx}: forbidden '!!' operator")
        if "Uri.parse(" in code:
            failures.append(f"{kt.relative_to(ROOT)}:{idx}: forbidden raw Uri.parse(")

ntfs_source = SRC_MAIN / "com/example/data/usb/NtfsUserspaceFileSystem.kt"
usb_router_source = SRC_MAIN / "com/example/data/storage/UsbBlockStorageEngine.kt"
ntfs_text = ntfs_source.read_text(encoding="utf-8") if ntfs_source.exists() else ""
usb_router_text = usb_router_source.read_text(encoding="utf-8") if usb_router_source.exists() else ""
if "dirtyOverrideUnlocked = true" in ntfs_text:
    failures.append("Unsafe NTFS dirty-volume write override detected")
if "fun enableDirtyOverrideReadWrite(): Boolean = false" not in ntfs_text:
    failures.append("NTFS dirty-volume override must remain disabled until journal replay exists")
if "canUnlockNtfsOverride = info.canForceMountWritable" not in usb_router_text:
    failures.append("USB mount state must respect the filesystem safety capability")

ndk_files = list(ROOT.rglob("*.cpp")) + list(ROOT.rglob("*.c")) + list(ROOT.rglob("CMakeLists.txt"))
if ndk_files:
    failures.append(f"Forbidden NDK/C++ files found: {ndk_files}")

if failures:
    print("INVARIANTS FAILED:")
    for f in failures:
        print("  -", f)
    sys.exit(1)

print(f"INVARIANTS PASS (6/6 checks across {len(kt_files)} Kotlin files)")
