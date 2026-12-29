# Il cambio account dentro l'ultima versione stabile di OBS, col plugin vero caricato (vedi tests/prova-profili.cpp)
param([string]$Payload)
$ErrorActionPreference = 'Stop'
$r = gh api repos/obsproject/obs-studio/releases/latest | ConvertFrom-Json
$asset = $r.assets | Where-Object { $_.name -match 'Windows.*x64.*\.zip$' -and $_.name -notmatch 'PDB' } | Select-Object -First 1
Write-Host "OBS $($r.tag_name): $($asset.name)"
Invoke-WebRequest $asset.browser_download_url -OutFile obs.zip
Expand-Archive obs.zip -DestinationPath obs
$root = (Get-ChildItem obs -Recurse -Filter obs64.exe | Select-Object -First 1).Directory.Parent.Parent.FullName
New-Item -ItemType Directory -Force "$root\obs-plugins\64bit", "$root\data\obs-plugins\prime-broadcaster", "$root\config\obs-studio" | Out-Null
Copy-Item "$Payload\prime-broadcaster\bin\64bit\prime-broadcaster.dll" "$root\obs-plugins\64bit\"
Copy-Item "$Payload\prime-broadcaster\data\*" "$root\data\obs-plugins\prime-broadcaster\" -Recurse -Force
Copy-Item "$Payload\prova\pb-prova.dll" "$root\obs-plugins\64bit\"
New-Item -ItemType File -Force "$root\portable_mode.txt" | Out-Null
# niente configurazione guidata al primo avvio; OBS in italiano come da noi
foreach ($f in 'global.ini', 'user.ini') { "[General]`nFirstRun=true`nLanguage=it-IT`nEnableAutoUpdates=false" | Set-Content "$root\config\obs-studio\$f" }
$out = Join-Path $env:RUNNER_TEMP 'profili.txt'
$env:PB_PROVA = $out
$p = Start-Process "$root\bin\64bit\obs64.exe" -WorkingDirectory "$root\bin\64bit" -PassThru -ArgumentList '--portable', '--disable-updater', '--disable-shutdown-check', '--multi'
for ($i = 0; $i -lt 180 -and -not $p.HasExited; $i++) { Start-Sleep 1 }
if (-not $p.HasExited) { Write-Host 'OBS non si è chiuso da solo'; Stop-Process -Id $p.Id -Force }
$log = Get-ChildItem "$root\config\obs-studio\logs" -Filter *.txt | Select-Object -Last 1
if ($log) { Get-Content $log.FullName | Select-String 'prime-broadcaster\]|pb-prova|profil|Profil|crash' | Select-Object -First 80 | ForEach-Object { $_.Line } }
$crash = Get-ChildItem "$root\config\obs-studio\crashes" -ErrorAction SilentlyContinue | Select-Object -First 1
if ($crash) { Get-Content $crash.FullName -TotalCount 60; throw 'OBS è andato in crash' }
Write-Host '-----'
if (-not (Test-Path $out)) { throw 'la prova non è arrivata in fondo' }
$text = Get-Content $out -Raw -Encoding utf8
Write-Host $text
if ($text -notmatch 'TUTTO A POSTO') { throw 'il cambio account non funziona' }
if (Test-Path "$out.jpg") { $b = [Convert]::ToBase64String([IO.File]::ReadAllBytes("$out.jpg")); for ($i = 0; $i -lt $b.Length; $i += 4000) { Write-Host "##IMG $($b.Substring($i, [Math]::Min(4000, $b.Length - $i)))" } }
