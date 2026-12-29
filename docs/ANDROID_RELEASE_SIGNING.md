# Android release signing and first public release

A stable Android signing key is required before publishing the APK used by the TV's universal QR. Android only permits in-place updates when the installed APK and the new APK are signed with the same key. The release key is private and must never be committed to this repository or sent in a chat.

## 1. Use the generated permanent keystore

A permanent release keystore has already been generated for Sofa Radio. Download the file `sofa-radio-release.jks` supplied with the setup handoff and keep at least two secure backups outside the Git repository.

The matching base64 value and passwords are in the separate `sofa-radio-github-actions-secrets.txt` setup file. Do not regenerate the keystore: a different key would have a different certificate fingerprint and would no longer match the generated Actions secrets or the App Links association file.

Losing the keystore means Android will no longer allow in-place updates signed by this key.

## 2. Add repository Actions secrets

In GitHub, open **Settings → Secrets and variables → Actions** for this repository. Create these four repository secrets:

- `SOFA_RELEASE_KEYSTORE_BASE64` — base64-encoded contents of `sofa-radio-release.jks`
- `SOFA_RELEASE_STORE_PASSWORD` — keystore password
- `SOFA_RELEASE_KEY_ALIAS` — exactly `sofa-radio`
- `SOFA_RELEASE_KEY_PASSWORD` — password for the alias key

To encode the keystore on macOS or Linux:

```bash
base64 < sofa-radio-release.jks | tr -d '\\n'
```

Copy the single-line output directly into the secret value. Do not put the keystore file in the Git repository.

## 3. Publish the first signed APK

After the secrets exist, open **Actions → Publish Sofa Radio Android APK → Run workflow**, enter `v0.3.0`, and start the workflow from `main`. It builds the signed APK and creates the GitHub Release with the asset `sofa-radio.apk`. You can also publish later versions by pushing a matching `vX.Y.Z` tag.

The stable direct URL is:

`https://github.com/slauka888/sofa-radio/releases/latest/download/sofa-radio.apk`

The TV's QR landing page uses this URL as its Android install fallback. Later version tags automatically publish a replacement at the same URL.

## Existing debug installs

The public release uses the persistent private key, while GitHub Actions debug artifacts use Android's debug key. Moving an installation from a debug APK to the first signed public APK may require uninstalling the debug build first. Uninstalling removes the app's private local music and saved queue, so preserve any data that matters before switching. After the first signed APK is installed, future signed releases can update in place as long as the keystore is retained.
