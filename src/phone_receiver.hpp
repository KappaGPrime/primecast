#pragma once

#include <obs-module.h>

#include <atomic>
#include <cstdint>
#include <functional>
#include <string>
#include <vector>

struct ReceiverCallbacks {
	std::function<void()> connected;
	std::function<void(struct obs_source_frame *frame)> video;
	std::function<void(const uint8_t *pcm, uint32_t frames, int channels, uint64_t timestampNs)> audio;
};

// Ricezione diretta dal telefono (come scrcpy): TCP sulla rete locale, cifrato AES-GCM,
// video H.264 decodificato subito dal decodificatore di Windows, audio PCM. Nessun buffer.
class PhoneReceiver {
public:
	// Bloccante: si collega al primo indirizzo che risponde e riceve finché la connessione
	// resta aperta o finché qualcuno chiama abort(). False se non è riuscito a collegarsi.
	bool run(const std::vector<std::string> &ips, int port, const std::string &passphrase,
		 const ReceiverCallbacks &cb, std::string &error);

	// Come run(), ma passando da internet (ponte del cloud): serve quando il telefono non è sulla
	// stessa rete del PC (es. in giro col 5G). url = indirizzo wss del ponte, auth = "Bearer ...".
	bool runRelay(const std::string &url, const std::string &auth, const std::string &passphrase,
		      const ReceiverCallbacks &cb, std::string &error);

	// Telefono in SRT (rete IRL). url = "srt://..." già completo (in ascolto o verso il ponte).
	// waited = true se era in ascolto ed è scaduto il tempo senza che nessuno si collegasse.
	bool runSrt(const std::string &url, const ReceiverCallbacks &cb, std::string &error, bool *waited = nullptr);

	// Da un altro thread: chiude subito la connessione in corso.
	void abort();
	void reset() { aborted = false; }

private:
	bool session(struct Link &link, const std::string &passphrase, const ReceiverCallbacks &cb, std::string &error);
	std::atomic<uintptr_t> sock{~(uintptr_t)0};
	std::atomic<void *> relay{nullptr}; // pbws::WebSocket in uso (per abort)
	std::atomic<bool> aborted{false};
};
