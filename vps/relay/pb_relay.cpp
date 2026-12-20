// pb-relay: il passaggio SRT della VPS IRL di Prime Broadcaster (al posto di MediaMTX).
//
// Telefono (attraverso srtla_rec) ──publish:irl/<chiave>──▶ pb-relay ──read:irl/<chiave>──▶ OBS
//
// Fa come i server delle app IRL (SLS e simili): passa il flusso MPEG-TS così com'è, senza smontarlo e
// rimontarlo. MediaMTX invece lo rimontava e, quando la rete del telefono perdeva pezzi, buttava fuori OBS
// («too many reordered frames»). In più:
//   - OBS resta collegato anche se il telefono cade e si ricollega (riparte dal primo fotogramma intero);
//   - un telefono che si ricollega con la stessa chiave prende subito il posto di quello vecchio;
//   - chi guarda e non sta al passo salta al fotogramma intero successivo invece di ricevere video rotto.
// Chiavi e posti li decide il portinaio (POST 127.0.0.1:9998/auth, come faceva MediaMTX). Lo stato si legge
// su 127.0.0.1:9997 con le stesse pagine di MediaMTX (/v3/paths/list, /v3/srtconns/list), così il
// portinaio e il pannello admin non cambiano.
#include <srt/srt.h>

#include <arpa/inet.h>
#include <netinet/in.h>
#include <sys/socket.h>
#include <unistd.h>

#include <atomic>
#include <cstdarg>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <map>
#include <memory>
#include <mutex>
#include <set>
#include <string>
#include <thread>
#include <vector>

static const char *envs(const char *k, const char *d)
{
	const char *v = getenv(k);
	return v && *v ? v : d;
}

static int64_t nowMs()
{
	return std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now().time_since_epoch())
		.count();
}

static std::string isoNow()
{
	time_t t = time(nullptr);
	char b[40];
	strftime(b, sizeof(b), "%Y-%m-%dT%H:%M:%SZ", gmtime(&t));
	return b;
}

static void logf(const char *fmt, ...) __attribute__((format(printf, 1, 2)));
static void logf(const char *fmt, ...)
{
	va_list ap;
	va_start(ap, fmt);
	vfprintf(stdout, fmt, ap);
	va_end(ap);
	fputc('\n', stdout);
	fflush(stdout);
}

// chiave nascosta nei registri: irl/abcd…
static std::string hidden(const std::string &key)
{
	return "irl/" + key.substr(0, 4) + "…";
}

// ------------------------------------------------------------------------------------------ MPEG-TS
// Si guarda solo quanto basta per sapere dove comincia un fotogramma intero (IDR, o SPS davanti).
struct TsWatch {
	int pmtPid = -1;
	int videoPid = -1;
	bool hevc = false;
	std::string pat, pmt;  // ultimi pacchetti PAT e PMT (si mandano per primi a chi arriva)

	static bool nalIsKey(const uint8_t *p, size_t n, bool hevc)
	{
		for (size_t i = 0; i + 3 < n; i++) {
			if (p[i] == 0 && p[i + 1] == 0 && p[i + 2] == 1) {
				uint8_t b = p[i + 3];
				if (!hevc) {
					int t = b & 0x1f;
					if (t == 5 || t == 7)
						return true;
				} else {
					int t = (b >> 1) & 0x3f;
					if ((t >= 16 && t <= 21) || (t >= 32 && t <= 34))
						return true;
				}
				i += 2;
			}
		}
		return false;
	}

