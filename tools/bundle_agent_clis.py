#!/usr/bin/env python3
"""Bundle pinned ARM64 AI CLI binaries for Narutama Web DevKit.

Matches the exact upstream third-party GitHub packaging used by
Narutama Android DevKit:
- Antigravity CLI (`agy`): https://github.com/wallentx/antigravity-cli-termux
- OpenAI Codex CLI (`codex`): https://github.com/wallentx/codex-termux
- Claude Code (`claude`): https://github.com/ferrumclaudepilgrim/claude-code-android
  (Anthropic's official linux-arm64 binary + Termux glibc loader)
- Optional OpenCode (`opencode`): https://github.com/opencode-ai/opencode

Two modes are supported:
1. Download & verify directly from upstream HTTPS (pass `--cache` and `--clang`).
2. Import already-staged binaries from a Narutama Android DevKit payload
   (`--from-devkit-payload /path/to/narutama-arm64-payload`).
"""

import argparse
import hashlib
import io
import json
import mmap
import os
import shutil
import subprocess
import tarfile
import tempfile
import urllib.parse
import urllib.request
import zipfile
from pathlib import Path

from align_native_apk import verify_elf

HERE = Path(__file__).resolve().parent
ANTIGRAVITY = "https://github.com/wallentx/antigravity-cli-termux"
CODEX = "https://github.com/wallentx/codex-termux"
CLAUDE = "https://github.com/ferrumclaudepilgrim/claude-code-android"
OPENCODE = "https://github.com/opencode-ai/opencode"

ARTIFACTS = {
    "agy.tar.gz": (
        f"{ANTIGRAVITY}/releases/download/v1.5.29/antigravity-termux-standalone.tar.gz",
        "350dc84a72654bf22cf3c1448fb1c365c12017e0d127b008bb8cfd308c98b84c",
    ),
    "codex.tar.gz": (
        f"{CODEX}/releases/download/rust-v0.177.3-termux/codex-aarch64-linux-android.tar.gz",
        "450bbef834b6f196f9bd720b2335976e2b59173dbc1b92f53b1401ec9b524f0d",
    ),
    "claude": (
        "https://downloads.claude.ai/claude-code-releases/2.1.346/linux-arm64/claude",
        "da5e5a2b886c5d1322ceaeb7f187007f7fb43bed5420e570d8de7f136d2f9efb",
    ),
    "glibc.deb": (
        "https://packages-cf.termux.dev/apt/termux-glibc/pool/stable/g/glibc/glibc_2.44_aarch64.deb",
        "5392d254e84c436e96783bcb6ffffe429d6b24c7ad00490f23f06f66c4769fb6",
    ),
}

BASE_INVENTORY = {
    "ANTIGRAVITY": {"version": "1.5.29", "source": ANTIGRAVITY},
    "CODEX": {"version": "0.177.3", "source": CODEX},
    "CLAUDE_CODE": {"version": "2.1.346", "source": f"{CLAUDE}/tree/v2.9.5"},
}

GLIBC_LIBRARIES = (
    "ld-linux-aarch64.so.1", "libc.so.6", "libdl.so.2", "libm.so.6",
    "libpthread.so.0", "libresolv.so.2", "librt.so.1",
)
GLIBC_ARCHIVE_ROOT = "./data/data/com.termux/files/usr/glibc/lib"
ENGINE_LIBRARIES = {
    "libnarutama_agent_agy_engine.so",
    "libnarutama_agent_claude_engine.so",
    "libnarutama_agent_codex.so",
    "libnarutama_agent_codex_code_mode_host.so",
    "libnarutama_agent_opencode_engine.so",
}


def sha256(path: Path) -> str:
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def require_https(url: str) -> None:
    parsed = urllib.parse.urlsplit(url)
    if parsed.scheme != "https" or not parsed.hostname or parsed.username is not None:
        raise ValueError("Agent downloads require HTTPS without embedded credentials")


