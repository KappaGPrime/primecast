#!/bin/bash
# sorgenti.sh <cartella>: elenco dei file da compilare per iPhone (codice Android + ponte + parte iPhone), con i piccoli ritocchi
I=$(cd "$(dirname "$0")/.." && pwd); A=$I/../android/app/src/main/java/com/kappagprime/primebroadcaster; O=$1; rm -rf "$O"; mkdir -p "$O"
for f in "$A"/*.kt; do n=$(basename "$f" .kt); grep -qx "$n" "$I/strumenti/esclusi.txt" || cp "$f" "$O/"; done
python3 "$I/strumenti/ritocchi.py" "$O"
ls "$O"/*.kt; find "$I/base" "$I/comune" "$I/gen" "$I/nativo" -name '*.kt' | while read f; do
  if grep -q '@set:JvmName' "$f"; then mkdir -p "$O/b"; sed 's/@set:JvmName("[a-zA-Z]*") *//' "$f" > "$O/b/$(basename "$f")"; echo "$O/b/$(basename "$f")"; else echo "$f"; fi; done
