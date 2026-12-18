#!/usr/bin/env python3
"""Add an ARM64 QA image export to a new local PRoot lab payload."""
import argparse
import hashlib
import json
import posixpath
import shutil
import tarfile
from pathlib import Path, PurePosixPath

MAX_BYTES = 1024 * 1024 * 1024


def archive_path(name):
    path = PurePosixPath(name)
    if path.is_absolute() or ".." in path.parts:
        raise ValueError(f"Unsafe archive path: {name}")
    return path


def pack_rootfs(image, result):
    with tarfile.open(image, "r:") as source:
        entries = {}
        size = 0
        for entry in source:
            path = archive_path(entry.name)
            if not path.parts or path.parts[0] in {"dev", "proc", "sys"}:
                continue
            if path in entries or not (entry.isdir() or entry.isfile() or entry.issym() or entry.islnk()):
                raise ValueError(f"Unsupported archive entry: {entry.name}")
            size += entry.size
            if size > MAX_BYTES or len(entries) >= 150_000:
                raise ValueError("QA rootfs exceeds the staging limit")
            entries[path] = entry

        with tarfile.open(result, "w:gz", compresslevel=3) as output:
            root = tarfile.TarInfo(".")
            root.type = tarfile.DIRTYPE
            root.mode = 0o755
            output.addfile(root)
            for path, entry in entries.items():
                for ancestor in path.parents:
                    if ancestor in entries and not entries[ancestor].isdir():
                        raise ValueError(f"Non-directory parent: {entry.name}")
                entry.name = path.as_posix()
                entry.mode &= 0o777
                if entry.isdir():
                    entry.mode |= 0o700
                entry.uid = entry.gid = 0
                entry.uname = entry.gname = ""
                entry.pax_headers = {}
                if entry.issym():
                    root_path = posixpath.normpath(
                        posixpath.join(path.parent.as_posix(), entry.linkname),
                    )
                    if root_path == ".." or root_path.startswith("../"):
                        raise ValueError(f"Outside symlink: {entry.name}")
                    entry.linkname = posixpath.relpath(root_path.lstrip("/") or ".", path.parent.as_posix())
                    output.addfile(entry)
                elif entry.islnk():
                    target = entries.get(archive_path(entry.linkname))
                    if target is None or not target.isfile():
                        raise ValueError(f"Unsupported hardlink: {entry.name}")
                    entry.type = tarfile.REGTYPE
                    entry.linkname = ""
                    entry.size = target.size
                    with source.extractfile(target) as stream:
                        output.addfile(entry, stream)
                elif entry.isfile():
                    with source.extractfile(entry) as stream:
                        output.addfile(entry, stream)
                else:
                    output.addfile(entry)
        return (
            PurePosixPath("opt/narutama-laravel/qa/smoke.sh") in entries,
            PurePosixPath("usr/bin/git") in entries,
        )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("proot_payload", type=Path)
    parser.add_argument("image_export", type=Path)
    parser.add_argument("output", type=Path, help="New directory")
    args = parser.parse_args()
    shutil.copytree(args.proot_payload, args.output)
    assets = args.output / "assets/g0"
    archive = assets / "react-rootfs.g0archive"
    includes_laravel, includes_git = pack_rootfs(args.image_export, archive)
    with archive.open("rb") as stream:
        checksum = hashlib.file_digest(stream, "sha256").hexdigest()
    if includes_laravel:
        (assets / "laravel-fixture").touch()
    if includes_git:
        (assets / "git-fixture").touch()
    (assets / "react-rootfs.json").write_text(json.dumps({"sha256": checksum}, indent=2) + "\n")


if __name__ == "__main__":
    main()
