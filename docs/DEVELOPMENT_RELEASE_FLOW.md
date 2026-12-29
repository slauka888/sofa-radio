# Sofa Radio: development, test and release flow

This document is the durable contract for how source changes, CI tests, preview installs, and stable releases relate. The goal is one installed Sofa Radio app that can receive preview and stable updates without maintaining two app copies.

## 1. Source visibility is not release visibility

The source repository `slauka888/sofa-radio` is public:
- Source files, branches, commits, pull-request diffs, tags, and code are publicly readable.
- A draft PR is not private; it means work-in-progress and not mergeable until marked ready.
- GitHub Actions artifacts in this public repository are available to repository readers after sign-in.
- Never put signing keys, passwords, tokens, private diagnostics, personal data, or confidential material in source, PRs, logs, or public artifacts.

## 2. Three lanes

| Lane | Trigger/source | Output | Who installs it |
|---|---|---|---|
| Development | Feature branch and draft PR | Public source diff and PR CI | Nobody as a normal app update |
| CI validation | Successful PR workflow | Debug APK for emulators plus an unsigned preview candidate | CI only; not an installable update |
| Test channel | Explicit dispatch from `main`, successful exact-head PR CI, protected environment approval | Production-signed GitHub pre-release APK | Owner/testers using the in-app Test channel |
| Stable channel | Approved source on `main`, stable version tag, protected environment approval | Production-signed GitHub Release APK | Normal users using the Stable channel |

CI success does not publish a release, change `main`, sign an APK, or update the installed television.

## 3. One installed Sofa Radio

Both channels use the same:
- `applicationId`: `com.sofaradio.tv`;
- production signing certificate as stable `v0.5.0`;
- application data and app identity.

The in-app updater offers **Stable** and **Test**. Test checks the latest published GitHub pre-release; Stable checks the latest published stable GitHub Release. The updater validates the APK's published SHA-256 digest before passing the file to Android's package installer. Android still asks the user to confirm the update; the app never installs silently.

The updater does not use draft PRs or raw CI artifacts as app updates. Only a signed, published pre-release appears in Test.

The current PR changes CI/signing workflows, so its own PR CI run is intentionally not eligible for the signer. After PR #1 is approved and merged, run Android CI on `main`, then dispatch the preview signer using that successful main-branch run ID. Later feature PRs that do not modify CI/signing workflow files may be signed from their successful exact-head PR CI run after manual Environment approval.

## 4. Version-code policy

The current stable release `v0.5.0` has:
- package `com.sofaradio.tv`;
- versionCode `5000`;
- versionName `0.5.0`;
- production signer SHA-256 `9B:E6:52:00:44:BB:98:D8:C1:34:3C:6C:C2:BB:D8:86:7D:97:C7:20:63:6E:EA:56:7B:9E:FB:F1:62:51:83:31`.

For new releases, reserve build numbers using:

`versionCode = major × 1,000,000,000 + minor × 1,000,000 + patch × 10,000 + build`

Preview builds use build numbers 1..9998 (currently named `0.6.0-preview.N`). Stable uses build 9999. This ensures the stable release for a given base version is greater than every preview of that version. The formula rejects Android version codes above 2,100,000,000.

The ordinary CI job produces:
- a debug APK for TV/phone emulator tests;
- a separate unsigned preview APK with its version and SHA-256 metadata.

Neither artifact is a user-installable update.

## 5. Protected preview signing

`.github/workflows/preview-sign.yml` can be dispatched only from `main`. It accepts a CI run ID and verifies:
1. The run belongs to this repository and is the Android CI workflow.
2. The run is a completed successful `pull_request` run.
3. The PR is open, marked ready for review (not draft), targets `main`, and its current head SHA equals the tested run's head SHA.
4. The pre-release tag for that run does not already exist.
5. The downloaded unsigned artifact's run ID, source SHA, version, versionCode, and SHA-256 match the validated run.
6. The package ID, versionName and versionCode match the expected values.
7. The signed APK certificate matches the existing production certificate.

