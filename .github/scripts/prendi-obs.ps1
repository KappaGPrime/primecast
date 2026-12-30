# Scarica una versione di OBS in «obs» (se non c'è già), ci mette il plugin e la prepara. Restituisce la cartella.
# -Versione: un tag (33.1.0), «ultima» (stabile) o «precedente» (l'ultima stabile della serie prima: gli amici non
# aggiornano OBS tutti lo stesso giorno)
param([string]$Payload, [string]$Versione = 'ultima')
$ErrorActionPreference = 'Stop'
if (-not (Test-Path obs)) {
  if ($Versione -in 'ultima', 'precedente') {
    $stabili = @(gh api 'repos/obsproject/obs-studio/releases?per_page=60' | ConvertFrom-Json | Where-Object { -not $_.draft -and -not $_.prerelease -and $_.tag_name -match '^\d+\.\d+\.\d+$' } | Sort-Object { [version]$_.tag_name } -Descending)
    $r = $stabili[0]
    if ($Versione -eq 'precedente') {
      $serie = ($r.tag_name -split '\.')[0..1] -join '.'
      $r = $stabili | Where-Object { (($_.tag_name -split '\.')[0..1] -join '.') -ne $serie } | Select-Object -First 1
    }
  } else { $r = gh api "repos/obsproject/obs-studio/releases/tags/$Versione" | ConvertFrom-Json }
  $asset = $r.assets | Where-Object { $_.name -match 'Windows.*x64.*\.zip$' -and $_.name -notmatch 'PDB' } | Select-Object -First 1
  if (-not $asset) { throw "OBS $($r.tag_name): zip per Windows non trovato" }
  Write-Host "OBS $($r.tag_name): $($asset.name)"
  Invoke-WebRequest $asset.browser_download_url -OutFile obs.zip
  Expand-Archive obs.zip -DestinationPath obs
}
$root = (Get-ChildItem obs -Recurse -Filter obs64.exe | Select-Object -First 1).Directory.Parent.Parent.FullName
New-Item -ItemType Directory -Force "$root\obs-plugins\64bit", "$root\data\obs-plugins\prime-broadcaster", "$root\config\obs-studio" | Out-Null
Copy-Item "$Payload\prime-broadcaster\bin\64bit\prime-broadcaster.dll" "$root\obs-plugins\64bit\"
Copy-Item "$Payload\prime-broadcaster\data\*" "$root\data\obs-plugins\prime-broadcaster\" -Recurse -Force
New-Item -ItemType File -Force "$root\portable_mode.txt" | Out-Null
$root