	// true se nel messaggio comincia un fotogramma intero
	bool scan(const uint8_t *m, size_t len)
	{
		bool key = false;
		for (size_t o = 0; o + 188 <= len; o += 188) {
			const uint8_t *p = m + o;
			if (p[0] != 0x47)
				continue;
			bool pusi = p[1] & 0x40;
			int pid = ((p[1] & 0x1f) << 8) | p[2];
			int afc = (p[3] >> 4) & 3;
			size_t off = 4;
			if (afc == 2)
				continue;
			if (afc == 3)
				off += 1 + p[4];
			if (off >= 188)
				continue;
			const uint8_t *pl = p + off;
			size_t pn = 188 - off;
			if (pid == 0 && pusi) {
				pat.assign((const char *)p, 188);
				size_t s = 1 + pl[0];  // pointer field
				if (s + 8 + 4 <= pn) {
					const uint8_t *t = pl + s;
					int secLen = ((t[1] & 0x0f) << 8) | t[2];
					for (int i = 8; i + 4 <= 3 + secLen - 4 && s + i + 4 <= pn; i += 4) {
						int prog = (t[i] << 8) | t[i + 1];
						if (prog != 0) {
							pmtPid = ((t[i + 2] & 0x1f) << 8) | t[i + 3];
							break;
						}
					}
				}
			} else if (pid == pmtPid && pusi) {
				pmt.assign((const char *)p, 188);
				size_t s = 1 + pl[0];
				if (s + 12 <= pn) {
					const uint8_t *t = pl + s;
					int secLen = ((t[1] & 0x0f) << 8) | t[2];
					int piLen = ((t[10] & 0x0f) << 8) | t[11];
					size_t i = 12 + piLen;
					size_t end = 3 + secLen - 4;
					while (i + 5 <= end && s + i + 5 <= pn) {
						int st = t[i];
						int epid = ((t[i + 1] & 0x1f) << 8) | t[i + 2];
						int esLen = ((t[i + 3] & 0x0f) << 8) | t[i + 4];
						if (st == 0x1b || st == 0x24) {
							videoPid = epid;
							hevc = st == 0x24;
							break;
						}
						i += 5 + esLen;
					}
				}
			} else if (pid == videoPid && pusi && pn > 9 && pl[0] == 0 && pl[1] == 0 && pl[2] == 1) {
				size_t es = 9 + pl[8];
				if (es < pn && nalIsKey(pl + es, pn - es, hevc))
					key = true;
			}
		}
		return key;
	}
};

// ------------------------------------------------------------------------------------------ stato
struct Reader {
	SRTSOCKET s;
	std::string ip;
	int64_t created;
	bool waitKey = true;  // aspetta un fotogramma intero prima di ricevere
	uint64_t dropped = 0;
};

struct Stream {
	std::string key;
	SRTSOCKET pub = SRT_INVALID_SOCK;
	std::string pubIp;
	std::string pubCreated;
	int64_t pubSince = 0;
	int64_t lastData = 0;
	TsWatch ts;
	std::map<SRTSOCKET, Reader> readers;
	std::map<SRTSOCKET, std::string> readerCreated;
	uint64_t bytesIn = 0, bytesOut = 0;
};

static std::mutex mu;
static std::map<std::string, std::unique_ptr<Stream>> streams;
static std::map<SRTSOCKET, std::string> pubOf;   // socket del telefono -> chiave
static std::map<SRTSOCKET, std::string> readOf;  // socket di OBS -> chiave
static int eid = -1;

struct Pending {
	SRTSOCKET s;
	bool publish;
	std::string key, ip;
	bool ok;
};
static std::mutex pendMu;
static std::vector<Pending> pending;
static std::atomic<int> authInFlight{0};

static std::string peerIp(SRTSOCKET s)
{
	sockaddr_storage ss{};
	int n = sizeof(ss);
	if (srt_getpeername(s, (sockaddr *)&ss, &n) != 0)
		return "";
	char b[INET6_ADDRSTRLEN + 8] = {0};
	if (ss.ss_family == AF_INET) {
		auto *a = (sockaddr_in *)&ss;
		inet_ntop(AF_INET, &a->sin_addr, b, sizeof(b));
		return std::string(b) + ":" + std::to_string(ntohs(a->sin_port));
	}
	auto *a = (sockaddr_in6 *)&ss;
	inet_ntop(AF_INET6, &a->sin6_addr, b, sizeof(b));
	return std::string("[") + b + "]:" + std::to_string(ntohs(a->sin6_port));
}

