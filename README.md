# Sofa Radio

**Local-first home music room. No cloud room server, no accounts, no analytics.**

The intended runtime is a device on the trusted home LAN acting as the room host. The TV can use Wi-Fi or Ethernet; phones connect directly over Wi-Fi on the same local network. If the local network is unavailable, the room is unavailable; Sofa Radio does not fall back to Cloudflare or another internet relay.

## Current repository contents

- `android/` — Android TV host and Android phone controller in one APK:
  - dedicated foreground room service owns the local HTTP/WebSocket server, queue, playback and mDNS lifecycle
  - room remains online when the TV app screen is sent to the background or the Home button is pressed
  - the TV app pauses playback when its screen goes to the background; the LAN server and phone connections remain active
  - persistent room token and queue restore after service/process recreation
  - mDNS advertisement (`_sofaradio._tcp.`) includes the local room endpoint and pairing token
  - TV discovers native phone/controller apps (`_sofaradio-controller._tcp.`)
  - on Android phones, the same APK opens a native discovery screen and automatically finds the TV
  - QR code and the locally hosted browser controller remain available as a fallback
  - direct audio-file upload from the phone to the TV over the LAN
  - persistent local event/error log, diagnostic ZIP export and direct local-Wi-Fi transfer to the desktop receiver
- `ios/SofaRadioController/` — native SwiftUI iOS controller project:
  - Bonjour discovery of the TV service
  - advertises the phone controller service so the TV can see the phone
  - opens the TV-hosted controller directly in a local WKWebView
  - re-runs Bonjour discovery when Wi-Fi is lost or restored
  - keeps a small local JSONL discovery log that can be shared from the app menu
  - local-network privacy descriptions and Bonjour service declarations are included
- `tools/sofa_debug_receiver.py` — Windows/macOS/Linux desktop receiver source (Python standard library only).
- `index.html` — legacy browser-only player/demo. It is not the LAN room host and does not synchronize devices.
- GitHub Actions builds the Android APK, builds the Windows diagnostics receiver and publishes the legacy web demo.

## Build artifacts

### Android TV and phone APK

The same Android app package opens the TV room host on Android TV and the auto-discovering controller on Android phones.

- Debug builds: use the **Build Sofa Radio Android TV** workflow and download `sofa-radio-tv-debug`.
- Public install link: `https://github.com/slauka888/sofa-radio/releases/latest/download/sofa-radio.apk`.
- Release workflow: push a version tag such as `v0.3.0`; **Publish Sofa Radio Android APK** builds a signed APK and attaches it to a GitHub Release under the stable filename `sofa-radio.apk`.
- The TV displays one universal QR in its **Устройства** tab. The connection page opens the installed Android app or falls back to the direct APK download. Android still requires its normal user confirmation to install a sideloaded APK.

Before the first public release, follow [the Android release signing guide](docs/ANDROID_RELEASE_SIGNING.md). A persistent private keystore must be stored in GitHub Actions secrets; it is never committed. Keeping the same signing key allows future versions to update in place without deleting the app's private music and queue data.

The release workflow deliberately stops when the signing secrets are missing. The QR landing page and stable download URL are already in the source, but the direct APK URL becomes active only after the first signed GitHub Release is published.

### Native iOS controller

Open `ios/SofaRadioController.xcodeproj` in Xcode on a Mac. Select the `SofaRadioController` scheme, set your Apple development team if device signing is required, then build for an iPhone or iPad. The iOS target currently has source/project files but no signed IPA artifact.

### Windows diagnostics receiver

Open the **Build Sofa Radio Debug Receiver** workflow. Download the `sofa-radio-debug-receiver-windows` artifact. Run `SofaRadioDebugReceiver.exe` on your Windows PC.

If you prefer running from source, install Python 3 and run:

```bash
python tools/sofa_debug_receiver.py
```

The receiver uses only the Python standard library and does not call the internet.

## Local discovery and connection

1. Install the signed APK on the Android TV and start Sofa Radio TV once.
2. Open the TV's **Устройства** tab to show the universal installation/connection QR and the live list of connected controllers.
3. A controller sends a temporary local device label (platform/model) after its WebSocket connects. The TV distinguishes apps merely discovered by mDNS from controllers actually connected to the room. Labels exist in room memory only while connected and are not written to diagnostics.


2. Install the same APK on an Android phone, or build the native iOS app on a Mac and install it on an iPhone/iPad.
3. Connect the TV and phone to the same trusted, non-guest home network. The phone uses Wi-Fi; the TV can use Wi-Fi or Ethernet.
4. Open Sofa Radio on the phone. It browses for the TV automatically and opens the local controller when the room is found.
5. The TV also browses for native phone/controller announcements and shows how many controller apps it can see.
6. If automatic discovery is unavailable on the router, open the local room URL shown below the universal QR in the phone's browser. The QR itself is only for installing/opening the app; the local URL opens the browser controller.

