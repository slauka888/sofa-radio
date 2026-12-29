# Android App Links domain verification

The TV QR points to:

`https://slauka888.github.io/sofa-radio/connect/`

The Android manifest declares this HTTPS path as a verified App Link for package `com.sofaradio.tv`. Android opens the installed app directly only after it verifies the site's Digital Asset Links association.

## Domain association file

The required file is stored in the root profile website repository `slauka888/slauka888.github.io` at `.well-known/assetlinks.json`.

The exact public URL is:

`https://slauka888.github.io/.well-known/assetlinks.json`

The file contains the public SHA-256 fingerprint of the permanent Sofa Radio release certificate:

`9B:E6:52:00:44:BB:98:D8:C1:34:3C:6C:C2:BB:D8:86:7D:97:C7:20:63:6E:EA:56:7B:9E:FB:F1:62:51:83:31`

The profile repository contains this association file. The file is public and is not a secret; the private keystore and its passwords must stay outside Git and remain backed up securely.

## What still needs verification

After the root GitHub Pages deployment serves the file at the exact URL above, Android must verify the association on a device. The source file being present in GitHub is not, by itself, proof that every Android device has completed domain verification.

When verification succeeds, scanning the QR with the signed app installed should open Sofa Radio directly. When the app is not installed, the QR opens the landing page and redirects to the stable APK download URL. Android's normal install confirmation remains required.

If direct app opening does not happen, first open the public `assetlinks.json` URL in a browser and check that it returns the expected JSON without an HTML 404 page. Then check App Links verification in Android settings. Do not replace the signing key to fix an association problem; update the public fingerprint only if the actual release certificate changes.
