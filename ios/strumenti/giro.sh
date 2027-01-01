#!/bin/bash
# giro.sh <app> <uscita foto> [giro]: apre l'app sul simulatore, fa il giro delle schermate e salva le foto
set -uo pipefail
APP=$1; O=$2; G=${3:-1}; ID=com.kappagprime.primebroadcaster; mkdir -p "$O"
xcrun simctl list devices available | grep iPhone | head -12
S=$(xcrun simctl list devices available -j | python3 -c "
import json,sys
d=[x for v in json.load(sys.stdin)['devices'].values() for x in v]
for n in ['iPhone 16','iPhone 15','iPhone 15 Pro','iPhone 14 Pro']:
    for x in d:
        if x['name']==n: print(x['udid']); sys.exit()
print([x for x in d if 'iPhone' in x['name']][0]['udid'])")
xcrun simctl boot $S; xcrun simctl bootstatus $S -b | tail -1
xcrun simctl status_bar $S override --time 9:41 --batteryState charged --batteryLevel 100 || true
xcrun simctl install $S "$APP" || exit 1
for p in camera microphone; do xcrun simctl privacy $S grant $p $ID || true; done
SIMCTL_CHILD_PB_GIRO=$G SIMCTL_CHILD_PB_BORDI=${PB_BORDI:-} xcrun simctl launch --stdout="$O/stdout.txt" --stderr="$O/stderr.txt" $S $ID -AppleLanguages "(it)" -AppleLocale it_IT || true
sleep 2; C=$(xcrun simctl get_app_container $S $ID data)/Library/Application\ Support/prove; echo "$C"
t=0; while [ $t -lt 1500 ]; do
  for r in "$C"/*.chiedi; do [ -f "$r" ] || continue; n=$(basename "$r" .chiedi); xcrun simctl io $S screenshot --type=png "$O/$n.png" > /dev/null 2>&1; rm -f "$r"; echo "foto $n"; done
  [ -f "$C/finito" ] && break; sleep 0.2; t=$((t+1))
  if [ $((t % 50)) = 0 ] && ! xcrun simctl spawn $S launchctl list | grep -q $ID; then echo "app chiusa da sola"; break; fi
done
xcrun simctl io $S screenshot --type=png "$O/fine.png" > /dev/null 2>&1
cp "$C"/*.txt "$C"/diario.log "$O/" 2>/dev/null; ls -t ~/Library/Logs/DiagnosticReports/*.ips 2>/dev/null | head -2 | while read f; do cp "$f" "$O/"; done; tail -40 "$O/diario.log" 2>/dev/null; tail -20 "$O/stderr.txt" 2>/dev/null; true
