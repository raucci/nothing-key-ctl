# EssentialMedia (`nothing-key-ctl`)

Android utility (pure Java + Android SDK, no Gradle wrapper bloat) that remaps the **Nothing Phone (3a) Essential Key** to toggle media playback and synchronize **Sony ULT WEAR** noise control modes via direct Bluetooth RFCOMM.

## Architecture & Key Components

- **Hardware Key Capture (`EssentialKeyService.java`):**
  - Uses an `AccessibilityService` (`flagRequestFilterKeyEvents`) to intercept the Essential Key (`scan=250` / GPIO key events) while the screen is on.
  - Falls back to a local TCP **Pocket Bridge** (`127.0.0.1:18765`) fed by a detached shell daemon (`essential_pocket.sh`) watching `NtEssentialKeyImpl` system logcat events when the screen is off.
- **Media Control (`MediaHelper.java`, `MediaNotifService.java`):**
  - Dispatches play/pause directly through the active `MediaController` (`NotificationListenerService`) for low latency, falling back to `KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE`.
- **Sony Bluetooth V2 RFCOMM Client (`SonyV2Client.java`):**
  - Connects directly to paired Sony ULT WEAR headphones over RFCOMM (`956c7b26-d49a-4ba8-b03f-b17d393cb6e2` / `956c7b26-b496-4447-ad7b-3a47900d8c86`) using Sony's MDR V2 framing (`0x3E` / `0x3C` markers and byte escaping).
  - Switches `Pause -> Ambient Sound (lv 20)` and `Play -> ANC` in ~120 to 190 ms.
- **PC-Free Reboot Recovery (`AdbTlsClient.java`, `AdbKeyUtil.java`, `SystemEventReceiver.java`):**
  - Generates and stores a device-local RSA-2048 keypair and self-signed X.509 certificate.
  - On boot or unlock, uses Wireless Debugging over loopback (`127.0.0.1` via TLS 1.3) and `WRITE_SECURE_SETTINGS` to re-arm the Pocket Bridge daemon (`uid=2000`) without requiring a PC connection.

## Build & Setup

- **CI Build:** `.github/workflows/build.yml` compiles with `javac`, `d8`, `aapt2`, and `apksigner` and publishes the signed APK to GitHub Releases.
- **One-time ADB provisioning:**

```bash
python setup_adb.py
```

Set `ADB_SERIAL=<device_id>` if multiple Android devices are connected.
