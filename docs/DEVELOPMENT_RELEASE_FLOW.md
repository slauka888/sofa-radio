# Sofa Radio: development, test and release flow

This document defines how source changes, CI tests, preview installs, and stable releases relate. The goal is one installed Sofa Radio app that can receive both preview and stable updates without users maintaining two app copies.

## 1. Source visibility is not release visibility

The source repository `slauka888/sofa-radio` is public. Therefore:
- Source files, branches, commits, tags, and pull-request diffs are publicly readable.
- A draft pull request is still public. “Draft” means work-in-progress and not mergeable; it is not a privacy setting.
- GitHub Actions artifacts require a signed-in user with repository read access. Because this repository is public, workflow artifacts are not a private distribution channel.
- Do not place credentials, signing keys, private diagnostics, personal data, or confidential material in this repository or its CI artifacts.

References:
- [GitHub: pull requests and draft status](https://docs.github.com/en/pull-requests/reference/pull-requests)
- [GitHub: downloading workflow artifacts](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/download-workflow-artifacts)

## 2. Three separate lanes

| Lane | Trigger/source | Output | Who should install it |
|---|---|---|---|
| Development | Feature branch and draft PR | Public source diff and PR CI results | Nobody as a normal app update |
| CI validation | Pull request workflow | Debug APK plus test reports and emulator screenshots | CI/emulators; not an update for the installed release |
| Stable release | Approved commit on `main`, tagged `vX.Y.Z` | Production-signed APK attached to a GitHub Release | Normal users and the owner's stable installation |

A green CI run means the tested source built and passed the listed automated checks. It does not publish a release, change `main`, or update the app already installed on a TV.

## 3. Current repository/release facts

- Repository visibility: public.
- Default branch: `main`.
- Latest stable release: `v0.5.0`.
- `v0.5.0` was built by the release workflow, and the run verified:
  - application ID: `com.sofaradio.tv`;
  - version code: `5000`;
  - version name: `0.5.0`;
  - production signer SHA-256: `9B:E6:52:00:44:BB:98:D8:C1:34:3C:6C:C2:BB:D8:86:7D:97:C7:20:63:6E:EA:56:7B:9E:FB:F1:62:51:83:31`.
- Current development PR #1 is a public draft and is not merged: [PR #1](https://github.com/slauka888/sofa-radio/pull/1).
- Latest passing CI run at the time of writing is [run #160](https://github.com/slauka888/sofa-radio/actions/runs/52591239401), which includes TV and phone emulator jobs.
- Current CI debug APK is signed with the debug signing key. It is not signed with the production release certificate and must not be offered as an in-place update to the installed v0.5.0 app.
- The branch currently contains project memory in `AGENTS.md`; it becomes part of `main` only after an approved merge.

## 4. The existing in-app updater

The TV home screen already has a `Проверить обновление` action. It is implemented by `AppUpdateHelper.java` and:
1. queries GitHub's latest published stable release;
2. compares the published numeric version with the installed version;
3. downloads the stable asset `sofa-radio.apk`;
4. opens Android's system package installer.

The user confirms installation in Android. The app does not silently install an APK.

Important limitations:
- It checks only GitHub's latest published stable release endpoint.
- It ignores draft PRs, CI artifacts, and pre-releases.
- It always downloads the latest stable release asset.
- There is no selectable preview/beta update channel yet.

So the installed v0.5.0 app can use this button for a future stable release, but it cannot update itself from the current feature branch or CI debug artifact.

## 5. One installed app: Android update requirements

Keep the same package ID, `com.sofaradio.tv`, for stable and preview builds. Do not create a separate beta app package.

Android accepts an in-place update when the package/application ID matches, the signing certificate matches (or a valid signing-key rotation proof exists), and the new version code is not lower than the installed one. Our policy should be stricter: each preview and stable APK must use a strictly greater version code than the previous installed build.

Official Android references:
- [How Android app updates work](https://developer.android.com/google/play/app-updates)
- [Android app signing](https://developer.android.com/studio/publish/app-signing)

Consequences:
- The debug APK from the ordinary PR workflow is for automation, not for updating v0.5.0.
- A preview APK that must install over v0.5.0 has to use the same production signing certificate.
- The production signing key must never be exposed to pull-request builds or to arbitrary branch-controlled Gradle scripts.
- If preview builds advance the version code, the eventual stable release must use a still-higher code. The current release workflow only supports stable `vMAJOR.MINOR.PATCH` tags; it does not yet implement safe pre-release versioning.

## 6. Required preview channel design (not implemented yet)

The intended experience is:
- Install Sofa Radio once.
- In the existing update screen, choose either **Stable** or **Test/Preview**.
- Stable checks the latest published stable release.
- Test/Preview checks the latest approved pre-release APK.
- Both channels install over the same application, retain app data, and use the same production signing identity.
- The user still confirms installation in Android's package installer.

Required engineering safeguards before enabling this:
1. Keep PR CI unprivileged: no production signing secrets in `pull_request` jobs.
2. Run all build, lint, unit, and TV/phone emulator checks before a preview can be signed.
3. Use a separately protected, explicitly owner-approved signing stage. Prefer signing a prebuilt, hash-verified APK with a narrowly scoped signing step; do not execute arbitrary branch-controlled build scripts while release secrets are available.
4. Verify package ID, version name/code, APK signature, expected certificate fingerprint, and SHA-256 before publication.
5. Publish previews as clearly marked pre-releases, not as stable releases. Because this source repository is public, a GitHub pre-release and its APK are public too.
6. Ensure version codes are globally monotonic across preview and stable channels. The stable release that replaces a preview must have a greater code.
7. Update `AppUpdateHelper` with an explicit channel selector, safe parsing of the corresponding release metadata, asset URL and checksum validation, clear installed/available version labels, cancellation/error handling, and tests.
8. Never claim silent installation. Android's package installer and the user's unknown-app-source permission/confirmation remain part of the flow.

Do not enable production-key preview publishing until the owner explicitly approves the channel and the protected signing design is in place.

## 7. Stable release safeguards

- The stable release workflow is `.github/workflows/release-android.yml`.
- It is triggered by a `v*` tag or manual `workflow_dispatch`, uses private GitHub Actions signing secrets, verifies the expected production certificate, and publishes a GitHub Release.
- A stable release must only be created from a commit already on `main`.
- The feature-branch copy of the workflow now checks that manual dispatch is on `main` and that a pushed tag points to a commit reachable from `main`. This protection takes effect on the default branch only after the approved PR is merged.
- At the last check, GitHub reported `main` as unprotected and the repository had no rulesets. Configure branch protection separately in GitHub: require pull requests and passing CI checks, and block force-push/deletion. Do not assume the draft PR alone prevents direct pushes to `main`.
- Never merge, tag, sign, or publish without explicit owner approval.

## 8. Current next work

1. Keep feature development and CI validation on the development branch.
2. Finish and test the preview signing/distribution lane before asking the owner to install a preview.
3. Add a selectable stable/preview channel to the existing update UI; don't make the user sideload different APKs or maintain two installed apps.
4. Enforce version-code monotonicity and test stable-to-preview, preview-to-preview, and preview-to-stable update paths without uninstalling or losing data.
5. Keep `AGENTS.md` and this document current as new implementation and test evidence is added.
