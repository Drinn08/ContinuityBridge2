# ContinuityBridge2

Personal hobby Android app that links two Android devices into one small "ecosystem" (think Apple Continuity, on Android): notification mirroring and clipboard sync, peer-to-peer, no cloud, no account.

Owner: Андрій. Reply to him in Ukrainian: short, informal, a bit of humor. If he is wrong, say so directly. Code identifiers, commit messages and this file stay in English; UI strings and code comments are currently in Ukrainian, keep that style.

## Stack

- Kotlin, Jetpack Compose (Material 3), kotlinx.serialization (JSON), coroutines
- Google Play Services Nearby Connections (`play-services-nearby`), strategy `P2P_POINT_TO_POINT`
- minSdk 29, targetSdk/compileSdk 34, JDK 17, Gradle 8.7
- `dev.rikka.shizuku` is in dependencies but not used yet (candidate for background clipboard, see Roadmap)

## Layout

```
app/src/main/java/com/ecosystem/continuity/
├── MainActivity.kt                      # setup UI (Compose): permissions, battery, listener access, test buttons
├── core/
│   ├── ConnectionForegroundService.kt   # Nearby advertise/discover/connect, packet send/receive, mirrored notifications
│   └── EcosystemPacket.kt               # wire format: type, senderDevice, title, body, extraData, timestamp
└── services/
    └── EcosystemNotificationService.kt  # NotificationListenerService, builds NOTIFICATION packets
```

## How it works

- `ConnectionForegroundService` advertises and discovers at the same time with one `SERVICE_ID`. On connect it stops both, on disconnect it restarts them.
- State is exposed to the UI through `MutableStateFlow` fields in the service companion object. `sendPacket()` goes through a static `instance`.
- Packet types are plain strings: `NOTIFICATION`, `CLIPBOARD`, `PING`. Receiving a `NOTIFICATION` re-posts it on the `continuity_mirror_channel`; receiving a `CLIPBOARD` sets the primary clip.
- `EcosystemNotificationService` skips ongoing notifications, its own package (loop protection) and empty bodies.

## Build and check

```bash
gradle assembleDebug            # no Gradle wrapper in the repo yet; use Gradle 8.7 + JDK 17
# output: app/build/outputs/apk/debug/app-debug.apk
```

- CI (`.github/workflows/build.yml`) builds a debug APK on every push to `main`.
- There are no tests yet. New logic that does not touch Android APIs (packet encoding, filtering, dedupe, role selection) goes into `app/src/test` as plain JVM tests.
- Anything that touches Nearby, notifications or clipboard can only be verified on two real devices. Say clearly when you could not verify it.

## Hard rules

1. Never call `acceptConnection` without checking `ConnectionInfo.authenticationDigits` / authentication token against a user confirmation or a stored trusted device. (Known gap in the current code, fix it before adding features.)
2. Notification text can contain OTP codes and private messages. Never log notification title/body, never send them anywhere except the paired device, and prefer an allowlist of apps over mirroring everything.
3. Android 10+ blocks reading the clipboard from the background. Do not pretend clipboard sync is automatic unless it really is; reading is allowed only from the foreground (or via an agreed workaround). Writing the clipboard is fine.
4. Do not add permissions to `AndroidManifest.xml` without a reason, and update the README permissions section when you do.
5. Do not break the wire format silently: if `EcosystemPacket` changes, add a protocol version field and keep decoding tolerant (`ignoreUnknownKeys`).
6. Keep changes small: one feature or fix per commit.

## Working with models

- Protocol, pairing, encryption and the background-clipboard decision: plan first (`/model opusplan` or plan mode with Opus), then implement with Sonnet.
- Routine feature code, Compose screens, tests: Sonnet.
- Searching the repo, boilerplate, strings, README: delegate to the `repo-scout` subagent (Haiku).
- Before merging anything that touches `core/` or `services/`, run the `security-reviewer` subagent (Opus) and fix what it finds.
- The Claude Code `/advisor` command is deprecated and turns off on 5 Jan 2027. Do not build the workflow around it.

## Roadmap

1. Base: this file, tests for `EcosystemPacket`, sealed class instead of string types, protocol version
2. Pairing security: confirmation code on both screens, trusted device storage, deterministic roles (avoid both sides calling `requestConnection`), clean restart of advertising/discovery
3. Notifications: app allowlist, dedupe by `sbn.key`, dismiss sync, tap opens the source app, no random notification ids
4. Clipboard in background: decide between Shizuku, a Quick Settings tile, or a Share target (needs a written decision first)
5. Files: Nearby `Payload.fromFile`
6. Full security review before any public release

## Definition of done

- `gradle assembleDebug` passes
- JVM tests pass (when they exist)
- Manual check on two devices described in the PR/commit message, or "not verified on device" stated explicitly
- README and permissions list are up to date
- `security-reviewer` run for changes in `core/` or `services/`
