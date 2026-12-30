# OBS si apre con scene simili alle nostre (video, pagine web, il microfono, telefono e Discord) e si chiude dalla X:
# deve chiudersi da solo, senza crash, e restituire la memoria. Prima senza plugin, per confronto.
# Usa l'OBS preparato da prendi-obs.ps1.
param([int]$Massimo = 5)
$ErrorActionPreference = 'Stop'
$bin = (Get-ChildItem obs -Recurse -Filter obs64.exe | Select-Object -First 1).Directory.FullName
$root = (Get-Item $bin).Parent.Parent.FullName
$cfg = "$root\config\obs-studio"
Remove-Item "$root\obs-plugins\64bit\pb-prova.dll" -ErrorAction SilentlyContinue
Remove-Item Env:PB_PROVA, Env:PB_PROVA_DUE -ErrorAction SilentlyContinue
Add-Type -TypeDefinition @'
using System; using System.Collections.Generic; using System.Runtime.InteropServices; using System.Text;
public static class Finestre {
  delegate bool Cb(IntPtr h, IntPtr p);
  [DllImport("user32.dll")] static extern bool EnumWindows(Cb cb, IntPtr p);
  [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
  [DllImport("user32.dll")] static extern bool IsWindowVisible(IntPtr h);
  [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern int GetWindowText(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll")] static extern bool PostMessage(IntPtr h, uint m, IntPtr w, IntPtr l);
  public static Dictionary<IntPtr, string> Di(int pid) {
    var r = new Dictionary<IntPtr, string>();
    EnumWindows((h, p) => { uint q; GetWindowThreadProcessId(h, out q); if (q == pid && IsWindowVisible(h)) { var s = new StringBuilder(300); GetWindowText(h, s, 300); if (s.Length > 0) r[h] = s.ToString(); } return true; }, IntPtr.Zero);
    return r;
  }
  public static void Chiudi(IntPtr h) { PostMessage(h, 0x0010, IntPtr.Zero, IntPtr.Zero); }
}
'@
$bad = 0
function Check($ok, $what) { if ($ok) { Write-Host "OK  $what" } else { Write-Host "NON VA  $what"; $script:bad++ } }

function Scene([bool]$nostre) {
  $src = @(); $items = @(); $n = 0
  $add = { param($id, $name, $set, $mon = 0)
    @{ id = $id; versioned_id = $id; name = $name; settings = $set; enabled = $true; volume = 1.0; mixers = 255; monitoring_type = $mon } }
  $src += & $add 'ffmpeg_source' 'Video 1' @{ local_file = 'C:/video/1.mp4'; is_local_file = $true } 1
  $src += & $add 'ffmpeg_source' 'Video 2' @{ local_file = 'C:/video/2.mp4'; is_local_file = $true } 1
  1..3 | ForEach-Object { $src += & $add 'browser_source' "Pagina $_" @{ url = 'about:blank'; width = 400; height = 300 } }
  $src += & $add 'wasapi_output_capture' 'Desktop' @{ device_id = 'default' }
  $src += & $add 'wasapi_input_capture' 'Mic' @{ device_id = 'default' }
  if ($nostre) {
    $src += & $add 'prime_broadcaster_phone' 'Telefono (Prime Broadcaster)' @{}
    1..3 | ForEach-Object { $src += & $add 'prime_broadcaster_discord' "Discord - Posto $_" @{} }
    $src += & $add 'browser_source' 'Subgoal' @{ url = 'http://localhost:38458/subgoal'; width = 900; height = 200 }
  }
  $src | ForEach-Object { $n++; $items += @{ name = $_.name; id = $n; visible = $true; pos = @{ x = 0; y = 0 }; scale = @{ x = 1; y = 1 } } }
  $src += @{ id = 'scene'; versioned_id = 'scene'; name = 'Scena'; settings = @{ id_counter = $n; custom_size = $false; items = $items } }
  New-Item -ItemType Directory -Force "$cfg\basic\scenes" | Out-Null
  $json = @{ name = 'Prova chiusura'; current_scene = 'Scena'; current_program_scene = 'Scena'; scene_order = @(@{ name = 'Scena' }); sources = $src; groups = @() } | ConvertTo-Json -Depth 12
  [IO.File]::WriteAllText("$cfg\basic\scenes\ProvaChiusura.json", $json)
  foreach ($f in 'global.ini', 'user.ini') {
    [IO.File]::WriteAllText("$cfg\$f", "[General]`nFirstRun=true`nLanguage=it-IT`nEnableAutoUpdates=false`n[Basic]`nSceneCollection=Prova chiusura`nSceneCollectionFile=ProvaChiusura`n")
  }
}

function Giro($nome, [int]$secondi) {
  Remove-Item "$cfg\logs\*", "$cfg\crashes\*" -ErrorAction SilentlyContinue
  $p = Start-Process "$bin\obs64.exe" -WorkingDirectory $bin -PassThru -ArgumentList '--portable', '--disable-updater', '--disable-shutdown-check', '--multi'
  Start-Sleep $secondi
  $p.Refresh()
  Check (-not $p.HasExited) "$nome`: aperto dopo $secondi secondi"
  # prima le finestrelle sopra OBS (per esempio «C'è una versione nuova»), come farebbe una persona
  for ($k = 0; $k -lt 5; $k++) {
    $altre = [Finestre]::Di($p.Id).GetEnumerator() | Where-Object { $_.Value -notmatch '^OBS ' }
    if (-not $altre) { break }
    $altre | ForEach-Object { Write-Host "    chiudo la finestra «$($_.Value)»"; [Finestre]::Chiudi($_.Key) }
    Start-Sleep 1
  }
  [Finestre]::Di($p.Id).GetEnumerator() | Where-Object { $_.Value -match '^OBS ' } | ForEach-Object { [Finestre]::Chiudi($_.Key) }
  $t = [Diagnostics.Stopwatch]::StartNew()
  $chiuso = $p.WaitForExit(30000)
  Check $chiuso "$nome`: si chiude da solo ($([int]$t.Elapsed.TotalSeconds) s)"
  if (-not $chiuso) { [Finestre]::Di($p.Id).Values | ForEach-Object { Write-Host "    ancora aperta: «$_»" }; Stop-Process -Id $p.Id -Force }
  Check (-not (Get-ChildItem "$cfg\crashes" -ErrorAction SilentlyContinue)) "$nome`: nessun crash"
  Start-Sleep 1
  $log = Get-ChildItem "$cfg\logs" -Filter *.txt | Select-Object -Last 1
  $script:text = Get-Content $log.FullName -Raw
  if ($script:text -match 'Number of memory leaks: (\d+)') { [int]$Matches[1] } else { -1 }
}

$dll = "$root\obs-plugins\64bit\prime-broadcaster.dll"
Scene $false
Move-Item $dll "$PWD\pb.dll" -Force
$senza = Giro 'OBS senza plugin' 15
Move-Item "$PWD\pb.dll" $dll -Force
$vuoto = Giro 'col plugin, scene normali' 15
Scene $true
$breve = Giro 'col plugin e le nostre fonti' 25
$fonti = ([regex]::Matches($text, "- source: ")).Count
Check ($fonti -ge 12) "scene di prova caricate ($fonti fonti)"
$lungo = Giro 'col plugin, più a lungo' 90
Write-Host "Memoria non restituita: senza plugin $senza; col plugin $vuoto; con le nostre fonti $breve; dopo 90 secondi $lungo"
Check ($senza -ge 0 -and $lungo -ge 0) 'OBS arriva in fondo alla chiusura'
Check (($lungo - $senza) -le $Massimo) 'il plugin restituisce la memoria'
if ($bad) { Write-Host ($text -split "`n" | Select-Object -Last 60 | Out-String); throw 'la chiusura di OBS col plugin non va' }
Write-Host 'TUTTO A POSTO'