class HttpsRedirectHandler(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        require_https(newurl)
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def fetch(cache: Path, filename: str) -> Path:
    url, expected = ARTIFACTS[filename]
    require_https(url)
    path = cache / filename
    if path.is_file() and sha256(path) == expected:
        return path
    with tempfile.NamedTemporaryFile(dir=cache, delete=False) as transfer:
        tmp = Path(transfer.name)
    try:
        request = urllib.request.Request(url, headers={"User-Agent": "Narutama-webkit-packager"})
        opener = urllib.request.build_opener(HttpsRedirectHandler)
        with opener.open(request, timeout=120) as source, tmp.open("wb") as destination:
            shutil.copyfileobj(source, destination, 1024 * 1024)
        if sha256(tmp) != expected:
            raise ValueError(f"SHA-256 mismatch for {filename}")
        tmp.replace(path)
    finally:
        tmp.unlink(missing_ok=True)
    return path


def deb_data(path: Path) -> io.BytesIO:
    with path.open("rb") as archive:
        if archive.read(8) != b"!<arch>\n":
            raise ValueError("Expected a Debian package")
        while header := archive.read(60):
            name = header[:16].decode("ascii").strip().rstrip("/")
            size = int(header[48:58].decode("ascii"))
            if name.startswith("data.tar"):
                return io.BytesIO(archive.read(size))
            archive.seek(size + size % 2, os.SEEK_CUR)
    raise ValueError("Missing data archive in Debian package")


def compile_launcher(clang: Path, destination: Path) -> None:
    subprocess.run([
        str(clang.resolve()), "--target=aarch64-linux-android29", "-O2", "-Wall", "-Wextra",
        "-fPIE", "-pie", "-Wl,-z,max-page-size=16384",
        "-o", str(destination), str(HERE / "agent-launcher.c"),
    ], check=True)


def write_version(assets: Path, native: Path) -> None:
    digest = hashlib.sha256()
    for path in sorted(assets.rglob("*")):
        if path.is_file() and path.name != "version":
            digest.update(path.relative_to(assets).as_posix().encode("utf-8"))
            digest.update(b"\0")
            digest.update(sha256(path).encode("ascii"))
            digest.update(b"\n")
    for path in sorted(native.glob("libnarutama_agent_*.so")):
        digest.update(path.name.encode("utf-8"))
        digest.update(b"\0")
        digest.update(sha256(path).encode("ascii"))
        digest.update(b"\n")
    (assets / "version").write_text(digest.hexdigest() + "\n", encoding="utf-8")


def package_from_upstream(args, output: Path) -> None:
    args.cache.mkdir(parents=True, exist_ok=True)
    needed = ("glibc.deb",) if args.runtime_only else tuple(ARTIFACTS.keys())
    artifacts = {name: fetch(args.cache, name) for name in needed}
    assets = output / "assets/agents"
    native = output / "jniLibs/arm64-v8a"
    assets.mkdir(parents=True, exist_ok=True)
    native.mkdir(parents=True, exist_ok=True)

    mappings = []

    def map_native(file: Path, destination: str) -> None:
        mappings.append(f"exec\t{destination}\t{file.name}")

    def add_native(stream, filename: str, destination: str) -> Path:
        file = native / f"libnarutama_agent_{filename}.so"
        with file.open("wb") as target:
            shutil.copyfileobj(stream, target, 1024 * 1024)
        map_native(file, destination)
        return file

    def add_member(archive, entry: str, filename: str, destination: str) -> Path:
        member = archive.getmember(entry)
        if not member.isfile():
            raise ValueError(f"Expected a regular file for {entry}")
        with archive.extractfile(member) as stream:
            return add_native(stream, filename, destination)

    launcher = native / "libnarutama_agent_launcher.so"
    compile_launcher(args.clang, launcher)
    inventory = dict(BASE_INVENTORY)
    for command in ("agy", "claude", "codex"):
        map_native(launcher, f"bin/{command}")
    if args.opencode_binary:
        with args.opencode_binary.open("rb") as stream:
            add_native(stream, "opencode_engine", "agents/opencode/opencode")
        map_native(launcher, "bin/opencode")
        inventory["OPENCODE"] = {"version": "0.15.0", "source": OPENCODE}

    codex_manifest = None
    if not args.runtime_only:
        with tarfile.open(artifacts["agy.tar.gz"]) as archive:
            add_member(archive, "agy.va39", "agy_engine", "agents/antigravity/agy.va39")
        with artifacts["claude"].open("rb") as stream:
            add_native(stream, "claude_engine", "agents/claude/claude")
        with tarfile.open(artifacts["codex.tar.gz"]) as archive:
            add_member(archive, "./bin/codex", "codex", "agents/codex/bin/codex")
            host = add_member(
                archive, "./bin/codex-code-mode-host", "codex_code_mode_host",
                "agents/codex/bin/codex-code-mode-host",
            )
            map_native(host, "bin/codex-code-mode-host")
            with archive.extractfile("./codex-package.json") as manifest:
                codex_manifest = manifest.read()

    with tarfile.open(fileobj=deb_data(artifacts["glibc.deb"])) as archive:
        for library in GLIBC_LIBRARIES:
            file = add_member(
                archive, f"{GLIBC_ARCHIVE_ROOT}/{library}",
                f"glibc_{library}", f"agents/glibc/{library}",
            )
            if library == "libc.so.6":
                content = file.read_bytes()
                paths = {
                    b"resolv.conf": b"/proc/self/fd/198",
                    b"nsswitch.conf": b"/proc/self/fd/199",
                    b"hosts": b"/system/etc/hosts",
                }
                for name, replacement in paths.items():
                    original = b"/data/data/com.termux/files/usr/glibc/etc/" + name + b"\0"
                    if content.count(original) != 1:
                        raise ValueError(f"The pinned glibc path has changed for {name!r}")
                    content = content.replace(original, replacement.ljust(len(original), b"\0"))
                file.write_bytes(content)

    for file in native.glob("libnarutama_agent_*.so"):
        with file.open("rb") as data, mmap.mmap(data.fileno(), 0, access=mmap.ACCESS_READ) as binary:
            verify_elf(binary)

    (assets / "glibc").mkdir(parents=True, exist_ok=True)
    (assets / "glibc/nsswitch.conf").write_text("hosts: files dns\n", encoding="utf-8")
    (assets / "codex").mkdir(parents=True, exist_ok=True)
    if codex_manifest is not None:
        (assets / "codex/codex-package.json").write_bytes(codex_manifest)
    (assets / "codex/codex-resources").mkdir(exist_ok=True)
    (assets / "codex/codex-path").mkdir(exist_ok=True)
    if args.ca_certs:
        shutil.copy2(args.ca_certs, assets / "ca-certificates.crt")
    (assets / "inventory.json").write_text(json.dumps(inventory, indent=2) + "\n", encoding="utf-8")
    (assets / "native.tsv").write_text("\n".join(mappings) + "\n", encoding="utf-8")
    write_version(assets, native)


def package_from_devkit_payload(args, output: Path) -> None:
    devkit = args.from_devkit_payload.resolve()
    src_native = devkit / "jniLibs/arm64-v8a"
    src_embedded = devkit / "assets/narutama-embedded"
    src_native_tsv = src_embedded / "native.tsv"
    src_zip = src_embedded / "payload.zip"
    if not src_native.is_dir() or not src_native_tsv.is_file() or not src_zip.is_file():
        raise ValueError(f"{devkit} does not look like a Narutama Android DevKit payload directory")

    assets = output / "assets/agents"
    native = output / "jniLibs/arm64-v8a"
    assets.mkdir(parents=True, exist_ok=True)
    native.mkdir(parents=True, exist_ok=True)

    agent_libs = sorted(src_native.glob("libnarutama_agent_*.so"))
    if not agent_libs:
        raise ValueError(f"No libnarutama_agent_*.so binaries found in {src_native}")

    for lib in agent_libs:
        if args.runtime_only and lib.name in ENGINE_LIBRARIES:
            continue
        shutil.copy2(lib, native / lib.name)
    if args.clang:
        compile_launcher(args.clang, native / "libnarutama_agent_launcher.so")

    for file in native.glob("libnarutama_agent_*.so"):
        with file.open("rb") as data, mmap.mmap(data.fileno(), 0, access=mmap.ACCESS_READ) as binary:
            verify_elf(binary)

    allowed_commands = {"bin/agy", "bin/claude", "bin/codex", "bin/codex-code-mode-host", "bin/opencode"}
    mappings = []
    for line in src_native_tsv.read_text(encoding="utf-8").splitlines():
        if not line.strip():
            continue
        kind, destination, lib_name = line.split("\t", 2)
        if kind == "exec" and (destination in allowed_commands or destination.startswith("agents/")):
            if (native / lib_name).is_file():
                mappings.append(line)

    with zipfile.ZipFile(src_zip) as archive:
        for entry in archive.infolist():
            if entry.filename == "ca-certificates.crt":
                with archive.open(entry) as src, (assets / "ca-certificates.crt").open("wb") as dst:
                    shutil.copyfileobj(src, dst, 1024 * 1024)
            elif entry.filename.startswith("agents/") and not entry.is_dir():
                rel = entry.filename.removeprefix("agents/")
                target = assets / rel
                target.parent.mkdir(parents=True, exist_ok=True)
                with archive.open(entry) as src, target.open("wb") as dst:
                    shutil.copyfileobj(src, dst, 1024 * 1024)

    (assets / "codex/codex-resources").mkdir(parents=True, exist_ok=True)
    (assets / "codex/codex-path").mkdir(parents=True, exist_ok=True)
    if args.ca_certs:
        shutil.copy2(args.ca_certs, assets / "ca-certificates.crt")
    if not (assets / "inventory.json").is_file():
        (assets / "inventory.json").write_text(json.dumps(BASE_INVENTORY, indent=2) + "\n", encoding="utf-8")
    (assets / "native.tsv").write_text("\n".join(mappings) + "\n", encoding="utf-8")
    write_version(assets, native)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", type=Path, default=None, help="Optional existing g0Payload directory to clone and extend.")
    parser.add_argument("--from-devkit-payload", type=Path, default=None, help="Import already-bundled agent binaries from Narutama Android DevKit.")
    parser.add_argument("--cache", type=Path, default=None, help="Directory for SHA-256 verified downloads (required without --from-devkit-payload).")
    parser.add_argument("--clang", type=Path, default=None, help="NDK clang executable (required without --from-devkit-payload; optional to recompile launcher for API 29).")
    parser.add_argument("--runtime-only", action="store_true", help="Bundle only the launcher, patched glibc, and metadata (~2 MB compressed); AI CLI engines are installed on-device as companion APKs.")
    parser.add_argument("--opencode-binary", type=Path, default=None, help="Optional verified ARM64 opencode ELF binary.")
    parser.add_argument("--ca-certs", type=Path, default=None, help="Optional PEM CA certificate bundle (ca-certificates.crt).")
    parser.add_argument("--output", type=Path, required=True, help="New output directory for the agent payload.")
    args = parser.parse_args()

    if args.from_devkit_payload is None and (args.cache is None or args.clang is None):
        parser.error("Provide either --from-devkit-payload OR both --cache and --clang.")

    output = args.output.resolve()
    if output.exists():
        parser.error(f"Output directory already exists: {output}")
    if args.base and output.is_relative_to(args.base.resolve()):
        parser.error("Choose an output directory outside --base.")

    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=".agent-payload-", dir=output.parent) as directory:
        staging = Path(directory) / "payload"
        if args.base:
            shutil.copytree(args.base.resolve(), staging)
        else:
            staging.mkdir()
        if args.from_devkit_payload:
            package_from_devkit_payload(args, staging)
        else:
            package_from_upstream(args, staging)
        staging.rename(output)
    print(output)


if __name__ == "__main__":
    main()
