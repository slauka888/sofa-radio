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
  - persistent local event/error log with size rotation
  - diagnostic ZIP export and direct local-Wi-Fi transfer to the desktop receiver
- `tools/sofa_debug_receiver.py` — Windows/macOS/Linux desktop receiver source (Python standard library only).
- `index.html` — legacy browser-only player/demo. It is not the LAN room host and does not synchronize devices.
- GitHub Actions workflows build the Android TV APK, build the Windows diagnostics receiver, and publish the legacy web demo.

## Build artifacts

### Android TV debug APK

Open the **Build Sofa Radio Android TV** workflow in GitHub Actions. Download the `sofa-radio-tv-debug` artifact from a successful run. It contains `app-debug.apk`.

### Windows diagnostics receiver

Open the **Build Sofa Radio Debug Receiver** workflow. Download the `sofa-radio-debug-receiver-windows` artifact from a successful run. Run `SofaRadioDebugReceiver.exe` on your Windows PC.

If you prefer running from source, install Python 3 and run:

```bash
python tools/sofa_debug_receiver.py
```

The receiver uses only the Python standard library and does not call the internet.

## First local-network test

1. Install the debug APK on an Android TV device.
2. Connect the TV and a phone to the same non-guest Wi-Fi network.
3. Open Sofa Radio TV. The TV starts its local room and displays a QR code.
4. Scan the QR code with the phone camera. The page opens from the TV's private LAN address.
5. Add an audio file from the phone and test playback controls.

## Send diagnostics from TV to your PC

1. Run `SofaRadioDebugReceiver.exe` on the PC.
2. Click **Запустить приёмник**. Note the private LAN IPv4 address and the pairing code shown in the window.
3. On the TV, open **Отправить диагностику на ПК**. Enter that IPv4 address and pairing code once.
4. After pairing, the TV button sends the diagnostic ZIP with one click. Long-press the button to change the paired PC.
5. The PC saves ZIPs in `~/SofaRadioDiagnostics`. Attach the ZIP to the Sofa Radio development conversation for analysis.

The desktop receiver listens on TCP port 8790 and accepts only private/local IP clients with the pairing code. Windows Firewall may ask for permission: allow it on **Private networks only**, not Public networks.

## Diagnostic privacy

The ZIP contains:
- app, Android version and device model
- room status, connected client count, queue count and playback state
- local structured event/error logs and stack traces

It does **not** contain audio, track names, room tokens, network IP addresses, or the saved music queue. Logs stay on the TV until the user explicitly presses the diagnostics-send button. The desktop receiver saves the ZIP locally; it does not upload it anywhere.

## Network and privacy rules

- Room traffic is local Wi-Fi only.
- No Cloudflare Worker, Durable Object, R2, remote signaling server or cloud fallback is used.
- The QR token authorizes access to the local room; anyone who can scan it and reach the TV on the same LAN can control the room.
- Audio is stored in the TV app's private storage.
- The phone-to-TV upload currently has a 100 MiB per-file limit.
- Router client isolation can prevent devices on the same Wi-Fi SSID from communicating.
- Android's `INTERNET` manifest permission is used to open the local TCP listener and send the user-requested diagnostics ZIP to a private LAN receiver. The app does not send usage analytics or room traffic to a public server.

## Known limitations

- The initial host is Android TV only.
- Phone control currently runs in the phone's browser using a page served directly by the TV.
- Native Android/iOS controller apps and native mDNS discovery on phones are not implemented yet.
- The TV host is an early foreground-activity prototype; closing the app or stopping its process ends the room. A robust background media service and boot/restart recovery remain to be done.
- The current WebSocket protocol handles basic playback controls and state updates; it is not yet load-tested.
- Audio codec support depends on the Android TV device.
- Local HTTP is used inside the home LAN. This is a trusted-network prototype, not yet a hardened public-network service.

No third-party music is bundled with this project.
