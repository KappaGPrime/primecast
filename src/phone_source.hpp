#pragma once

// Fonte "Telefono (Prime Broadcaster)": riceve schermo e audio (o la fotocamera) dal telefono
// in SRT sulla rete locale. Il telefono si trova tramite l'account: nessun IP da scrivere.
void register_phone_source();

// Chiede alle fonti telefono di ricontrollare subito (es. dopo il login).
void phone_sources_poke();
