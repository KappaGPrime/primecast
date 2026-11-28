#pragma once

#include <string>

// Stato del microfono visto da Windows (prima dei filtri di OBS): muto di Windows o della cuffia,
// volume a zero, e livello reale del segnale (così il noise gate non inganna il controllo).
struct MicDeviceState {
	bool known = false; // false se Windows non ha risposto
	bool muted = false;
	bool volumeZero = false;
	float peak = 0.0f; // 0..1
};

// deviceId: quello delle impostazioni della fonte ("default", "communications" o l'ID di Windows).
// Va chiamata dal thread dell'interfaccia.
MicDeviceState micDeviceState(const std::string &deviceId);
void micDeviceRelease();
