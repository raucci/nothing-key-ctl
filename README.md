# EssentialMedia (`nothing-key-ctl`)

Android utility (pure Java + Android SDK, no Gradle wrapper bloat) that remaps the **Nothing Phone (3a) Essential Key** to control media playback and synchronize headset noise control modes over direct Bluetooth RFCOMM (**Sennheiser MOMENTUM 4** and **Sony ULT WEAR**), plus a token-protected LAN API for PC hotkey control.

## Architecture & Key Components

- **Hardware Key Capture (`EssentialKeyService.java`):**
  - Uses an `AccessibilityService` (`flagRequestFilterKeyEvents`) to intercept the Essential Key (`scan=250` / GPIO key events) while the screen is on.
  - Falls back to a local TCP **Pocket Bridge** (`127.0.0.1:18765`) fed by a detached shell daemon (`essential_pocket.sh`) watching `NtEssentialKeyImpl` system logcat events when the screen is off.
- **Media Control & Game Mode (`MediaHelper.java`, `MediaNotifService.java`):**
  - Dispatches play/pause directly through the active `MediaController` (`NotificationListenerService`) for low latency, falling back to `KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE`.
  - When no media is active (e.g., in-game), single-click toggles noise control (`Transparency / Ambient <-> ANC`) without accidentally triggering playback.
- **Sennheiser MOMENTUM 4 GAIA v3 RFCOMM Client (`Momentum4GaiaClient.java`):**
  - Connects over Bluetooth Classic RFCOMM (`a2129ff3-081b-4c45-8afe-469d9c4842ec`) using Qualcomm GAIA v3 framing (`vendor 0x0495`, feature 13 noise control; tested on firmware `3.38.3`).
  - Uses a cached socket for fast toggling between `Transparency 100%` and `ANC 100%` (~46 to 48 ms on cached link).
- **Sony Bluetooth V2 RFCOMM Client (`SonyV2Client.java`):**
  - Connects directly to paired Sony ULT WEAR headphones over RFCOMM (`956c7b26-d49a-4ba8-b03f-b17d393cb6e2` / `956c7b26-b496-4447-ad7b-3a47900d8c86`) using Sony's MDR V2 framing (`0x3E` / `0x3C` markers and byte escaping).
  - Switches `Pause -> Ambient Sound (lv 20)` and `Play -> ANC` in ~120 to 190 ms.
- **PC-Free Reboot Recovery (`AdbTlsClient.java`, `AdbKeyUtil.java`, `SystemEventReceiver.java`):**
  - Generates and stores a device-local RSA-2048 keypair and self-signed X.509 certificate.
  - On boot or unlock, uses Wireless Debugging over loopback (`127.0.0.1` via TLS 1.3) and `WRITE_SECURE_SETTINGS` to re-arm the Pocket Bridge daemon (`uid=2000`) without requiring a PC connection.

## LAN API (`:18766`)

An optional local HTTP endpoint runs on port `18766` (enabled by default, toggleable in the app UI under `Controle LAN via PC (:18766)`) so a PC hotkey tool can query headset status or toggle noise control over the local network.

- **Security:**
  - Accepts connections only from private LAN IP ranges (`403 lan_only` otherwise).
  - Requires a 128-bit hex `token` query parameter generated per device via `SecureRandom` and verified in constant time with `MessageDigest.isEqual` (`401 unauthorized` on mismatch).
  - No IP addresses or tokens are stored in the repository.

- **Endpoints (`GET` only):**
  - `GET /status?token=<token>`
    - Returns the currently active supported headset name.
    - Response (`200 OK`): `{"ok":true,"headset":"<name>"}`
  - `GET /m4?mode=ambient|anc&token=<token>`
    - Switches the active supported headset between `ambient` (Transparency / Ambient Sound) and `anc`.
    - Response (`200 OK`): `{"ok":true,"ms":<elapsed_ms>,"result":"<status>"}`
    - Error responses: `400 bad_mode` (invalid `mode`), `404 not_found`, `502` (Bluetooth command failed).

## Build & Setup

- **CI Build:** `.github/workflows/build.yml` compiles with `javac`, `d8`, `aapt2`, and `apksigner` and publishes the signed APK to GitHub Releases.
- **One-time ADB provisioning:**

```bash
python setup_adb.py
```

Set `ADB_SERIAL=<device_id>` if multiple Android devices are connected.
