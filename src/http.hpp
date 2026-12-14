#pragma once

#include <string>
#include <utility>
#include <vector>

struct HttpResponse {
	int status = 0;
	std::string body;
	std::string range;    // intestazione Range (fin dove Google ha già ricevuto)
	std::string location; // intestazione Location (caricamenti a riprese di Google)
	std::string error; // errore di rete (vuoto se la richiesta è arrivata al server)

	bool ok() const { return error.empty() && status >= 200 && status < 300; }
};

using HttpHeaders = std::vector<std::pair<std::string, std::string>>;

// Richiesta HTTP(S) sincrona: da chiamare solo da un thread di lavoro, mai dall'interfaccia.
HttpResponse http_request(const std::string &method, const std::string &url, const HttpHeaders &headers,
			  const std::string &body = std::string());

#include <functional>

// Scarica direttamente in un file (per i file grandi). progress(scaricati, totale o -1).
HttpResponse http_download(const std::string &url, const HttpHeaders &headers, const std::wstring &filePath,
			   const std::function<void(long long, long long)> &progress);
