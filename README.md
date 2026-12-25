# LocalSend Native (Android)

A lightweight **native Android client for the [LocalSend](https://localsend.org) v2 protocol**,
ported from the [`localsend-cli`](https://github.com/Chordlini/localsend-cli) Python implementation.

* **Runs on very old Android** — `minSdk 14` (Android 4.0), API compatibility enforced in CI via lint.
* **Minimal dependencies** — no AndroidX, no support library, no HTTP/server libs. Only
  BouncyCastle's pure-Java TLS stack (used on Android 4.x, see below) and ZXing core (QR decoding),
  both shrunk by R8.
* **Works with encryption on, even on Android 4.x** — Android < 5 has no AES-GCM and keeps
  TLS 1.2 off, so official LocalSend apps reject its handshakes. Below API 21 the app uses the
  bundled BouncyCastle TLS 1.2/1.3 stack (ECDHE + AES-GCM / ChaCha20) for both sending and
  receiving; Android 5+ uses the system TLS.
* **Progress & speed** for sending and receiving (bytes, MB/s, time left); every error can be
  tapped to view or long-pressed to copy.
* **Send & receive** any files over the local network via UDP multicast discovery + HTTPS.
* **Share Android apps** — pick any installed app and send its **APK (including split APKs)** to another device.
* **Install split APKs** — received split app bundles are installed via the `PackageInstaller` session API.
* **Chat-style UI** — every device is a conversation with file/text bubbles, live progress,
  cancel, open and install. Home has big *Send* / *Receive* buttons and quick actions.
* **Send anything** — apps, photos/videos/music, files, **whole folders** (sub-folders kept) and
  **text messages** (shown as text in the official apps); search in every tab.
* **Receive by QR** — the Receive page shows this device's address as a QR code and as text;
  the other device **scans it with the built-in QR scanner** (or uses *Send to address*), which
  connects even when multicast discovery is blocked.
* **Games with OBB data** — apps whose `Android/obb/<package>` folder holds files get an *OBB*
  badge; the expansion files are sent along automatically and put back in place when the app is
  installed from LocalSend Native.
* **Translations** — English and Persian (فارسی) with a full right-to-left layout on Android 4.2+;
  pick the language in *Settings* (or follow the system). Device names use the official app's
  translated name lists.
* **LocalSend look** — the official teal colour scheme, dark mode and Material You dynamic
  colour (Android 12+); device names from the official LocalSend name generator ("Smart Mango").
* **Your save folder** — `Download/LocalSend` by default, or any folder (Android 5+ folder picker,
  or a path); received files can be sorted into sub-folders by type and are listed by type in
  *Received files*.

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

1. Open the app — it starts the LocalSend engine (persistent notification) and stops it, freeing
   the port, when you leave the app.
2. **Send**: pick apps, media, files/folders or type a text (or *Share* into the app from any
   other app), tap *Send* and choose a device — or *Enter address* (`192.168.1.5` or
   `192.168.1.5:53317`). The transfer opens as a chat with progress and speed.
3. **Receive**: other devices see you by name; the page shows your address and a QR code.
   With *Accept automatically* off you are asked for every transfer. Without Wi-Fi, turn on the
   hotspot and connect the other device to it — no internet needed.
4. **History**: all conversations; long-press to delete. *Received files* lists everything by type.
5. **Settings**: device name (with the official random generator), save folder, sort by type,
   auto-accept, install permission, theme (system/light/dark), dynamic colour, network info.
6. Received apps (including split APKs) get an *Install app* button in the chat. On Android 8+
   allow *Install unknown apps* for this app first (Settings → Receive).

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
  Hub.java           # engine events -> conversations, sending, installs
  MessageStore.java  # conversation history (JSON in app storage)
  BaseActivity.java  # theme, incoming-request sheet, device picker
  MainActivity.java  # Home / History / Settings
  SendActivity.java  # select apps, media, files, folders, text (+ search)
  ReceiveActivity.java # address + QR code, waiting / progress, offline help
  ChatActivity.java  # one conversation
  ReceivedFilesActivity.java # received files by type
  Ui.java, Palette.java # code-only widget toolkit, Material 3 colours (teal / dynamic)
  QrCode.java, AliasGenerator.java, FileKinds.java, SafStorage.java, FilesProvider.java
```

## License

MIT (same as `localsend-cli`).
