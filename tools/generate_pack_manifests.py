#!/usr/bin/env python3
"""Generate pre-compiled binary AndroidManifest.xml files for on-device AI CLI companion APKs.

Each companion APK holds one ARM64 AI CLI binary (16 KB aligned, extractNativeLibs=true,
hasCode=false) so Android's PackageManager extracts it into a read-only nativeLibraryDir
in compliance with SELinux W^X.
"""

import argparse
import subprocess
import tempfile
import zipfile
from pathlib import Path

PACKS = (
    ("agy", "id.narutama.webkit.pack.agy", "Narutama Antigravity CLI", 1, "1.5.29"),
    ("codex", "id.narutama.webkit.pack.codex", "Narutama Codex CLI", 1, "0.177.3"),
    ("claude", "id.narutama.webkit.pack.claude", "Narutama Claude Code", 1, "2.1.346"),
)

MANIFEST_TEMPLATE = """<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="{package}"
    android:versionCode="{version_code}"
    android:versionName="{version_name}">
    <uses-sdk android:minSdkVersion="29" android:targetSdkVersion="36" />
    <application
        android:allowBackup="false"
        android:extractNativeLibs="true"
        android:hasCode="false"
        android:label="{label}" />
</manifest>
"""


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--aapt2", type=Path, required=True, help="Path to Android SDK aapt2 binary.")
    parser.add_argument("--android-jar", type=Path, required=True, help="Path to platforms/android-36/android.jar.")
    parser.add_argument("--output", type=Path, required=True, help="Destination directory for compiled manifests.")
    args = parser.parse_args()

    args.output.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="narutama-manifests-") as tmp:
        tmp_dir = Path(tmp)
        for key, package, label, version_code, version_name in PACKS:
            xml_path = tmp_dir / f"{key}.xml"
            apk_path = tmp_dir / f"{key}.apk"
            xml_path.write_text(
                MANIFEST_TEMPLATE.format(
                    package=package,
                    version_code=version_code,
                    version_name=version_name,
                    label=label,
                ),
                encoding="utf-8",
            )
            subprocess.run(
                [
                    str(args.aapt2),
                    "link",
                    "-I", str(args.android_jar),
                    "--manifest", str(xml_path),
                    "-o", str(apk_path),
                ],
                check=True,
            )
            with zipfile.ZipFile(apk_path) as archive:
                (args.output / f"{key}-manifest.xml").write_bytes(archive.read("AndroidManifest.xml"))
            print(f"Generated {args.output / f'{key}-manifest.xml'} ({(args.output / f'{key}-manifest.xml').stat().st_size} bytes)")


if __name__ == "__main__":
    main()
