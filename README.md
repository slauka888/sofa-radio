# Sofa Radio

**Local-first home music room. No cloud room server, no accounts, no analytics.**

The product is a shared living-room jukebox: the TV owns playback and the queue, while phones join the room to add music and choose what plays next. See [the product vision and readiness bar](docs/PRODUCT_VISION.md).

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
  - persistent local event/error log, diagnostic ZIP export and direct local-LAN transfer to the desktop receiver
  - one-tap version check and APK download/install flow on both TV and Android phone; Android performs the final install confirmation
- `ios/SofaRadioController/` — native SwiftUI iOS controller project:
  - Bonjour discovery of the TV service
  - advertises the phone controller service so the TV can see the phone
  - opens the TV-hosted controller directly in a local WKWebView
  - re-runs Bonjour discovery when Wi-Fi is lost or restored
  - keeps a small local JSONL discovery log that can be shared from the app menu
  - local-network privacy descriptions and Bonjour service declarations are included
- `tools/sofa_debug_receiver.py` and `tools/github_diagnostics.py` — desktop diagnostics receiver with local LAN discovery and optional private GitHub upload. The Windows build bundles the official GitHub CLI.
- `index.html` — legacy browser-only player/demo. It is not the LAN room host and does not synchronize devices.
- GitHub Actions builds the Android APK, builds the Windows diagnostics receiver and publishes the legacy web demo.

## Build artifacts

### Android TV and phone APK

The same Android app package opens the TV room host on Android TV and the auto-discovering controller on Android phones.

- Debug builds: use the **Build Sofa Radio Android TV** workflow and download `sofa-radio-tv-debug`.
- Public install link: `https://github.com/slauka888/sofa-radio/releases/latest/download/sofa-radio.apk`.
- Release workflow: push a version tag such as `v0.6.0`; **Publish Sofa Radio Android APK** builds a signed APK and attaches it to a GitHub Release under the stable filename `sofa-radio.apk`.
- The TV displays one universal QR in its **Устройства** tab. The connection page opens the installed Android app or falls back to the direct APK download. Android still requires its normal user confirmation to install a sideloaded APK.

The signed public `v0.3.0`, `v0.4.0` and `v0.5.0` releases are published. Future APKs must keep using the same private signing keystore so Android can install them as updates without deleting the app's private music and queue data. The release workflow checks the signing certificate, package name and version before publishing. See [the Android release guide](docs/ANDROID_RELEASE_SIGNING.md); never commit or regenerate the private keystore.

### Native iOS controller

Open `ios/SofaRadioController.xcodeproj` in Xcode on a Mac. Select the `SofaRadioController` scheme, set your Apple development team if device signing is required, then build for an iPhone or iPad. The iOS target currently has source/project files but no signed IPA artifact.

### Windows diagnostics receiver

Open the **Build Sofa Radio Debug Receiver** workflow. Download the `sofa-radio-debug-receiver-windows` artifact. Run `SofaRadioDebugReceiver.exe` on your Windows PC.

If you prefer running from source, install Python 3 and run:

```bash
python tools/sofa_debug_receiver.py
```

The local LAN receiver uses the Python standard library and does not need internet access. The optional GitHub sign-in/upload feature uses the network only after you explicitly connect the account.

## Local discovery and connection

1. Install the signed APK on the Android TV and start Sofa Radio TV once.
2. Open the TV's **Устройства** tab to show the universal installation/connection QR and the live list of connected controllers.
3. A controller sends a temporary local device label (platform/model) after its WebSocket connects. The TV distinguishes apps merely discovered by mDNS from controllers actually connected to the room. Labels exist in room memory only while connected and are not written to diagnostics.

4. Install the same APK on an Android phone, or build the native iOS app on a Mac and install it on an iPhone/iPad.
5. Connect the TV and phone to the same trusted, non-guest home network. The phone uses Wi-Fi; the TV can use Wi-Fi or Ethernet.
6. Open Sofa Radio on the phone. It browses for the TV automatically and opens the local controller when the room is found.
7. The TV also browses for native phone/controller announcements and shows how many controller apps it can see.
8. If automatic discovery is unavailable on the router, open the local room URL shown below the universal QR in the phone's browser. The QR itself is only for installing/opening the app; the local URL opens the browser controller.

Discovery uses Bonjour/mDNS multicast. Guest networks, client isolation, multicast filtering, or some mesh/router settings can prevent discovery or direct connections. There is no cloud or internet relay fallback.

## Background room behavior

The TV starts `RoomHostService` as an Android foreground service. The service, not the visible TV screen, owns the HTTP/WebSocket server, local queue, player and discovery sessions. Pressing Home or moving the TV app to the background does not intentionally stop the room server. Playback is paused when the TV screen leaves the foreground. The service is configured to be restarted by Android after ordinary process reclamation, and its room token and queue are stored locally.

Android can still stop foreground services because of force-stop, device/vendor power management, reboot, or system policy. Automatic boot-start is not enabled. The app must be launched on the TV to start the room service.

## In-app Android updates

