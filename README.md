<div align="center">

# Narutama Web DevKit

**Build and run full-stack web apps directly on Android**

*Internal preview · ARM64 · No root · Phone and Samsung DeX*

![Android](https://img.shields.io/badge/Android-API%2029%2B%20%7C%20target%2036-3DDC84?logo=android&logoColor=white)
![ABI](https://img.shields.io/badge/ABI-arm64--v8a-0EA5E9)
![UI](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white)
![Build](https://img.shields.io/badge/Gradle-9.1.0%20%7C%20AGP%209.0.1-02303A?logo=gradle&logoColor=white)

[![License](https://img.shields.io/badge/License-Apache--2.0-blue.svg)](LICENSE)

[Overview](#overview) · [Requirements](#system-requirements) · [Interface](#interface-preview) · [Architecture](#system-architecture) · [Build](#building-the-apk) · [Verification](#production-readiness) · [License](#license-and-attribution)

</div>

## Overview

**Narutama Web DevKit** is a mobile IDE for developing web applications on unrooted Android devices. Create a React or Laravel project, edit its source, run the application and PostgreSQL on the device, then inspect the result in the built-in preview.

Choose the **full-stack build** for a working development environment. The **base build** is a smaller diagnostic APK for testing native execution, terminal behavior, storage, and networking before packaging a Linux runtime.

> **Release status · December 18, 2026**<br>
> The project is in internal testing. Earlier lab builds passed all nine available runtime checks. The current release APK is unsigned, and end-to-end acceptance testing for data recovery and external sharing remains open. See [production readiness](#production-readiness).

## System Requirements

| Component | Requirement |
| --- | --- |
| Android device or emulator | Android 10 (API 29) or later, `arm64-v8a` |
| Internal storage | The full-stack installer checks for 1.5 GB free before unpacking. Allow additional space for projects, databases, and backups. |
| Android build host | JDK 17 or 21, Android SDK Platform 36, NDK `28.2.13676358`, Platform Tools |
| Full-stack packaging | Python 3.11+, Node.js 22+, npm, and Docker with Linux ARM64 support |
| Network | Required for initial dependency downloads, remote Git operations, cloud AI providers, and external tunnels |

## Interface Preview

### Samsung DeX workspace

![Wide workspace with project files, editor, terminal, and AI panel](docs/design/renders/verify-dex-ide.png)

### Phone workspace

<table>
<tr>
<th width="33%">Projects</th>
<th width="33%">Code editor</th>
<th width="33%">Database</th>
</tr>
<tr>
<td><img src="docs/design/renders/verify-phone-hub.png" alt="Create, import, or clone a project on Android"></td>
<td><img src="docs/design/renders/verify-phone-editor.png" alt="Editing a React component on a phone"></td>
<td><img src="docs/design/renders/verify-phone-db.png" alt="Inspecting a PostgreSQL table on a phone"></td>
</tr>
</table>

The screenshots show the Indonesian interface. [Browse more previews](docs/design/renders/) or open the [FigCraft design file](docs/design/narutama-ui-ux.figcraft).

## System Architecture

Narutama uses a single Android application module, `:app`. Kotlin manages project files, user actions, and process lifetimes. The full-stack APK bundles an ARM64 Linux filesystem. PRoot runs the selected web stack under the Android app's UID. Docker is only used on the build host.

### Runtime and request flow

```mermaid
flowchart TB
    subgraph Android["Android app · Kotlin and Jetpack Compose"]
        UI["Workspace UI"] --> Model["WorkspaceModel"]
        Model --> Store["ProjectStore"]
        Model --> Runtime["WorkspaceRuntime"]
        Store --> Files["Private project files"]
        UI --> Preview["Local preview"]
    end
    subgraph Guest["PRoot · ARM64 Linux userspace"]
        Launch["workspace/run.sh"] --> Gateway["Nginx · loopback"]
        Gateway -->|React| Vite["Vite"]
        Gateway -->|API| API["Express or Go"]
        Gateway -->|FastCGI| PHP["PHP-FPM · Laravel"]
        API --> DB[("PostgreSQL")]
        PHP --> DB
    end
    Files -.->|Mounted at /workspace| Launch
    Runtime -->|Starts| Launch
    Preview -->|HTTP| Gateway
```

The diagram shows the alternative full-stack routes. Each session starts the services required by the selected template. A React project uses Vite and an API server. Laravel uses PHP-FPM over a Unix socket. Both expose one local gateway URL to the preview.

### From source to a running project

```mermaid
flowchart LR
    subgraph Host["Build host"]
        Images["React and Laravel QA images"] --> Export["Export ARM64 rootfs"]
        Export --> Stage["Stage archive and SHA-256"]
        Packages["PRoot and BusyBox"] --> Stage
        Stage --> APK["Gradle APK"]
    end
    subgraph Device["Android device"]
        APK --> Check["Verify and unpack runtime"]
        Check --> Select["Create or open project"]
        Select --> Run["Start services"]
        Run --> Ready["Check gateway readiness"]
        Ready --> Preview["Open preview"]
    end
```

1. **Install the runtime.** [WorkspaceRuntime](app/src/main/java/id/narutama/webkit/WorkspaceRuntime.kt) checks the bundled archive against its SHA-256 manifest before extraction. Subsequent runs reuse the verified installation.
2. **Prepare the project.** [ProjectStore](app/src/main/java/id/narutama/webkit/ProjectStore.kt) keeps each project's source in `filesDir/projects/<uuid>/src`. PRoot binds that directory to `/workspace`. PostgreSQL stores its cluster under `/workspace/.narutama/postgres`, separate from temporary session files.
3. **Start services.** [WorkspaceModel](app/src/main/java/id/narutama/webkit/WorkspaceModel.kt) manages one active run. The [startup script](app/src/main/assets/workspace/run.sh) initializes the database when needed, applies migrations, starts application processes, and checks the gateway.
4. **Monitor and stop.** The UI enters the running state when the process sends the expected readiness token. The model monitors health, captures redacted logs, and removes temporary session files after the process exits.

### Preview and sharing boundaries

The default preview uses `http://127.0.0.1:<port>`. [HostingModel](app/src/main/java/id/narutama/webkit/HostingModel.kt) manages sharing separately from the local run.

| Mode | Request path | What to verify |
| --- | --- | --- |
| Local | Device preview → loopback gateway | Check startup, restart, and port cleanup. |
| LAN | Wi-Fi or Ethernet address → HTTP proxy → gateway | Use a trusted network. The verification code checks connectivity and does not authenticate ordinary requests. |
| Tailscale | VPN address → HTTP proxy → gateway | Test allowed and denied peers, then disconnect the VPN and check Wi-Fi exposure. |
| Cloudflare | Tunnel → Access token validation → gateway | Test identity restrictions, expiry, revocation, and connector shutdown with real clients. |

> **Use sample data for sharing tests.** The [Android entry point](hosting/demo/android-entry.mjs) forwards requests to the running application. The [local demo tests](hosting/demo/gate.test.mjs) exercise a read-only snapshot. Passing those tests does not establish that the live application is read-only.

## Key Capabilities

| Area | Features |
| --- | --- |
| Projects | Create from a template, import a ZIP archive, clone a Git repository, or export source files. |
| Editor and terminal | Edit multiple files, inspect service logs, and use a PTY terminal with VT/ANSI rendering. |
| Web development | Run React with Express, Laravel with PHP-FPM, or a frontend or backend separately. Go templates require an additional toolchain. |
| Data and APIs | Browse PostgreSQL tables, run queries, test HTTP requests, and exercise database backup and restore. |
| AI tools | Use API chat or add native CLI engines through a local payload or companion APKs. |
| Diagnostics | Inspect native execution, child processes, PTY behavior, storage, loopback networking, and bundled runtime checks. |

## Repository Structure

```text
app/
  build.gradle.kts                 Build profiles, payload detection, signing
  src/main/
    java/id/narutama/webkit/       Compose UI, project storage, runtime, hosting
    cpp/probe.c                    Native Android diagnostics
    assets/workspace/              Startup scripts and project assets
templates/
  react-express/                   React, Vite, Express, PostgreSQL, Nginx
  laravel-postgres/                Laravel, PHP-FPM, PostgreSQL, Nginx
hosting/demo/                      Node.js proxy, Access gate, and tests
tools/                             Runtime staging and CLI packaging
docs/
  design/                          Interface source and screenshots
  evidence/                        Device reports and validation history
```

## Building the APK

Run the following commands from the repository root. The examples use a POSIX shell and the macOS Android SDK location. Adjust the path for your host.

### 1. Build the diagnostic APK

```sh
# Example SDK path on macOS. Adjust for your host.
export ANDROID_HOME="$HOME/Library/Android/sdk"
export PATH="$ANDROID_HOME/platform-tools:$PATH"

./gradlew -PbaseBuild=true :app:assembleDebug
adb devices
```

Select a device from the ADB list. Replace the example serial if necessary.

```sh
export ANDROID_SERIAL=emulator-5554
adb install --no-incremental -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n id.narutama.webkit/.MainActivity
```

Open **Diagnostik → Jalankan diagnostik → Ekspor JSON** to run the available probes and export a report. Record the device model and APK hash alongside the report.

All profiles use `id.narutama.webkit`. If the installed app uses a different signing key, use a separate test device or back up projects and databases before replacing the installation.

### 2. Prepare PRoot

Use a new output directory for each staging command. The preparation script verifies the SHA-256 hashes of the Termux and Debian packages and records their origins in `assets/g0/lock.json`.

```sh
python3 tools/prepare_g0_proot.py app/build/g0-payload
```

For a PRoot-only smoke test, run `./gradlew -PbaseBuild=true -Pg0Payload=app/build/g0-payload :app:assembleDebug`. Continue below for the web IDE.

### 3. Package the full-stack runtime

The Laravel image extends the React image. Export the final image to include both templates in one APK.

```sh
npm --prefix hosting/demo ci
docker build --platform linux/arm64 -f templates/react-express/Dockerfile.qa \
  -t narutama-webkit-react-qa:0.1 templates/react-express
docker build --platform linux/arm64 -f templates/laravel-postgres/Dockerfile.qa \
  -t narutama-webkit-laravel-qa:0.1 templates/laravel-postgres

fixture_id=$(docker create --platform linux/arm64 narutama-webkit-laravel-qa:0.1)
docker export --output app/build/fullstack-rootfs.tar "$fixture_id"
docker rm "$fixture_id"
```

Stage the exported filesystem, build the APK, and install it on the selected device.

```sh
python3 tools/stage_g0_fullstack.py app/build/g0-payload \
  app/build/fullstack-rootfs.tar app/build/fullstack-payload
./gradlew -PbaseBuild=true -Pg0Payload=app/build/fullstack-payload :app:assembleDebug
adb install --no-incremental -r app/build/outputs/apk/debug/app-debug.apk
```

Open **Buat Proyek**, select a template, and press **Run**. Create a note in the preview. Stop the project, run it again, and confirm that the note is still present.

### 4. Select optional runtime components

`-PbaseBuild=true` disables automatic payload discovery while honoring explicit Gradle properties. Without that flag, Gradle checks `app/build/fullstack-payload`, `app/build/extracted-payload`, and `app/build/g0-payload` in order. It discovers CLI and binary assets independently.

Use explicit paths when comparing builds. Gradle's `clean` task removes payloads staged under `app/build/`.

| Gradle property | Input |
| --- | --- |
| `-Pg0Payload` | Runtime directory containing `assets/g0/lock.json` |
| `-PagentPayload` | CLI directory containing `assets/agents/inventory.json` |
| `-PgoToolchain` | Go toolchain archive for the React runtime |
| `-PcloudflaredBinary` | Cloudflare connector binary for the React runtime |

<details>
<summary><strong>Native AI CLI packaging</strong></summary>

Download the packages with SHA-256 verification using the NDK Clang executable.

```sh
python3 tools/bundle_agent_clis.py \
  --cache app/build/agent-cache \
  --clang "$ANDROID_HOME/ndk/28.2.13676358/toolchains/llvm/prebuilt/darwin-x86_64/bin/clang" \
  --output app/build/agent-payload
```

Alternatively, import an existing Narutama Android DevKit payload into a fresh output directory.

```sh
python3 tools/bundle_agent_clis.py \
  --from-devkit-payload ~/Downloads/narutama-arm64-payload \
  --output app/build/agent-payload
```

Add `-PagentPayload=app/build/agent-payload` to the Gradle command. Use the packaging script's `--runtime-only` option to install CLI engines separately as companion APKs. Run `python3 tools/bundle_agent_clis.py --help` for all options.

</details>

## Verification and Release Signing

After staging the full-stack payload, run the demo tests and build a release candidate.

```sh
npm --prefix hosting/demo test
./gradlew -PbaseBuild=true -Pg0Payload=app/build/fullstack-payload \
  :app:test :app:lintRelease :app:assembleRelease
```

Review the [Gradle configuration](app/build.gradle.kts) and the generated report at `app/build/reports/lint-results-release.html`. A Gradle test task marked `NO-SOURCE` executed no unit tests.

The default output is `app/build/outputs/apk/release/app-release-unsigned.apk`. To produce a signed `app-release.apk`, supply the following environment variables through your secret manager before running Gradle.

| Variable | Purpose |
| --- | --- |
| `NARUTAMA_KEYSTORE` | Keystore path |
| `NARUTAMA_STORE_PASSWORD` | Keystore password |
| `NARUTAMA_KEY_ALIAS` | Signing key alias |
| `NARUTAMA_KEY_PASSWORD` | Signing key password |

Use a lab key for internal testing. Before distribution, review runtime and CLI redistribution terms, binary provenance, and companion APK installation permissions. Record the signed APK's SHA-256 and test that exact artifact.

## Production Readiness

The [emulator report](docs/evidence/g0.md) and [Galaxy S23 Ultra screenshot](docs/evidence/g0-s23-ultra.png) show nine passing diagnostics on earlier lab builds. Hosting and lifecycle tests are outside those nine checks.

The December 18 build completed with 33 lint warnings and no lint errors. Android unit tests reported `NO-SOURCE`. On Node.js 26.4.0, the demo revocation test failed with `ECONNRESET` in five of ten repeat runs. Verify both active socket closure and rejection of new connections.

| Acceptance scenario | Evidence still needed |
| --- | --- |
| R1 · Clean install | Run both templates, disconnect the internet, and restart each project offline. |
| R2 · Project import | Check consent before running scripts and recover from port conflicts and invalid configuration without losing files. |
| R3 · Recovery | Back up three records, restore to a new location, verify the records, and test rollback. |
| R4 · Private network | Test cross-network Tailscale access and confirm Wi-Fi remains closed after VPN loss. |
| R5 · Client demo | Exercise authorized and anonymous access, revocation during an active session, and automatic expiry. |
| R6 · Forced shutdown | Reopen the app and inspect ports, data integrity, sharing state, and orphaned processes. |

The performance targets are a p95 warm start of 15 seconds or less per template and a p95 React refresh of 2 seconds or less, each measured over 30 trials. For screen-off hosting, sample client responses every 30 seconds for 30 minutes. Store results with the OS version, APK and template hashes, runtime versions, and power conditions in [docs/evidence](docs/evidence/).

## Documentation

The supporting specifications and lab reports are in Indonesian.

- [Product requirements and release criteria](prd.md)
- [Full-stack architecture and hosting design](architecture.md)
- [React and Express template](templates/react-express/README.md)
- [Laravel and PostgreSQL template](templates/laravel-postgres/README.md)
- [Client Demo snapshot gate](hosting/demo/README.md)
- [Device validation and build evidence](docs/evidence/g0.md)

## License and Attribution

Copyright 2026 Ramdan Septiawan. Narutama Web DevKit is licensed under the [Apache License 2.0](LICENSE) unless otherwise specified. See [NOTICE](NOTICE) for attribution.

The [Laravel template](templates/laravel-postgres/LICENSE) retains its MIT license. Third-party libraries, runtime payloads, and optional CLI engines have separate terms. Review the [third-party notices](THIRD_PARTY_NOTICES.md) before distributing an APK.
