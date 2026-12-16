#pragma once

#include <obs.h>

// Apre la finestra «Sincronizza audio e video» per una fonte «Telefono» (dal thread dell'interfaccia).
// settingKey: dove ricordare la correzione per la rete in uso (Casa o IRL).
void phoneSyncOpen(obs_source_t *source, const char *settingKey);
