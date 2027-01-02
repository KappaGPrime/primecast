#!/bin/bash
# giro.sh <app> <uscita foto> [giro]: apre l'app sul simulatore, fa il giro delle schermate e salva le foto
set -uo pipefail
APP=$1; O=$2; G=${3:-1}; ID=com.kappagprime.primebroadcaster; mkdir -p "$O"
S=$(xcrun simctl list devices | grep "${SIM:-pb} (" | head -1 | grep -oE "[0-9A-F-]{36}"); [ -n "$S" ] || { S=$(xcrun simctl create ${SIM:-pb} "${TELEFONO:-iPhone 16}"); xcrun simctl boot $S; }; xcrun simctl bootstatus $S -b | tail -1
xcrun simctl status_bar $S override --time 9:41 --batteryState charged --batteryLevel 100 || true
xcrun simctl terminate $S $ID 2>/dev/null; xcrun simctl uninstall $S $ID 2>/dev/null; xcrun simctl install $S "$APP" || exit 1
for p in camera microphone; do xcrun simctl privacy $S grant $p $ID || true; done
rm -rf "$(xcrun simctl get_app_container $S $ID data)/Library/Application Support/prove"
D=--wait-for-debugger; [ "$G" = sfondo ] && D="" # il programma che cerca gli errori terrebbe sveglia l'app
P=$(SIMCTL_CHILD_PB_GIRO=$G SIMCTL_CHILD_PB_BORDI=${PB_BORDI:-} xcrun simctl launch $D --stdout="$O/stdout.txt" --stderr="$O/stderr.txt" $S $ID -AppleLanguages "(it)" -AppleLocale it_IT | awk '{print $2}')
# col debugger attaccato: se l'app si chiude si vede subito dove
[ -z "$D" ] || xcrun lldb -p $P --batch -o "process handle SIGPIPE SIGUSR1 SIGUSR2 -n false -p true -s false" -o "c" -k "bt 60" -k "thread list" -k "quit" > "$O/lldb.txt" 2>&1 &
sleep 8; C=$(xcrun simctl get_app_container $S $ID data)/Library/Application\ Support/prove; echo "$C"
t=0; while [ $t -lt 1500 ]; do
  for r in "$C"/*.chiedi; do [ -f "$r" ] || continue; n=$(basename "$r" .chiedi); xcrun simctl io $S screenshot --type=png "$O/$n.png" > /dev/null 2>&1; rm -f "$r"; echo "foto $n"; done
  for r in "$C"/*.vai; do [ -f "$r" ] || continue; n=$(basename "$r" .vai); case $n in dietro) xcrun simctl launch $S com.apple.Preferences; sleep 1;; davanti) xcrun simctl launch $S $ID; sleep 1;;
      # dita finte sull'avviso fuori dall'app: lo si allarga, si blocca il telefono, si preme «Termina» e poi «Sì»
      isola) axe touch -x 200 -y 30 --down --up --delay 1.2 --udid $S >> "$O/axe.txt" 2>&1; sleep 1.5; xcrun simctl io $S screenshot --type=png "$O/isola.png" > /dev/null 2>&1;;
      blocca) axe button lock --udid $S >> "$O/axe.txt" 2>&1; sleep 2; axe button lock --udid $S >> "$O/axe.txt" 2>&1; sleep 2.5; xcrun simctl io $S screenshot --type=png "$O/blocco.png" > /dev/null 2>&1; axe describe-ui --udid $S > "$O/blocco.json" 2>> "$O/axe.txt";;
      termina) axe tap --label "Termina la diretta" --udid $S >> "$O/axe.txt" 2>&1; sleep 2; xcrun simctl io $S screenshot --type=png "$O/blocco_conferma.png" > /dev/null 2>&1;;
      si) axe tap --label "Sì" --udid $S >> "$O/axe.txt" 2>&1; sleep 2; xcrun simctl io $S screenshot --type=png "$O/blocco_dopo.png" > /dev/null 2>&1;; *) xcrun simctl io $S screenshot --type=png "$O/$n.png" > /dev/null 2>&1;; esac; rm -f "$r"; done
  # la parte di iOS nella trasmissione dello schermo, che il simulatore non ha
  if [ -n "${PROVA:-}" ] && [ -f "$C/schermo.txt" ]; then K=$(cat "$C/schermo.txt"); rm -f "$C/schermo.txt"; (xcrun simctl spawn $S "$PROVA" "$K" "$(cat "$C/secondi.txt")" >> "$O/prova-schermo.txt" 2>&1 &); fi
  [ -f "$C/finito" ] && break; sleep 0.2; t=$((t+1))
  if [ $((t % 50)) = 0 ] && ! kill -0 $P 2>/dev/null; then echo "app chiusa da sola"; break; fi
done
xcrun simctl io $S screenshot --type=png "$O/fine.png" > /dev/null 2>&1
[ -f "$C/finito" ] || { sleep 2; xcrun simctl spawn $S log show --last 4m --style compact --predicate 'process == "PrimeBroadcaster"' 2>/dev/null | tail -400 > "$O/sistema.log"; }
cp "$C"/*.txt "$C"/*.h264 "$C"/*.pcm "$C"/diario.log "$O/" 2>/dev/null; ls -t ~/Library/Logs/DiagnosticReports/*.ips 2>/dev/null | head -2 | while read f; do cp "$f" "$O/"; done; tail -40 "$O/diario.log" 2>/dev/null; tail -20 "$O/stderr.txt" 2>/dev/null; true