// streamid: «publish:irl/<chiave>» o «read:irl/<chiave>» (come con MediaMTX)
static bool parseSid(const std::string &sid, bool &publish, std::string &key)
{
	std::string rest;
	if (sid.rfind("publish:", 0) == 0) {
		publish = true;
		rest = sid.substr(8);
	} else if (sid.rfind("read:", 0) == 0) {
		publish = false;
		rest = sid.substr(5);
	} else {
		return false;
	}
	if (rest.rfind("irl/", 0) != 0)
		return false;
	key = rest.substr(4);
	if (key.empty() || key.size() > 64)
		return false;
	for (char c : key)
		if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')))
			return false;
	return true;
}

// domanda al portinaio (HTTP semplice su 127.0.0.1)
static bool askPortinaio(bool publish, const std::string &key, const std::string &ip)
{
	int fd = socket(AF_INET, SOCK_STREAM, 0);
	if (fd < 0)
		return false;
	timeval tv{8, 0};
	setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
	setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof(tv));
	sockaddr_in a{};
	a.sin_family = AF_INET;
	a.sin_port = htons(atoi(envs("AUTH_PORT", "9998")));
	a.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
	bool ok = false;
	if (connect(fd, (sockaddr *)&a, sizeof(a)) == 0) {
		std::string ipOnly = ip.substr(0, ip.rfind(':'));
		std::string body = std::string("{\"action\":\"") + (publish ? "publish" : "read") + "\",\"path\":\"irl/" +
				   key + "\",\"protocol\":\"srt\",\"ip\":\"" + ipOnly + "\"}";
		std::string req = "POST /auth HTTP/1.0\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\nContent-Length: " +
				  std::to_string(body.size()) + "\r\n\r\n" + body;
		if (send(fd, req.data(), req.size(), MSG_NOSIGNAL) == (ssize_t)req.size()) {
			char buf[64] = {0};
			ssize_t n = recv(fd, buf, sizeof(buf) - 1, 0);
			ok = n > 12 && strncmp(buf + 9, "200", 3) == 0;
		}
	}
	close(fd);
	return ok;
}

static Stream &streamFor(const std::string &key)
{
	auto &p = streams[key];
	if (!p) {
		p.reset(new Stream);
		p->key = key;
	}
	return *p;
}

static void dropSocket(SRTSOCKET s)
{
	srt_epoll_remove_usock(eid, s);
	srt_close(s);
}

// a lock preso
static void removePub(Stream &st, const char *why)
{
	if (st.pub == SRT_INVALID_SOCK)
		return;
	logf("%s: telefono staccato (%s)", hidden(st.key).c_str(), why);
	pubOf.erase(st.pub);
	dropSocket(st.pub);
	st.pub = SRT_INVALID_SOCK;
	st.ts = TsWatch();
	// chi guarda resta collegato e riparte dal primo fotogramma intero del telefono nuovo
	for (auto &r : st.readers)
		r.second.waitKey = true;
}

static void removeReader(Stream &st, SRTSOCKET s, const char *why)
{
	auto it = st.readers.find(s);
	if (it == st.readers.end())
		return;
	logf("%s: OBS staccato (%s)", hidden(st.key).c_str(), why);
	readOf.erase(s);
	st.readers.erase(it);
	st.readerCreated.erase(s);
	dropSocket(s);
}

static void cleanup(const std::string &key)
{
	auto it = streams.find(key);
	if (it != streams.end() && it->second->pub == SRT_INVALID_SOCK && it->second->readers.empty())
		streams.erase(it);
}

