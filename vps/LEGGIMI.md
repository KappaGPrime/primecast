# VPS IRL di Prime Broadcaster

Ponte per le live IRL: il telefono manda alla VPS (bonding Wi-Fi + dati mobili, SRTLA su UDP 9000),
OBS la prende dalla VPS (SRT su UDP 9001). Nessuno apre porte sul router di casa.

Installazione (Ubuntu 24.04, da root):

    git clone https://github.com/KappaGPrime/primecast && cd primecast/vps && bash install.sh

Alla fine stampa `IRL_SECRET` e `IRL_PASS`: vanno messi nel cloud (segreti del worker) insieme a
`IRL_HOST` (l'indirizzo della VPS). Finché non ci sono, app e plugin usano il collegamento diretto al PC.

Servizi: `pb-mediamtx`, `pb-srtla`, `pb-portinaio` (systemd). Massimo di live insieme: `MAX_LIVES`
in `/etc/primebroadcaster/irl.env` (le live in corso non vengono mai staccate).
