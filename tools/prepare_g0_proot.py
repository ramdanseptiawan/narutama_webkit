#!/usr/bin/env python3
"""Stage pinned lab fixtures for a local G0 APK. No packages are installed."""
import argparse
import hashlib
import io
import json
import tarfile
from pathlib import Path
from urllib.request import urlopen

TERMUX = "https://packages.termux.dev/apt/termux-main/"
DEBIAN = "https://deb.debian.org/debian/pool/main/b/busybox/"
PREFIX = "./data/data/com.termux/files/usr/"
PACKAGES = (
    (
        TERMUX + "pool/main/p/proot/proot_5.1.107.105_aarch64.deb",
        "da329490a50b9708d3be17357013cb3cd1c20b84c1849b51d437cb19ea2b1439",
        {
            PREFIX + "bin/proot": "jniLibs/arm64-v8a/libnarutama_proot.so",
            PREFIX + "libexec/proot/loader": "jniLibs/arm64-v8a/libnarutama_proot_loader.so",
        },
    ),
    (
        TERMUX + "pool/main/libt/libtalloc/libtalloc_2.5.0_aarch64.deb",
        "556591f43bb773ad8777e1a29522640866a55f95dab71914418b94a8c58ad5a7",
        {PREFIX + "lib/libtalloc.so.2.5.0": "jniLibs/arm64-v8a/libtalloc_2.so"},
    ),
    (
        TERMUX + "pool/main/liba/libandroid-shmem/libandroid-shmem_0.7_aarch64.deb",
        "0da3a24d558b93c92bcf8d611e0826a99ff96e396b148e6cdf33b47c47c57ff6",
        {PREFIX + "lib/libandroid-shmem.so": "jniLibs/arm64-v8a/libandroid-shmem.so"},
    ),
    (
        DEBIAN + "busybox-static_1.37.0-6+b10_arm64.deb",
        "f907596aa4d8756d0cf26295b59cdbed56b30710ebab4b98bca3fa4e793ca19c",
        {"./usr/bin/busybox": "assets/g0/busybox"},
    ),
)


def data_archive(package):
    if not package.startswith(b"!<arch>\n"):
        raise ValueError("Expected a Debian ar archive")
    cursor = 8
    while cursor + 60 <= len(package):
        name = package[cursor:cursor + 16].decode("ascii").strip().rstrip("/")
        size = int(package[cursor + 48:cursor + 58])
        start = cursor + 60
        if name == "data.tar.xz" and start + size <= len(package):
            return io.BytesIO(package[start:start + size])
        cursor = start + size + size % 2
    raise ValueError("Missing Debian data archive")


def stage(output):
    payload = {}
    for url, digest, members in PACKAGES:
        with urlopen(url, timeout=30) as response:
            package = response.read(4 * 1024 * 1024)
        if hashlib.sha256(package).hexdigest() != digest:
            raise ValueError(f"Digest mismatch: {url}")
        with tarfile.open(fileobj=data_archive(package), mode="r:xz") as archive:
            for source, destination in members.items():
                member = archive.getmember(source)
                if not member.isfile():
                    raise ValueError(f"Expected regular package file: {source}")
                binary = archive.extractfile(member).read()
                if not binary.startswith(b"\x7fELF"):
                    raise ValueError(f"Expected ELF: {source}")
                if destination.endswith(("libnarutama_proot.so", "libtalloc_2.so")):
                    # Use an Android-extractable filename for the pinned SONAME and its reference.
                    original = b"libtalloc.so.2\0"
                    packaged = b"libtalloc_2.so\0"
                    if binary.count(original) != 1 or len(original) != len(packaged):
                        raise ValueError(f"Unexpected ELF string table: {source}")
                    binary = binary.replace(original, packaged)
                payload[destination] = binary
    output.mkdir(parents=True, exist_ok=False)
    for destination, binary in payload.items():
        path = output / destination
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(binary)
    lock = {
        "profile": "termux-proot-5.1.107.105-busybox-debian-1.37.0-6+b10",
        "packages": [{"source": url, "sha256": digest} for url, digest, _ in PACKAGES],
        "files": {path: hashlib.sha256(data).hexdigest() for path, data in payload.items()},
    }
    (output / "assets/g0/lock.json").write_text(json.dumps(lock, indent=2) + "\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path, help="New path for the local lab payload")
    stage(parser.parse_args().directory)
