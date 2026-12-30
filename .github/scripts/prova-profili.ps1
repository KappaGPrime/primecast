# Il cambio account dentro una versione vera di OBS, col plugin vero caricato (vedi tests/prova-profili.cpp)
param([string]$Payload, [string]$Versione = 'ultima')
$ErrorActionPreference = 'Stop'
$root = & "$PSScriptRoot\prendi-obs.ps1" -Payload $Payload -Versione $Versione
Copy-Item "$Payload\prova\pb-prova.dll" "$root\obs-plugins\64bit\"
# si parte da un OBS pulito: un avvio precedente (controllo automatico) lascia un profilo in più e la conta non torna
Remove-Item "$root\config\obs-studio" -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force "$root\config\obs-studio" | Out-Null
# niente configurazione guidata al primo avvio; OBS in italiano come da noi
foreach ($f in 'global.ini', 'user.ini') { "[General]`nFirstRun=true`nLanguage=it-IT`nEnableAutoUpdates=false" | Set-Content "$root\config\obs-studio\$f" }
$out = Join-Path $env:RUNNER_TEMP 'profili.txt'
$env:PB_PROVA = $out
$p = Start-Process "$root\bin\64bit\obs64.exe" -WorkingDirectory "$root\bin\64bit" -PassThru -ArgumentList '--portable', '--disable-updater', '--disable-shutdown-check', '--multi'
for ($i = 0; $i -lt 180 -and -not $p.HasExited; $i++) { Start-Sleep 1 }
if (-not $p.HasExited) { Write-Host 'OBS non si è chiuso da solo'; Stop-Process -Id $p.Id -Force }
$log = Get-ChildItem "$root\config\obs-studio\logs" -Filter *.txt | Select-Object -Last 1
if ($log) { Get-Content $log.FullName | Select-String 'prime-broadcaster\]|pb-prova|profil|Profil|crash|memory leaks' | Select-Object -First 80 | ForEach-Object { $_.Line } }
$crash = Get-ChildItem "$root\config\obs-studio\crashes" -ErrorAction SilentlyContinue | Select-Object -First 1
if ($crash) { Get-Content $crash.FullName -TotalCount 60; throw 'OBS è andato in crash' }
Write-Host '-----'
if (-not (Test-Path $out)) { throw 'la prova non è arrivata in fondo' }
$text = Get-Content $out -Raw -Encoding utf8
Write-Host $text
if ($text -notmatch 'TUTTO A POSTO') { throw 'il cambio account non funziona' }
if (Test-Path "$out.jpg") { $b = [Convert]::ToBase64String([IO.File]::ReadAllBytes("$out.jpg")); for ($i = 0; $i -lt $b.Length; $i += 4000) { Write-Host "##IMG $($b.Substring($i, [Math]::Min(4000, $b.Length - $i)))" } }
