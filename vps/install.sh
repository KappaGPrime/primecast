#!/bin/bash
# Installa la VPS IRL di Prime Broadcaster su Ubuntu 24.04 (da root):
#   - pb-relay: riceve le live in SRT (porta UDP 9001) e le passa a OBS così come sono
#   - srtla_rec: riceve il bonding del telefono (Wi-Fi + dati insieme, porta UDP 9000) e lo passa a pb-relay
#   - portinaio: solo chiavi vere, e quando è piena rifiuta le live nuove (mai quelle in corso)
# Si può rilanciare: aggiorna tutto e tiene le chiavi già fatte.
set -euo pipefail
DIR=/opt/primebroadcaster
ENVF=/etc/primebroadcaster/irl.env
mkdir -p "$DIR" /etc/primebroadcaster

apt-get update -qq
apt-get install -y -qq curl git build-essential python3 python3-websockets ufw ca-certificates >/dev/null

# chiavi (fatte una volta sola)
NUOVE=0
if [ ! -f "$ENVF" ]; then
  NUOVE=1
  echo "IRL_SECRET=$(head -c 32 /dev/urandom | base64 | tr -dc 'a-zA-Z0-9' | head -c 40)" > "$ENVF"
  echo "IRL_PASS=$(head -c 32 /dev/urandom | base64 | tr -dc 'a-zA-Z0-9' | head -c 32)" >> "$ENVF"
  echo "MAX_LIVES=25" >> "$ENVF"
  chmod 600 "$ENVF"
fi
. "$ENVF"

# pb-relay: il passaggio SRT (telefono -> OBS) fatto da noi, al posto di MediaMTX (che smontava il video e
# buttava fuori OBS quando la rete del telefono perdeva pezzi)
apt-get install -y -qq g++ pkg-config libsrt-openssl-dev >/dev/null
# ffmpeg: copia la diretta verso Twitch quando passa dalla VPS (senza ricodificare)
apt-get install -y -qq --no-install-recommends ffmpeg >/dev/null
# la libreria SRT: prima come la dà pkg-config, se no -lsrt, se no il file della libreria trovato sul disco
SRT_LIBS="$(pkg-config --libs srt 2>/dev/null || true)"
[ -n "$SRT_LIBS" ] || SRT_LIBS="-lsrt"
if ! g++ -O2 -std=c++17 -o "$DIR/pb-relay.new" "$(dirname "$0")/relay/pb_relay.cpp" $SRT_LIBS -pthread 2>/tmp/pb-relay-build.log; then
  LIBF="$(ls /usr/lib/x86_64-linux-gnu/libsrt*.so* 2>/dev/null | grep -v srtp | head -1)"
  echo "libreria SRT: provo $LIBF"
  g++ -O2 -std=c++17 -o "$DIR/pb-relay.new" "$(dirname "$0")/relay/pb_relay.cpp" "$LIBF" -pthread
fi
mv -f "$DIR/pb-relay.new" "$DIR/pb-relay"
# MediaMTX non serve più
if systemctl list-unit-files pb-mediamtx.service >/dev/null 2>&1; then
  systemctl disable -q --now pb-mediamtx 2>/dev/null || true
  rm -f /etc/systemd/system/pb-mediamtx.service "$DIR/mediamtx" "$DIR/mediamtx.yml"
fi

# srtla_rec (bonding)
rm -rf /tmp/srtla && git clone -q --depth 1 https://github.com/BELABOX/srtla /tmp/srtla
python3 "$(dirname "$0")/patch_srtla.py" /tmp/srtla/srtla_rec.c
make -s -C /tmp/srtla
install -m 755 /tmp/srtla/srtla_rec "$DIR/srtla_rec"
if "$DIR/srtla_rec" --help 2>&1 | grep -q -- '--srtla_port'; then
  SRTLA_ARGS="--srtla_port 9000 --srt_hostname 127.0.0.1 --srt_port 9001"
else
  SRTLA_ARGS="9000 127.0.0.1 9001"
fi

install -m 755 "$(dirname "$0")/portinaio.py" "$DIR/portinaio.py"

