# Sofa Radio — visual QA and automated previews

This document describes what GitHub Actions can render and what still requires a real device.

## Automated previews

| Surface | CI environment | What is captured | Limitation |
|---|---|---|---|
| Phone remote page | Playwright + Chromium, 320/360/390/430/768 px | Queue collapsed/open, active track, transport state, responsive layout | Mock TV state and WebSocket; not a real phone/WebView session |
| Android TV dashboard | Android TV emulator, API 28, 1920×1080 | Overview and Devices tabs | Emulator networking and remote hardware differ from a physical TV |
| Android phone discovery screen | Android emulator, API 35, Pixel 7 Pro profile | Native discovery/onboarding screen | No real TV discovery or phone radio behavior is proven |

The preview workflows upload PNG screenshots as Actions artifacts named:

- `sofa-radio-controller-visual-preview`
- `sofa-radio-android-tv-emulator-preview`
- `sofa-radio-android-phone-emulator-preview`

## Privacy-safe controller diagnostics

The controller page emits only fixed event identifiers to the Android WebView console. `PhoneControllerActivity` accepts an allow-list and writes mapped names to the existing local `DiagnosticsLog`.

Events cover WebSocket connect/open/close/reconnect/error, queue open/close, transport button commands, and upload start/success/failure. Raw console messages are not stored. Do not add track titles, original filenames, room tokens, IP addresses, full URLs, or audio data to diagnostics.

TV-host diagnostics remain the source for authoritative room events such as actual WebSocket client changes, Ping/Pong, transport commands, media preparation, file reception, queue changes and server errors.

## Visual work still to do

1. Refine the compact phone remote after reviewing its five-width screenshot set; the current checks use Chromium with a mocked room state. Validate font scaling, touch behavior and WebView differences on a real Android device.
2. The native phone discovery screen is condensed to two primary actions. An Android phone emulator screenshot confirms the compact layout; after a TV is discovered, the onboarding panel hides and the embedded remote takes the full viewport. A main-page load error returns to discovery. Still verify the connected WebView inside Android WebView against a real TV.
3. The TV Overview has been changed to a two-column layout: playback/transport/actions on the left and a separately scrollable queue on the right. The queue now has D-pad focus with a visible focus border. Review the next Android TV emulator screenshots at 1080p, then validate navigation on an actual remote. The Devices panel QR card has also been shortened slightly.
4. Review the desktop diagnostics receiver's Windows interface and error/confirmation states.
5. Review iOS screens separately after Android interactions stabilize.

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
- [x] TV Overview changed to side-by-side playback and queue layout; queue is D-pad focusable and scrollable.
- [x] GitHub Actions Android TV and phone emulator screenshot jobs.
- [ ] Connected-phone WebView visual test inside Android emulator with a live test room.
- [ ] End-to-end diagnostics upload from phone to desktop receiver and explicit private-repository upload.
- [ ] Physical TV/phone smoke tests and actual remote D-pad checks.

No release should be made based only on screenshots or successful compilation.
