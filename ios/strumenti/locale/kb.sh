#!/bin/bash
# compila la base (e l'app, con «app») per il computer
I=/home/claude/primecast/ios; A=/home/claude/primecast/android/app/src/main/java/com/kappagprime/primebroadcaster
F=$(find $I/base $I/gen $I/preview $I/comune -name '*.kt' 2>/dev/null)
if [ "$1" = app ]; then for f in $A/*.kt; do n=$(basename $f .kt); grep -qx "$n" $I/strumenti/esclusi.txt || F="$F $f"; done; fi
rm -rf /tmp/ios/out; bash /tmp/kc.sh /tmp/ios/out $F > /tmp/ios/err.txt 2>&1; grep -c ': error:' /tmp/ios/err.txt
