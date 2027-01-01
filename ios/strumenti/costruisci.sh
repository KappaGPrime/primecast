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
V=$(grep -oE 'versionName = "[^"]+"' "$I/../android/app/build.gradle.kts" | cut -d'"' -f2); N=$(grep -oE 'versionCode = [0-9]+' "$I/../android/app/build.gradle.kts" | grep -oE '[0-9]+')
sed "s/VERSIONE/$V/; s/NUMERO/$N/" "$I/Info.plist" > "$B/Info.plist"; plutil -convert binary1 "$B/Info.plist"; printf 'APPL????' > "$B/PkgInfo"
codesign --force --sign - "$B"; du -sh "$B"
