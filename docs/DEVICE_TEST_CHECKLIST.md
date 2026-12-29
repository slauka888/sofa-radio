# Device verification checklist (not yet executed)

This is a future manual test plan. No real-device checks are implied by this document.

## 1. Android TV room startup

- [ ] Install the latest debug APK on Android TV and open Sofa Radio TV.
- [ ] Confirm the status says the room is available on the local network.
- [ ] Confirm the QR URL is shown and the QR code is generated.
- [ ] Confirm logs include `room_service.created`, `room.local_server_started`, `mdns.tv_service_registered` and `mdns.phone_discovery_started`.

## 2. TV remote navigation (D-pad)

- [ ] On first launch, the **Обзор** tab is visibly focused.
- [ ] Use only the physical TV remote: Up/Down/Left/Right moves the visible focus ring between controls.
- [ ] Press OK/Select on **Добавить музыку**, **Играть / Пауза**, **Предыдущий трек**, **Следующий трек** and diagnostics; each action is activated once.
- [ ] Use Left/Right to move between **Обзор** and **Устройства** tabs; the focused tab is visibly highlighted.
- [ ] After changing tabs, focus remains on the selected tab and does not disappear into a hidden panel.
- [ ] From **Устройства**, press Back and confirm it returns to **Обзор**; from **Обзор**, Back leaves the screen while Home goes to the TV launcher.
- [ ] If the TV remote has dedicated media keys, verify Play, Pause, Play/Pause, Next and Previous control the room while Sofa Radio TV is open.

## 3. TV dashboard and universal QR

- [ ] Open the **Устройства** tab with the TV remote.
- [ ] Confirm one QR is displayed and points to the GitHub Pages connection page.
- [ ] Confirm the local LAN room URL is displayed separately as a manual fallback.
- [ ] Connect an Android controller and confirm its platform/model label appears in the connected-device list.
- [ ] Close the controller and confirm its name disappears while the connected count decreases.
- [ ] Confirm mDNS-discovered app count is shown separately from active WebSocket clients.
- [ ] Scan the QR from Android with the app installed and confirm the app opens.
- [ ] Scan from Android without the app and confirm the browser falls back to the direct APK download.
- [ ] Confirm Android still presents its normal unknown-app/install confirmation.
- [ ] Confirm iPhone displays the current App Store/TestFlight availability message.

## 4. Background behavior

- [ ] Connect one phone controller and confirm it shows the TV as connected.
- [ ] Start local audio playback.
- [ ] Press Home on the TV remote.
- [ ] Confirm audio pauses.
- [ ] Confirm the phone still shows the room and can change queue/control state.
- [ ] Reopen Sofa Radio TV and confirm queue, current track and connected-client count are still visible.
- [ ] Expected TV log: `playback.paused_when_tv_app_backgrounded`; there should be no `room_service.stopping` or server-stop event during a normal Home transition.

## 5. Android phone automatic discovery

- [ ] Install the same APK on an Android phone.
- [ ] Connect TV and phone to the same trusted, non-guest home LAN (phone over Wi-Fi; TV over Wi-Fi or Ethernet).
- [ ] Open the phone app without scanning the QR code.
- [ ] Confirm it finds the TV and opens the local controller.
- [ ] Confirm the TV screen reports at least one discovered controller app.
- [ ] Expected phone logs include `phone.mdns_start_requested`, `mdns.phone_service_registered`, `mdns.tv_discovery_started`, `mdns.tv_service_found`, `mdns.tv_service_resolved` and `phone.controller_page_loaded`.
- [ ] Expected TV log includes `mdns.phone_discovered`.

## 6. iPhone automatic discovery

- [ ] Build and sign the iOS app in Xcode on a Mac.
- [ ] Install it on an iPhone/iPad and approve the Local Network permission.
- [ ] Open Sofa Radio and confirm the TV is found without QR scanning.
- [ ] Confirm the controller page loads from the TV's local address.
- [ ] Confirm the TV discovers the iOS controller service.

## 7. Queue, upload and playback

- [ ] Add one small audio file from a phone.
- [ ] Confirm it appears in the TV queue and on all connected controllers.
- [ ] Start, pause, skip forward and skip backward from the phone.
- [ ] Pause a playing track, wait briefly, then press Play; playback resumes from the paused position rather than restarting the file.
- [ ] Send Home while a track is still preparing; it must not start later while the TV app remains in the background.
- [ ] Let a track finish; the next item starts only while playback remains requested. Pause around the transition and confirm no unexpected auto-start.
- [ ] Confirm the TV log contains the matching `remote_command.*`, `audio.uploaded`, `queue.track_added` and `playback.track_prepared` events.
- [ ] Confirm the audio file remains on the TV and plays with Wi-Fi internet access disabled, as long as the local Wi-Fi LAN remains active.

## 8. Diagnostics

- [ ] Run the desktop debug receiver.
- [ ] Pair the TV with its local IP and PIN.
- [ ] Send a ZIP using the TV's one-click diagnostics button.
- [ ] Attach the ZIP to the development conversation for review.
- [ ] Confirm the ZIP does not contain audio, track names, room tokens or local IP addresses.

## 9. Network edge cases

- [ ] Repeat TV-host discovery with the TV connected by Ethernet and the phone connected by Wi-Fi to the same LAN.
- [ ] Later, separately verify Wi-Fi loss and recovery.
- [ ] Later, verify a router with multicast/client isolation disabled and enabled.
- [ ] Record whether mDNS returns after changing Wi-Fi or restarting the router.
- [ ] Do not interpret failure on a guest network or client-isolated SSID as an internet/server defect: Sofa Radio intentionally has no WAN relay fallback.

## Current boundary

Android APK compilation and the desktop receiver build/tests are checked by GitHub Actions. Real Android TV/phone behavior and iOS runtime behavior have not yet been tested on devices. The iOS simulator build is a compile-only workflow, not a runtime/device test.
