#!/bin/bash
# kn.sh : compila tutto per il simulatore (solo controllo degli errori). Errori in /tmp/ios/n.txt
I=/home/claude/primecast/ios; A=/home/claude/primecast/android/app/src/main/java/com/kappagprime/primebroadcaster; K=/tmp/kn/linux-x86_64
python3 $I/strumenti/risorse.py /home/claude/primecast/android/app/src/main $I/gen /tmp/ios-res > /dev/null
bash $I/strumenti/sorgenti.sh /tmp/ios/sorg > /tmp/ios/sorg.txt
L=""; for k in ${DIP:-/tmp/kn/dip/iossimulatorarm64}/*.klib; do [ -f $k ] && L="$L -l $k"; done
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
JAVA_OPTS="-Xmx5g" $K/bin/kotlinc-native $(cat /tmp/ios/sorg.txt) -target ios_simulator_arm64 -p library -o /tmp/ios/pb -nowarn -Xallow-kotlin-package -Xmulti-platform $L > /tmp/ios/n.txt 2>&1
grep -c ': error:' /tmp/ios/n.txt; grep ': error:' /tmp/ios/n.txt | sed 's#.*/\([A-Za-z]*\.kt:[0-9:]*\)#\1#' | head -${1:-40}
