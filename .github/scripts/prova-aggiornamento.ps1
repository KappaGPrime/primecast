# Prova dell'aggiornamento del plugin su Windows vero, con un finto OBS aperto (28/12: l'aggiornamento
# chiedeva «Avanti», restava nascosto e riaprendo OBS si richiedeva da capo con l'errore 32).
param([string]$Setup)
$ErrorActionPreference = 'Stop'
$dll = "$env:ProgramData\obs-studio\plugins\prime-broadcaster\bin\64bit\prime-broadcaster.dll"
$work = Join-Path $env:RUNNER_TEMP 'agg'; New-Item -ItemType Directory -Force $work | Out-Null
$Setup = (Resolve-Path $Setup).Path

function Check($ok, $what) { if ($ok) { Write-Host "OK  $what" } else { throw "NON VA: $what" } }
function Old { New-Item -ItemType Directory -Force (Split-Path $dll) | Out-Null; Set-Content $dll 'vecchio' }
function IsOld { (Test-Path $dll) -and (Get-Item $dll).Length -lt 100 }
function MutexOpen { try { $m = [Threading.Mutex]::OpenExisting('Global\PrimeBroadcasterInstallazione'); $m.Dispose(); $true } catch [Threading.WaitHandleCannotBeOpenedException] { $false } catch { $true } }
function WaitFor($seconds, [scriptblock]$cond) { for ($i = 0; $i -lt $seconds * 4; $i++) { if (& $cond) { return $true }; Start-Sleep -Milliseconds 250 }; $false }

# finto OBS: un programma qualunque che si chiama obs64.exe e resta aperto
$obs = Join-Path $work 'obs64.exe'
Add-Type -TypeDefinition 'public static class P { public static void Main() { System.Threading.Thread.Sleep(600000); } }' -OutputAssembly $obs -OutputType ConsoleApplication

Write-Host '--- 1. aggiornamento lanciato dal plugin'
Old
Check (-not (MutexOpen)) 'nessuna installazione aperta prima di cominciare'
$o = Start-Process $obs -PassThru -WindowStyle Hidden
$exe1 = Join-Path $work 'PrimeBroadcaster-Setup-1.exe'; Copy-Item $Setup $exe1
$s = Start-Process $exe1 "/AGGIORNA /ATTENDI=$($o.Id)" -PassThru
Start-Sleep 6
$s.Refresh()
Check (-not $s.HasExited) 'con OBS aperto aspetta'
Check (IsOld) 'con OBS aperto non tocca il plugin'
Check (MutexOpen) 'segna che è aperto (il plugin non lo richiede)'
Check ($s.MainWindowHandle -eq 0) 'nessuna finestra mentre aspetta'

# il comando che riapre OBS, preso dal codice del plugin (così si prova quello vero)
$src = Get-Content src/updater.cpp -Raw
$m = [regex]::Match($src, 'const QString ps = QString\((?<x>.*?)\)\s*\.arg\(installer\)', 'Singleline')
Check $m.Success 'comando di riapertura trovato nel codice'
$ps = -join ([regex]::Matches($m.Groups['x'].Value, '"((?:[^"\\]|\\.)*)"') | ForEach-Object { $_.Groups[1].Value })
$ps = $ps.Replace('%1', "$($s.Id)").Replace('%2', "$($o.Id)").Replace('%3', $obs).Replace('%4', $work).Replace('%5', '')
Write-Host $ps
Start-Process powershell.exe -ArgumentList @('-NoProfile', '-WindowStyle', 'Hidden', '-ExecutionPolicy', 'Bypass', '-Command', $ps) | Out-Null
Start-Sleep 3
Check ((Get-Process obs64).Count -eq 1) 'non riapre OBS prima del tempo'

Stop-Process $o -Force
Check (WaitFor 40 { $s.Refresh(); $s.HasExited }) 'chiuso OBS, finisce da solo senza Avanti e Fine'
Check (-not (IsOld)) 'plugin nuovo installato'
Check (WaitFor 15 { @(Get-Process obs64 -ErrorAction SilentlyContinue).Count -eq 1 }) 'OBS si riapre da solo'
Check (-not (MutexOpen)) 'segno tolto alla fine'
Get-Process obs64 | Stop-Process -Force; Start-Sleep 1

Write-Host '--- 2. aggiornamento lanciato dai plugin vecchi (senza opzioni, OBS già chiuso)'
Old
$exe2 = Join-Path $work 'PrimeBroadcaster-Setup-aggiornamento.exe'; Copy-Item $Setup $exe2
$s = Start-Process $exe2 -PassThru
Check (WaitFor 40 { -not (IsOld) -and (Test-Path $dll) }) 'si installa senza premere Avanti'
Check (WaitFor 15 { $s.Refresh(); $s.MainWindowHandle -ne 0 -or $s.HasExited }) 'mostra il messaggio finale'
if (-not $s.HasExited) { $s.CloseMainWindow() | Out-Null; if (-not $s.WaitForExit(8000)) { $s.Kill() } }

Write-Host '--- 3. installazione a mano: la prima pagina c''è ancora'
Old
$exe3 = Join-Path $work 'PrimeBroadcaster-Setup-prova.exe'; Copy-Item $Setup $exe3
$s = Start-Process $exe3 -PassThru
Start-Sleep 5; $s.Refresh()
Check (-not $s.HasExited -and $s.MainWindowHandle -ne 0) 'finestra aperta'
Check (IsOld) 'aspetta che si prema Avanti'
$s.Kill()
Write-Host 'TUTTO A POSTO'