cat > /etc/systemd/system/pb-relay.service <<UNIT
[Unit]
Description=Prime Broadcaster - relay SRT
After=network-online.target pb-portinaio.service
[Service]
EnvironmentFile=$ENVF
Environment=SRT_PORT=9001
ExecStart=$DIR/pb-relay
NoNewPrivileges=yes
ProtectSystem=full
ProtectHome=yes
PrivateTmp=yes
Restart=always
RestartSec=1
LimitNOFILE=65536
[Install]
WantedBy=multi-user.target
UNIT
cat > /etc/systemd/system/pb-srtla.service <<UNIT
[Unit]
Description=Prime Broadcaster - srtla_rec (bonding)
After=pb-relay.service
[Service]
ExecStart=$DIR/srtla_rec $SRTLA_ARGS
NoNewPrivileges=yes
ProtectSystem=full
ProtectHome=yes
PrivateTmp=yes
Restart=always
RestartSec=2
[Install]
WantedBy=multi-user.target
UNIT
cat > /etc/systemd/system/pb-portinaio.service <<UNIT
[Unit]
Description=Prime Broadcaster - portinaio
After=network-online.target
[Service]
EnvironmentFile=$ENVF
ExecStart=/usr/bin/python3 $DIR/portinaio.py
NoNewPrivileges=yes
ProtectSystem=full
ProtectHome=yes
PrivateTmp=yes
Restart=always
RestartSec=2
[Install]
WantedBy=multi-user.target
UNIT

# ponte di «Casa» quando telefono e PC non sono sulla stessa rete (al posto di quello su Cloudflare)
cp "$(dirname "$0")/ponte.py" "$DIR/ponte.py"
cat > /etc/systemd/system/pb-ponte.service <<UNIT
[Unit]
Description=Prime Broadcaster - ponte del telefono
After=network-online.target
[Service]
EnvironmentFile=$ENVF
ExecStart=/usr/bin/python3 $DIR/ponte.py
NoNewPrivileges=yes
ProtectSystem=full
ProtectHome=yes
PrivateTmp=yes
Restart=always
RestartSec=2
[Install]
WantedBy=multi-user.target
UNIT

# rete: buffer UDP grandi per SRT
cat > /etc/sysctl.d/90-primebroadcaster.conf <<SYS
net.core.rmem_max=26214400
net.core.wmem_max=26214400
net.core.rmem_default=4194304
net.core.wmem_default=4194304
SYS
sysctl -q --system

ufw allow 22/tcp >/dev/null
ufw allow 9000/udp >/dev/null
ufw allow 9001/udp >/dev/null
ufw allow 9010/tcp >/dev/null
ufw --force enable >/dev/null

systemctl daemon-reload
systemctl enable -q --now pb-portinaio pb-relay pb-srtla pb-ponte
systemctl restart pb-portinaio pb-relay pb-srtla pb-ponte
sleep 2
# registri tecnici (orari e indirizzi dei collegamenti): si tengono al massimo 14 giorni, come scritto nella privacy
mkdir -p /etc/systemd/journald.conf.d
printf '[Journal]\nMaxRetentionSec=14day\nSystemMaxUse=500M\n' > /etc/systemd/journald.conf.d/primebroadcaster.conf
systemctl restart systemd-journald
journalctl --vacuum-time=14d >/dev/null 2>&1 || true
# ogni programma controllato da solo (prima bastava che ne funzionasse uno per leggere «TUTTO ATTIVO»)
FERMI=""
for S in pb-portinaio pb-relay pb-srtla pb-ponte; do
  systemctl --quiet is-active "$S" || FERMI="$FERMI $S"
done
if [ -z "$FERMI" ]; then
  echo "TUTTO ATTIVO"
else
  echo "NON PARTITI:$FERMI"
  for S in $FERMI; do journalctl -u "$S" -n 15 --no-pager; done
  exit 1
fi
# le chiavi si mostrano solo la prima volta (servono per Cloudflare); poi restano nel file, così non finiscono
# negli screenshot
if [ "$NUOVE" = 1 ]; then
  echo "IRL_SECRET=$IRL_SECRET"
  echo "IRL_PASS=$IRL_PASS"
fi
