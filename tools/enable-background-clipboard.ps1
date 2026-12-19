# Одноразово дозволяє застосунку читати буфер телефона у фоні (Android інакше не дає).
# На телефоні: Налаштування -> Для розробників -> Бездротове налагодження -> увімкнути -> "Підключити пристрій за кодом".
# Запуск: powershell -ExecutionPolicy Bypass -File tools\enable-background-clipboard.ps1
$ErrorActionPreference = 'Stop'
$pkg = 'com.ecosystem.continuity'
$adb = (Get-Command adb -ErrorAction SilentlyContinue).Source
if (-not $adb) { $adb = (Get-ChildItem "$env:LOCALAPPDATA\Microsoft\WinGet\Packages" -Recurse -Filter adb.exe -ErrorAction SilentlyContinue | Select-Object -First 1).FullName }
if (-not $adb) { throw 'adb не знайдено. Встановіть: winget install Google.PlatformTools' }

$pair = Read-Host 'Адреса для підключення за кодом (наприклад 192.168.1.5:37123)'
$code = Read-Host 'Шестизначний код'
& $adb pair $pair $code
$connect = Read-Host 'Адреса бездротового налагодження з головного екрана (IP і порт, інший за попередній)'
& $adb connect $connect
& $adb shell pm grant $pkg android.permission.READ_LOGS
& $adb shell appops set $pkg SYSTEM_ALERT_WINDOW allow
& $adb shell am force-stop $pkg
& $adb shell monkey -p $pkg -c android.intent.category.LAUNCHER 1 | Out-Null
Write-Host 'Готово: буфер телефона тепер їде на ПК сам. Бездротове налагодження можна вимкнути.' -ForegroundColor Green
