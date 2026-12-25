# ContinuityBridge2

Current branch: feature/auto-update. Personal hobby Android app that links a phone with a Windows PC, and two Android devices, into one small "ecosystem" (think Apple Continuity): notifications, calls, clipboard, files. Peer-to-peer, no own server, no account. The PC side is MyIsland, a separate project in `../projects`.

Owner: Андрій. Reply to him in Ukrainian: short, informal, a bit of humor. If he is wrong, say so directly. Code identifiers, commit messages and this file stay in English; UI strings and code comments are in Ukrainian, keep that style.

## Stack

- Kotlin, Jetpack Compose (Material You), kotlinx.serialization, coroutines, WorkManager
- Phone↔PC: TLS over TCP 47821, UDP 47821 for discovery, Tailscale away from home
- Phone↔phone: Google Nearby Connections
- minSdk 29, targetSdk/compileSdk 34, JDK 17, Gradle 8.7

## Layout

```
app/src/main/java/com/ecosystem/continuity/
├── pc/        # phone↔PC: PcConnection (link, files), PcProtocol (wire format), PcDiscovery, Tailscale,
│              #   PcBridge (state for UI), PcBridgeService, PhoneStorage (phone files for PC), CallMonitor, PcTileService
├── core/      # phone↔phone: BridgeConnection (Nearby), TrustStore, PairingCrypto, EcosystemPacket
├── CrashLog.kt  # crashes and survived errors: crash.log for adb, sent to the PC as CRASH; never put user data there
├── services/  # EcosystemNotificationService: sends notifications to both sides
├── ui/        # HomeScreen, SettingsScreen, PcFilesScreen, PhoneScreen, shared parts in Components
└── update/    # auto-update from GitHub Releases
app/src/test          # JVM tests: protocol, storage paths, update info
app/src/androidTest   # ScreenshotTest: runs on the CI emulator
windows/              # old standalone PC app, frozen; do not develop
```

## How it works

- The phone races all known PC addresses, LAN discovery and (a bit later) Tailscale; the first one with the pinned certificate wins.
- A new PC or phone is confirmed by a code on both screens, then a stored token/key is used.
- File requests carry an id in `fileId`; the answer has the same id. Paths start with a root key, so nothing outside the allowed roots can be named.
- The shared folder lives on Google Drive; the PC only sends its link.

## Build, check, release

- No Android SDK on the PC: GitHub Actions builds on push to `main` and `feature/**` (tests, APK, emulator screenshots).
- Release: raise `versionCode` and `versionName`, commit, tag it `vX.Y`, push branch and tag together. Publishing works from `main` and `feature/auto-update*`; phones then offer the update.
- Signing key: secrets `SIGNING_KEYSTORE_BASE64` and `SIGNING_PASSWORD`, original in `Documents/Continuity Bridge Key`. Never print, commit or replace it: updates would stop installing.
- After every release run `tools/save-release.ps1`: it saves the APK and the MyIsland zip to `Documents/Continuity Bridge` and Google Drive `06 Проєкти/Continuity Bridge`, and keeps only the two latest versions there. Clean up your own temp files too, without asking. Never touch the shared folder, the key folder or other files of the owner.
- Calls, notifications, tile, permissions and updates can only be verified on a real phone. Say clearly what you could not verify.

## Hard rules

1. Never accept a connection without a confirmed code or a stored key. Never weaken certificate pinning.
2. Never log notification text, clipboard, file names or keys, and send them only to the paired device.
3. Android 10+ blocks reading the clipboard from the background: sending it is a button, do not call it automatic.
4. No new permissions in `AndroidManifest.xml` without a reason; keep the README up to date.
5. `pc/PcProtocol.kt` must match `../projects/Phone/Wire.cs`. Only add optional fields and new types, never rename: old versions must keep working.
6. One feature or fix per commit. Do not ask before edits, commits, pushes to feature branches and builds. Ask before deleting, merging into `main`, logins, passwords, money.

## Who does what

- **Sonnet** (main session) writes all the code, screens and tests.
- **`opus-advisor`** only advises, and only in hard spots: protocol, pairing, crypto, architecture, a bug that survived two attempts. One precise question at a time.
- **`repo-scout`** (Haiku) does the chores: searching, boilerplate, strings, README, reading logs.
- **`release-manager`** (Sonnet) does a release end to end: version, build, save, cleanup, notes.
- **`security-reviewer`** (Opus) runs once, before merging into `main`.
- Use the helpers for real: hand searches, string/README edits, log summaries and cleanup to `repo-scout`. End every report to the owner with one line saying what the helpers did, or «помічників не кликав».
- Save tokens: read only the needed parts of files, do not rebuild without a reason, report briefly.

## Roadmap

1. Check on the real phone: auto-update, files both ways, calls, tile
2. Notifications: choose apps, dismiss on both sides, open the source app
3. Merge the feature branches into `main` after a security review

## Definition of done

- CI is green, and new logic without Android APIs has a JVM test
- Checked on the phone, or "not verified on device" is stated
- README and the permissions list are up to date

## Безпека
- Після кожної збірки `tools/save-release.ps1` запускає `../projects/Setup/security-scan.ps1`. Якщо він пише `FINDINGS`, виклич `security-reviewer` (Opus, режим аудиту): він розбирає лише змінене від останньої перевірки. Користувачу показувати звіт лише коли знайдено щось важливе.

## CatPix (лаунчер планшета, `launcher/`)
- Лише планшет (smallestScreenWidthDp ≥ 600): `App.onCreate` вмикає/вимикає `LauncherActivity`. Lawnchair лишається основним, доки Андрій сам не обере CatPix. Збірка лише через GitHub Actions; APK скачується з артефакту токеном git (кожен раз потрібен дозвіл).
- Правила вигляду (Apple HIG/WWDC, Material 3 Expressive): скло лише на панелях і картках, ніколи скло на склі; одна кольорова кнопка на картку; елемент реагує на дотик одразу (`touch`, пружина), дія при відпусканні; пружини без відскоку, крім жестів із розгоном; внутрішній радіус = зовнішній мінус відступ; підписи не прибирати; при вимкненій анімації системи без пружних ефектів.
- Продуктивність (планшет SM-X400, 90 Гц): `dumpsys gfxinfo` до й після кожної зміни руху; ефект, що ламає кадр, прибрати. Меню програм тримати готовим за екраном, значки кешувати, нічого не опитувати.
