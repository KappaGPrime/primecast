#include "http.hpp"

#ifdef _WIN32

#include <windows.h>
#include <winhttp.h>

#include <vector>

#ifndef WINHTTP_ACCESS_TYPE_AUTOMATIC_PROXY
#define WINHTTP_ACCESS_TYPE_AUTOMATIC_PROXY 4
#endif

namespace {

std::wstring widen(const std::string &s)
{
	if (s.empty())
		return std::wstring();
	int n = MultiByteToWideChar(CP_UTF8, 0, s.data(), (int)s.size(), nullptr, 0);
	std::wstring out(n, L'\0');
	MultiByteToWideChar(CP_UTF8, 0, s.data(), (int)s.size(), out.data(), n);
	return out;
}

std::string last_error(const char *what)
{
	return std::string(what) + " (codice " + std::to_string(GetLastError()) + ")";
}

struct Handle {
	HINTERNET h = nullptr;
	explicit Handle(HINTERNET handle) : h(handle) {}
	~Handle()
	{
		if (h)
			WinHttpCloseHandle(h);
	}
	Handle(const Handle &) = delete;
	Handle &operator=(const Handle &) = delete;
	operator HINTERNET() const { return h; }
};

HINTERNET open_session()
{
	HINTERNET s = WinHttpOpen(L"PrimeBroadcaster/0.1", WINHTTP_ACCESS_TYPE_AUTOMATIC_PROXY, WINHTTP_NO_PROXY_NAME,
				  WINHTTP_NO_PROXY_BYPASS, 0);
	if (!s) // Windows più vecchi di 8.1 non conoscono AUTOMATIC_PROXY
		s = WinHttpOpen(L"PrimeBroadcaster/0.1", WINHTTP_ACCESS_TYPE_DEFAULT_PROXY, WINHTTP_NO_PROXY_NAME,
				WINHTTP_NO_PROXY_BYPASS, 0);
	return s;
}

} // namespace

