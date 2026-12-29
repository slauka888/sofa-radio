# AGENTS.md — Sofa Radio project handoff

Read this file before changing code. It is the durable project memory for every contributor and future AI session. Update it whenever architecture, workflows, constraints, or product decisions materially change.

## Product intent
Sofa Radio is a local-first shared-room music player. An Android TV is the room host and owns playback and the shared queue; Android phones are remote controllers. The project is evolving toward optional shared-room karaoke and TV music visualizations. Keep features staged and honest: never present a prototype/status indicator as working live microphone streaming or production karaoke.

## Non-negotiable workflow
- Work on the existing draft PR branch `ux/phone-controller-compact-sheet` unless the owner explicitly requests otherwise.
- Never merge the draft PR, modify `main`, publish a release, sign/publish an APK, or change stable distribution without explicit owner approval.
- Before writing commits, fetch the latest branch ref and use compare-and-swap (`expected_sha`) updates. Never force-push.
- Inspect CI job summaries and logs after every meaningful commit. A green APK build is not equivalent to a passing TV/phone emulator test.
- Report exact evidence. Distinguish build success, unit tests, browser visual tests, emulator tests, and physical-device tests. Do not claim physical-device validation unless actually performed.
- Prefer small, reviewable commits. Keep screenshots/artifacts and explain regressions. Do not hide failures by weakening assertions.
- Avoid unrelated refactors while addressing a specific defect.

## Architecture map
- One Android application/APK serves both TV and phone. `MainActivity` hosts the TV UI; non-TV devices route to `PhoneControllerActivity`.
- `RoomHostService` owns TV playback and queue. `LocalRoomServer` serves the phone controller page and local WebSocket/HTTP endpoints.
- Phone controller web UI: `android/app/src/main/assets/controller.html`; native phone activity: `PhoneControllerActivity.java`.
- Transport protocol validation: `RoomProtocolUtils`. Keep command allowlists explicit and test protocol changes.
- TV visualizer: `VisualizerActivity`; custom audio-reactive drawing and preset store are in the visualizer-related Java classes. It must analyze the TV player's audio session, not the room microphone.
- Diagnostics: `DiagnosticsLog.java`, `DiagnosticsReceiverDiscovery.java`, `docs/DIAGNOSTICS_GITHUB.md`, and `tools/github_diagnostics.py`.
- Main TV UI is programmatic Android Views. Preserve D-pad/focus navigation and accessibility labels.
- CI workflow: `.github/workflows/android-build.yml`. It builds/lints/tests, checks responsive phone UI, and boots TV/phone emulators with screenshot artifacts.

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

## Current known state (2026-12-29)
- Latest stable public release remains v0.5.0. No new release is authorized.
- Draft PR #1: https://github.com/slauka888/sofa-radio/pull/1
- Branch head at the time this note was written is recorded in git history; always fetch it rather than relying on this note.
- Visualizer prototype exists with TV UI entry point, AudioEffect.Visualizer attached to the MediaPlayer audio session, three in-app scenes, and an opt-in downloadable preset pack. This is not the full projectM/MilkDrop engine.
- Latest CI run at time of writing failed only in the Android TV emulator-preview step after build, phone emulator, and controller visual tests passed. Root cause: a multi-line Python heredoc inside the emulator action script was interpreted as separate shell commands (`import: not found`). Fix the shell script; do not change Activity export security just to satisfy the test.
- Prior successful CI run exists; inspect run history for exact SHA before drawing conclusions.
- Visualizer audio capture and actual preset downloads still require testing on physical target TVs. Emulator uses `-noaudio`, so it cannot prove audible signal response.
- Phone identity/name selection and the room-wide “Хочу петь” state are planned requirements. Full microphone streaming/mixing is not implemented yet.
- Three Voc_FT models (3x/4x/5x) are requested for a test-only Android Vocal Lab; no production inference integration should be claimed until ONNX input/output preprocessing, licences, runtime compatibility, and real-device performance are verified.

## Before finishing any task
1. Fetch current branch head and inspect relevant files.
2. State intended behavior and identify risks before broad changes.
3. Implement the smallest end-to-end slice.
4. Run applicable lint, unit, browser, emulator, and/or device tests.
5. Inspect logs/screenshots/artifacts, not just green checkmarks.
6. Update this file and relevant docs with new decisions and remaining gaps.
7. Summarize changed files, commit SHA, tests that passed/failed, and next concrete step.