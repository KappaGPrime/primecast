#!/bin/bash
PK=com.kappagprime.primebroadcaster
adb root; sleep 3; adb wait-for-device
adb shell settings put global hide_error_dialogs 1
adb shell settings put secure anr_show_background 0
adb shell wm size 1179x2556; adb shell wm density 480
adb shell cmd overlay enable com.android.internal.systemui.navbar.gestural
adb shell settings put secure immersive_mode_confirmations confirmed
adb shell settings put system accelerometer_rotation 0
sleep 45; adb shell am kill-all; adb shell input keyevent 3; sleep 3
adb install -r -g "$(find android/app/build/outputs/apk/debug -name '*.apk' | head -1)"
adb shell cmd locale set-app-locales $PK --locales it-IT
adb shell appops set $PK SYSTEM_ALERT_WINDOW allow
mkdir -p /tmp/rif/fonts; adb pull /system/fonts /tmp/fonti >/dev/null; cp /tmp/fonti/Roboto*.ttf /tmp/fonti/NotoColorEmoji*.ttf /tmp/fonti/NotoSansSymbols* /tmp/rif/fonts/ 2>/dev/null; adb pull /system/etc/fonts.xml /tmp/rif/fonts/; ls -la /tmp/rif/fonts
adb shell am start -W -n $PK/.MainActivity; sleep 8
timeout 1500 python3 ios/riferimento/foto.py /tmp/rif/foto
# prova: la versione pubblicata si chiude girando il telefono?
if [ -f /tmp/vecchia.apk ]; then adb logcat -c; adb install -r -g /tmp/vecchia.apk; adb shell am start -W -n $PK/.MainActivity; sleep 8; adb shell cmd window user-rotation lock 1; sleep 8; adb exec-out screencap -p > /tmp/rif/foto/vecchia_girata.png; adb logcat -d | grep -A12 "FATAL EXCEPTION" | head -40 | tee /tmp/rif/foto/vecchia.txt; adb shell cmd window user-rotation lock 0; fi
adb logcat -d -t 400 '*:E' > /tmp/rif/foto/log.txt
true
