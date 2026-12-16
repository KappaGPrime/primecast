#pragma once

#include <obs-frontend-api.h>

// I replay istantanei sono stati tolti (16/12: inutili, ci sono già le clip di Twitch).
// Resta solo la pulizia: il buffer replay di OBS acceso da noi torna spento (e il suo tasto sparisce)
// e la scena «Replay (Prime Broadcaster)» viene tolta dalla raccolta.
namespace replay {
void onEvent(enum obs_frontend_event event);
}
