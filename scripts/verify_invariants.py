#!/usr/bin/env python3
"""
BladeRunner OTG — Static Security, Privacy & Architecture Invariant Auditor.
Zero external dependencies (Python 3 stdlib only).

Checks:
  1. Zero android.permission.INTERNET or ACCESS_NETWORK_STATE in AndroidManifest.xml
  2. Zero non-null assertion operators (!!) in app/src/main Kotlin code
  3. Zero raw Uri.parse( calls in app/src/main Kotlin code (must use androidx.core.net.toUri())
  4. Zero app-authored NDK/C/C++/CMake files under app/src/main
  5. Zero active material-icons-extended dependency in Gradle files
  6. Locked applicationId ("com.aistudio.otgmaster.vqxkzn") and namespace ("com.example")
"""

import json
import os
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MANIFEST_PATH = ROOT / "app" / "src" / "main" / "AndroidManifest.xml"
MAIN_SRC_DIR = ROOT / "app" / "src" / "main"
APP_GRADLE = ROOT / "app" / "build.gradle.kts"
LIBS_TOML = ROOT / "gradle" / "libs.versions.toml"

EXPECTED_APP_ID = "com.aistudio.otgmaster.vqxkzn"
EXPECTED_NAMESPACE = "com.example"

NDK_EXTENSIONS = {".c", ".cc", ".cpp", ".cxx", ".h", ".hpp"}
NDK_FILENAMES = {"CMakeLists.txt", "Android.mk", "Application.mk"}


def strip_kotlin_comments_and_strings(source: str) -> str:
    """Strips block/line comments and string/char literals while preserving line count."""
    out = []
    i = 0
    n = len(source)
    in_block_comment = False
    in_line_comment = False
    in_triple_string = False
    in_string = False
    in_char = False

    while i < n:
        ch = source[i]
        nxt = source[i + 1] if i + 1 < n else ""

        if in_line_comment:
            if ch == "\n":
                in_line_comment = False
                out.append("\n")
            i += 1
            continue

        if in_block_comment:
            if ch == "*" and nxt == "/":
                in_block_comment = False
                i += 2
            else:
                if ch == "\n":
                    out.append("\n")
                i += 1
            continue

        if in_triple_string:
            if source[i : i + 3] == '"""':
                in_triple_string = False
                i += 3
            else:
                if ch == "\n":
                    out.append("\n")
                i += 1
            continue

        if in_string:
            if ch == "\\" and i + 1 < n:
                i += 2
            elif ch == '"':
                in_string = False
                i += 1
            else:
                if ch == "\n":
                    out.append("\n")
                i += 1
            continue

        if in_char:
            if ch == "\\" and i + 1 < n:
                i += 2
            elif ch == "'":
                in_char = False
                i += 1
            else:
                i += 1
            continue

        if ch == "/" and nxt == "/":
            in_line_comment = True
            i += 2
        elif ch == "/" and nxt == "*":
            in_block_comment = True
            i += 2
        elif source[i : i + 3] == '"""':
            in_triple_string = True
            i += 3
        elif ch == '"':
            in_string = True
            i += 1
        elif ch == "'":
            in_char = True
            i += 1
        else:
            out.append(ch)
            i += 1

    return "".join(out)


def check_manifest() -> list[str]:
    violations = []
    if not MANIFEST_PATH.exists():
        return [f"Missing AndroidManifest.xml at {MANIFEST_PATH}"]
    text = MANIFEST_PATH.read_text(encoding="utf-8")
    # Strip XML comments
    clean_xml = re.sub(r"<!--.*?-->", "", text, flags=re.DOTALL)
    for forbidden in ("android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE"):
        if forbidden in clean_xml:
            violations.append(f"Forbidden permission present in AndroidManifest.xml: {forbidden}")
    return violations


