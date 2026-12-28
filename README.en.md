# Continuity Bridge

[🇺🇦 Українська](README.md) · 🇬🇧 English

A self-made Android + Windows "ecosystem" in the spirit of Apple Continuity: notifications, calls, clipboard and files shared between your phone, tablet and PC. No third-party account or cloud server: devices connect directly over Wi-Fi, or through a tiny relay of your own on Cloudflare that only forwards encrypted bytes.

> A personal hobby project. It runs on the author's Pixel, Samsung tablet and Windows 11 PC. Use at your own risk.

| Phone | Phone (dark) |
| --- | --- |
| ![Home](docs/screenshots/phone-home.png) | ![Dark](docs/screenshots/phone-home-dark.png) |

| Tablet: home | Tablet: desk mode |
| --- | --- |
| ![Tablet](docs/screenshots/tablet-home.png) | ![Desk mode](docs/screenshots/tablet-desk.png) |

Screenshots come from an emulator and contain no personal data. The app UI is in Ukrainian.

## Features

### Phone ↔ PC
- send files both ways (they land in `Downloads/Continuity Bridge`);
- file access: the PC sees the phone storage (after granting "All files access"), the phone sees chosen PC folders;
- a shared Google Drive folder for files needed offline;
- clipboard sync with one button;
- lock the PC from the phone;
- phone notifications on the PC;
- incoming-call window on the PC (answer, reject, mute; the call itself stays on the phone);
- autostart with Windows.

### Two Android devices
Direct link over Bluetooth and Wi-Fi (Google Nearby Connections): mirrored notifications, clipboard sending, code-confirmed pairing with automatic reconnect, background operation. Needs Android 10+ with Google Play services.

### Tablet (work in progress)
Notification island, standby clock, desk mode for keyboard and mouse, and a custom home screen called CatPix. It lives in separate branches (`feature/launcher` and others) and is not in stable releases yet.

## Install

1. Download `ContinuityBridge.apk` from [Releases](https://github.com/Drinn08/ContinuityBridge2/releases/latest) and install it on Android 10 or newer (allow installs from unknown sources).
2. On the PC you need the MyIsland island app (a separate project, not published yet) or the legacy `ContinuityBridge.exe` built from `windows/`.
3. Pair the devices: tap "Find computer" on the phone, confirm on the PC, compare the code on both. At home both must be on the same Wi-Fi; away from home the Cloudflare relay is used. The app then updates itself from Releases.

## Privacy

- No Continuity account, ads or analytics.
- Notifications, clipboard and files travel only between your own devices, encrypted (TLS). The relay sees only encrypted bytes.
- The crash log stays on the device and never contains notification text, addresses or file names.
- Google sign-in is used only for the shared Drive folder and device discovery.
- Found a vulnerability? Open an [issue](https://github.com/Drinn08/ContinuityBridge2/issues) without exploit details.

## Build

GitHub Actions builds the APK and the Windows app on every push to `main` or `feature/…`: **Actions → Build Continuity APK**. The Windows app also builds locally with `powershell -ExecutionPolicy Bypass -File windows\build.ps1`. Details on the code layout are in the Ukrainian README and `CLAUDE.md`.

## License

[MIT](LICENSE).