Discovery uses Bonjour/mDNS multicast. Guest networks, client isolation, multicast filtering, or some mesh/router settings can prevent discovery or direct connections. There is no cloud or internet relay fallback.

## Background room behavior

The TV starts `RoomHostService` as an Android foreground service. The service, not the visible TV screen, owns the HTTP/WebSocket server, local queue, player and discovery sessions. Pressing Home or moving the TV app to the background does not intentionally stop the room server. Playback is paused when the TV screen leaves the foreground. The service is configured to be restarted by Android after ordinary process reclamation, and its room token and queue are stored locally.

Android can still stop foreground services because of force-stop, device/vendor power management, reboot, or system policy. Automatic boot-start is not enabled. The app must be launched on the TV to start the room service.

## Send diagnostics from TV to your PC

1. Run `SofaRadioDebugReceiver.exe` on the PC.
2. Click **Запустить приёмник**. Note the private LAN IPv4 address and pairing code shown in the window.
3. On the TV or Android phone, open **Отправить диагностику на ПК**. Enter that IPv4 address and pairing code once.
4. After pairing, the diagnostics button sends the device's own local diagnostic ZIP with one click. Long-press the button to change the paired PC.
5. The PC saves ZIPs in `~/SofaRadioDiagnostics`. Attach the ZIP to the Sofa Radio development conversation for analysis.

The desktop receiver listens on TCP port 8790 and accepts only private/local IP clients with the pairing code. Windows Firewall may ask for permission: allow it on **Private networks only**, not Public networks.

## Diagnostic privacy

The ZIP contains:
- app, Android version and device model
- room status, discovered/connected controller counts, queue count and playback state
- local structured event/error logs and stack traces

It does **not** contain audio, track names, room tokens, network IP addresses, or the saved music queue. Logs stay on the TV until the user explicitly presses the diagnostics-send button. The desktop receiver saves ZIPs locally; it does not upload them anywhere.

## Network and privacy rules

- Room traffic and discovery are local Wi-Fi only.
- No Cloudflare Worker, Durable Object, R2, remote signaling server, analytics endpoint or cloud fallback is used.
- The TV publishes its room token in the local mDNS service record to allow native phone apps to connect automatically. Devices able to browse the same trusted LAN can therefore discover the room token; use a trusted, non-guest home network.
- The QR token authorizes access to the local room; anyone who can reach the TV on the same LAN and obtain the token can control the room.
- Audio is stored in the TV app's private storage.
- The phone-to-TV upload currently has a 100 MiB per-file limit.
- Router client isolation or multicast filtering can prevent discovery and device-to-device connections.
- Android's `INTERNET` manifest permission is used for local TCP sockets and user-requested diagnostics transfer to a private LAN receiver. The app does not send room traffic or usage analytics to a public server.

## Universal QR and installation route

The TV's single QR opens `https://slauka888.github.io/sofa-radio/connect/`. The Android manifest declares this URL as a verified App Link: when the domain association is published, Android opens the installed app directly before the browser appears. If no app is installed, the page immediately redirects to the stable GitHub Release APK URL. The app-link association requires the permanent release-key fingerprint; finish it using [the Android App Links guide](docs/ANDROID_APP_LINKS.md). Until that public `assetlinks.json` file is deployed, opening the QR with an installed app may still reach the download page.

The browser page is served from GitHub Pages, but the room itself is never hosted there. After installation, the Android app discovers the TV over mDNS on the local network.

The iOS controller source exists, but there is no public App Store/TestFlight build yet. iPhone users currently see an availability notice on the same QR landing page. The universal page requires internet to open; an already-installed controller can still discover the TV locally when the WAN connection is unavailable.

## Android stabilization

See the [Android stabilization plan](docs/ANDROID_STABILIZATION_PLAN.md) for the ordered verification work before starting iOS device testing.

## Current implementation status and limitations

- Android foreground-service, local-network recovery and mDNS code has been added; real Android TV/phone lifecycle and network behavior have not yet been device-tested.
- The Android phone controller is native for discovery, reconnect and diagnostic export, and uses the TV-hosted web UI for playback controls and uploads.
- The iOS SwiftUI/Bonjour controller project has been added with Wi-Fi recovery and a shareable local discovery log. Its simulator build is handled by GitHub Actions; it has not been tested on an iPhone/iPad.
- The browser controller and native apps require the TV and phone to be reachable on the same LAN.
- Audio codec support depends on the Android TV device.
- Local HTTP/WebSocket is used inside the home LAN. This is a trusted-network prototype, not a public-network service.

No third-party music is bundled with this project.
