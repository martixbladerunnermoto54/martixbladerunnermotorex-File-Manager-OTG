#!/usr/bin/env python3
"""Static safety and release-metadata checks for BladeRunner OTG."""
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parent.parent
MANIFEST = ROOT / "app/src/main/AndroidManifest.xml"
BUILD_GRADLE = ROOT / "app/build.gradle.kts"
SRC_MAIN = ROOT / "app/src/main/java"

EXPECTED_APPLICATION_ID = "com.aistudio.otgmaster.vqxkzn"
EXPECTED_NAMESPACE = "com.example"
EXPECTED_VERSION_NAME = "0.8.1"
EXPECTED_VERSION_CODE = 1001

failures = []
manifest_text = MANIFEST.read_text(encoding="utf-8") if MANIFEST.exists() else ""
gradle_text = BUILD_GRADLE.read_text(encoding="utf-8") if BUILD_GRADLE.exists() else ""

if not manifest_text:
    failures.append("AndroidManifest.xml is missing or empty")
if not gradle_text:
    failures.append("app/build.gradle.kts is missing or empty")

for forbidden in (
    "android.permission.READ_MEDIA_IMAGES",
    "android.permission.READ_MEDIA_VIDEO",
    "android.permission.READ_MEDIA_AUDIO",
    "android.permission.SYSTEM_ALERT_WINDOW",
    "android.permission.QUERY_ALL_PACKAGES",
    "android.permission.ACCESS_BACKGROUND_LOCATION",
):
    if forbidden in manifest_text:
        failures.append(f"Manifest contains forbidden permission: {forbidden}")

checks = {
    "applicationId": rf'applicationId\s*=\s*"{re.escape(EXPECTED_APPLICATION_ID)}"',
    "namespace": rf'namespace\s*=\s*"{re.escape(EXPECTED_NAMESPACE)}"',
    "versionName": rf'versionName\s*=\s*"{re.escape(EXPECTED_VERSION_NAME)}"',
    "versionCode": rf'versionCode\s*=\s*{EXPECTED_VERSION_CODE}\b',
    "minSdk": r'minSdk\s*=\s*24\b',
}
for label, pattern in checks.items():
    if not re.search(pattern, gradle_text):
        failures.append(f"Gradle {label} does not match the expected release configuration")

if "material-icons-extended" in gradle_text:
    failures.append("Unwanted dependency: material-icons-extended")

kt_files = sorted(SRC_MAIN.rglob("*.kt")) if SRC_MAIN.exists() else []
for kt in kt_files:
    source = kt.read_text(encoding="utf-8")
    for line_number, line in enumerate(source.splitlines(), 1):
        code = line.split("//", 1)[0]
        if "!!" in code and '""' not in code:
            failures.append(f"{kt.relative_to(ROOT)}:{line_number}: avoid Kotlin non-null assertion (!!)")
        if "Uri.parse(" in code:
            failures.append(f"{kt.relative_to(ROOT)}:{line_number}: use a validated URI construction path")

ndk_files = [
    path for path in ROOT.rglob("*")
    if path.is_file() and (
        path.suffix.lower() in {".cpp", ".c", ".so"}
        or path.name == "CMakeLists.txt"
    )
    and ".git" not in path.parts
]
if ndk_files:
    failures.append("Unexpected native/NDK files found: " + ", ".join(str(p.relative_to(ROOT)) for p in ndk_files))

if failures:
    print("PROJECT CHECKS FAILED:")
    for failure in failures:
        print(f"  - {failure}")
    sys.exit(1)

print(
    "PROJECT CHECKS PASSED: package/version policy, manifest restrictions, "
    f"and source checks ({len(kt_files)} Kotlin files)."
)
