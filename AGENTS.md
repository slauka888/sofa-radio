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
- The preview CI is unprivileged and produces an unsigned `0.6.0-preview.N` APK plus metadata. Only `.github/workflows/preview-sign.yml`, dispatched from `main`, can request a same-run artifact from successful CI. For a PR run, it verifies the exact current PR head and rejects PRs that modify CI/signing workflows. For workflow changes, merge them first and validate a successful main-branch CI run. The signer signs only the APK with the protected production key; it does not execute PR code in the signing job.
- Both preview signing and stable release use the `sofa-radio-signing` GitHub Environment. Configure required reviewers and branch/tag restrictions. Move `SOFA_RELEASE_KEYSTORE_BASE64`, `SOFA_RELEASE_STORE_PASSWORD`, `SOFA_RELEASE_KEY_ALIAS`, and `SOFA_RELEASE_KEY_PASSWORD` into Environment secrets, then delete the repository-level copies. Until that is done, production-key signing stays disabled.
- The in-app updater now offers Stable/Test channels, compares stable and preview versions, uses the release asset URL, requires GitHub's SHA-256 asset digest, and verifies the downloaded APK before opening Android's installer.
- The existing in-app `Проверить обновление` action now lets the user choose Stable or Test, fetches only published releases, validates the asset URL and SHA-256, and opens Android's package installer after verification. It remains user-confirmed, not silent. Preview signing requires the protected environment setup described below.
- For details and remaining implementation work, read `docs/DEVELOPMENT_RELEASE_FLOW.md`.

## Current verified state (2026-12-29)
- Repository: public `slauka888/sofa-radio`; default branch `main`.
- Latest stable published release: `v0.5.0`, package `com.sofaradio.tv`, versionCode `5000`.
- The successful v0.5.0 release workflow run #3 verified the APK with the production signing certificate SHA-256 fingerprint `9B:E6:52:00:44:BB:98:D8:C1:34:3C:6C:C2:BB:D8:86:7D:97:C7:20:63:6E:EA:56:7B:9E:FB:F1:62:51:83:31`.
- Current development PR #1 is a public draft: `https://github.com/slauka888/sofa-radio/pull/1`. Last checked branch head: `2716a6efa68709a35cf9a892c3bb3d9436ec927a`. Last checked `main` head: `9afb5eb24aa22a49b5d481c9d08eb4c2818f8427`. PR is open, draft, and not merged.
- Latest full validation run: GitHub Actions run #160, `52591239401`, on `2716a6e`, succeeded. Build/lint/unit tests, controller visual checks, Android phone emulator, and Android TV emulator all passed.
- The TV emulator test installed the debug APK, opened the TV UI and Devices panel, found/tapped the `Визуализатор` button (logged coordinates 577,821), verified `VisualizerActivity` became active, and captured `tv-visualizer.png`. This verifies navigation/rendering only. Emulator uses `-noaudio`; actual audio-reactive behavior and OEM Visualizer support still require a physical TV.
- TV emulator test-script lesson: the emulator runner executes each command line in its own shell invocation. Multi-line shell `if` blocks and Python heredocs in its `script` input failed. The working fix is a single-line Python command that reads the UI hierarchy, extracts bounds, and taps; keep the Activity export security unchanged.
- Visualizer prototype: TV UI entry point, `AudioEffect.Visualizer` attached to the MediaPlayer audio session, three in-app scenes, and an opt-in downloadable preset pack. This is not the full projectM/MilkDrop engine.
- Full phone microphone streaming/mixing, phone identity/name selection, and room-wide “Хочу петь” are not yet implemented as production features.
- Three Voc_FT models (3x/4x/5x) are requested for a test-only Android Vocal Lab; do not claim inference integration until ONNX input/output preprocessing, licences, runtime compatibility, and real-device performance are verified.
- No new stable or preview release is authorized by this code change alone. Do not merge PR #1, trigger the signer, or publish an APK without explicit owner approval.
- Current implementation commit and exact CI evidence must be refreshed after every change; do not copy historical SHAs/statuses forward.

## Protected signing setup still required by the repository owner
1. On GitHub, create the `sofa-radio-signing` Environment.
2. Add the owner as a required reviewer. Restrict deployment branches/tags to `main` and `v*` as supported by the environment UI.
3. Move the four `SOFA_RELEASE_*` secrets from repository-level Actions secrets into Environment secrets with the same names. Delete the repository-level copies after verifying the environment secrets.
4. Do not run preview signing until this is configured. The workflow's environment approval is the final manual gate.
5. Configure `main` branch protection separately: require pull requests, require the Android CI checks, and disallow force-push and deletion.

## Before finishing any task
1. Fetch current branch head and inspect relevant files; never rely on this snapshot as the current head.
2. State intended behavior and identify risks before broad changes.
3. Implement the smallest end-to-end slice.
4. Run applicable lint, unit, browser, emulator, and/or device tests.
5. Inspect logs/screenshots/artifacts, not just green checkmarks.
6. Update this file and relevant docs with new decisions and remaining gaps.
7. Summarize changed files, commit SHA, exact tests passed/failed, and the next concrete step.