static void attach(const Pending &p)
{
	if (!p.ok) {
		logf("%s: rifiutato (%s, %s)", hidden(p.key).c_str(), p.publish ? "telefono" : "OBS", p.ip.c_str());
		srt_close(p.s);
		return;
	}
	if (srt_getsockstate(p.s) != SRTS_CONNECTED) {
		srt_close(p.s);
		return;
	}
	Stream &st = streamFor(p.key);
	int ev = p.publish ? (SRT_EPOLL_IN | SRT_EPOLL_ERR) : SRT_EPOLL_ERR;
	if (p.publish) {
		if (st.pub != SRT_INVALID_SOCK)
			removePub(st, "sostituito da un collegamento nuovo");
		st.pub = p.s;
		st.pubIp = p.ip;
		st.pubCreated = isoNow();
		st.pubSince = nowMs();
		st.lastData = nowMs();
		pubOf[p.s] = p.key;
		logf("%s: telefono collegato da %s", hidden(p.key).c_str(), p.ip.c_str());
	} else {
		Reader r{p.s, p.ip, nowMs()};
		st.readers[p.s] = r;
		st.readerCreated[p.s] = isoNow();
		readOf[p.s] = p.key;
		logf("%s: OBS collegato da %s", hidden(p.key).c_str(), p.ip.c_str());
	}
	srt_epoll_add_usock(eid, p.s, &ev);
}

static void sendTo(Stream &st, Reader &r, const char *data, int len, std::vector<SRTSOCKET> &dead)
{
	int n = srt_sendmsg2(r.s, data, len, nullptr);
	if (n == SRT_ERROR) {
		int e = srt_getlasterror(nullptr);
		if (e == SRT_EASYNCSND) {
			// OBS non sta al passo: si salta al prossimo fotogramma intero (meglio un salto che video rotto)
			r.waitKey = true;
			r.dropped++;
		} else {
			dead.push_back(r.s);
		}
		return;
	}
	st.bytesOut += len;
}

static void onPublisherData(Stream &st)
{
	char buf[1500];
	std::vector<SRTSOCKET> dead;
	for (;;) {
		int n = srt_recvmsg(st.pub, buf, sizeof(buf));
		if (n == SRT_ERROR) {
			if (srt_getlasterror(nullptr) != SRT_EASYNCRCV)
				removePub(st, "collegamento chiuso");
			break;
		}
		if (n <= 0)
			break;
		st.bytesIn += n;
		st.lastData = nowMs();
		bool key = st.ts.scan((const uint8_t *)buf, n);
		for (auto &it : st.readers) {
			Reader &r = it.second;
			if (r.waitKey) {
				if (!key)
					continue;
				// si riparte: prima le tabelle del flusso, poi il fotogramma intero
				if (!st.ts.pat.empty() && !st.ts.pmt.empty()) {
					std::string head = st.ts.pat + st.ts.pmt;
					sendTo(st, r, head.data(), (int)head.size(), dead);
				}
				r.waitKey = false;
			}
			sendTo(st, r, buf, n, dead);
		}
	}
	for (SRTSOCKET s : dead)
		removeReader(st, s, "non raggiungibile");
}

// ------------------------------------------------------------------------------------------ pagine di stato
static std::string jstr(const std::string &s)
{
	std::string o = "\"";
	for (char c : s) {
		if (c == '"' || c == '\\')
			o += '\\', o += c;
		else if ((unsigned char)c < 0x20)
			o += ' ';
		else
			o += c;
	}
	return o + "\"";
}

