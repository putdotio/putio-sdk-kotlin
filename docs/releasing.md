# Releasing

On pushes to `main`, [Wax](../wax.json) reads Conventional Commits
since the last immutable release and plans the next `v` tag. When there is a
version to publish, [CI](../.github/workflows/ci.yml) first checks the Kotlin SDK
and compiles the Android clients on that commit. Pull requests skip the Android
build and the Kotlin 2.3 consumer. A `fix:` or
`perf:` publishes a patch, `feat:` a minor version and a breaking change a major
version. Published versions stay on Maven Central.

Before switching on Wax, require verified commit signatures on `main` and
`v*` tags. Allow new tags so the workflow token can create them. Block tag
updates and deletions, with no bypasses.

Gradle stages the versioned JARs, POM and module metadata without credentials.
A separate job signs all five files. CI attests the ZIP and checksum, then Wax
publishes them to GitHub. The Central job downloads that immutable ZIP and
checks its release signature, source commit and provenance before uploading it.
The Maven coordinate remains `io.put:putio-sdk-kotlin`.

## Recovery

- If GitHub publication stops, preserve the original run and its artifacts.
  Follow the [Wax recovery guide](https://github.com/uinaf/.github#recover-a-workflow-release).
  Never move a tag or replace a draft.
- If Central upload stops, check the deployment ID in the job log and inspect
  the [Central Portal](https://central.sonatype.com/publishing/deployments).
  Check every run for this version, including queued runs. Wait if a deployment
  is pending, validating, validated or publishing. If an upload timed out before
  returning an ID and you cannot establish its outcome, stop and resolve it
  with Central. A rerun can upload only if all earlier attempts skipped the
  Central job. Otherwise it can only confirm an existing publication.
- Dispatch CI on `main` with `recover_version=X.Y.Z` alone to check publication.
  The job fails if it cannot confirm publication. Central's published check
  cannot rule out pending deployments, and the status API needs a deployment
  ID. A fresh dispatch has no attempt history from other runs.
- Only after confirming the version is absent, no deployment is active and
  no other upload is queued, repeat the exact version in both fields. This
  authorizes uploading the original verified GitHub release ZIP without
  rebuilding or signing again. A mistaken or stale confirmation can still
  duplicate an upload. Never queue multiple recoveries.

  ```bash
  gh workflow run ci.yml --repo putdotio/putio-sdk-kotlin --ref main \
    -f recover_version=X.Y.Z -f confirm_absent_version=X.Y.Z
  ```

## Credentials

Restrict the `release` environment to `main`. The signing step uses
`SIGNING_KEY_ID` (the last eight hex characters of the PGP key ID),
`SIGNING_KEY` (the armored secret key) and `SIGNING_PASSWORD`. When rotating
the key, publish the public key to `keyserver.ubuntu.com` before use.
Only the upload step reads `MAVEN_CENTRAL_USERNAME` and `MAVEN_CENTRAL_PASSWORD`.
