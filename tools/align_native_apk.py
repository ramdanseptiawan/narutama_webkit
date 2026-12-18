#!/usr/bin/env python3
"""Prepare an APK for zipalign and verify the ARM64 libraries in a finished APK."""

import argparse
import copy
import re
import shutil
import struct
import zipfile
from pathlib import Path

PAGE_SIZE = 16 * 1024
LIBRARY = re.compile(r"lib/arm64-v8a/[^/]+\.so$")
V1_SIGNATURE = re.compile(r"META-INF/(?:MANIFEST\.MF|[^/]+\.(?:SF|RSA|DSA|EC))$", re.IGNORECASE)


def verify_elf(library: bytes) -> None:
    if library[:6] != b"\x7fELF\x02\x01" or struct.unpack_from("<H", library, 18)[0] != 183:
        raise ValueError("expected an ARM64 ELF library")
    program_offset = struct.unpack_from("<Q", library, 32)[0]
    entry_size, count = struct.unpack_from("<HH", library, 54)
    loads = 0
    for index in range(count):
        kind, _, offset, address, _, _, _, alignment = struct.unpack_from(
            "<IIQQQQQQ", library, program_offset + index * entry_size
        )
        if kind == 1:
            loads += 1
            if alignment < PAGE_SIZE or (offset - address) % PAGE_SIZE:
                raise ValueError("ELF LOAD segment is not 16 KB aligned")
    if loads == 0:
        raise ValueError("ELF has no LOAD segments")


def prepare(source: Path, destination: Path) -> None:
    if source.resolve() == destination.resolve():
        raise ValueError("Choose distinct input and output APK paths.")
    with zipfile.ZipFile(source) as original, zipfile.ZipFile(destination, "w") as output:
        for entry in original.infolist():
            if V1_SIGNATURE.fullmatch(entry.filename):
                continue
            target = copy.copy(entry)
            if LIBRARY.fullmatch(entry.filename):
                verify_elf(original.read(entry))
                target.compress_type = zipfile.ZIP_STORED
            with original.open(entry) as contents, output.open(target, "w") as staged:
                shutil.copyfileobj(contents, staged, 1024 * 1024)


def verify(apk: Path) -> None:
    with zipfile.ZipFile(apk) as archive, apk.open("rb") as raw:
        libraries = [entry for entry in archive.infolist() if LIBRARY.fullmatch(entry.filename)]
        if not libraries:
            raise ValueError("No bundled ARM64 libraries found.")
        errors = []
        for entry in libraries:
            try:
                verify_elf(archive.read(entry))
                raw.seek(entry.header_offset + 26)
                name_bytes, extra_bytes = struct.unpack("<HH", raw.read(4))
                data_offset = entry.header_offset + 30 + name_bytes + extra_bytes
                if entry.compress_type != zipfile.ZIP_STORED or data_offset % PAGE_SIZE:
                    raise ValueError("APK entry needs uncompressed 16 KB ZIP alignment")
            except (ValueError, struct.error) as error:
                errors.append(f"{entry.filename}: {error}")
        if errors:
            raise ValueError("\n".join(errors))
        print(f"Verified ELF and ZIP alignment for {len(libraries)} ARM64 libraries.")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    prepare_command = commands.add_parser("prepare")
    prepare_command.add_argument("source", type=Path)
    prepare_command.add_argument("destination", type=Path)
    verify_command = commands.add_parser("verify")
    verify_command.add_argument("apk", type=Path)
    args = parser.parse_args()
    try:
        if args.command == "prepare":
            prepare(args.source, args.destination)
        else:
            verify(args.apk)
    except (OSError, ValueError, zipfile.BadZipFile) as error:
        parser.exit(1, f"{error}\n")


if __name__ == "__main__":
    main()
