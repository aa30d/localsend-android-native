# LocalSend Native (Android)

A lightweight **native Android client for the [LocalSend](https://localsend.org) v2 protocol**,
ported from the [`localsend-cli`](https://github.com/Chordlini/localsend-cli) Python implementation.

* **Runs on very old Android** — `minSdk 14` (Android 4.0), API compatibility enforced in CI via lint.
* **Minimal dependencies** — no AndroidX, no support library, no HTTP/server libs. The only
  library is BouncyCastle's pure-Java TLS stack, used on Android 4.x (see below) and shrunk by R8.
* **Works with encryption on, even on Android 4.x** — Android < 5 has no AES-GCM and keeps
  TLS 1.2 off, so official LocalSend apps reject its handshakes. Below API 21 the app uses the
  bundled BouncyCastle TLS 1.2/1.3 stack (ECDHE + AES-GCM / ChaCha20) for both sending and
  receiving; Android 5+ uses the system TLS.
* **Progress & speed** for sending and receiving (bytes, MB/s, time left); every error can be
  tapped to view or long-pressed to copy.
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
2. **Send** tab: tap *Add files* or *Add apps* (or share files into the app from any other app),
   then tap a discovered device to send. Picked files are streamed directly from their
   source, nothing is copied first.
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
  TlsManager.java    # per-install TLS identity + trust-all system TLS client
  LegacyTls.java     # BouncyCastle TLS server/client for Android < 5
  SimpleHttpClient.java # tiny HTTP/1.1 client over LegacyTls
  RateMeter.java     # transfer progress / speed
  ApkUtils.java      # list/share installed apps, install split APKs
  LocalSendApp.java  # application + engine owner
  LocalSendService.java # foreground service (keeps engine alive)
  MainActivity.java  # UI (Send / Receive / Apps / Settings)
```

## License

MIT (same as `localsend-cli`).
