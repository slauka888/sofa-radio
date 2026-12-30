# Sofa Radio — visual QA and automated previews

This document describes what GitHub Actions can render and what still requires a real device.

## Automated previews

| Surface | CI environment | What is captured | Limitation |
|---|---|---|---|
| Phone remote page | Playwright + Chromium, 320/360/390/430/768 px | Queue collapsed/open, selectable queue buttons, exact play-index command, active track, transport state, responsive layout | Mock TV state and WebSocket; not a real phone/WebView session |
| Android TV dashboard | Android TV emulator, API 28, 1920×1080 plus 1280×720 output-size check | Populated queue, selectable queue buttons, now-playing, Devices tab, D-pad focus, visible control bounds | Emulator networking and remote hardware differ from a physical TV; no real TV audio route |
| Android phone controller | Android emulator, API 35, Pixel 7 Pro profile + isolated CI-only local TV preview server | Native discovery screen, connected Android WebView controller, expanded queue, local diagnostics events | Uses simulated TV state over a real emulator WebView; no physical phone/TV radio or Wi-Fi behavior is proven |

The preview workflows upload PNG screenshots as Actions artifacts named:

- `sofa-radio-controller-visual-preview`
- `sofa-radio-android-tv-emulator-preview`
- `sofa-radio-android-phone-emulator-preview` (discovery, connected WebView, queue-open state and local diagnostics event log)

## TV QR entry and app updates

The TV QR page lives at `/qr/`. It offers three explicit actions on Android:
- Connect to the current TV room through `sofaradio://join`.
- Download the latest stable release.
- Download the latest published preview release.

The TV room URL and room token are embedded in the URL fragment, not in the path or query sent to GitHub Pages. The landing page validates private IPv4, port 8787 and token shape before building the app deep link. The Android app validates the room link again before loading it in WebView. When the app is older and cannot consume the room URL directly, the normal mDNS discovery path remains the fallback. The legacy `/connect/` URL redirects to this landing page.

The new Android app checks its selected release channel once per day on foreground resume. It only prompts when a newer compatible APK exists. Downloads from the in-app updater are checked against the GitHub SHA-256 digest before Android's system installer opens. Android still asks the user to confirm installation. Preview installs default to the preview channel when no channel preference exists; stable installs default to stable. An older installed version that predates these changes cannot run the new updater, so the QR page remains the bootstrap path for installing the new build.

CI checks the Android QR landing page with a simulated Android browser, a valid private room link and an invalid public-IP link. It verifies the join URI, stable/preview release labels, and that the room token is not sent to the GitHub APIs.

## Visualizer display modes and settings

The full-screen visualizer can run in either opaque immersive mode or as a translucent layer above the existing TV room dashboard. Backdrop mode keeps the player, transport controls and queue visible underneath the spectrum. The dashboard cards and visualizer header/footer use translucent surfaces. Settings are reachable with the TV remote and persist locally: scene, FFT sensitivity, visual brightness, panel transparency and track-title visibility.

TV emulator QA should capture both the default room-backdrop view and the settings panel. Physical TV QA must also confirm that the transparent Activity window correctly reveals the underlying dashboard on the device firmware.

## Physical TV visualizer triage

The visualizer renders its background scene even when a TV denies the Android audio-capture effect. That fallback is animated but is not audio-reactive. Only an actual FFT callback proves that the TV exposes the player's audio session. Local diagnostics distinguish permission denied, missing audio session, capture attach failure, attached effect with no FFT, and a received FFT signal. The user-facing status must not describe fallback animation as successful music visualization.

## Privacy-safe controller diagnostics

The controller page emits only fixed event identifiers to the Android WebView console. `PhoneControllerActivity` accepts an allow-list and writes mapped names to the existing local `DiagnosticsLog`.

Events cover WebSocket connect/open/close/reconnect/error, queue open/close, transport button commands, and upload start/success/failure. Raw console messages are not stored. Do not add track titles, original filenames, room tokens, IP addresses, full URLs, or audio data to diagnostics.

