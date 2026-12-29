# Android App Links domain verification

The TV QR points to:

\`https://slauka888.github.io/sofa-radio/connect/\`

The Android manifest now declares this HTTPS path as a verified App Link for package \`com.sofaradio.tv\`. Android only opens the installed app directly after it verifies the domain's Digital Asset Links file.

## Why the association file is not committed here yet

Android requires the SHA-256 certificate fingerprint of the APK's signing certificate. The fingerprint is only known after the persistent private release keystore has been created. A temporary debug certificate is not suitable: debug keys can differ between CI runs and would break verification and future updates.

The file must be served from the origin root:

\`https://slauka888.github.io/.well-known/assetlinks.json\`

The QR landing page lives in the Sofa Radio project site at a subpath, but Android requires \`.well-known/assetlinks.json\` at the domain root. The root GitHub Pages site is the separate repository \`slauka888/slauka888.github.io\`.

## Finalize after creating the release keystore

1. Follow [ANDROID_RELEASE_SIGNING.md](ANDROID_RELEASE_SIGNING.md) and create the permanent \`sofa-radio-release.jks\` with alias \`sofa-radio\`.
2. Read its public SHA-256 certificate fingerprint:

   \`\`\`bash
   keytool -list -v -keystore sofa-radio-release.jks -alias sofa-radio
   \`\`\`

3. Publish this JSON at \`.well-known/assetlinks.json\` in \`slauka888/slauka888.github.io\`, replacing the fingerprint placeholder with the exact colon-separated SHA-256 value:

   \`\`\`json
   [
     {
       "relation": ["delegate_permission/common.handle_all_urls"],
       "target": {
         "namespace": "android_app",
         "package_name": "com.sofaradio.tv",
         "sha256_cert_fingerprints": [
           "AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99"
         ]
       }
     }
   ]
   \`\`\`

4. Confirm the file is publicly served as JSON at the exact origin-root URL above.

Once Android verifies the association, scanning the QR with the app installed opens Sofa Radio directly, without first displaying the web page. When the app is not installed, the QR opens the landing page, which immediately sends Android to the stable APK download URL. Android's normal install confirmation remains required.

The public certificate fingerprint is not a secret. The keystore and its passwords are private and must never be committed or shared.
