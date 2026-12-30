# AGENTS.md — Sofa Radio project handoff

This file is the durable project memory for every contributor and future AI session. Read it before changing code. Update it in the same branch whenever architecture, workflow, product decisions, test evidence, or known gaps materially change. Do not rely on chat history alone.

## Product intent
Sofa Radio is a local-first shared-room music player. An Android TV is the room host and owns playback and the shared queue; Android phones are remote controllers. The project is evolving toward optional shared-room karaoke and TV music visualizations. Keep features staged and honest: never present a prototype/status indicator as working live microphone streaming or production karaoke.

## Non-negotiable workflow
- Work on the existing development branch `ux/phone-controller-compact-sheet` unless the owner explicitly requests otherwise.
- Never merge a PR, modify `main`, publish a release, sign/distribute an APK, or change stable distribution without explicit owner approval.
- Before writing commits, fetch the latest branch ref and use compare-and-swap (`expected_sha`) updates. Never force-push.
- Inspect CI job summaries, logs, and generated artifacts after every meaningful commit. A green APK build alone is not a passing TV/phone test.
- Report exact evidence. Distinguish build, unit, browser visual, emulator, and physical-device tests. Never claim physical-device validation unless performed.
- Prefer small, reviewable commits. Keep assertions strict; do not hide a failure by weakening a test.
- When an implementation/test attempt fails, record the actual root cause and corrected approach here so future sessions do not repeat it.
- Before finishing, update this file and `docs/DEVELOPMENT_RELEASE_FLOW.md` when release/update workflow or project operating rules change.

## Repository visibility and collaboration
- The canonical source repository is public: `slauka888/sofa-radio`. All branches, commits, pull-request diffs, and source files are publicly readable.
- A draft PR is not private. Draft means work-in-progress and not mergeable until marked ready; it does not hide the branch or its code.
- GitHub Actions artifacts require repository read access; in a public repository, anyone can read the repository and obtain public workflow artifacts after signing in.
- Never put signing keys, passwords, tokens, private diagnostic archives, personal data, or other secrets in source, docs, PR comments, logs, or public artifacts.
- Current repository state at the last check: `main` is not protected (`protected=false`) and the repository has no rulesets. The workflow instructions in this file are not a technical substitute for branch protection. Configure `main` in GitHub to require PRs and passing checks, and to block force-push/deletion.
- See `docs/DEVELOPMENT_RELEASE_FLOW.md` for the source/test/release distinction and the one-installed-app update policy.

## Architecture map
- One Android application/APK serves both TV and phone. `MainActivity` hosts the TV UI; non-TV devices route to `PhoneControllerActivity`.
- `RoomHostService` owns TV playback and queue. `LocalRoomServer` serves the phone controller page and local WebSocket/HTTP endpoints.
- Phone controller web UI: `android/app/src/main/assets/controller.html`; native phone activity: `PhoneControllerActivity.java`.
- Transport protocol validation: `RoomProtocolUtils`. Keep command allowlists explicit and test protocol changes.
- TV visualizer: `VisualizerActivity`; custom audio-reactive drawing and preset store are in visualizer-related Java classes. It must analyze the TV player's audio session, not the room microphone.
- App updates: `AppUpdateHelper.java` is currently user-initiated and checks only the latest published stable GitHub Release. It does not inspect draft PRs, CI artifacts, or prereleases.
- Diagnostics: `DiagnosticsLog.java`, `DiagnosticsReceiverDiscovery.java`, `docs/DIAGNOSTICS_GITHUB.md`, and `tools/github_diagnostics.py`.
- Main TV UI is programmatic Android Views. Preserve D-pad/focus navigation and accessibility labels.
- CI workflow: `.github/workflows/android-build.yml`. It builds/lints/tests, checks responsive phone UI, and boots TV/phone emulators with screenshot artifacts.
- Stable APK workflow: `.github/workflows/release-android.yml`. It uses private GitHub Actions signing secrets and validates the release certificate before publishing.