Both the TV host and Android phone controller have a **Проверить обновление** action. It checks the latest public GitHub Release version, downloads the APK through the stable URL, and opens Android's system package installer. Android still requires the user to confirm installation; on some devices it may first ask to allow Sofa Radio to install packages. Updates use the permanent release signing key and should install in place without deleting the local music or queue. The update check/download is user-initiated; room traffic remains LAN-only.

## Send diagnostics from TV or phone to your PC

1. Run `SofaRadioDebugReceiver.exe` on the PC and click **Запустить приёмник**.
2. Keep the computer and the TV/phone on the same trusted home LAN.
3. In Sofa Radio, tap **Отправить диагностику на ПК**. The app automatically searches the LAN and shows the computer by name. Select it and confirm sending.
4. No IP address or pairing code needs to be typed. If the computer is not found, check that the receiver is running and allow it on the private home network in the firewall.
5. The PC saves ZIPs in `~/SofaRadioDiagnostics`.

For optional private GitHub storage, click **Подключить GitHub** in the desktop receiver. It opens the official GitHub browser/device sign-in. After you approve, the receiver creates or verifies a private `sofa-radio-diagnostics` repository. Then either click **Отправить последний ZIP** for each file or explicitly enable automatic upload in the receiver. The repository stores each original ZIP plus readable JSON/JSONL files and a `latest.md` index, so the connected GitHub reader can inspect them as text. Local copies remain on the PC. The Android app does not contain a GitHub token. See [private GitHub diagnostics](docs/DIAGNOSTICS_GITHUB.md).

Discovery uses a short UDP broadcast on local port 8791; the ZIP is sent directly over the LAN to TCP port 8790. The receiver does not send diagnostics to GitHub unless you explicitly upload a ZIP or enable its optional automatic-upload switch. The discovered pairing token is used only for the local upload request.

## Diagnostic privacy

The ZIP contains:
- app, Android version and device model
- room status, discovered/connected controller counts, queue count and playback state
- local structured event/error logs and stack traces

It does **not** contain audio, track names, room tokens, network IP addresses, or the saved music queue. Logs stay on the TV until the user explicitly presses the diagnostics-send button. The desktop receiver always saves ZIPs locally first; it uploads them to the private GitHub diagnostics repository only after manual confirmation or when the user has explicitly enabled its auto-upload option.

## Network and privacy rules

- Room traffic and discovery stay on the home LAN; the TV may use Ethernet or Wi-Fi, and phones connect over Wi-Fi.
- No Cloudflare Worker, Durable Object, R2, remote signaling server, analytics endpoint or cloud fallback is used.
- The TV publishes its room token in the local mDNS service record to allow native phone apps to connect automatically. Devices able to browse the same trusted LAN can therefore discover the room token; use a trusted, non-guest home network.
- The QR token authorizes access to the local room; anyone who can reach the TV on the same LAN and obtain the token can control the room.
- Audio is stored in the TV app's private storage.
- The phone-to-TV upload currently has a 100 MiB per-file limit.
- Router client isolation or multicast filtering can prevent discovery and device-to-device connections.
- Android's `INTERNET` manifest permission is used for local TCP sockets and user-requested diagnostics transfer to a private LAN receiver. The app does not send room traffic or usage analytics to a public server.

## Universal QR and installation route

The TV's single QR opens `https://slauka888.github.io/sofa-radio/connect/`. The Android manifest declares this URL as a verified App Link. The matching `assetlinks.json` with the permanent release-key fingerprint is stored at the root of the profile website repository; Android must verify that file before opening the installed app directly. If no app is installed, the page redirects to the stable GitHub Release APK URL. See [the Android App Links guide](docs/ANDROID_APP_LINKS.md) for the domain association details.

The browser page is served from GitHub Pages, but the room itself is never hosted there. After installation, the Android app discovers the TV over mDNS on the local network.

The iOS controller source exists, but there is no public App Store/TestFlight build yet. iPhone users currently see an availability notice on the same QR landing page. The universal page requires internet to open; an already-installed controller can still discover the TV locally when the WAN connection is unavailable.

## Android stabilization and interface design

See the [Android stabilization plan](docs/ANDROID_STABILIZATION_PLAN.md) for the ordered verification work before starting iOS device testing. Follow the shared [Sofa Radio UX/UI guidelines](docs/UX_UI_GUIDELINES.md) for new screens and interface changes.

## Current implementation status and limitations

- Android foreground-service, local-network recovery and mDNS code has been added; real Android TV/phone lifecycle and network behavior have not yet been device-tested.
- The Android phone controller is native for discovery, reconnect and diagnostic export, and uses the TV-hosted web UI for playback controls and uploads.
- The iOS SwiftUI/Bonjour controller project has been added with Wi-Fi recovery and a shareable local discovery log. Its simulator build is handled by GitHub Actions; it has not been tested on an iPhone/iPad.
- The browser controller and native apps require the TV and phone to be reachable on the same LAN.
- Audio codec support depends on the Android TV device.
- Local HTTP/WebSocket is used inside the home LAN. This is a trusted-network prototype, not a public-network service.

No third-party music is bundled with this project.
