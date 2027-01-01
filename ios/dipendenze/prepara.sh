#!/bin/bash
# Scarica Skia per Kotlin (skiko) e compila SRT per iPhone e simulatore. Uscita: $RUNNER_TEMP/dip
set -euo pipefail
D=$RUNNER_TEMP/dip; W=$RUNNER_TEMP/w; mkdir -p "$D" "$W"; cd "$W"
MC=https://repo1.maven.org/maven2
SK=$(curl -sL $MC/org/jetbrains/skiko/skiko/maven-metadata.xml | grep -oE '<version>0\.9\.[0-9.]+</version>' | tail -1 | sed 's/<[^>]*>//g'); echo "skiko $SK" | tee "$D/versioni.txt"
curl -sL $MC/org/jetbrains/skiko/skiko-iosarm64/$SK/skiko-iosarm64-$SK.pom | tee "$D/skiko.pom"; curl -sL "$MC/org/jetbrains/skiko/skiko-iosarm64/$SK/skiko-iosarm64-$SK.module" > "$D/skiko.module"
prendi() { # gruppo nome versione
  curl -sfL "$MC/$1/$2/$3/$2-$3.klib" -o "$4" && ls -la "$4"; }
for a in iosarm64 iossimulatorarm64; do
  mkdir -p "$D/$a"; prendi org/jetbrains/skiko skiko-$a $SK "$D/$a/skiko.klib"
  python3 - "$D/skiko.pom" <<'P' | while read g n v; do n2=${n/iosarm64/$a}; prendi "$g" "$n2" "$v" "$D/$a/${n%-iosarm64}.klib" || true; done
import re,sys
s=open(sys.argv[1]).read()
for d in re.findall(r'<dependency>(.*?)</dependency>',s,re.S):
    if '<version>' not in d or 'stdlib' in d: continue
    g,n,v=[re.search(f'<{k}>(.*?)</{k}>',d).group(1) for k in('groupId','artifactId','version')]
    if 'stdlib' not in n: print(g.replace('.','/'),n if n.endswith('iosarm64') else n+'-iosarm64',v)
P
done
CO=$(curl -sL $MC/org/jetbrains/kotlinx/atomicfu-iosarm64/maven-metadata.xml | grep -oE '<version>[0-9.]+</version>' | tail -1 | sed 's/<[^>]*>//g'); for a in iosarm64 iossimulatorarm64; do [ -f "$D/$a/atomicfu.klib" ] || prendi org/jetbrains/kotlinx atomicfu-$a $CO "$D/$a/atomicfu.klib"; done
# --- SRT con mbedTLS
git clone -q --depth 1 -b v3.6.2 --recurse-submodules --shallow-submodules https://github.com/Mbed-TLS/mbedtls.git
git clone -q --depth 1 -b v1.5.4 https://github.com/Haivision/srt.git
for a in iosarm64:iphoneos iossimulatorarm64:iphonesimulator; do t=${a%:*}; sdk=${a#*:}; P=$W/out-$t
  C="-DCMAKE_SYSTEM_NAME=iOS -DCMAKE_OSX_SYSROOT=$sdk -DCMAKE_OSX_ARCHITECTURES=arm64 -DCMAKE_OSX_DEPLOYMENT_TARGET=15.0 -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX=$P -DCMAKE_POLICY_VERSION_MINIMUM=3.5"
  cmake -S mbedtls -B b-m-$t $C -DENABLE_PROGRAMS=OFF -DENABLE_TESTING=OFF -DMBEDTLS_FATAL_WARNINGS=OFF > /dev/null && cmake --build b-m-$t -j4 --target install > /dev/null
  cmake -S srt -B b-s-$t $C -DENABLE_APPS=OFF -DENABLE_SHARED=OFF -DENABLE_STATIC=ON -DUSE_ENCLIB=mbedtls -DENABLE_STDCXX_SYNC=ON -DMBEDTLS_PREFIX=$P -DMBEDTLS_INCLUDE_DIR=$P/include -DMBEDTLS_INCLUDE_DIRS=$P/include "-DMBEDTLS_LIBRARIES=$P/lib/libmbedtls.a;$P/lib/libmbedx509.a;$P/lib/libmbedcrypto.a" "-DSSL_INCLUDE_DIRS=$P/include" "-DSSL_LIBRARIES=$P/lib/libmbedtls.a;$P/lib/libmbedx509.a;$P/lib/libmbedcrypto.a" -DENABLE_BONDING=OFF > cfg-$t.txt 2>&1 || { tail -50 cfg-$t.txt; exit 1; }
  cmake --build b-s-$t -j4 --target install > bld-$t.txt 2>&1 || { tail -60 bld-$t.txt; exit 1; }
  mkdir -p "$D/$t/srt"; libtool -static -o "$D/$t/srt/libsrt_tutto.a" $P/lib/libsrt.a $P/lib/libmbedtls.a $P/lib/libmbedx509.a $P/lib/libmbedcrypto.a 2>/dev/null; cp -R $P/include "$D/$t/srt/include"
done
# --- ponte C per Kotlin (cinterop): SRT
KV=2.4.20; curl -sL https://github.com/JetBrains/kotlin/releases/download/v$KV/kotlin-native-prebuilt-macos-aarch64-$KV.tar.gz | tar xz; KN=$W/kotlin-native-prebuilt-macos-aarch64-$KV
cat > srt.def <<'F'
headers = srt/srt.h mbedtls/gcm.h
headerFilter = srt/** mbedtls/gcm.h mbedtls/cipher.h
package = pb.csrt
linkerOpts = -lc++
F
for a in iosarm64:ios_arm64 iossimulatorarm64:ios_simulator_arm64; do t=${a%:*}; $KN/bin/cinterop -def srt.def -target ${a#*:} -compiler-option -I"$D/$t/srt/include" -libraryPath "$D/$t/srt" -staticLibrary libsrt_tutto.a -o "$D/$t/csrt.klib"; done
find "$D" -type f -size +95M | while read f; do split -b 90m "$f" "$f.p" && rm "$f"; done; find "$D" -type f | xargs ls -la
