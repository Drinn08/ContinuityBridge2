# Після кожного випуску: зберігає APK і острівець у "Документах" та на Google Диску й лишає дві останні версії.
# Видалене йде в кошик Windows і в кошик Google Диска. Запуск: powershell -ExecutionPolicy Bypass -File tools\save-release.ps1 [-WhatIf]
[CmdletBinding(SupportsShouldProcess)] param([int]$Keep = 2)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName Microsoft.VisualBasic
$releases = 'https://github.com/Drinn08/ContinuityBridge2/releases'
$island = Join-Path $PSScriptRoot '..\..\projects'
$work = Join-Path $env:TEMP ('save-release-' + [Guid]::NewGuid().ToString('N').Substring(0, 8))
New-Item -ItemType Directory $work -WhatIf:$false | Out-Null

try {
    # APK: лише якщо збіглася контрольна сума
    $info = (& curl.exe -sfL "$releases/latest/download/update.json") | ConvertFrom-Json
    if (-not $info.versionName) { throw 'Не вдалося дізнатися останню версію' }
    $apk = Join-Path $work "ContinuityBridge-$($info.versionName)-ВСТАНОВИТИ.apk"
    & curl.exe -sfL -o $apk "$releases/download/v$($info.versionName)/ContinuityBridge.apk"
    $sum = [BitConverter]::ToString([Security.Cryptography.SHA256]::Create().ComputeHash([IO.File]::ReadAllBytes($apk))) -replace "-"
    if ($sum -ne $info.sha256) { throw 'Контрольна сума APK не збіглася' }

    # Острівець: готова збірка з run.ps1
    $version = ([xml](Get-Content -Raw -Encoding UTF8 (Join-Path $island 'MyIsland.csproj'))).Project.PropertyGroup.Version
    $name = 'MyIsland-' + ($version -replace '\.0$', '')
    $pack = Join-Path $work $name
    New-Item -ItemType Directory $pack -WhatIf:$false | Out-Null
    Get-ChildItem (Join-Path $island 'bin\Release\net10.0-windows10.0.19041.0') | Where-Object Name -ne 'check' |
        Copy-Item -Destination $pack -Recurse -WhatIf:$false
    Compress-Archive $pack "$pack.zip" -WhatIf:$false

    # Папку на Диску могли перенести, тому шукаємо за назвою
    $places = @(Join-Path $env:USERPROFILE 'Documents\Continuity Bridge')
    $drive = [IO.DriveInfo]::GetDrives() | Where-Object { $_.IsReady -and $_.VolumeLabel -eq 'Google Drive' } | Select-Object -First 1
    if ($drive) {
        $my = Get-ChildItem $drive.Name -Directory | Where-Object Name -notmatch '^[.$]' | Select-Object -First 1
        $found = Get-ChildItem $my.FullName -Directory -Recurse -Depth 1 | Where-Object Name -eq 'Continuity Bridge' | Select-Object -First 1
        if ($found) { $places += $found.FullName }
    }
    if ($places.Count -lt 2) { Write-Warning 'Google Диск не запущено: збережено лише на комп''ютері' }

    foreach ($place in $places) {
        foreach ($file in $apk, "$pack.zip") {
            if ($PSCmdlet.ShouldProcess($place, "зберегти $(Split-Path $file -Leaf)")) { Copy-Item -LiteralPath $file $place -Force }
        }
        # Лише файли з нашими назвами просто в цій папці. Спільна папка, знімки та все інше лишаються
        foreach ($pattern in '^ContinuityBridge-(\d+(\.\d+)+)-ВСТАНОВИТИ\.apk$', '^MyIsland-(\d+(\.\d+)+)\.zip$') {
            Get-ChildItem -LiteralPath $place -File | Where-Object Name -match $pattern |
                Sort-Object { [version]([regex]::Match($_.Name, $pattern).Groups[1].Value) } -Descending | Select-Object -Skip $Keep |
                ForEach-Object {
                    if (-not $PSCmdlet.ShouldProcess($_.FullName, 'видалити в кошик')) { return }
                    if ($place -like "$($env:SystemDrive)*") { [Microsoft.VisualBasic.FileIO.FileSystem]::DeleteFile($_.FullName, 'OnlyErrorDialogs', 'SendToRecycleBin') }
                    else { Remove-Item -LiteralPath $_.FullName }
                    "видалено: $($_.FullName)"
                }
        }
        "$place`: " + ((Get-ChildItem -LiteralPath $place | ForEach-Object Name) -join ', ')
    }
}
finally { Remove-Item $work -Recurse -Force -WhatIf:$false }

# Після випуску: дешева автоматична розвідка безпеки (лише лічить, токенів не їсть).
& powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $PSScriptRoot '..\..\projects\Setup\security-scan.ps1')
