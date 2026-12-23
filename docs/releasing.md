# Releasing

- The squash commit's type decides whether a merge to `main` publishes ([.releaserc.json](../.releaserc.json)), from the `release` job in [ci.yml](../.github/workflows/ci.yml). Every merge must be releasable.
- A squash-merged `Revert "…"` commit publishes a patch release even when it reverts a `docs:` commit, and Maven Central never removes a published release.
- semantic-release pushes the tag before publishing. Never delete or re-push a `v*` tag: it would cut the same version again, and Central rejects a re-upload.
- If a publish or GitHub release fails, finish it from `main`. If the Central Portal still shows the deployment as publishing, wait first.

  ```bash
  gh workflow run ci.yml --repo putdotio/putio-sdk-kotlin --ref main -f recover_version=X.Y.Z
  ```

- Keep the `release` environment's deployment rule limited to `main`, and the "Protect v\* release tags" ruleset limited to org admins and the release GitHub App. The release job runs `main`'s build scripts with publishing credentials.
- `SIGNING_KEY_ID` is the PGP key ID's last eight hex characters, and `SIGNING_KEY` is `gpg --armor --export-secret-keys <id>`.
- When rotating the signing key, publish the public key to `keyserver.ubuntu.com`, or Central rejects the signature.
