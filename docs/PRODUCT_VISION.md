# Sofa Radio — product vision

## The product in one sentence

Sofa Radio is a shared, local-first music room: the TV is the room's player and display; phones are the remotes and music contributors.

## The intended experience

1. **Open the room on the TV.** Sofa Radio starts one room on the trusted home network. The TV can stay connected while the app screen is in the background.
2. **Join from a phone.** A phone discovers the TV automatically and opens a remote without accounts, pairing to a cloud service, or an internet relay.
3. **Build one shared queue.** A person chooses audio files on the TV or adds them from a phone. Everyone sees the same queue and can select a particular track, not just skip forwards or backwards.
4. **Listen together.** The TV owns playback, queue order and now-playing state. Controllers send commands; the TV reports the authoritative state back to every connected controller.
5. **Make the TV feel like a music product.** The TV screen should show clear now-playing information, a genuinely usable queue, connected people/devices, and a visualizer that demonstrably reacts to the room's audio session.

## Product principles

- **Local first:** media transfer, playback and remote control stay on the home LAN. No cloud audio relay or analytics.
- **One shared truth:** the TV host owns playback and queue state; phones do not maintain competing copies.
- **Selectable music:** queue rows are controls. Choosing a song starts that song on the TV.
- **Understandable metadata:** prefer embedded artist/title tags; show the actual audio format as a small badge; fall back to a cleaned filename when tags are absent.
- **TV-safe layout:** controls must stay inside their cards at 720p and 1080p, be reachable by D-pad, and remain readable with TV overscan and larger text.
- **Honest visualizer:** distinguish “effect attached” from “audio frames received”. A running animation with no audio signal must not be presented as a working visualizer.
- **Trustworthy diagnostics:** technical logs are local by default and can be explicitly exported. They contain no audio or track names.

## What makes it useful

The benefit is not another music player with a TV screen. It is a small shared jukebox for a living room: a person adds music, another picks the next track from a phone, and the TV keeps the shared room state visible.

## Readiness bar

Before calling the product ready for people outside development, verify all of the following on physical devices:

- TV layout tested at 720p and 1080p with overscan, D-pad focus, and real text scaling.
- Queue supports select/play, and its state stays synchronized across two phones and the TV.
- Add, next, previous, pause/resume, completion/auto-next, restart and queue persistence all work.
- Phone-to-TV discovery and audio transfer work on the actual home LAN, including Ethernet TV + Wi-Fi phone.
- Visualizer receives FFT frames from the real TV playback session and visibly reacts to multiple songs; no-audio or permission failures are clearly explained.
- Ten-minute idle and background/foreground tests do not drop the room or lose queue state.

Passing compilation and emulator screenshots alone is not enough. The emulator has no real TV audio route and cannot prove the hardware visualizer path.
