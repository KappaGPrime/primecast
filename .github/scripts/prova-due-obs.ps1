# Due OBS aperti insieme, il primo bloccato (come dopo un crash): il plugin se ne accorge, li chiude e riapre OBS.
# Usa l'OBS preparato da prova-profili.ps1.
$ErrorActionPreference = 'Stop'
$bin = (Get-ChildItem obs -Recurse -Filter obs64.exe | Select-Object -First 1).Directory.FullName
$root = (Get-Item $bin).Parent.Parent.FullName
$logs = "$root\config\obs-studio\logs"
Remove-Item "$root\obs-plugins\64bit\pb-prova.dll" -ErrorAction SilentlyContinue
Remove-Item "$logs\*" -ErrorAction SilentlyContinue
Remove-Item Env:PB_PROVA -ErrorAction SilentlyContinue
Add-Type -Namespace W -Name Nt -MemberDefinition '[DllImport("ntdll.dll")] public static extern int NtSuspendProcess(IntPtr h);'
$bad = 0
function Check($ok, $what) { if ($ok) { Write-Host "OK  $what" } else { Write-Host "NON VA  $what"; $script:bad++ } }
function WaitFor($sec, $test) { for ($i = 0; $i -lt $sec * 2; $i++) { if (& $test) { return $true }; Start-Sleep -Milliseconds 500 }; return $false }
function Logs { Get-ChildItem $logs -Filter *.txt -ErrorAction SilentlyContinue | Sort-Object CreationTime | ForEach-Object { Get-Content $_.FullName -ErrorAction SilentlyContinue } }
$opt = '--portable', '--disable-updater', '--multi'

$env:PB_PROVA_DUE = '1'
$a = Start-Process "$bin\obs64.exe" -WorkingDirectory $bin -PassThru -ArgumentList $opt
Check (WaitFor 60 { (Logs) -match 'aggiorna|avvio Feed|regia' }) 'primo OBS aperto'
Start-Sleep 5
Check (-not ((Logs) -match 'due OBS aperti')) 'da solo non dice niente'

# Subgoal: pagina, dati, caratteri e suono serviti dal plugin vero
foreach ($u in 'subgoal', 'subgoal/state', 'subgoal/bangers.woff2', 'subgoal/festa.ogg') {
  $w = try { Invoke-WebRequest "http://localhost:38458/$u" -UseBasicParsing -TimeoutSec 5 } catch { $null }
  Check ($w -and $w.RawContentLength -gt 200) "subgoal: /$u risponde ($($w.RawContentLength) byte)"
}
$b = Start-Process "$bin\obs64.exe" -WorkingDirectory $bin -PassThru -ArgumentList $opt
Check (WaitFor 60 { (Logs) -match 'CEF failed to initialize' }) 'nel secondo il browser interno non parte (come da Kappa)'
[W.Nt]::NtSuspendProcess($a.Handle) | Out-Null
Remove-Item Env:PB_PROVA_DUE
Check (WaitFor 40 { (Logs) -match 'due OBS aperti: chiudo' }) 'il plugin se ne accorge e propone di chiuderli'
Check (WaitFor 30 { $a.Refresh(); $b.Refresh(); $a.HasExited -and $b.HasExited }) 'chiusi tutti e due'
Check (WaitFor 30 { @(Get-Process obs64 -ErrorAction SilentlyContinue).Count -eq 1 }) 'OBS si riapre, uno solo'
Logs | Select-String 'due OBS|CEF failed|multiple' | ForEach-Object { Write-Host $_.Line }
Get-Process obs64 -ErrorAction SilentlyContinue | Stop-Process -Force
if ($bad) { Get-ChildItem $logs | ForEach-Object { Write-Host "##LOG $($_.Name)"; Get-Content $_.FullName -Tail 60 | ForEach-Object { Write-Host "##LOG $_" } } }
if ($bad) { throw 'il controllo dei due OBS non funziona' }
Write-Host 'TUTTO A POSTO'