def check_kotlin_sources() -> tuple[list[str], list[str], int]:
    bang_violations = []
    uri_parse_violations = []
    kt_files = 0
    for kt_file in sorted(MAIN_SRC_DIR.rglob("*.kt")):
        kt_files += 1
        raw = kt_file.read_text(encoding="utf-8")
        cleaned = strip_kotlin_comments_and_strings(raw)
        rel = kt_file.relative_to(ROOT)
        for line_no, line in enumerate(cleaned.splitlines(), start=1):
            if "!!" in line:
                bang_violations.append(f"{rel}:{line_no} contains forbidden '!!' operator")
            if "Uri.parse(" in line:
                uri_parse_violations.append(f"{rel}:{line_no} contains forbidden raw 'Uri.parse(' call")
    return bang_violations, uri_parse_violations, kt_files


def check_ndk_files() -> list[str]:
    violations = []
    for path in sorted(MAIN_SRC_DIR.rglob("*")):
        if path.is_file():
            if path.suffix.lower() in NDK_EXTENSIONS or path.name in NDK_FILENAMES:
                violations.append(f"Forbidden native/NDK file found: {path.relative_to(ROOT)}")
    return violations


def check_gradle_and_identity() -> tuple[list[str], list[str]]:
    dep_violations = []
    id_violations = []

    if not APP_GRADLE.exists():
        id_violations.append(f"Missing {APP_GRADLE}")
    else:
        gradle_text = APP_GRADLE.read_text(encoding="utf-8")
        for line_no, line in enumerate(gradle_text.splitlines(), start=1):
            stripped = line.strip()
            if stripped.startswith("//") or stripped.startswith("*"):
                continue
            if "material-icons-extended" in stripped or "material.icons.extended" in stripped:
                dep_violations.append(f"app/build.gradle.kts:{line_no} activates forbidden material-icons-extended")

        if f'applicationId = "{EXPECTED_APP_ID}"' not in gradle_text:
            id_violations.append(f'applicationId is not locked to "{EXPECTED_APP_ID}" in app/build.gradle.kts')
        if f'namespace = "{EXPECTED_NAMESPACE}"' not in gradle_text:
            id_violations.append(f'namespace is not locked to "{EXPECTED_NAMESPACE}" in app/build.gradle.kts')

    if LIBS_TOML.exists():
        toml_text = LIBS_TOML.read_text(encoding="utf-8")
        for line_no, line in enumerate(toml_text.splitlines(), start=1):
            stripped = line.strip()
            if stripped.startswith("#"):
                continue
            if "material-icons-extended" in stripped:
                dep_violations.append(f"gradle/libs.versions.toml:{line_no} declares active material-icons-extended")

    return dep_violations, id_violations


def main() -> int:
    manifest_v = check_manifest()
    bang_v, uri_v, kt_count = check_kotlin_sources()
    ndk_v = check_ndk_files()
    dep_v, id_v = check_gradle_and_identity()

    checks = {
        "zero_internet_permissions": len(manifest_v) == 0,
        "zero_non_null_assertions": len(bang_v) == 0,
        "zero_raw_uri_parse": len(uri_v) == 0,
        "zero_ndk_native_code": len(ndk_v) == 0,
        "zero_material_icons_extended": len(dep_v) == 0,
        "locked_app_identity": len(id_v) == 0,
    }
    all_violations = manifest_v + bang_v + uri_v + ndk_v + dep_v + id_v
    passed = len(all_violations) == 0

    report = {
        "project": "BladeRunner OTG",
        "applicationId": EXPECTED_APP_ID,
        "kotlinMainFilesScanned": kt_count,
        "passed": passed,
        "checks": checks,
        "violationCount": len(all_violations),
        "violations": all_violations,
    }

    print("=== BladeRunner OTG Invariant Verification ===")
    for name, ok in checks.items():
        status = "PASS" if ok else "FAIL"
        print(f"  [{status}] {name}")
    print(f"Scanned {kt_count} Kotlin source files under app/src/main.")
    if all_violations:
        print("\nViolations:")
        for v in all_violations:
            print(f"  - {v}")
    print("\nJSON Summary:")
    print(json.dumps(report, indent=2))
    return 0 if passed else 1


if __name__ == "__main__":
    sys.exit(main())
