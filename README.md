# ContinuityBridge2

Link two Android devices into one small "ecosystem": notifications from one device show up on the other, and the clipboard follows you between them. No cloud, no account: devices talk directly over Google's Nearby Connections API.

> **Status:** work in progress (stage 2: notification interception). Personal hobby project.

## What it does

- **Device discovery and pairing** via Nearby Connections (Bluetooth / Wi-Fi), kept alive by a foreground service.
- **Notification mirroring**: a notification listener captures notifications and sends them to the paired device, where they are re-posted.
- **Clipboard sync**: copied text on one device lands in the clipboard of the other.
- Everything travels as small JSON packets (`EcosystemPacket`: type, sender device, title, body, timestamp).

## Tech

Kotlin, Jetpack Compose, kotlinx.serialization, Google Play Services Nearby. Min SDK 29 (Android 10), target SDK 34.

## Project layout

```
app/src/main/java/com/ecosystem/continuity/
├── MainActivity.kt                      # setup UI (Compose)
├── core/
│   ├── ConnectionForegroundService.kt   # discovery, connection, packet handling
│   └── EcosystemPacket.kt               # wire format
└── services/
    └── EcosystemNotificationService.kt  # captures notifications to mirror
```

## Build

Every push to `main` builds a debug APK in GitHub Actions: open the **Actions** tab, pick the latest run, download the `ContinuityBridge-APK` artifact.

Locally (JDK 17 + Gradle 8.7):

```bash
gradle assembleDebug
# app/build/outputs/apk/debug/app-debug.apk
```

## Permissions

Bluetooth, nearby Wi-Fi devices and location (required by Android for device discovery), notifications, foreground service, and the notification-listener access that you grant manually in system settings.

## License

[MIT](LICENSE)
