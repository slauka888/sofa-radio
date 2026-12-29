# Android release signing and publishing

The signed public APKs `v0.3.0`, `v0.4.0` and `v0.5.0` have been published. The next planned release is `v0.6.0`. Every public APK must use the same permanent signing key so Android accepts it as an in-place update and preserves the TV's local music, room token and saved queue.

## Permanent signing key

A permanent Sofa Radio keystore was generated for the project. Keep at least two secure backups outside the Git repository. Never commit the keystore or share its passwords. Do not generate a replacement key: a different certificate will prevent in-place updates and will no longer match the published App Links fingerprint.

The successful `v0.3.0` release workflow completed secret validation and the certificate-fingerprint check. This confirms the release signing setup was usable when that release was built. The four repository Actions secrets used by the workflow are:

- `SOFA_RELEASE_KEYSTORE_BASE64`
- `SOFA_RELEASE_STORE_PASSWORD`
- `SOFA_RELEASE_KEY_ALIAS` (value: `sofa-radio`)
- `SOFA_RELEASE_KEY_PASSWORD`

Do not change or remove them between releases. If a future release fails at the signing-secret step, check **Settings → Secrets and variables → Actions** and restore the values from the secure setup backup.

## Publish v0.6.0

1. Open **Actions → Publish Sofa Radio Android APK** in the `slauka888/sofa-radio` repository.
2. Select **Run workflow** on branch `main`.
3. Keep the default release tag `v0.6.0`, then start the workflow.
4. Wait for the workflow to finish successfully. It runs the protocol unit tests and release Lint, builds a signed APK, verifies the certificate fingerprint, package name and version, then attaches `sofa-radio.apk` to the GitHub Release.

The release workflow can also be triggered by pushing a semantic-version tag such as `v0.6.0`.

The stable direct install URL is:

`https://github.com/slauka888/sofa-radio/releases/latest/download/sofa-radio.apk`

The TV's universal QR landing page uses this stable URL. The stable link now serves `v0.5.0`; future releases continue to use the same URL.

## Updating an installed app

- A phone/TV already running signed public release `v0.4.0` can install `v0.5.0` as an update, provided the permanent key remains unchanged. The release workflow checked the APK fingerprint and published `v0.5.0` on December 29, 2026.
- A debug APK uses a different signing key. Android may refuse to update it with the public release. Uninstalling a debug build removes that app's private files, including any music and saved queue; do not uninstall without preserving anything important first.
- After the first signed public install, future releases with the same key should update in place.