static std::string connJson(SRTSOCKET s, const std::string &path, const std::string &created, const std::string &ip,
			    const char *state)
{
	SRT_TRACEBSTATS b{};
	srt_bstats(s, &b, 0);
	char t[1200];
	snprintf(t, sizeof(t),
		 "{\"path\":%s,\"created\":%s,\"state\":\"%s\",\"remoteAddr\":%s,\"msRTT\":%.1f,"
		 "\"packetsReceived\":%lld,\"packetsReceivedLoss\":%d,\"packetsReceivedDrop\":%d,"
		 "\"packetsReceivedRetrans\":%d,\"packetsSent\":%lld,\"packetsSentLoss\":%d,\"packetsSentDrop\":%d,"
		 "\"packetsRetrans\":%d,\"mbpsReceiveRate\":%.3f,\"mbpsSendRate\":%.3f,\"bytesReceived\":%llu,"
		 "\"bytesSent\":%llu,\"msReceiveBuf\":%d}",
		 jstr(path).c_str(), jstr(created).c_str(), state, jstr(ip).c_str(), b.msRTT, (long long)b.pktRecvTotal,
		 b.pktRcvLossTotal, b.pktRcvDropTotal, b.pktRcvRetrans, (long long)b.pktSentTotal,
		 b.pktSndLossTotal, b.pktSndDropTotal, b.pktRetransTotal, b.mbpsRecvRate, b.mbpsSendRate,
		 (unsigned long long)b.byteRecvTotal, (unsigned long long)b.byteSentTotal, b.msRcvBuf);
	return t;
}

static std::string pathsJson()
{
	std::lock_guard<std::mutex> l(mu);
	std::string o = "{\"itemCount\":" + std::to_string(streams.size()) + ",\"items\":[";
	bool first = true;
	for (auto &it : streams) {
		Stream &st = *it.second;
		bool ready = st.pub != SRT_INVALID_SOCK && st.ts.videoPid >= 0;
		if (!first)
			o += ",";
		first = false;
		o += "{\"name\":" + jstr("irl/" + st.key) + ",\"ready\":" + (ready ? "true" : "false") +
		     ",\"available\":" + (st.pub != SRT_INVALID_SOCK ? "true" : "false") + ",\"tracks\":[" +
		     (st.ts.videoPid >= 0 ? (st.ts.hevc ? "\"H265\"" : "\"H264\"") : "") + "],\"readers\":[";
		bool f2 = true;
		for (auto &r : st.readers) {
			if (!f2)
				o += ",";
			f2 = false;
			o += "{\"type\":\"srtConn\",\"id\":\"" + std::to_string(r.first) + "\"}";
		}
		o += "],\"bytesReceived\":" + std::to_string(st.bytesIn) + ",\"bytesSent\":" + std::to_string(st.bytesOut) +
		     "}";
	}
	return o + "]}";
}

static std::string connsJson()
{
	std::lock_guard<std::mutex> l(mu);
	std::string o = "{\"items\":[";
	bool first = true;
	for (auto &it : streams) {
		Stream &st = *it.second;
		std::string path = "irl/" + st.key;
		if (st.pub != SRT_INVALID_SOCK) {
			o += (first ? "" : ",") + connJson(st.pub, path, st.pubCreated, st.pubIp, "publish");
			first = false;
		}
		for (auto &r : st.readers) {
			o += (first ? "" : ",") + connJson(r.first, path, st.readerCreated[r.first], r.second.ip, "read");
			first = false;
		}
	}
	return o + "]}";
}

static void httpServer()
{
	int fd = socket(AF_INET, SOCK_STREAM, 0);
	int one = 1;
	setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof(one));
	sockaddr_in a{};
	a.sin_family = AF_INET;
	a.sin_port = htons(atoi(envs("API_PORT", "9997")));
	a.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
	if (bind(fd, (sockaddr *)&a, sizeof(a)) != 0 || listen(fd, 16) != 0) {
		logf("pagine di stato non disponibili (porta occupata)");
		return;
	}
	for (;;) {
		int c = accept(fd, nullptr, nullptr);
		if (c < 0)
			continue;
		timeval tv{3, 0};
		setsockopt(c, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
		char req[2048] = {0};
		ssize_t n = recv(c, req, sizeof(req) - 1, 0);
		std::string r(req, n > 0 ? n : 0);
		std::string body;
		int code = 200;
		if (r.rfind("GET /v3/paths/list", 0) == 0)
			body = pathsJson();
		else if (r.rfind("GET /v3/srtconns/list", 0) == 0)
			body = connsJson();
		else
			code = 404, body = "{}";
		std::string resp = "HTTP/1.0 " + std::to_string(code) + (code == 200 ? " OK" : " Not Found") +
				   "\r\nContent-Type: application/json\r\nContent-Length: " + std::to_string(body.size()) +
				   "\r\nConnection: close\r\n\r\n" + body;
		send(c, resp.data(), resp.size(), MSG_NOSIGNAL);
		close(c);
	}
}

