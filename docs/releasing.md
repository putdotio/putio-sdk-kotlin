# Releasing

[CI](../.github/workflows/ci.yml) checks the Kotlin SDK and compiles the Android
clients. On pushes to `main`, [Wax](../wax.json) reads Conventional Commits
since the last immutable release and plans the next `v` tag. A `fix:` or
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
  Wait for pending deployments. A rerun can upload only if all earlier attempts
  skipped the Central job. Otherwise it can only confirm an existing publication.
- Only if no deployment is active and the version is absent, run recovery
  from `main` with the version of the immutable GitHub bundle. This reuses
  the signed files without rebuilding or signing again:

  ```bash
  gh workflow run ci.yml --repo putdotio/putio-sdk-kotlin --ref main -f recover_version=X.Y.Z
  ```

## Credentials

Restrict the `release` environment to `main`. The signing step uses
`SIGNING_KEY_ID` (the last eight hex characters of the PGP key ID),
`SIGNING_KEY` (the armored secret key) and `SIGNING_PASSWORD`. When rotating
the key, publish the public key to `keyserver.ubuntu.com` before use.
Only the upload step reads `MAVEN_CENTRAL_USERNAME` and `MAVEN_CENTRAL_PASSWORD`.
