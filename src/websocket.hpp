#pragma once

// Collegamento WebSocket con WinHTTP (incluso in Windows): usato da regia, feed di Twitch e
// StreamElements. Tutte le chiamate bloccanti si possono annullare da un altro thread con abort().

#include <mutex>
#include <string>
#include <vector>

#ifdef _WIN32
#include <windows.h>
#include <winhttp.h>
#endif

namespace pbws {

inline std::wstring widen(const std::string &s)
{
#ifdef _WIN32
	int n = MultiByteToWideChar(CP_UTF8, 0, s.c_str(), (int)s.size(), nullptr, 0);
	std::wstring out(n, L'\0');
	MultiByteToWideChar(CP_UTF8, 0, s.c_str(), (int)s.size(), out.data(), n);
	return out;
#else
	return std::wstring(s.begin(), s.end());
#endif
}

#ifdef _WIN32
// Tutte le maniglie si possono chiudere da un altro thread (abort): le chiamate bloccanti in corso
// vengono annullate subito, così OBS non resta mai appeso in chiusura.
class WebSocket {
public:
	~WebSocket() { close(); }

	bool open(const std::string &urlIn, const std::string &authorization, std::string &error)
	{
		// WinHTTP non conosce wss:// e ws:// (dava «indirizzo non valido»: feed di Twitch e di
		// StreamElements non si collegavano mai). Stesso indirizzo con https:// e http://.
		std::string url = urlIn;
		if (url.rfind("wss://", 0) == 0)
			url = "https://" + url.substr(6);
		else if (url.rfind("ws://", 0) == 0)
			url = "http://" + url.substr(5);
		std::wstring wurl = widen(url);
		URL_COMPONENTS uc{};
		uc.dwStructSize = sizeof(uc);
		uc.dwHostNameLength = (DWORD)-1;
		uc.dwUrlPathLength = (DWORD)-1;
		uc.dwExtraInfoLength = (DWORD)-1;
		if (!WinHttpCrackUrl(wurl.c_str(), 0, 0, &uc)) {
			error = "indirizzo non valido";
			return false;
		}
		std::wstring host(uc.lpszHostName, uc.dwHostNameLength);
		std::wstring path(uc.lpszUrlPath, uc.dwUrlPathLength);
		if (uc.lpszExtraInfo)
			path.append(uc.lpszExtraInfo, uc.dwExtraInfoLength);

		HINTERNET ses = WinHttpOpen(L"PrimeBroadcaster/regia", WINHTTP_ACCESS_TYPE_AUTOMATIC_PROXY,
					    WINHTTP_NO_PROXY_NAME, WINHTTP_NO_PROXY_BYPASS, 0);
		if (!ses)
			ses = WinHttpOpen(L"PrimeBroadcaster/regia", WINHTTP_ACCESS_TYPE_DEFAULT_PROXY,
					  WINHTTP_NO_PROXY_NAME, WINHTTP_NO_PROXY_BYPASS, 0);
		if (!ses) {
			error = "WinHTTP non disponibile";
			return false;
		}
		// Ricezione senza limite (la stanza può restare zitta a lungo); il resto al massimo 8 s.
		WinHttpSetTimeouts(ses, 8000, 8000, 8000, 0);
		if (!keep(session, ses)) {
			error = "annullato";
			return false;
		}
		HINTERNET con = WinHttpConnect(ses, host.c_str(), uc.nPort, 0);
		if (!con || !keep(connection, con)) {
			error = "connessione non riuscita";
			return false;
		}
		HINTERNET req = WinHttpOpenRequest(con, L"GET", path.c_str(), nullptr, WINHTTP_NO_REFERER,
						   WINHTTP_DEFAULT_ACCEPT_TYPES,
						   uc.nScheme == INTERNET_SCHEME_HTTPS ? WINHTTP_FLAG_SECURE : 0);
		if (!req || !keep(request, req)) {
			error = "richiesta non creata";
			return false;
		}
		WinHttpSetOption(req, WINHTTP_OPTION_UPGRADE_TO_WEB_SOCKET, nullptr, 0);
		std::wstring headers = authorization.empty() ? L""
							     : L"Authorization: " + widen(authorization) + L"\r\n";
		bool ok = WinHttpSendRequest(req, headers.empty() ? WINHTTP_NO_ADDITIONAL_HEADERS : headers.c_str(),
					     headers.empty() ? 0 : (DWORD)-1L, WINHTTP_NO_REQUEST_DATA, 0, 0, 0) &&
			  WinHttpReceiveResponse(req, nullptr);
		DWORD status = 0;
		DWORD size = sizeof(status);
		if (ok)
			WinHttpQueryHeaders(req, WINHTTP_QUERY_STATUS_CODE | WINHTTP_QUERY_FLAG_NUMBER,
					    WINHTTP_HEADER_NAME_BY_INDEX, &status, &size, WINHTTP_NO_HEADER_INDEX);
		if (!ok || status != 101) {
			error = ok ? "risposta " + std::to_string(status) : "nessuna risposta";
			return false;
		}
		HINTERNET ws = WinHttpWebSocketCompleteUpgrade(req, 0);
		closeOne(request);
		if (!ws || !keep(socket, ws)) {
			error = "WebSocket non riuscito";
			return false;
		}
		return true;
	}