## Product/security constraints
- Local-first: playback, room state, control, and media remain on the home LAN. Do not add cloud accounts, relay, analytics, or telemetry by default.
- Diagnostics are local, bounded, privacy-filtered JSONL. Never log IPs, auth tokens, track titles, filenames, raw audio, or personal identifiers. Upload is explicit and user-initiated.
- A user may export diagnostics to a user-controlled receiver and optionally to a separate private GitHub diagnostics repository. Keep that repository separate from this public source repo; never commit diagnostic logs into this repository.
- Never transmit microphone audio or music files as diagnostics. Karaoke microphone streaming, if implemented, must be explicit, visible, permission-gated, LAN-only, and independently tested.
- Respect Android foreground-service, runtime permission, background execution, and lock-screen rules. Do not claim microphone capture continues while locked until a real foreground-service flow is implemented and tested.
- Downloadable visualizer content must be data/assets (presets/textures) from a documented source with clear redistribution rights; verify checksums and write atomically. The rendering engine/code is packaged in the app, not downloaded as executable code at runtime. A user click does not waive upstream licences.
- Keep third-party notices and source/license obligations for native libraries and content. Verify model-weight licenses separately from source-code licenses before bundling or distributing ML models.
- Do not bundle or redistribute media/presets/models with unclear rights.
- Avoid main-thread network, disk, model inference, audio processing, or blocking waits. Bound queues/buffers and cancel work when screens/services stop.

## Performance and reliability
- Preserve the existing WebSocket heartbeat, reconnect/backoff, stale-callback protection, and background network behavior.
- Keep audio/visualizer callbacks lightweight; copy/decimate FFT data and render on the UI thread. Release AudioEffect/Visualizer resources when the screen stops or audio session changes.
- Measure frame time, dropped frames, memory, CPU, inference duration, audio underruns, queue depth, and network latency where applicable. Use bounded buffers and backpressure; never let diagnostic logging block playback.
- Add regression tests for every reported crash, protocol issue, focus-navigation issue, and UI overlap. Include narrow-phone and Android TV cases.
- Treat device/firmware differences as real: Android TV OEM audio effects and AudioEffect.Visualizer availability vary. Handle unavailable permissions/effects gracefully.

## One installed app: update/signing rules
- Keep the production `applicationId` as `com.sofaradio.tv`. Do not introduce a second beta package/application ID unless the owner explicitly changes this product decision.
- Android in-place updates require the same application ID, the same signing certificate (or a valid signing-key rotation lineage), and a version code that is not lower than the installed version. For our preview/release policy, always use a strictly higher version code.
- The ordinary PR CI job builds a debug APK. It is signed with the Android debug key, not the production release key; it is for CI/emulator validation and must not be presented as an update for the installed stable app.
- Never expose production signing secrets to `pull_request` jobs or untrusted build scripts. Do not put signing secrets into logs/artifacts.
- A preview APK that updates the existing stable installation must be signed with the same production certificate used by v0.5.0. It must be built only through a separately protected, explicitly approved signing path after CI passes. Prefer a separated signing stage that signs a prebuilt/verified artifact without running branch-controlled Gradle scripts while secrets are present.
- Preview and stable version codes use the reserved formula `major*1,000,000,000 + minor*1,000,000 + patch*10,000 + build`. Preview build numbers are 1..9998; stable uses 9999. Thus a stable release outranks every preview of the same base version. Android's versionCode ceiling is 2,100,000,000; the formula rejects versions outside the supported range.
- The preview CI is unprivileged and produces an unsigned `0.6.0-preview.N` APK plus metadata. Only `.github/workflows/preview-sign.yml`, dispatched from `main`, can request a same-run artifact from successful CI. For a PR run, it verifies the exact current PR head, rejects draft PRs, and rejects PRs that modify CI/signing workflows. For workflow changes, merge them first and validate a successful main-branch CI run. The signer signs only the APK with the protected production key; it does not execute PR code in the signing job.
- Both preview signing and stable release use the `sofa-radio-signing` GitHub Environment. Configure required reviewers and branch/tag restrictions. Move `SOFA_RELEASE_KEYSTORE_BASE64`, `SOFA_RELEASE_STORE_PASSWORD`, `SOFA_RELEASE_KEY_ALIAS`, and `SOFA_RELEASE_KEY_PASSWORD` into Environment secrets, then delete the repository-level copies. Until that is done, production-key signing stays disabled.
- The in-app updater now offers Stable/Test channels, compares stable and preview versions, uses the release asset URL, requires GitHub's SHA-256 asset digest, and verifies the downloaded APK before opening Android's installer.
- The existing in-app `Проверить обновление` action now lets the user choose Stable or Test, fetches only published releases, validates the asset URL and SHA-256, and opens Android's package installer after verification. It remains user-confirmed, not silent. Preview signing requires the protected environment setup described below.
- For details and remaining implementation work, read `docs/DEVELOPMENT_RELEASE_FLOW.md`.

