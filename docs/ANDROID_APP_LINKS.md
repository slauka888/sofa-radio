# Android App Links domain verification

The TV QR points to:

\`https://slauka888.github.io/sofa-radio/connect/\`

The Android manifest now declares this HTTPS path as a verified App Link for package \`com.sofaradio.tv\`. Android only opens the installed app directly after it verifies the domain's Digital Asset Links file.

## Why the association file is not committed here yet

Android requires the SHA-256 certificate fingerprint of the APK's signing certificate. The fingerprint is only known after the persistent private release keystore has been created. A temporary debug certificate is not suitable: debug keys can differ between CI runs and would break verification and future updates.

The file must be served from the origin root:

\`https://slauka888.github.io/.well-known/assetlinks.json\`

The QR landing page lives in the Sofa Radio project site at a subpath, but Android requires \`.well-known/assetlinks.json\` at the domain root. The root GitHub Pages site is the separate repository \`slauka888/slauka888.github.io\`.

## Publish the domain association file

The permanent release keystore has been generated. Its public SHA-256 certificate fingerprint is:

\`9B:E6:52:00:44:BB:98:D8:C1:34:3C:6C:C2:BB:D8:86:7D:97:C7:20:63:6E:EA:56:7B:9E:FB:F1:62:51:83:31\`

The matching complete JSON file is supplied as \`assetlinks.json\`. Publish it at \`.well-known/assetlinks.json\` in the separate profile website repository \`slauka888/slauka888.github.io\`. The exact public URL must be:

\`https://slauka888.github.io/.well-known/assetlinks.json\`

The fingerprint is public and is not a secret. The keystore and its passwords must stay private. The GitHub connection available in this session could read the profile website repository but rejected writes to it, so this one public file still needs to be added through that repository's GitHub web UI or another authorized write method.

Once Android verifies the association, scanning the QR with the app installed opens Sofa Radio directly, without first displaying the web page. When the app is not installed, the QR opens the landing page, which immediately sends Android to the stable APK download URL. Android's normal install confirmation remains required.

The public certificate fingerprint is not a secret. The keystore and its passwords are private and must never be committed or shared.
