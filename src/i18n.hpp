#pragma once

// Lingue del plugin. L'italiano è la lingua di base (le scritte nel codice sono in italiano); con OBS in
// un'altra lingua si usa il dizionario data/i18n/en.json (per ora inglese per tutte le altre).
// Una frase che manca nel dizionario resta in italiano.
#include <QString>

QString TR(const char *italian);
bool pbItalian(); // OBS è in italiano?