TV-host diagnostics remain the source for authoritative room events such as actual WebSocket client changes, Ping/Pong, transport commands, media preparation, file reception, queue changes and server errors.

## Visual work still to do
- Review the new TV screenshots at both 720p and 1080p before merging each UI change; check actual button bounds, not just the whole document's scroll width.
- Treat the TV emulator's no-audio mode as a layout test only. The Visualizer must report a successful FFT frame on real hardware; otherwise show a clear no-signal state and collect one diagnostic event.
- Keep the phone queue rows as real buttons and verify each tap emits play_index with the correct zero-based queue index.

1. Refine the compact phone remote after reviewing its five-width screenshot set; the current checks use Chromium with a mocked room state. Validate font scaling, touch behavior and WebView differences on a real Android device.
2. The native phone discovery screen is condensed to two primary actions. An Android phone emulator screenshot confirms the compact layout; after a TV is discovered, the onboarding panel hides and the embedded remote takes the full viewport. A main-page load error returns to discovery. Still verify the connected WebView inside Android WebView against a real TV.
3. The connected phone controller is exercised inside Android WebView using a fixed debug-only URL (10.0.2.2:8765 and a CI token) with a local fake TV room. Native Android WindowInsets are applied to the root so the WebView status pill and bottom queue sheet stay clear of the Android status/navigation bars. CI verifies the WebSocket-connected diagnostics event, opens the queue and checks the corresponding local event. This does not change release behavior or permit arbitrary debug URLs.
4. The TV Overview has been changed to a two-column layout: playback/transport/actions on the left and a separately scrollable queue on the right. The queue now has D-pad focus with a visible focus border. Review the latest Android TV emulator screenshots at 1080p, then validate navigation on an actual remote. The Devices panel QR card has also been shortened slightly.
5. Review the desktop diagnostics receiver's Windows interface and error/confirmation states.
6. Review iOS screens separately after Android interactions stabilize.

## Device checks that CI cannot replace

- TV and phone on the actual home LAN, including Ethernet-TV / Wi-Fi-phone.
- Ten-minute idle WebSocket session, two phones, Play/Pause/Next/Previous and queue synchronization.
- Phone lock/background and TV Home/background transitions.
- File transfer from phone to TV and the explicit desktop diagnostics upload flow.
- Wi-Fi loss/recovery, app restart, TV restart and queue persistence.
- Actual remote-control D-pad, overscan, font scaling and touch targets.

## Current implementation status

- [x] Compact browser controller with responsive screenshot checks.
- [x] Privacy-safe WebView event allow-list connected to local phone diagnostics.
- [x] Condensed phone discovery screen; controller fills the screen after discovery.
- [x] TV Overview changed to side-by-side playback and queue layout; queue is D-pad focusable, scrollable and each track is a selectable button.
- [x] Phone queue rows are selectable controls; their action is covered at five Chromium viewport sizes.
- [x] Queue state includes a safe audio-format label and reads embedded title/artist tags where available.
- [x] Emulator CI checks horizontal button bounds at 720p and 1080p and seeds a populated TV queue.
- [x] Visualizer distinguishes an attached capture effect from actual incoming FFT frames and records a one-shot diagnostic event.
- [x] GitHub Actions Android TV and phone emulator screenshot jobs.
- [x] Connected-phone WebView visual test inside Android emulator with an isolated fake local room; the full real TV/phone LAN path remains untested.
- [ ] End-to-end diagnostics upload from phone to desktop receiver and explicit private-repository upload.
- [ ] Physical TV/phone smoke tests and actual remote D-pad checks.
- [ ] Verify on the user's physical TV that visualizer.fft_signal_received appears and the visuals react to real music.
- [ ] Confirm layout with the TV's real overscan / picture-size setting and larger system font scaling.

No release should be made based only on screenshots or successful compilation.
