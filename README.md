# Sofa Radio

**Local-first home music room. No cloud room server, no accounts, no analytics.**

The intended runtime is a device on the home Wi-Fi network acting as the room host. Other devices connect directly to it over the local network. If the local Wi-Fi connection is unavailable, the room is unavailable; Sofa Radio does not fall back to Cloudflare or another internet relay.

## Current repository contents

- `android/` — early Android TV host prototype:
  - embedded HTTP and WebSocket server on the TV
  - mDNS service advertisement (`_sofaradio._tcp.`)
  - QR code with a per-room random access token
  - local playback queue stored on the TV
  - play, pause, previous and next commands from connected phones
  - direct audio-file upload from the phone browser to the TV over the LAN
  - no analytics, telemetry, remote API or CDN calls in the TV controller
- `index.html` — legacy browser-only player/demo. It is not yet the LAN room host and does not synchronize devices.
- `.github/workflows/android-build.yml` — builds a debug APK and uploads it as a GitHub Actions artifact.
- `.github/workflows/pages.yml` — publishes the browser demo to GitHub Pages.

## Build the Android TV debug APK

The Android project is in `android/`. CI builds it with JDK 17, Android SDK 35 and Gradle 8.9.

After a successful **Build Sofa Radio Android TV** workflow run, download the `sofa-radio-tv-debug` artifact from the run's **Artifacts** section. It contains `app-debug.apk`.

## First LAN test

1. Install the debug APK on an Android TV device.
2. Connect the TV and a phone to the same non-guest Wi-Fi network.
3. Open Sofa Radio TV. The TV starts its local room and displays a QR code.
4. Scan the QR code with the phone camera. The page opens from the TV's private LAN address.
5. Add an audio file from the phone and test playback controls.

The TV host is currently an early foreground-activity prototype. Closing the app or allowing Android TV to stop its process ends the room. Background-service persistence, richer reconnect handling, device discovery from a native phone app, iOS support, permissions/security review, and real-device testing remain to be completed.

## Network and privacy rules

- Room traffic is local Wi-Fi only.
- No Cloudflare Worker, Durable Object, R2, remote signaling server or cloud fallback is used.
- The QR token authorizes access to the local room; anyone who can scan it and reach the TV on the same LAN can control the room.
- Audio is stored in the TV app's private storage.
- The phone-to-TV upload currently has a 100 MiB per-file limit.
- Router client isolation can prevent devices on the same Wi-Fi SSID from communicating.
- Android's `INTERNET` manifest permission is required to open a local TCP listener. It does not mean the app sends data to the public internet.

## Known limitations

- The initial host is Android TV only.
- Phone control currently runs in the phone's browser using a page served directly by the TV.
- Native Android/iOS controller apps and native mDNS discovery on phones are not implemented yet.
- The current WebSocket protocol handles basic playback controls and state updates; it is not yet load-tested.
- Audio codec support depends on the Android TV device.
- Local HTTP is used inside the home LAN. This is a trusted-network prototype, not yet a hardened public-network service.

No third-party music is bundled with this project.