// ------------------------------------------------------------------------------------------ ingresso
static int onListen(void *, SRTSOCKET, int, const sockaddr *, const char *sid)
{
	bool pub;
	std::string key;
	if (!sid || !parseSid(sid, pub, key))
		return -1;
	if (authInFlight.load() > 64)
		return -1;  // troppe richieste insieme: si riprova tra poco
	return 0;
}

int main()
{
	setvbuf(stdout, nullptr, _IOLBF, 0);
	std::string pass = envs("IRL_PASS", "");
	int port = atoi(envs("SRT_PORT", "9001"));
	int latency = atoi(envs("SRT_LATENCY", "120"));  // minimo: vale quello più alto tra i due lati
	if (pass.size() < 10) {
		logf("IRL_PASS mancante o troppo corta");
		return 1;
	}
	srt_startup();
	srt_setloglevel(2);  // solo errori gravi della libreria
	SRTSOCKET ls = srt_create_socket();
	bool no = false;
	int keylen = 16;
	int64_t maxbw = 0;
	int fc = 25600;  // finestra grande: video veloci con ritardi alti
	int rcvbuf = 48 * 1024 * 1024, sndbuf = 48 * 1024 * 1024;
	srt_setsockflag(ls, SRTO_RCVSYN, &no, sizeof(no));
	srt_setsockflag(ls, SRTO_SNDSYN, &no, sizeof(no));
	srt_setsockflag(ls, SRTO_PASSPHRASE, pass.data(), (int)pass.size());
	srt_setsockflag(ls, SRTO_PBKEYLEN, &keylen, sizeof(keylen));
	srt_setsockflag(ls, SRTO_LATENCY, &latency, sizeof(latency));
	srt_setsockflag(ls, SRTO_MAXBW, &maxbw, sizeof(maxbw));
	srt_setsockflag(ls, SRTO_FC, &fc, sizeof(fc));
	srt_setsockflag(ls, SRTO_RCVBUF, &rcvbuf, sizeof(rcvbuf));
	srt_setsockflag(ls, SRTO_SNDBUF, &sndbuf, sizeof(sndbuf));
	sockaddr_in6 a{};
	a.sin6_family = AF_INET6;
	a.sin6_port = htons(port);
	a.sin6_addr = in6addr_any;
	int v6only = 0;
	srt_setsockflag(ls, SRTO_IPV6ONLY, &v6only, sizeof(v6only));
	int bound = srt_bind(ls, (sockaddr *)&a, sizeof(a));
	if (bound == SRT_ERROR) {
		// macchina senza IPv6: solo IPv4
		srt_close(ls);
		ls = srt_create_socket();
		srt_setsockflag(ls, SRTO_RCVSYN, &no, sizeof(no));
		srt_setsockflag(ls, SRTO_SNDSYN, &no, sizeof(no));
		srt_setsockflag(ls, SRTO_PASSPHRASE, pass.data(), (int)pass.size());
		srt_setsockflag(ls, SRTO_PBKEYLEN, &keylen, sizeof(keylen));
		srt_setsockflag(ls, SRTO_LATENCY, &latency, sizeof(latency));
		srt_setsockflag(ls, SRTO_MAXBW, &maxbw, sizeof(maxbw));
		srt_setsockflag(ls, SRTO_FC, &fc, sizeof(fc));
		srt_setsockflag(ls, SRTO_RCVBUF, &rcvbuf, sizeof(rcvbuf));
		srt_setsockflag(ls, SRTO_SNDBUF, &sndbuf, sizeof(sndbuf));
		sockaddr_in a4{};
		a4.sin_family = AF_INET;
		a4.sin_port = htons(port);
		a4.sin_addr.s_addr = htonl(INADDR_ANY);
		bound = srt_bind(ls, (sockaddr *)&a4, sizeof(a4));
	}
	if (bound == SRT_ERROR) {
		logf("porta %d occupata: %s", port, srt_getlasterror_str());
		return 1;
	}
	srt_listen_callback(ls, onListen, nullptr);
	srt_listen(ls, 128);
	eid = srt_epoll_create();
	int lev = SRT_EPOLL_IN | SRT_EPOLL_ERR;
	srt_epoll_add_usock(eid, ls, &lev);
	std::thread(httpServer).detach();
	logf("pb-relay in ascolto sulla porta %d (SRT)", port);

	SRT_EPOLL_EVENT evs[256];
	int64_t lastSweep = nowMs();
	for (;;) {
		int n = srt_epoll_uwait(eid, evs, 256, 20);
		std::lock_guard<std::mutex> l(mu);
		// collegamenti appena controllati dal portinaio
		{
			std::vector<Pending> ready;
			{
				std::lock_guard<std::mutex> pl(pendMu);
				ready.swap(pending);
			}
			for (auto &p : ready)
				attach(p);
		}
		for (int i = 0; i < n; i++) {
			SRTSOCKET s = evs[i].fd;
			if (s == ls) {
				for (;;) {
					sockaddr_storage ss;
					int sl = sizeof(ss);
					SRTSOCKET c = srt_accept(ls, (sockaddr *)&ss, &sl);
					if (c == SRT_INVALID_SOCK)
						break;
					char sid[600] = {0};
					int sidl = sizeof(sid) - 1;
					srt_getsockflag(c, SRTO_STREAMID, sid, &sidl);
					Pending p{c, false, "", peerIp(c), false};
					if (!parseSid(std::string(sid, sidl > 0 ? sidl : 0), p.publish, p.key)) {
						srt_close(c);
						continue;
					}
					authInFlight++;
					std::thread([p]() mutable {
						p.ok = askPortinaio(p.publish, p.key, p.ip);
						{
							std::lock_guard<std::mutex> pl(pendMu);
							pending.push_back(p);
						}
						authInFlight--;
					}).detach();
				}
				continue;
			}
			auto pi = pubOf.find(s);
			if (pi != pubOf.end()) {
				std::string key = pi->second;
				Stream &st = streamFor(key);
				if (evs[i].events & SRT_EPOLL_ERR)
					removePub(st, "collegamento caduto");
				else
					onPublisherData(st);
				cleanup(key);
				continue;
			}
			auto ri = readOf.find(s);
			if (ri != readOf.end()) {
				std::string key = ri->second;
				removeReader(streamFor(key), s, "collegamento chiuso");
				cleanup(key);
			}
		}
		// ogni secondo: si tolgono i collegamenti morti che non hanno dato segno
		if (nowMs() - lastSweep > 1000) {
			lastSweep = nowMs();
			std::vector<std::string> keys;
			for (auto &it : streams)
				keys.push_back(it.first);
			for (auto &k : keys) {
				Stream &st = *streams[k];
				if (st.pub != SRT_INVALID_SOCK && srt_getsockstate(st.pub) > SRTS_CONNECTED)
					removePub(st, "collegamento caduto");
				std::vector<SRTSOCKET> gone;
				for (auto &r : st.readers)
					if (srt_getsockstate(r.first) > SRTS_CONNECTED)
						gone.push_back(r.first);
				for (SRTSOCKET s : gone)
					removeReader(st, s, "collegamento caduto");
				cleanup(k);
			}
		}
	}
}
