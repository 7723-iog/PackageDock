# Third-party licenses

## Project license

PackageDock is licensed under GNU AGPL-3.0-or-later. See `LICENSE`.

## Adapted upstream source

- **YunX（云析）** — AGPL-3.0-or-later — https://github.com/CYQawa/YunX
  - Copyright (C) 2026 CYQawa and contributors.
  - Embedded chunk transport (`ChunkDownloader`, `HttpRangePolicy`), download scheduling budgets, link-recognition and netdisk parsing code are adapted under the same license. See `docs/UPSTREAM.md` and `LICENSE`.

## Planned/runtime dependencies

The Gradle dependency graph is the authoritative list. Direct dependencies currently include:

- AndroidX Core KTX, Lifecycle, Activity Compose, WebKit — Apache-2.0
- Jetpack Compose UI, Material 3, Material Icons — Apache-2.0
- AndroidX Room (runtime, KTX, compiler) — Apache-2.0
- Kotlin standard library, kotlinx.coroutines, kotlinx-coroutines-test — Apache-2.0
- OkHttp and MockWebServer (tests) — Apache-2.0
- org.json (JVM tests) — JSON License (public domain-style “shall be used for Good, not Evil” terms)
- AndroidX Test Ext JUnit, Test Runner, Espresso, Compose UI Test — Apache-2.0
- JUnit 4 — Eclipse Public License 1.0
- Gradle wrapper and Android Gradle Plugin — Apache-2.0
