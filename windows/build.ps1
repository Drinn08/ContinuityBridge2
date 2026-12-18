# Builds ContinuityBridge.exe with the compiler built into Windows and runs the self-test.
$ErrorActionPreference = 'Stop'
$csc = "$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319\csc.exe"
$out = Join-Path $PSScriptRoot 'build'
New-Item -ItemType Directory -Force $out | Out-Null

$references = '/r:System.Web.Extensions.dll', '/r:System.Security.dll', '/r:System.Windows.Forms.dll', '/r:System.Drawing.dll'
$sources = Get-ChildItem (Join-Path $PSScriptRoot 'app') -Filter *.cs | ForEach-Object FullName
$core = $sources | Where-Object { $_ -notmatch '(Program|MainForm|CallForm|Autostart)\.cs$' }

& $csc /nologo /codepage:65001 /optimize /target:winexe "/out:$out\ContinuityBridge.exe" $references $sources
if ($LASTEXITCODE) { exit 1 }
& $csc /nologo /codepage:65001 "/out:$out\SelfTest.exe" $references $core (Join-Path $PSScriptRoot 'tests\SelfTest.cs')
if ($LASTEXITCODE) { exit 1 }
& "$out\SelfTest.exe"
exit $LASTEXITCODE
