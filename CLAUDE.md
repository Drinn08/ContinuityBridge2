# Continuity Bridge (Android)
Застосунок для телефону: зв'язок із ПК (острівець MyIsland, `../projects`) і з іншим Android. Kotlin, Compose, Material You.
`windows/` - стара окрема програма, не розвиваємо.

## Де що (`app/src/main/java/com/ecosystem/continuity`)
- `pc/PcConnection.kt` з'єднання, файли, відповіді ПК; `PcBridge.kt` стан для екранів; `PcBridgeService.kt` робота у фоні.
- `pc/PcProtocol.kt` формат повідомлень; `PcDiscovery.kt` пошук удома (UDP); `Tailscale.kt` поза домом.
- `pc/PhoneStorage.kt` файли телефону для ПК; `PcFiles.kt` файли з ПК; `CallMonitor.kt` дзвінки; `PcTileService.kt` плитка.
- `ui/` екрани: `HomeScreen`, `SettingsScreen`, `PcFilesScreen`, `PhoneScreen`; спільне в `Components.kt`.
- `update/` автооновлення з GitHub Releases; `core/` зв'язок двох Android.

## Протокол
- Має збігатися з `../projects/Phone/Wire.cs`. Нові поля зі значенням за замовчуванням, нові типи старі версії ігнорують. Наявне не перейменовувати.
- TCP 47821 (TLS, сертифікат ПК закріплено), UDP 47821 пошук. Ключі й формат знайомства не міняти: інакше телефон доведеться додавати знову.

## Збірка й випуск
- Локально Android SDK немає, збирає GitHub Actions (`build.yml`) після push у `main` або `feature/**`: тести, APK, запуск на емуляторі зі знімками.
- Випуск: підняти `versionCode` і `versionName`, коміт, мітка `vX.Y` на нього, push гілки й мітки разом: `git push origin <гілка> vX.Y`. Публікується лише з `main` і `feature/auto-update*`.
- Ключ підпису: секрети `SIGNING_KEYSTORE_BASE64`, `SIGNING_PASSWORD`; оригінал у `Документи/Continuity Bridge Key`. Не показувати, не комітити, не міняти: оновлення перестануть ставитися.
- APK кожної версії: `Документи/Continuity Bridge` і Google Диск `06 Проєкти/Continuity Bridge`, назва `ContinuityBridge-X.Y-ВСТАНОВИТИ.apk`.
- Стан збірки: `https://github.com/Drinn08/ContinuityBridge2/releases/latest/download/update.json`; API без входу дає лише 60 запитів на годину.

## Правила
- Відповідати українською, просто й коротко. Коментарі українською.
- Не питати: правки, коміти, push у feature-гілки, збірки, інструменти розробки.
- Питати: видалення, перенесення в `main`, входи й паролі, гроші.
- Економити токени: читати лише потрібні частини файлів, не повторювати збірок без причини.
