#!/bin/bash
# Installa la VPS IRL di Prime Broadcaster su Ubuntu 24.04 (da root):
#   - MediaMTX: riceve le live in SRT (porta UDP 9001) e le dà a OBS
#   - srtla_rec: riceve il bonding del telefono (Wi-Fi + dati insieme, porta UDP 9000) e lo passa a MediaMTX
#   - portinaio: solo chiavi vere, e quando è piena rifiuta le live nuove (mai quelle in corso)
# Si può rilanciare: aggiorna tutto e tiene le chiavi già fatte.
set -euo pipefail
DIR=/opt/primebroadcaster
ENVF=/etc/primebroadcaster/irl.env
mkdir -p "$DIR" /etc/primebroadcaster

apt-get update -qq
apt-get install -y -qq curl git build-essential python3 python3-websockets ufw ca-certificates >/dev/null

# chiavi (fatte una volta sola)
if [ ! -f "$ENVF" ]; then
  echo "IRL_SECRET=$(head -c 32 /dev/urandom | base64 | tr -dc 'a-zA-Z0-9' | head -c 40)" > "$ENVF"
  echo "IRL_PASS=$(head -c 32 /dev/urandom | base64 | tr -dc 'a-zA-Z0-9' | head -c 32)" >> "$ENVF"
  echo "MAX_LIVES=25" >> "$ENVF"
  chmod 600 "$ENVF"
fi
. "$ENVF"

# MediaMTX (ultima versione)
TAG=$(curl -fsSL https://api.github.com/repos/bluenviron/mediamtx/releases/latest | python3 -c 'import json,sys;print(json.load(sys.stdin)["tag_name"])')
curl -fsSL "https://github.com/bluenviron/mediamtx/releases/download/${TAG}/mediamtx_${TAG}_linux_amd64.tar.gz" | tar xz -C "$DIR" mediamtx
cat > "$DIR/mediamtx.yml" <<YML
logLevel: info
api: yes
apiAddress: 127.0.0.1:9997
authMethod: http
authHTTPAddress: http://127.0.0.1:9998/auth
authHTTPExclude:
  - action: api
  - action: metrics
  - action: pprof
rtsp: no
rtmp: no
hls: no
webrtc: no
playback: no
srt: yes
srtAddress: :9001
paths:
  all_others:
    srtPublishPassphrase: ${IRL_PASS}
    srtReadPassphrase: ${IRL_PASS}
YML

# srtla_rec (bonding)
rm -rf /tmp/srtla && git clone -q --depth 1 https://github.com/BELABOX/srtla /tmp/srtla
make -s -C /tmp/srtla
install -m 755 /tmp/srtla/srtla_rec "$DIR/srtla_rec"
if "$DIR/srtla_rec" --help 2>&1 | grep -q -- '--srtla_port'; then
  SRTLA_ARGS="--srtla_port 9000 --srt_hostname 127.0.0.1 --srt_port 9001"
else
  SRTLA_ARGS="9000 127.0.0.1 9001"
fi

install -m 755 "$(dirname "$0")/portinaio.py" "$DIR/portinaio.py"

cat > /etc/systemd/system/pb-mediamtx.service <<UNIT
[Unit]
Description=Prime Broadcaster - MediaMTX (SRT)
After=network-online.target pb-portinaio.service
[Service]
ExecStart=$DIR/mediamtx $DIR/mediamtx.yml
Restart=always
RestartSec=2
LimitNOFILE=65536
[Install]
WantedBy=multi-user.target
UNIT
cat > /etc/systemd/system/pb-srtla.service <<UNIT
[Unit]
Description=Prime Broadcaster - srtla_rec (bonding)
After=pb-mediamtx.service
[Service]
ExecStart=$DIR/srtla_rec $SRTLA_ARGS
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
systemctl enable -q --now pb-portinaio pb-mediamtx pb-srtla pb-ponte
systemctl restart pb-portinaio pb-mediamtx pb-srtla pb-ponte
sleep 2
systemctl --no-pager --quiet is-active pb-portinaio pb-mediamtx pb-srtla pb-ponte && echo "TUTTO ATTIVO"
echo "IRL_SECRET=$IRL_SECRET"
echo "IRL_PASS=$IRL_PASS"
