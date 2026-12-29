# Sofa Radio

A local-first home music room MVP. The current GitHub Pages build plays audio files selected on the current device; it does not yet synchronize devices or transfer audio over WebRTC.

## Run locally

Open `index.html` from a local web server (recommended) or publish the repository with GitHub Pages.

## Publish with GitHub Pages

Repository Settings → Pages → Build and deployment → Source: `GitHub Actions`. The first workflow run cannot configure Pages until Pages is enabled in repository settings.

## Current MVP

- Responsive browser music player
- Local file selection and playback
- Local music library persisted in browser IndexedDB (files stay on this device)
- Queue, shuffle, previous/next
- Full-screen TV display mode with keyboard controls and optional screen wake lock
- Shareable room URL and room code (demo only; no live signaling yet)
- Media-session controls where the browser and operating system support them
- No music is uploaded to a server

## Roadmap

1. Realtime room service: phone-to-TV connection, shared playback state and shared queue
2. WebRTC peer-to-peer file transfer
3. IndexedDB storage quotas, import/export and cache management
4. Provider adapters, respecting each service's embed/API terms

No third-party music is bundled with this project.
