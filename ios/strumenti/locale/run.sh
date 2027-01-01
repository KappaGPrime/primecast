#!/bin/bash
# run.sh [schermate...]
I=/home/claude/primecast/ios; G=/opt/gradle/lib
python3 $I/strumenti/risorse.py /home/claude/primecast/android/app/src/main $I/gen /tmp/ios-res > /dev/null
[ -z "$NOC" ] && { n=$(/tmp/ios/kb.sh app); [ "$n" != 0 ] && { grep ': error:' /tmp/ios/err.txt | head -30; exit 1; }; }
timeout 300 java -Xmx2g -cp /tmp/ios/out:$(ls $G/kotlin-stdlib-2*.jar) pb.anteprima.MainKt /tmp/ios-res /tmp/ios/foto /tmp/rif/fonts ${B:-0,72,0,72} $I/preview/skia.py "$@" > /tmp/ios/run.txt 2>&1; grep -v "^I/" /tmp/ios/run.txt | head -${RIGHE:-60}
