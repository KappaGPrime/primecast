#!/bin/bash
# costruisci.sh sim|tel <uscita>: crea PrimeBroadcaster.app (su macOS)
set -euo pipefail
T=$1; O=$2; I=$(cd "$(dirname "$0")/.." && pwd); W=${RUNNER_TEMP:-/tmp}; KN=$W/kn; DIP=$W/dip
if [ "$T" = sim ]; then A=ios_simulator_arm64; D=iossimulatorarm64; else A=ios_arm64; D=iosarm64; fi
[ -d "$KN" ] || { mkdir -p "$KN"; curl -sL https://github.com/JetBrains/kotlin/releases/download/v2.4.20/kotlin-native-prebuilt-macos-aarch64-2.4.20.tar.gz | tar xz -C "$KN" --strip-components 1; }
B="$O/PrimeBroadcaster.app"; rm -rf "$B"; mkdir -p "$B/pb/fonts"
python3 "$I/strumenti/risorse.py" "$I/../android/app/src/main" "$I/gen" "$W/res" > /dev/null
bash "$I/strumenti/sorgenti.sh" "$W/sorg" > "$W/sorg.txt"; wc -l "$W/sorg.txt"
L=""; for k in "$DIP/$D"/*.klib; do L="$L -l $k"; done
export JAVA_OPTS="-Xmx6g"
time "$KN/bin/kotlinc-native" $(cat "$W/sorg.txt") -target $A -p program -e pb.ios.main -o "$W/pb-$T" -nowarn -Xallow-kotlin-package -Xmulti-platform ${OPZ:--g} -Xoverride-konan-properties=minVersion.ios=16.0 $L
cp "$W/pb-$T.kexe" "$B/PrimeBroadcaster"; cp -R "$W/res/"* "$B/pb/"; cp "$I"/caratteri/*.ttf "$B/pb/fonts/"
read V N < <(python3 -c "
import re,sys; v=re.search(r'\"version\"\s*:\s*\"(\d+\.\d+\.\d+)\"\s*,\s*\"author\"',open(sys.argv[1]).read()).group(1); a,b,c=map(int,v.split('.')); print(v,a*10000+b*100+c)" "$I/../buildspec.json")
sed "s/VERSIONE/$V/; s/NUMERO/$N/" "$I/Info.plist" > "$B/Info.plist"; P=iphonesimulator; [ "$T" = sim ] || P=iphoneos
xcrun actool "$I/Assets.xcassets" --compile "$B" --platform $P --minimum-deployment-target 16.0 --app-icon AppIcon --output-partial-info-plist "$W/icona.plist" > "$W/actool.txt" || cat "$W/actool.txt"
/usr/libexec/PlistBuddy -c "Merge $W/icona.plist" "$B/Info.plist"; plutil -convert binary1 "$B/Info.plist"; printf 'APPL????' > "$B/PkgInfo"
codesign --force --sign - "$B"; du -sh "$B"
