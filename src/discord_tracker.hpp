#pragma once

// Discord: chi è in chiamata e dove sta il suo riquadro.
// Lettore in sottofondo dell'accessibilità di Windows (UI Automation) sulla finestra di Discord:
// per ogni riquadro Discord espone «Riquadro chiamata, <username>» (o «…, streaming, <username>» per la
// condivisione dello schermo) con il rettangolo esatto. Tutto in locale, niente rete, niente client modificati.

#include <algorithm>
#include <cstdint>
#include <memory>
#include <string>
#include <vector>

namespace discord {

struct Tile {
	std::string username;           // username Discord (unico e stabile), in minuscolo
	std::string display;            // nome visualizzato, se Discord lo espone (altrimenti vuoto)
	bool stream = false;            // condivisione dello schermo («Guarda in diretta» già premuto in Discord)
	int x = 0, y = 0, w = 0, h = 0; // in pixel dell'area della finestra (come la cattura di OBS)

	std::string key() const { return (stream ? "s:" : "c:") + username; }
};

enum class Status { Starting, NoDiscord, Minimized, NoCall, InCall };

struct Snapshot {
	uint64_t gen = 0; // cresce a ogni lettura
	Status status = Status::Starting;
	uintptr_t hwnd = 0;
	int clientW = 0, clientH = 0; // misura della finestra al momento della lettura
	int64_t readStartMs = 0;      // inizio della lettura (orologio di nowMs)
	int readMs = 0;               // durata della lettura
	std::vector<Tile> tiles;
	std::string windowSetting; // finestra per la «Cattura finestra» di OBS ("titolo:classe:exe")

	const Tile *find(const std::string &key) const
	{
		for (const Tile &t : tiles)
			if (t.key() == key)
				return &t;
		return nullptr;
	}
};

// Condivisioni dello schermo che stai guardando, dalla più grande (quella che hai cliccato in Discord)
inline std::vector<const Tile *> sharesBySize(const Snapshot &s)
{
	std::vector<const Tile *> v;
	for (const Tile &t : s.tiles)
		if (t.stream)
			v.push_back(&t);
	std::stable_sort(v.begin(), v.end(), [](const Tile *a, const Tile *b) {
		long long aa = (long long)a->w * a->h, bb = (long long)b->w * b->h;
		if (aa != bb)
			return aa > bb;
		return a->username < b->username;
	});
	return v;
}

namespace tracker {
int64_t nowMs();
void retain();  // una fonte Discord o il pannello aperto: il lettore lavora
void release(); // quando non serve più nessuno il lettore si ferma (resta in attesa)
void stop();    // OBS si chiude
std::shared_ptr<const Snapshot> latest();
void requestRead();                                 // la griglia sembra cambiata: rileggi subito
std::string normalizeUser(const std::string &text); // "Nome (user)" / "@User " -> "user"
} // namespace tracker
} // namespace discord
