#!/bin/bash
# giro.sh <app> <uscita foto> [giro]: apre l'app sul simulatore, fa il giro delle schermate e salva le foto
set -uo pipefail
APP=$1; O=$2; G=${3:-1}; ID=com.kappagprime.primebroadcaster; mkdir -p "$O"
S=$(xcrun simctl list devices | grep "${SIM:-pb} (" | head -1 | grep -oE "[0-9A-F-]{36}"); [ -n "$S" ] || { S=$(xcrun simctl create ${SIM:-pb} "${TELEFONO:-iPhone 16}"); xcrun simctl boot $S; xcrun simctl bootstatus $S -b | tail -1; xcrun simctl spawn $S defaults write -g AppleLanguages -array it-IT; xcrun simctl spawn $S defaults write -g AppleLocale it_IT; xcrun simctl shutdown $S; xcrun simctl boot $S; }; xcrun simctl bootstatus $S -b | tail -1
xcrun simctl status_bar $S override --time 9:41 --batteryState charged --batteryLevel 100 || true
xcrun simctl terminate $S $ID 2>/dev/null; xcrun simctl uninstall $S $ID 2>/dev/null; xcrun simctl install $S "$APP" || exit 1
for p in camera microphone; do xcrun simctl privacy $S grant $p $ID || true; done
rm -rf "$(xcrun simctl get_app_container $S $ID data)/Library/Application Support/prove"
D=--wait-for-debugger; [ "$G" = sfondo ] || [ "$G" = finestra ] && D="" # il programma che cerca gli errori terrebbe sveglia l'app
P=$(SIMCTL_CHILD_PB_GIRO=$G SIMCTL_CHILD_PB_BORDI=${PB_BORDI:-} xcrun simctl launch $D --stdout="$O/stdout.txt" --stderr="$O/stderr.txt" $S $ID -AppleLanguages "(it)" -AppleLocale it_IT | awk '{print $2}')
# col debugger attaccato: se l'app si chiude si vede subito dove
[ -z "$D" ] || xcrun lldb -p $P --batch -o "process handle SIGPIPE SIGUSR1 SIGUSR2 -n false -p true -s false" -o "c" -k "bt 60" -k "thread list" -k "thread backtrace all" -k "quit" > "$O/lldb.txt" 2>&1 &
sleep 8; C=$(xcrun simctl get_app_container $S $ID data)/Library/Application\ Support/prove; echo "$C"
t=0; while [ $t -lt 1500 ]; do
  for r in "$C"/*.chiedi; do [ -f "$r" ] || continue; n=$(basename "$r" .chiedi); xcrun simctl io $S screenshot --type=png "$O/$n.png" > /dev/null 2>&1; rm -f "$r"; echo "foto $n"; done
  for r in "$C"/*.vai; do [ -f "$r" ] || continue; n=$(basename "$r" .vai); case $n in dietro) xcrun simctl launch $S com.apple.Preferences; sleep 1;; davanti) xcrun simctl launch $S $ID; sleep 1;;
      # un dito vero (XCTest) sull'avviso fuori dall'app: vedi dita/Dita.swift
      avviso) [ -z "${DITA:-}" ] || TEST_RUNNER_DOVE="$O" perl -e 'alarm 220; exec @ARGV' xcodebuild test-without-building -xctestrun "$DITA" -destination "id=$S" > "$O/dita.log" 2>&1 || tail -30 "$O/dita.log";;
      *) xcrun simctl io $S screenshot --type=png "$O/$n.png" > /dev/null 2>&1;; esac; rm -f "$r"; done
  # la parte di iOS nella trasmissione dello schermo, che il simulatore non ha
  if [ -n "${PROVA:-}" ] && [ -f "$C/schermo.txt" ]; then K=$(cat "$C/schermo.txt"); rm -f "$C/schermo.txt"; (xcrun simctl spawn $S "$PROVA" "$K" "$(cat "$C/secondi.txt")" >> "$O/prova-schermo.txt" 2>&1 &); fi
  [ -f "$C/finito" ] && break; sleep 0.2; t=$((t+1))
  if [ $((t % 50)) = 0 ] && ! kill -0 $P 2>/dev/null; then echo "app chiusa da sola"; break; fi
done
xcrun simctl io $S screenshot --type=png "$O/fine.png" > /dev/null 2>&1
[ -f "$C/finito" ] || { sleep 2; xcrun simctl spawn $S log show --last 4m --style compact --predicate 'process == "PrimeBroadcaster"' 2>/dev/null | tail -400 > "$O/sistema.log"; }
cp "$C"/*.txt "$C"/*.h264 "$C"/*.pcm "$C"/diario.log "$O/" 2>/dev/null; ls -t ~/Library/Logs/DiagnosticReports/*.ips 2>/dev/null | head -2 | while read f; do cp "$f" "$O/"; done; tail -40 "$O/diario.log" 2>/dev/null; tail -20 "$O/stderr.txt" 2>/dev/null; true
