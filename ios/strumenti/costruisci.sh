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
# sul simulatore i permessi speciali (cartella in comune con PbSchermo) stanno dentro il programma; sul telefono li mette la firma
DIR=""; [ "$T" = sim ] && DIR="-linker-options -sectcreate -linker-options __TEXT -linker-options __entitlements -linker-options $I/diritti.plist"
export JAVA_OPTS="-Xmx6g"
time "$KN/bin/kotlinc-native" $(cat "$W/sorg.txt") -target $A -p program -e pb.ios.main -o "$W/pb-$T" -nowarn -Xallow-kotlin-package -Xmulti-platform ${OPZ:--g} -Xoverride-konan-properties=minVersion.ios=16.0 $L $DIR
cp "$W/pb-$T.kexe" "$B/PrimeBroadcaster"; cp -R "$W/res/"* "$B/pb/"; cp "$I"/caratteri/*.ttf "$B/pb/fonts/"
read V N < <(python3 -c "
import re,sys; v=re.search(r'\"version\"\s*:\s*\"(\d+\.\d+\.\d+)\"\s*,\s*\"author\"',open(sys.argv[1]).read()).group(1); a,b,c=map(int,v.split('.')); print(v,a*10000+b*100+c)" "$I/../buildspec.json")
sed "s/VERSIONE/$V/; s/NUMERO/$N/" "$I/Info.plist" > "$B/Info.plist"; P=iphonesimulator; [ "$T" = sim ] || P=iphoneos
xcrun actool "$I/Assets.xcassets" --compile "$B" --platform $P --minimum-deployment-target 16.0 --app-icon AppIcon --output-partial-info-plist "$W/icona.plist" > "$W/actool.txt" || cat "$W/actool.txt"
/usr/libexec/PlistBuddy -c "Merge $W/icona.plist" "$B/Info.plist"; plutil -convert binary1 "$B/Info.plist"; printf 'APPL????' > "$B/PkgInfo"; cp "$I/PrivacyInfo.xcprivacy" "$B/"
PZ() { sed "s/VERSIONE/$V/; s/NUMERO/$N/" "$1" > "$2/Info.plist"; plutil -convert binary1 "$2/Info.plist"; }
SDK=$(xcrun --sdk $P --show-sdk-path); X=""; [ "$T" = sim ] && X=-simulator
# PbSchermo: cattura dello schermo
S="$B/PlugIns/PbSchermo.appex"; mkdir -p "$S"; PZ "$I/schermo/Info.plist" "$S"; CF="-isysroot $SDK -target arm64-apple-ios16.0$X -fobjc-arc -Os -Wall -Werror=return-type -framework Foundation -framework CoreMedia -framework CoreVideo -framework Metal -framework VideoToolbox -framework AVFAudio -framework AudioToolbox"
xcrun clang $CF -fapplication-extension -e _NSExtensionMain -framework ReplayKit "$I"/schermo/PbMotore.m "$I"/schermo/PbSchermo.m -o "$S/PbSchermo"
[ "$T" = tel ] || xcrun clang $CF -framework CoreGraphics -framework CoreText "$I"/schermo/PbMotore.m "$I"/schermo/prova.m -o "$O/prova-schermo"
# avviso fisso «sei in diretta»
A="$B/PlugIns/PbAvviso.appex"; Q="$B/Frameworks/PbAttivita.framework"; mkdir -p "$A" "$Q"; PZ "$I/avviso/Info.plist" "$A"; PZ "$I/avviso/Quadro.plist" "$Q"; cp "$I"/Assets.xcassets/AppIcon.appiconset/*.png "$W/icona.png" 2>/dev/null || true; sips -Z 180 "$W/icona.png" --out "$A/marchio.png" > /dev/null
xcrun swiftc -O -sdk "$SDK" -target arm64-apple-ios16.2$X -application-extension -parse-as-library -module-name PbAvviso "$I"/avviso/Comune.swift "$I"/avviso/Avviso.swift -Xlinker -e -Xlinker _NSExtensionMain -o "$A/PbAvviso"
xcrun swiftc -O -sdk "$SDK" -target arm64-apple-ios16.0$X -parse-as-library -emit-library -module-name PbAttivita "$I"/avviso/Comune.swift "$I"/avviso/Attivita.swift -Xlinker -weak_framework -Xlinker ActivityKit -Xlinker -install_name -Xlinker @rpath/PbAttivita.framework/PbAttivita -o "$Q/PbAttivita"
codesign --force --sign - "$Q"; codesign --force --sign - "$A"; codesign --force --sign - --entitlements "$I/diritti.plist" "$S"; codesign --force --sign - --entitlements "$I/diritti.plist" "$B"; du -sh "$B" "$S" "$A" "$Q"