HttpResponse http_request(const std::string &method, const std::string &url, const HttpHeaders &headers,
			  const std::string &body)
{
	HttpResponse res;
	std::wstring wurl = widen(url);

	URL_COMPONENTS uc{};
	uc.dwStructSize = sizeof(uc);
	uc.dwSchemeLength = (DWORD)-1;
	uc.dwHostNameLength = (DWORD)-1;
	uc.dwUrlPathLength = (DWORD)-1;
	uc.dwExtraInfoLength = (DWORD)-1;
	if (!WinHttpCrackUrl(wurl.c_str(), 0, 0, &uc)) {
		res.error = last_error("Indirizzo non valido");
		return res;
	}

	std::wstring host(uc.lpszHostName, uc.dwHostNameLength);
	std::wstring path(uc.lpszUrlPath, uc.dwUrlPathLength);
	if (uc.lpszExtraInfo)
		path.append(uc.lpszExtraInfo, uc.dwExtraInfoLength);
	if (path.empty())
		path = L"/";
	bool secure = uc.nScheme == INTERNET_SCHEME_HTTPS;

	Handle session(open_session());
	if (!session) {
		res.error = last_error("WinHttpOpen non riuscito");
		return res;
	}
	WinHttpSetTimeouts(session, 15000, 30000, 120000, 120000);

	Handle connect(WinHttpConnect(session, host.c_str(), uc.nPort, 0));
	if (!connect) {
		res.error = last_error("Connessione non riuscita");
		return res;
	}

	std::wstring wmethod = widen(method);
	Handle request(WinHttpOpenRequest(connect, wmethod.c_str(), path.c_str(), nullptr, WINHTTP_NO_REFERER,
					  WINHTTP_DEFAULT_ACCEPT_TYPES, secure ? WINHTTP_FLAG_SECURE : 0));
	if (!request) {
		res.error = last_error("Richiesta non creata");
		return res;
	}

	// niente redirect automatici: Google risponde 308 per dire «pezzo ricevuto, manda il prossimo»
	// e WinHTTP lo scambierebbe per un redirect, fallendo (codice 12156)
	DWORD policy = WINHTTP_OPTION_REDIRECT_POLICY_NEVER;
	if (method == "PUT")
		WinHttpSetOption(request, WINHTTP_OPTION_REDIRECT_POLICY, &policy, sizeof(policy));

	std::wstring header_block;
	for (const auto &[name, value] : headers)
		header_block += widen(name) + L": " + widen(value) + L"\r\n";

	BOOL sent = WinHttpSendRequest(request,
				       header_block.empty() ? WINHTTP_NO_ADDITIONAL_HEADERS : header_block.c_str(),
				       header_block.empty() ? 0 : (DWORD)-1L,
				       body.empty() ? WINHTTP_NO_REQUEST_DATA : (LPVOID)body.data(), (DWORD)body.size(),
				       (DWORD)body.size(), 0);
	if (!sent || !WinHttpReceiveResponse(request, nullptr)) {
		res.error = last_error("Nessuna risposta dal server (controlla la connessione)");
		return res;
	}

	DWORD status = 0;
	DWORD size = sizeof(status);
	WinHttpQueryHeaders(request, WINHTTP_QUERY_STATUS_CODE | WINHTTP_QUERY_FLAG_NUMBER,
			    WINHTTP_HEADER_NAME_BY_INDEX, &status, &size, WINHTTP_NO_HEADER_INDEX);
	res.status = (int)status;
	{
		wchar_t loc[2048];
		DWORD locSize = sizeof(loc);
		if (WinHttpQueryHeaders(request, WINHTTP_QUERY_LOCATION, WINHTTP_HEADER_NAME_BY_INDEX, loc, &locSize,
					WINHTTP_NO_HEADER_INDEX)) {
			std::wstring w(loc, locSize / sizeof(wchar_t));
			res.location.assign(w.begin(), w.end());
		}
		wchar_t rng[256];
		DWORD rngSize = sizeof(rng);
		if (WinHttpQueryHeaders(request, WINHTTP_QUERY_CUSTOM, L"Range", rng, &rngSize, WINHTTP_NO_HEADER_INDEX)) {
			std::wstring w(rng, rngSize / sizeof(wchar_t));
			res.range.assign(w.begin(), w.end());
		}
	}

	for (;;) {
		DWORD available = 0;
		if (!WinHttpQueryDataAvailable(request, &available)) {
			res.error = last_error("Lettura della risposta interrotta");
			return res;
		}
		if (available == 0)
			break;
		size_t old = res.body.size();
		res.body.resize(old + available);
		DWORD read = 0;
		if (!WinHttpReadData(request, res.body.data() + old, available, &read)) {
			res.error = last_error("Lettura della risposta interrotta");
			return res;
		}
		res.body.resize(old + read);
	}

	return res;
}

