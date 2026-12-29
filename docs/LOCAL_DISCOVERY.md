# Local discovery protocol

Sofa Radio uses Bonjour/DNS-SD (mDNS) only on the current local network. There is no cloud directory, internet relay, external DNS service or remote signaling component.

## TV room advertisement

| Field | Value |
|---|---|
| Service type | `_sofaradio._tcp.` |
| TCP port | `8787` |
| TXT `protocol` | `1` |
| TXT `token` | Per-installation room access token, persisted in Android private preferences |

The service is registered only after the TV's local HTTP/WebSocket server starts. Native phone clients resolve the service, read the TXT token and open:

```text
http://<resolved-local-host>:8787/?token=<room-token>
```

The TV-hosted page then establishes the local WebSocket connection at `/ws` and uses `/api/upload` for direct audio uploads.

## Phone/controller presence

| Field | Value |
|---|---|
| Service type | `_sofaradio-controller._tcp.` |
| TCP port | Ephemeral local port owned by the phone presence listener |
| TXT `protocol` | `1` |

Android and iOS controller apps publish this service while their discovery screen is active. The TV browses for it and records only the discovered service count/name for its on-screen status and local diagnostics. The TV does not connect to the phone's presence endpoint.

## Pairing and privacy

- Both service types are restricted to the local network.
- The room token is deliberately included in the room's local mDNS TXT record to enable automatic native discovery without QR scanning.
- Therefore, any device able to browse the same trusted LAN can discover the room token. Use a trusted home network; do not put the TV on an untrusted guest/public Wi-Fi network.
- The QR code carries the same room URL as an alternative for devices without a native controller.
- There are no analytics, remote services, cloud fallback, or audio uploads to internet endpoints.
- Router client isolation or multicast filtering may block discovery or direct device-to-device traffic.

## Compatibility contract

Keep the service names, TXT keys and protocol version aligned across:
- Android TV `RoomHostService`
- Android phone `PhoneControllerActivity`
- iOS `RoomDiscovery`

When changing the protocol, preserve the QR/browser controller until all native clients have been updated.