## Current verified state (2026-12-29)
- Repository: public `slauka888/sofa-radio`; default branch `main`.
- Latest stable published release remains `v0.5.0`, package `com.sofaradio.tv`, versionCode `5000`, production signer SHA-256 `9B:E6:52:00:44:BB:98:D8:C1:34:3C:6C:C2:BB:D8:86:7D:97:C7:20:63:6E:EA:56:7B:9E:FB:F1:62:51:83:31`. This proves an existing production signing key was used successfully. Never generate a new key for routine updates.
- PR #1 has been squash-merged. Merge commit and current `main` head: `d85967c7ba4eb1c78c5bc7f737db3a8272e84f13`.
- Latest fully green PR validation was run #169 (`52601085209`) on head `2f3f0b8`: build/lint/unit tests, unsigned preview candidate, Playwright, Android TV and Android phone emulators all passed.
- Main-branch Android CI after merge is run #170 (`52603949014`); recheck exact status before using it as the preview-sign workflow input.
- No preview pre-release or new stable release has been published. No production signing job has been run.
- The updater UI offers Stable/Test, validates GitHub release metadata and SHA-256 before opening Android's package installer. It is not silent.
- CI creates separate debug and unsigned preview APKs; PR CI never uses production signing credentials.
- Preview signer runs only from `main`, checks a successful exact-head CI run, rejects draft PRs and PRs changing CI/signing workflows, validates candidate metadata/hash/package/version, and signs only the prebuilt APK.
- Both signing workflows reuse the original four repository-level production secrets used for v0.5.0: `SOFA_RELEASE_KEYSTORE_BASE64`, `SOFA_RELEASE_STORE_PASSWORD`, `SOFA_RELEASE_KEY_ALIAS`, `SOFA_RELEASE_KEY_PASSWORD`. The `sofa-radio-signing` Environment is a human approval gate only; no new key, duplicate values, or readiness variable is required.
- Fork-originated PR workflows do not receive repository secrets. Keep same-repository write access restricted to trusted maintainers because those maintainers can explicitly access repository secrets in their own PR workflows.
- Repository still needs a protected `sofa-radio-signing` Environment with required reviewer and deployment restrictions, and branch protection on `main`. The GitHub connector does not have the required administration settings access; owner must configure these in GitHub UI.
- TV emulator uses `-noaudio`: it verifies UI navigation/rendering but not real sound-reactive visuals on a physical TV.
- Full phone microphone streaming/mixing, phone identity/name selection, and room-wide “Хочу петь” remain unimplemented production features.
- Voc_FT 3x/4x/5x models remain planned for a test-only Vocal Lab; do not claim inference integration before preprocessing, licences, runtime compatibility, and device performance are verified.
- Stable release v0.5.0 is unchanged; no APK was published or distributed.

## Protected signing setup still required by the repository owner
1. On GitHub, create the `sofa-radio-signing` Environment.
2. Add the owner as a required reviewer. Restrict deployment branches/tags to `main` and `v*`. Leave prevent-self-review disabled if the owner is the sole reviewer.
3. Keep the four existing repository-level signing secrets exactly as they are: `SOFA_RELEASE_KEYSTORE_BASE64`, `SOFA_RELEASE_STORE_PASSWORD`, `SOFA_RELEASE_KEY_ALIAS`, and `SOFA_RELEASE_KEY_PASSWORD`. They are the credentials already used to sign v0.5.0. Do not generate a new keystore, rename secrets, or copy secret values elsewhere.
4. Configure `main` branch protection: require pull requests and Android CI checks, and block force-push and branch deletion.
5. Keep write access limited to trusted maintainers; fork-originated PR workflows do not receive repository secrets.

## Recent QA finding (2026-12-30)
- Android TV visualizer settings are intentionally scrollable. The first QA attempt on PR #5 (run 52686358620) failed because the test searched for every settings label in one accessibility-hierarchy snapshot without scrolling. The captured screenshot showed the dialog at the sensitivity control; brightness, panel transparency, and track-title controls were farther down the ScrollView, not missing from the implementation.
- The regression check now scans successive scroll positions for all settings labels, then returns the dialog to its top before testing fullscreen-mode selection. Keep this check strict: do not remove appearance controls from the required set to make it pass.

## Before finishing any task
1. Fetch current branch head and inspect relevant files; never rely on this snapshot as the current head.
2. State intended behavior and identify risks before broad changes.
3. Implement the smallest end-to-end slice.
4. Run applicable lint, unit, browser, emulator, and/or device tests.
5. Inspect logs/screenshots/artifacts, not just green checkmarks.
6. Update this file and relevant docs with new decisions and remaining gaps.
7. Summarize changed files, commit SHA, exact tests passed/failed, and the next concrete step.
