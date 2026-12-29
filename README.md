# Sofa Radio

A local-first home music room MVP. The current GitHub Pages build plays audio files selected on the current device; it does not yet synchronize devices or transfer audio over WebRTC.

## Run locally

Open `index.html` from a local web server (recommended) or publish the repository with GitHub Pages.

## Publish with GitHub Pages

Repository Settings → Pages → Deploy from a branch → `main` → `/ (root)`. The included workflow can also deploy Pages when GitHub Pages is enabled with GitHub Actions as the source.

## Current MVP

- Responsive browser music player
- Local file selection and playback
- Queue, shuffle, previous/next
- Shareable room URL and room code (demo only; no live signaling)
- No music is uploaded to a server

## Roadmap

1. WebRTC signaling and peer-to-peer file transfer
2. TV receiver view and shared queue
3. IndexedDB persistence for the library/cache
4. Provider adapters, respecting each service's embed/API terms

No third-party music is bundled with this project.