Only after these checks does the workflow sign the prebuilt APK and publish it as a GitHub pre-release. It accepts successful `push` or `workflow_dispatch` CI runs from `main` for this bootstrap case; feature-branch workflow changes cannot self-certify their own tests. The signing job does not check out or run scripts from the PR branch; PR code is treated only as APK input. The production key is exposed only to a job referencing the protected `sofa-radio-signing` Environment.

## 6. Required one-time GitHub settings

Before using either signing workflow:

1. Open repository Settings → Environments and create `sofa-radio-signing`.
2. Add the repository owner as a **Required reviewer**. Do not enable self-review prevention if the owner is the only reviewer and must approve their own workflow dispatch.
3. Restrict deployment branches/tags to `main` and stable `v*` tags using the environment's deployment branch/tag rules.
4. Add the Environment variable `SOFA_SIGNING_ENVIRONMENT_READY` with the exact value `true`. Only do this after the required reviewer and deployment branch/tag restrictions are saved.
5. Copy the current production signing values into Environment secrets with these new names:
   - `SOFA_SIGNING_KEYSTORE_BASE64`
   - `SOFA_SIGNING_STORE_PASSWORD`
   - `SOFA_SIGNING_KEY_ALIAS`
   - `SOFA_SIGNING_KEY_PASSWORD`
6. Delete the old repository-level secrets `SOFA_RELEASE_KEYSTORE_BASE64`, `SOFA_RELEASE_STORE_PASSWORD`, `SOFA_RELEASE_KEY_ALIAS`, and `SOFA_RELEASE_KEY_PASSWORD`. The workflows no longer read those names, so they cannot silently fall back to the old repository-level copies.
7. Configure Settings → Branches → `main`: require pull requests, require the Android CI checks, and block force-push and branch deletion.

GitHub environments can require human approval and keep Environment secrets unavailable until approval. On GitHub Free, required reviewers and Environment secrets are available for public repositories. See [GitHub deployment environments](https://docs.github.com/en/actions/reference/workflows-and-actions/deployments-and-environments) and [managing environments](https://docs.github.com/en/actions/how-tos/deploy/configure-and-manage-deployments/manage-environments).

Both workflows fail closed unless the Environment variable is exactly `true` and all four Environment secrets exist. Until the Environment and secret migration are complete, do not run preview signing or stable release publishing. Existing repository-level secrets must be deleted manually; this repository connector cannot read or move secret values.

## 7. Stable release

`.github/workflows/release-android.yml`:
- runs only for tags that point to commits already reachable from `main`, or manual dispatch from `main`;
- uses the same `sofa-radio-signing` Environment and production key;
- computes a stable versionCode with build number 9999;
- verifies package metadata and the production certificate;
- attaches `sofa-radio.apk` to the GitHub stable Release.

A final stable release for `0.6.0` will have versionCode `6009999`, greater than all `0.6.0-preview.N` builds. The existing stable `v0.5.0` remains unchanged until an explicitly approved future release. After publishing stable `v0.6.0`, move `PREVIEW_BASE_VERSION` in the CI and preview signer workflows to the next planned version before creating another preview; never publish previews with the same base version that is already stable.

Switching from a newer preview back to an older stable version is not an in-place update because Android rejects lower version codes. The Stable channel will be able to replace a preview once a newer stable version with a greater code is published. Users should not uninstall as the normal update path.

## 8. Verified state and honest limits

- The last known stable release is `v0.5.0`.
- PR #1 remains a public draft and is not merged.
- Full CI run #165 (`52599972195`) on `20f3da1` passed build/lint/unit tests, controller visuals, Android TV and phone emulator previews.
- Latest run #167 (`52600250851`) on `94544c9` passed build/lint/unit tests, preview candidate creation/upload, debug APK, and controller visuals; TV/phone emulator jobs were still running at the last status check. Recheck before treating that exact head as fully emulator-verified.
- TV emulator uses `-noaudio`: it verifies navigation and rendering, not actual audio-reactive behaviour on physical TV hardware.
- The in-app updater still opens Android's installer; the user must confirm, and some devices require the one-time “install unknown apps” permission.
- The Environment and secret migration described above is a manual owner action and must be verified before protected signing is used.