	bool send(const std::string &text)
	{
		return sendAs(WINHTTP_WEB_SOCKET_UTF8_MESSAGE_BUFFER_TYPE, text.data(), text.size());
	}

	bool sendBinary(const void *data, size_t len)
	{
		return sendAs(WINHTTP_WEB_SOCKET_BINARY_MESSAGE_BUFFER_TYPE, data, len);
	}

	// Bloccante: un messaggio di testo intero. False se il collegamento si è chiuso.
	bool receive(std::string &text)
	{
		text.clear();
		std::vector<char> buf(64 * 1024);
		for (;;) {
			HINTERNET s;
			{
				std::lock_guard<std::mutex> lock(mutex);
				s = socket;
			}
			DWORD read = 0;
			WINHTTP_WEB_SOCKET_BUFFER_TYPE type;
			if (!s || WinHttpWebSocketReceive(s, buf.data(), (DWORD)buf.size(), &read, &type) != NO_ERROR)
				return false;
			if (type == WINHTTP_WEB_SOCKET_CLOSE_BUFFER_TYPE)
				return false;
			text.append(buf.data(), read);
			if (type == WINHTTP_WEB_SOCKET_UTF8_MESSAGE_BUFFER_TYPE ||
			    type == WINHTTP_WEB_SOCKET_BINARY_MESSAGE_BUFFER_TYPE)
				return true;
			if (text.size() > 4 * 1024 * 1024)
				return false;
		}
	}

	void close()
	{
		{
			std::lock_guard<std::mutex> lock(mutex);
			if (socket && !aborted)
				WinHttpWebSocketClose(socket, WINHTTP_WEB_SOCKET_SUCCESS_CLOSE_STATUS, nullptr, 0);
		}
		closeAll();
	}

	// Da un altro thread: annulla subito qualunque chiamata in corso.
	void abort()
	{
		{
			std::lock_guard<std::mutex> lock(mutex);
			aborted = true;
		}
		closeAll();
	}

private:
	// Un invio alla volta (sendMutex); «mutex» si tiene solo un attimo, così abort() può annullare un invio
	// bloccato dalla rete invece di aspettarlo
	bool sendAs(WINHTTP_WEB_SOCKET_BUFFER_TYPE type, const void *data, size_t len)
	{
		std::lock_guard<std::mutex> one(sendMutex);
		HINTERNET s;
		{
			std::lock_guard<std::mutex> lock(mutex);
			s = aborted ? nullptr : socket;
		}
		return s && WinHttpWebSocketSend(s, type, (PVOID)data, (DWORD)len) == NO_ERROR;
	}

	bool keep(HINTERNET &slot, HINTERNET h)
	{
		std::lock_guard<std::mutex> lock(mutex);
		if (aborted) {
			WinHttpCloseHandle(h);
			return false;
		}
		slot = h;
		return true;
	}

	void closeOne(HINTERNET &slot)
	{
		std::lock_guard<std::mutex> lock(mutex);
		if (slot) {
			WinHttpCloseHandle(slot);
			slot = nullptr;
		}
	}

	void closeAll()
	{
		closeOne(socket);
		closeOne(request);
		closeOne(connection);
		closeOne(session);
	}

	HINTERNET session = nullptr;
	HINTERNET connection = nullptr;
	HINTERNET request = nullptr;
	HINTERNET socket = nullptr;
	bool aborted = false;
	std::mutex mutex;
	std::mutex sendMutex;
};
#else
class WebSocket {
public:
	bool open(const std::string &, const std::string &, std::string &error)
	{
		error = "solo Windows";
		return false;
	}
	bool send(const std::string &) { return false; }
	bool sendBinary(const void *, size_t) { return false; }
	bool receive(std::string &) { return false; }
	void close() {}
	void abort() {}
};
#endif

} // namespace pbws
