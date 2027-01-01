# Contributing

## Setup

Install a Java runtime from [.java-version](./.java-version) and Node from the
`engines` field in [package.json](./package.json) (for `oxfmt`).

## Checks

```bash
./gradlew verify            # local and CI gate
./gradlew test              # unit suite only
./gradlew putemuTest        # opt-in, offline; needs putemu on PATH (minimum checked in Putemu.kt)
./gradlew liveTest          # opt-in, real put.io API; excludes error-path probes
./gradlew liveErrorPathTest # opt-in live tests that intentionally trigger 4xx responses
```

- `./gradlew spotlessApply` fixes ktlint findings.
- `npx --yes oxfmt@<version> '**/*.md'` fixes Markdown findings, with the version pinned in [package.json](./package.json).
- `./gradlew apiDump` updates [api/putio-sdk-kotlin.api](./api/putio-sdk-kotlin.api) after intentional public API changes.
- The coverage floor and task graph live in [build.gradle.kts](./build.gradle.kts).
- [CI](./.github/workflows/ci.yml) also checks relative Markdown links and anchors, which `verify` does not.

`putemuTest` starts a fresh [putemu](https://github.com/putdotio/homebrew-tap/releases/tag/putemu-v0.11.0)
on loopback for each test. The minimum version is enforced in
[Putemu.kt](./src/liveTest/kotlin/io/putdotio/sdk/live/Putemu.kt). It ignores
live credentials and `.env` files.

## Live environment

The live suite reads the variables in [.env.example](./.env.example) from the
environment first, then `.env.local` and `.env`; aliases and the optional
`PUTIO_BASE_URL` are in
[LiveSupport.kt](./src/liveTest/kotlin/io/putdotio/sdk/live/LiveSupport.kt).
`PUTIO_PLAYBACK_FIXTURE_ID` must be an owned, converted video with sidecar
subtitles on that account.

Pass credentials through the environment or copy `.env.example` to the
gitignored `.env.local` before running `./gradlew liveTest`.

## Live safety rules

Live tests hit a real put.io account. Tests in
[src/liveTest](./src/liveTest/kotlin/io/putdotio/sdk/live) may only:

- run read-only probes
- mutate settings reversibly, with cleanup
- create disposable files and trash entries, with cleanup
- add disposable transfers, app config keys, and device-linked OAuth tokens,
  then remove exactly the ones they created

They must never:

- run destructive account mutations
- mutate `use_start_from`; disabling it clears every saved resume position
- send IFTTT events without a dedicated non-production target
- clear history or empty trash
- mutate anything without cleanup
