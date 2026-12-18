#pragma once
// Musica che suona sul PC (Spotify, YouTube nel browser, qualsiasi lettore): titolo, copertina,
// play/pausa, avanti/indietro e volume del solo lettore. Usa i comandi multimediali di Windows
// (gli stessi dei tasti della tastiera), senza accessi a Spotify o ad altri servizi.
#include <cstdint>
#include <string>
#include <vector>

namespace music {

struct Player {
	std::string id;  // identificativo del lettore per Windows
	std::string app; // nome da mostrare (Spotify, Chrome, Edge…)
};

struct Snapshot {
	bool any = false; // c'è almeno un lettore
	std::vector<Player> players;
	std::string cur, app; // lettore comandato
	std::string title, artist, album;
	bool playing = false, canPrev = false, canNext = false, canToggle = false;
	double pos = 0, dur = 0; // secondi (pos già portata a «adesso»)
	int vol = -1;            // 0..100, -1 se non si trova il volume del lettore
	uint64_t artKey = 0;     // cambia quando cambia la copertina
};

Snapshot snapshot();
// action: toggle, next, prev, volume (value 0..100), select (player = id)
bool command(const std::string &action, double value, const std::string &player, std::string &error);
// Copertina attuale in JPEG (base64), piccola; vuota se non c'è
std::string artBase64(uint64_t &key);
void shutdown();

} // namespace music
