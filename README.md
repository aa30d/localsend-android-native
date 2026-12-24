# LocalSend Native (Android)

A dependency-free **native Android client for the [LocalSend](https://localsend.org) v2 protocol**,
ported from the [`localsend-cli`](https://github.com/Chordlini/localsend-cli) Python implementation.

* **Runs on very old Android** — `minSdk 14` (Android 4.0), API compatibility enforced in CI via lint.
* **Zero dependencies** — no AndroidX, no support library, no external HTTP/server libs. Just the framework + a small bundled self-signed TLS keystore.
* **Send & receive** any files over the local network via UDP multicast discovery + HTTPS.
* **Share Android apps** — pick any installed app and send its **APK (including split APKs)** to another device.
* **Install split APKs** — received split app bundles are installed via the `PackageInstaller` session API.

## How it works

The app implements the same protocol as `localsend-cli`:

* Follows the official [LocalSend protocol v2](https://github.com/localsend/protocol):
  * discovery via UDP multicast `224.0.0.167:53317` (reply only to `announce: true`,
    via `POST /register`, multicast fallback) and the HTTP "legacy" subnet scan (§3.2)
    when you tap *Scan*;
  * `/register` answers with this device's info, the fingerprint is the SHA-256 of the
    per-install self-signed certificate (§2);
  * upload API `/prepare-upload` → `/upload` → `/cancel` with all status codes
    (204, 400, 401, 403, 409, 422 sha256 mismatch, 429, 500), uploader-IP checks,
    parallel uploads, chunked request bodies and stale-session expiry.
* Runs the HTTPS server on port `53317` (falling back to `53318`–`53320`).

Because it is wire-compatible, it can talk to the official LocalSend apps as well as `localsend-cli`.

## Building

Continuous integration (`.github/workflows/build.yml`) builds a debug APK, runs Android Lint
with `NewApi` as a hard error (so no call above API 14 slips in unguarded), and uploads the APK
as the `localsend-native-apk` artifact. To build locally you need JDK 17, the Android SDK
(platform 33, build-tools 33.0.2) and Gradle 7.6:

```bash
gradle :app:assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

Install on a device:

```bash
adb install app/build/outputs/apk/debug/app-debug.apk
```

## Usage

1. Open the app (it starts the LocalSend engine automatically and shows a persistent notification).
2. **Send** tab: tap *Add files* or *Add apps*, then tap a discovered device to send.
3. **Receive** tab: keep *Auto-accept* on (default) and other devices can push files to you.
   Received files land in the public **`Download/LocalSend/`** folder (Android 6–10 ask for the
   storage permission once; if it is denied, files go to the app's private folder instead).
4. **Apps** tab: select one or more installed apps and *Send selected to device*.
   When a transfer contains split APKs, use *Install APK(s)* to install the bundle.
5. On Android 8+ you must allow *Install unknown apps* for this app (button on the Receive tab)
   before installing received APKs.

## Project layout

```
app/src/main/java/com/localsend/nativeclient/
  Engine.java        # discovery, HTTPS server, send/receive client
  TlsManager.java    # bundled self-signed keystore + trust-all client
  ApkUtils.java      # list/share installed apps, install split APKs
  LocalSendApp.java  # application + engine owner
  LocalSendService.java # foreground service (keeps engine alive)
  MainActivity.java  # UI (Send / Receive / Apps / Settings)
app/src/main/res/raw/localsend_keystore  # bundled PKCS12 keystore
```

## License

MIT (same as `localsend-cli`).