HttpResponse http_download(const std::string &url, const HttpHeaders &headers, const std::wstring &filePath,
			   const std::function<void(long long, long long)> &progress)
{
	HttpResponse res;
	std::wstring wurl = widen(url);

	URL_COMPONENTS uc{};
	uc.dwStructSize = sizeof(uc);
	uc.dwSchemeLength = (DWORD)-1;
	uc.dwHostNameLength = (DWORD)-1;
	uc.dwUrlPathLength = (DWORD)-1;
	uc.dwExtraInfoLength = (DWORD)-1;
	if (!WinHttpCrackUrl(wurl.c_str(), 0, 0, &uc)) {
		res.error = last_error("Indirizzo non valido");
		return res;
	}
	std::wstring host(uc.lpszHostName, uc.dwHostNameLength);
	std::wstring path(uc.lpszUrlPath, uc.dwUrlPathLength);
	if (uc.lpszExtraInfo)
		path.append(uc.lpszExtraInfo, uc.dwExtraInfoLength);
	if (path.empty())
		path = L"/";
	bool secure = uc.nScheme == INTERNET_SCHEME_HTTPS;

	Handle session(open_session());
	if (!session) {
		res.error = last_error("WinHttpOpen non riuscito");
		return res;
	}
	WinHttpSetTimeouts(session, 15000, 30000, 120000, 300000);
	Handle connect(WinHttpConnect(session, host.c_str(), uc.nPort, 0));
	if (!connect) {
		res.error = last_error("Connessione non riuscita");
		return res;
	}
	Handle request(WinHttpOpenRequest(connect, L"GET", path.c_str(), nullptr, WINHTTP_NO_REFERER,
					  WINHTTP_DEFAULT_ACCEPT_TYPES, secure ? WINHTTP_FLAG_SECURE : 0));
	if (!request) {
		res.error = last_error("Richiesta non creata");
		return res;
	}
	std::wstring header_block;
	for (const auto &[name, value] : headers)
		header_block += widen(name) + L": " + widen(value) + L"\r\n";
	if (!WinHttpSendRequest(request, header_block.empty() ? WINHTTP_NO_ADDITIONAL_HEADERS : header_block.c_str(),
				header_block.empty() ? 0 : (DWORD)-1L, WINHTTP_NO_REQUEST_DATA, 0, 0, 0) ||
	    !WinHttpReceiveResponse(request, nullptr)) {
		res.error = last_error("Nessuna risposta dal server (controlla la connessione)");
		return res;
	}
	DWORD status = 0;
	DWORD size = sizeof(status);
	WinHttpQueryHeaders(request, WINHTTP_QUERY_STATUS_CODE | WINHTTP_QUERY_FLAG_NUMBER,
			    WINHTTP_HEADER_NAME_BY_INDEX, &status, &size, WINHTTP_NO_HEADER_INDEX);
	res.status = (int)status;
	if (status < 200 || status >= 300) {
		// corpo breve con il messaggio d'errore
		char buf[2048];
		DWORD read = 0;
		if (WinHttpReadData(request, buf, sizeof(buf), &read))
			res.body.assign(buf, read);
		return res;
	}

	long long total = -1;
	wchar_t lenBuf[32] = {0};
	DWORD lenSize = sizeof(lenBuf);
	if (WinHttpQueryHeaders(request, WINHTTP_QUERY_CONTENT_LENGTH, WINHTTP_HEADER_NAME_BY_INDEX, lenBuf, &lenSize,
				WINHTTP_NO_HEADER_INDEX))
		total = _wtoi64(lenBuf);

	HANDLE file =
		CreateFileW(filePath.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, nullptr);
	if (file == INVALID_HANDLE_VALUE) {
		res.error = last_error("Impossibile scrivere il file");
		return res;
	}
	std::vector<char> buf(1 << 20);
	long long done = 0;
	bool ok = true;
	for (;;) {
		DWORD read = 0;
		if (!WinHttpReadData(request, buf.data(), (DWORD)buf.size(), &read)) {
			res.error = last_error("Scaricamento interrotto");
			ok = false;
			break;
		}
		if (read == 0)
			break;
		DWORD written = 0;
		if (!WriteFile(file, buf.data(), read, &written, nullptr) || written != read) {
			res.error = last_error("Impossibile scrivere il file");
			ok = false;
			break;
		}
		done += read;
		if (progress)
			progress(done, total);
	}
	CloseHandle(file);
	if (!ok || (total >= 0 && done != total)) {
		if (res.error.empty())
			res.error = "Scaricamento incompleto";
		DeleteFileW(filePath.c_str());
	}
	return res;
}

#else

HttpResponse http_download(const std::string &, const HttpHeaders &, const std::wstring &,
			   const std::function<void(long long, long long)> &)
{
	HttpResponse res;
	res.error = "Sistema operativo non ancora supportato";
	return res;
}

// Per ora Prime Broadcaster è solo per Windows: su macOS/Linux arriverà la versione con libcurl.
HttpResponse http_request(const std::string &, const std::string &, const HttpHeaders &, const std::string &)
{
	HttpResponse res;
	res.error = "Sistema operativo non ancora supportato";
	return res;
}

#endif
