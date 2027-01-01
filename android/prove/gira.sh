#!/bin/bash
# Gira il telefono avanti e indietro in ogni pagina: se l'app si chiude la prova fallisce
PK=com.kappagprime.primebroadcaster; O=/tmp/gira; mkdir -p $O
adb root; sleep 3; adb wait-for-device; adb shell settings put global hide_error_dialogs 1; adb shell settings put secure immersive_mode_confirmations confirmed
adb shell wm size 1179x2556; adb shell wm density 480; adb shell settings put system accelerometer_rotation 0; sleep 40; adb shell input keyevent 3
adb install -r -g "$(find android/app/build/outputs/apk/release -name '*.apk' | head -1)"; adb shell cmd locale set-app-locales $PK --locales it-IT
adb logcat -c; adb shell am start -W -n $PK/.MainActivity; sleep 10
premi() { adb shell uiautomator dump /sdcard/v.xml > /dev/null 2>&1; p=$(adb shell cat /sdcard/v.xml | tr '>' '\n' | grep -E "$1" | head -1 | grep -oE 'bounds="[^"]*"' | grep -oE '[0-9]+'); set -- $p; [ -n "$4" ] && adb shell input tap $((($1+$3)/2)) $((($2+$4)/2)) || echo "non trovato"; sleep ${T:-3}; }
gira() { adb exec-out screencap -p > $O/$1.png; for r in 1 0 3 0 1; do adb shell cmd window user-rotation lock $r; sleep 4; done; adb exec-out screencap -p > $O/$1_girato.png; adb shell cmd window user-rotation lock 0; sleep 4; echo "$1: $(adb shell pidof $PK || echo CHIUSA)"; }
P0=$(adb shell pidof $PK); echo "processo $P0"; gira benvenuto
premi 'text="Prova senza account"'; gira home
premi 'resource-id="[^"]*:id/navSend"'; gira invia
premi 'resource-id="[^"]*:id/navRegia"'; gira regia
T=8 premi 'resource-id="[^"]*:id/navLive"'; gira diretta
# uscendo dalla diretta in orizzontale la pagina non deve restare sopra alle altre
adb shell cmd window user-rotation lock 1; sleep 5; premi 'resource-id="[^"]*:id/navHome"'; adb exec-out screencap -p > $O/uscita_diretta_orizzontale.png
premi 'resource-id="[^"]*:id/navRegia"'; adb exec-out screencap -p > $O/uscita_diretta_orizzontale2.png
adb logcat -d | grep -A25 "FATAL EXCEPTION" | tee $O/errori.txt; P1=$(adb shell pidof $PK); echo "processo prima $P0, dopo $P1"
[ -n "$P0" ] && [ "$P0" = "$P1" ] && [ ! -s $O/errori.txt ]
