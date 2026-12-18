# Third-party notices

The repository's [Apache License 2.0](LICENSE) covers original Narutama Web DevKit material unless a more specific license applies. The following components have separate provenance or license terms.

## Files in this repository

| Component | License and attribution |
| --- | --- |
| [Narutama Android DevKit](https://github.com/ramdanseptiawan/narutama-android-devkit) | Apache-2.0, Copyright 2026 Ramdan Septiawan. See [NOTICE](NOTICE). |
| [Gradle Wrapper](https://github.com/gradle/gradle/tree/v4.6.0) | Apache-2.0, Gradle authors. The wrapper JAR identifies itself as 4.6. The [wrapper configuration](gradle/wrapper/gradle-wrapper.properties) selects Gradle 9.1.0. |
| [Laravel notes template](templates/laravel-postgres/) | [MIT](templates/laravel-postgres/LICENSE), as declared in [composer.json](templates/laravel-postgres/composer.json). The template uses the [Laravel application skeleton](https://github.com/laravel/laravel). |
| [lib/pq v1.10.9](app/src/main/assets/workspace/react-go/backend/vendor/github.com/lib/pq/) | [MIT](app/src/main/assets/workspace/react-go/backend/vendor/github.com/lib/pq/LICENSE.md), pq contributors and Blake Mizerany. The [SCRAM implementation](app/src/main/assets/workspace/react-go/backend/vendor/github.com/lib/pq/scram/scram.go) carries Gustavo Niemeyer's own copyright and redistribution terms. |

## Dependencies and optional payloads

- [Android dependencies](app/build.gradle.kts) include [Sora Editor](https://github.com/Rosemoe/sora-editor) 0.24.4, whose Maven metadata declares LGPL 2.1. Review its [license](https://www.gnu.org/licenses/old-licenses/lgpl-2.1.html) when distributing APKs.
- Node.js and PHP dependencies retain their package licenses. See the lockfiles for [Client Demo](hosting/demo/package-lock.json), [React](templates/react-express/frontend/package-lock.json), [Express](templates/react-express/backend/package-lock.json), and [Laravel](templates/laravel-postgres/composer.lock).
- The [PRoot staging script](tools/prepare_g0_proot.py), [Linux filesystem packager](tools/stage_g0_fullstack.py), and [agent bundler](tools/bundle_agent_clis.py) prepare separate runtime payloads. These include or can load software from Termux, Debian, and third-party CLI providers.

This source inventory does not cover every binary in a custom APK. Before redistributing a build, inventory its exact payloads, include applicable license texts and notices, and check source availability and redistribution requirements for each component.
