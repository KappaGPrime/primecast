#!/bin/bash
# costruisci.sh sim|tel <uscita>: crea PrimeBroadcaster.app (su macOS)
set -euo pipefail
T=$1; O=$2; I=$(cd "$(dirname "$0")/.." && pwd); W=${RUNNER_TEMP:-/tmp}; KN=$W/kn; DIP=$W/dip
if [ "$T" = sim ]; then BT=ios_simulator_arm64; D=iossimulatorarm64; else BT=ios_arm64; D=iosarm64; fi
[ -d "$KN" ] || { mkdir -p "$KN"; curl -sL https://github.com/JetBrains/kotlin/releases/download/v2.4.20/kotlin-native-prebuilt-macos-aarch64-2.4.20.tar.gz | tar xz -C "$KN" --strip-components 1; }
B="$O/PrimeBroadcaster.app"; rm -rf "$B"; mkdir -p "$B/pb/fonts"
python3 "$I/strumenti/risorse.py" "$I/../android/app/src/main" "$I/gen" "$W/res" > /dev/null
bash "$I/strumenti/sorgenti.sh" "$W/sorg" > "$W/sorg.txt"; wc -l "$W/sorg.txt"
L=""; for k in "$DIP/$D"/*.klib; do L="$L -l $k"; done
# sul simulatore i permessi speciali (cartella in comune con PbSchermo) stanno dentro il programma; sul telefono li mette la firma
DIR=""; [ "$T" = sim ] && DIR="-linker-options -sectcreate -linker-options __TEXT -linker-options __entitlements -linker-options $I/diritti.plist"
export JAVA_OPTS="-Xmx6g"
cp -R "$W/res/"* "$B/pb/"; cp "$I"/caratteri/*.ttf "$B/pb/fonts/"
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
[ "$T" = tel ] || xcrun clang $CF -DPB_PROVA -framework CoreGraphics -framework CoreText "$I"/schermo/PbMotore.m "$I"/schermo/prova.m -o "$O/prova-schermo"
# la stessa parte costruita per il Mac, per misurarne la memoria
[ "$T" = tel ] || xcrun --sdk macosx clang -target arm64-apple-macos14.0 -fobjc-arc -Os -w -DPB_PROVA -framework Foundation -framework CoreMedia -framework CoreVideo -framework Metal -framework VideoToolbox -framework AVFAudio -framework AudioToolbox -framework CoreGraphics -framework CoreText "$I"/schermo/PbMotore.m "$I"/schermo/prova.m -o "$O/prova-memoria"
# avviso fisso «sei in diretta»
A="$B/PlugIns/PbAvviso.appex"; Q="$B/Frameworks/PbAttivita.framework"; mkdir -p "$A" "$Q"; PZ "$I/avviso/Info.plist" "$A"; PZ "$I/avviso/Quadro.plist" "$Q"; cp "$I"/Assets.xcassets/AppIcon.appiconset/*.png "$W/icona.png" 2>/dev/null || true; sips -Z 180 "$W/icona.png" --out "$A/marchio.png" > /dev/null
xcrun swiftc -O -sdk "$SDK" -target arm64-apple-ios16.2$X -application-extension -parse-as-library -module-name PbAvviso "$I"/avviso/Comune.swift "$I"/avviso/Avviso.swift -Xlinker -e -Xlinker _NSExtensionMain -o "$A/PbAvviso"
xcrun swiftc -O -sdk "$SDK" -target arm64-apple-ios16.0$X -parse-as-library -emit-library -module-name PbAttivita "$I"/avviso/Comune.swift "$I"/avviso/Attivita.swift "$I"/avviso/Finestrella.swift -Xlinker -weak_framework -Xlinker ActivityKit -Xlinker -install_name -Xlinker @rpath/PbAttivita.framework/PbAttivita -o "$Q/PbAttivita"
# elenco dei tasti dell'avviso, per iOS (lo fa Xcode nei suoi progetti; qui a mano): dentro l'app e dentro l'avviso
echo '["AnyResolverProviding","AppEntity","AppEnum","AppExtension","AppIntent","AppIntentsPackage","AppShortcutProviding","AppShortcutsProvider","DynamicOptionsProvider","EntityQuery","ExtensionPointDefining","IntentValueQuery","Resolver","TransientEntity","_AssistantIntentsProvider","_GenerativeFunctionExtractable","_IntentValueRepresentable"]' > "$W/protocolli.json"
TASTI() { # modulo minimo programma dove id sorgenti...
  local m=$1 min=$2 bin=$3 dove=$4 id=$5; shift 5; xcrun swiftc -typecheck -wmo -sdk "$SDK" -target arm64-apple-ios$min$X -module-name $m -parse-as-library "$@" -emit-const-values-path "$W/$m.swiftconstvalues" -Xfrontend -const-gather-protocols-file -Xfrontend "$W/protocolli.json"
  printf '%s\n' "$@" > "$W/$m.sorgenti"; echo "$W/$m.swiftconstvalues" > "$W/$m.valori"
  xcrun appintentsmetadataprocessor --output "$dove" --toolchain-dir "$(xcode-select -p)/Toolchains/XcodeDefault.xctoolchain" --module-name $m --sdk-root "$SDK" --xcode-version "$(xcodebuild -version | awk '/Build version/{print $3}')" --platform-family iOS --deployment-target $min --bundle-identifier $id --target-triple arm64-apple-ios$min$X --binary-file "$bin" --stringsdata-file "$W/$m.stringsdata" --source-file-list "$W/$m.sorgenti" --swift-const-vals-list "$W/$m.valori" --compile-time-extraction --deployment-aware-processing --no-app-shortcuts-localization --force
  ls "$dove/Metadata.appintents"; }
TASTI PbAvviso 16.2 "$A/PbAvviso" "$A" com.kappagprime.primebroadcaster.avviso "$I"/avviso/Comune.swift "$I"/avviso/Avviso.swift
TASTI PbAttivita 16.0 "$Q/PbAttivita" "$B" com.kappagprime.primebroadcaster "$I"/avviso/Comune.swift "$I"/avviso/Attivita.swift "$I"/avviso/Finestrella.swift
# il programma vero per ultimo: è la parte lunga, e gli errori delle altre si vedono subito
time "$KN/bin/kotlinc-native" $(cat "$W/sorg.txt") -target $BT -p program -e pb.ios.main -o "$W/pb-$T" -nowarn -Xallow-kotlin-package -Xmulti-platform ${OPZ:--g} -Xoverride-konan-properties=minVersion.ios=16.0 $L $DIR
cp "$W/pb-$T.kexe" "$B/PrimeBroadcaster"
codesign --force --sign - "$Q"; codesign --force --sign - "$A"; codesign --force --sign - --entitlements "$I/diritti.plist" "$S"; codesign --force --sign - --entitlements "$I/diritti.plist" "$B"; du -sh "$B" "$S" "$A" "$Q"
