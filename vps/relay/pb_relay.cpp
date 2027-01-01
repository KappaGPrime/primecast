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

#include <fcntl.h>
#include <signal.h>
#include <sys/wait.h>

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
static std::string hidden(const std::string &path)
{
	size_t sl = path.find('/');
	if (sl == std::string::npos)
		return path.substr(0, 4) + "…";
	return path.substr(0, sl + 1) + path.substr(sl + 1, 4) + "…";
}

// ------------------------------------------------------------------------------------------ MPEG-TS
// Si guarda solo quanto basta per sapere dove comincia un fotogramma intero (IDR, o SPS davanti).
struct TsWatch {
	int pmtPid = -1;
	int videoPid = -1;
	bool hevc = false;
	int audioPid = -1;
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
						} else if (audioPid < 0 && (st == 0x0f || st == 0x11 || st == 0x03 || st == 0x04)) {
							audioPid = epid;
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
	std::string out;  // dove mandare la diretta (tel/ e pc/)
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
	// irl/<chiave>: telefono -> OBS (lo legge il plugin)
	// tel/<chiave>, pc/<chiave>: telefono o OBS -> la VPS lo manda a Twitch (solo invio)
	// pcb/<chiave>: il secondo PC dello stesso account, mentre il primo gli passa la diretta (se usassero lo
	// stesso posto il secondo butterebbe fuori il primo, che ricollegandosi butterebbe fuori il secondo...)
	std::string pre;
	if (rest.rfind("irl/", 0) == 0)
		pre = "irl/";
	else if (rest.rfind("tel/", 0) == 0 || rest.rfind("pc/", 0) == 0 || rest.rfind("pcb/", 0) == 0)
		pre = rest.substr(0, rest.find('/') + 1);
	else
		return false;
	if (pre != "irl/" && !publish)
		return false;
	std::string k = rest.substr(pre.size());
	if (k.empty() || k.size() > 64)
		return false;
	for (char c : k)
		if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')))
			return false;
	key = pre + k;
	return true;
}

// domanda al portinaio (HTTP semplice su 127.0.0.1)
static bool askPortinaio(bool publish, const std::string &key, const std::string &ip, std::string *out = nullptr)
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
		std::string body = std::string("{\"action\":\"") + (publish ? "publish" : "read") + "\",\"path\":\"" +
				   key + "\",\"protocol\":\"srt\",\"ip\":\"" + ipOnly + "\"}";
		std::string req = "POST /auth HTTP/1.0\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\nContent-Length: " +
				  std::to_string(body.size()) + "\r\n\r\n" + body;
		if (send(fd, req.data(), req.size(), MSG_NOSIGNAL) == (ssize_t)req.size()) {
			std::string resp;
			char buf[2048];
			ssize_t n;
			while ((n = recv(fd, buf, sizeof(buf), 0)) > 0 && resp.size() < 16384)
				resp.append(buf, n);
			ok = resp.size() > 12 && resp.compare(9, 3, "200") == 0;
			// {"out": "rtmp://..."}: dove mandare la diretta (solo per tel/ e pc/)
			if (ok && out) {
				size_t k = resp.find("\"out\"");
				if (k != std::string::npos) {
					size_t a = resp.find('"', resp.find(':', k) + 1);
					size_t b = a == std::string::npos ? a : resp.find('"', a + 1);
					if (b != std::string::npos)
						*out = resp.substr(a + 1, b - a - 1);
				}
			}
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


// ------------------------------------------------------------------------------------------ uscita verso Twitch
// Per ogni account: un solo collegamento con Twitch (ffmpeg che copia, senza ricodificare), tenuto aperto
// dalla VPS. Le sorgenti sono il telefono (tel/) e OBS (pc/): si manda quella attiva e al passaggio si
// cambia al primo fotogramma intero della nuova, con i tempi che continuano (per Twitch è la stessa diretta).
static const int64_t TS_MASK = (1LL << 33) - 1;
static bool tsAfter(int64_t a, int64_t b) { return ((a - b) & TS_MASK) < (1LL << 32) && a != b; }

static std::string crcSection(int tableId, const std::string &body)
{
	int len = (int)body.size() + 4;
	std::string sec;
	sec += (char)tableId;
	sec += (char)(0xB0 | (len >> 8));
	sec += (char)(len & 0xFF);
	sec += body;
	uint32_t crc = 0xFFFFFFFF;
	for (unsigned char c : sec) {
		crc ^= (uint32_t)c << 24;
		for (int i = 0; i < 8; i++)
			crc = (crc & 0x80000000) ? (crc << 1) ^ 0x04C11DB7 : crc << 1;
	}
	sec += (char)(crc >> 24);
	sec += (char)(crc >> 16);
	sec += (char)(crc >> 8);
	sec += (char)crc;
	return sec;
}

// da dove può arrivare la diretta di un account
static const char *const OUT_SRC[] = {"tel/", "pc/", "pcb/"};
static const char *chi(const std::string &src)
{
	return src == "pc/" ? "OBS" : src == "pcb/" ? "OBS (secondo PC)" : "telefono";
}

struct Out {
	std::string acct;
	std::string target;
	pid_t pid = -1;
	int fd = -1;
	std::string active, pending;  // uno di OUT_SRC
	bool haveOffset = false;
	int64_t offset = 0;
	int64_t lastPts = -1, lastAudio = -1;
	bool needKey = true;
	bool dropAudio = false;
	std::map<int, int> cc;
	std::map<int, int> ccIn;  // contatori della sorgente: un salto = pacchetti persi per strada
	uint64_t lostFrames = 0;
	// il fotogramma video in corso resta da parte finché non è arrivato tutto: se ne manca un pezzo
	// si butta intero (un fotogramma rotto a Twitch fa andare in errore i browser di chi guarda)
	std::string vbuf;
	bool vbad = false;
	int sincePsi = 1000;
	std::string obuf;
	int64_t lastData = 0, startAt = 0, restartAt = 0;
	int64_t goneAt = 0;  // quando è andata via l'ultima sorgente (0 = c'è)
	std::string goneSrc;
	bool hevc = false;
	int64_t killAt = 0;  // fermato: se per quest'ora è ancora vivo si chiude a forza
};
static std::map<std::string, std::unique_ptr<Out>> outs;

static void outStop(Out &o, const char *why)
{
	if (o.fd >= 0)
		close(o.fd);
	o.fd = -1;
	if (o.pid > 0) {
		kill(o.pid, SIGINT);
		if (!o.killAt)
			o.killAt = nowMs() + 5000;
		logf("%s: diretta verso Twitch chiusa (%s)", hidden("out/" + o.acct).c_str(), why);
	}
	// il processo si raccoglie nel giro di controllo (waitpid)
	o.obuf.clear();
	o.vbuf.clear();
	o.vbad = false;
	o.needKey = true;
}

static bool outStart(Out &o)
{
	if (o.target.empty())
		return false;
	int pf[2];
	// O_CLOEXEC: le dirette degli altri non devono restare aperte dentro questo processo
	if (pipe2(pf, O_CLOEXEC) != 0)
		return false;
	pid_t pid = fork();
	if (pid < 0) {
		close(pf[0]);
		close(pf[1]);
		return false;
	}
	if (pid == 0) {
		dup2(pf[0], 0);
		close(pf[0]);
		close(pf[1]);
		int nul = open("/dev/null", O_WRONLY);
		if (nul >= 0)
			dup2(nul, 1);
		close_range(3, ~0U, 0);
		execlp("ffmpeg", "ffmpeg", "-hide_banner", "-nostdin", "-loglevel", "error", "-fflags", "+genpts+nobuffer",
		       "-analyzeduration", "2000000", "-probesize", "2000000", "-f", "mpegts", "-i", "pipe:0", "-map", "0:v?",
		       "-map", "0:a?", "-c", "copy", "-f", "flv", "-flvflags", "no_duration_filesize", o.target.c_str(),
		       (char *)nullptr);
		_exit(127);
	}
	close(pf[0]);
	fcntl(pf[1], F_SETFL, fcntl(pf[1], F_GETFL) | O_NONBLOCK);
	fcntl(pf[1], F_SETPIPE_SZ, 1 << 20);
	o.fd = pf[1];
	o.pid = pid;
	o.startAt = nowMs();
	o.killAt = 0;
	o.needKey = true;
	o.sincePsi = 1000;
	logf("%s: diretta verso Twitch aperta", hidden("out/" + o.acct).c_str());
	return true;
}

static void outFlush(Out &o)
{
	while (o.fd >= 0 && !o.obuf.empty()) {
		ssize_t n = write(o.fd, o.obuf.data(), o.obuf.size());
		if (n > 0) {
			o.obuf.erase(0, n);
			continue;
		}
		if (n < 0 && (errno == EAGAIN || errno == EWOULDBLOCK))
			break;
		outStop(o, "uscita interrotta");
		return;
	}
	// Twitch non tiene il passo: si butta e si riparte dal prossimo fotogramma intero
	if (o.obuf.size() > 6 * 1024 * 1024) {
		o.obuf.clear();
		o.needKey = true;
		logf("%s: rete verso Twitch lenta, salto al prossimo fotogramma intero", hidden("out/" + o.acct).c_str());
	}
}

static void outPacket(Out &o, int pid, const uint8_t *p, std::string *to = nullptr)
{
	uint8_t q[188];
	memcpy(q, p, 188);
	q[1] = (q[1] & 0xE0) | (pid >> 8);
	q[2] = pid & 0xFF;
	if (to) { // il contatore si mette quando il fotogramma va davvero fuori
		to->append((const char *)q, 188);
		return;
	}
	int &c = o.cc[pid];
	if (((q[3] >> 4) & 1) != 0)  // con dati: il contatore avanza
		c = (c + 1) & 0x0F;
	q[3] = (q[3] & 0xF0) | c;
	o.obuf.append((const char *)q, 188);
}

// fotogramma video arrivato tutto intero: fuori
static void commitVideo(Out &o)
{
	if (!o.vbad)
		for (size_t i = 0; i + 188 <= o.vbuf.size(); i += 188)
			outPacket(o, 0x100, (const uint8_t *)o.vbuf.data() + i);
	o.vbuf.clear();
	o.vbad = false;
}

static void outPsi(Out &o)
{
	static std::string pat, pmtV, pmtH;
	if (pat.empty()) {
		pat = crcSection(0x00, std::string("\x00\x01\xC1\x00\x00\x00\x01\xF0\x00", 9));
		std::string body("\x00\x01\xC1\x00\x00\xE1\x00\xF0\x00", 9);
		pmtV = crcSection(0x02, body + std::string("\x1B\xE1\x00\xF0\x00\x0F\xE1\x01\xF0\x00", 10));
		pmtH = crcSection(0x02, body + std::string("\x24\xE1\x00\xF0\x00\x0F\xE1\x01\xF0\x00", 10));
	}
	for (int i = 0; i < 2; i++) {
		const std::string &sec = i == 0 ? pat : (o.hevc ? pmtH : pmtV);
		int pid = i == 0 ? 0 : 0x1000;
		uint8_t q[188];
		memset(q, 0xFF, 188);
		q[0] = 0x47;
		q[1] = 0x40 | (pid >> 8);
		q[2] = pid & 0xFF;
		q[3] = 0x10;
		q[4] = 0;
		memcpy(q + 5, sec.data(), sec.size());
		outPacket(o, pid, q);
	}
	o.sincePsi = 0;
}

static int64_t rdTs(const uint8_t *b)
{
	return ((int64_t)((b[0] >> 1) & 7) << 30) | ((int64_t)b[1] << 22) | ((int64_t)(b[2] >> 1) << 15) |
	       ((int64_t)b[3] << 7) | (b[4] >> 1);
}

static void wrTs(uint8_t *b, int64_t v)
{
	v &= TS_MASK;
	b[0] = (b[0] & 0xF0) | (uint8_t)(((v >> 29) & 0x0E) | 1);
	b[1] = (uint8_t)(v >> 22);
	b[2] = (uint8_t)(((v >> 14) & 0xFE) | 1);
	b[3] = (uint8_t)(v >> 7);
	b[4] = (uint8_t)(((v << 1) & 0xFE) | 1);
}

static Out &outFor(const std::string &acct)
{
	auto &p = outs[acct];
	if (!p) {
		p.reset(new Out);
		p->acct = acct;
		p->lastData = nowMs();  // appena creata: non va tolta dal giro di controllo prima che arrivi qualcosa
	}
	return *p;
}

static void outFeed(Out &o, const std::string &src, const TsWatch &ts, const uint8_t *m, size_t len, bool key)
{
	if (src == o.pending && key) {
		if (o.active != src)
			logf("%s: passaggio a %s", hidden("out/" + o.acct).c_str(), chi(src));
		o.active = src;
		o.pending.clear();
		o.haveOffset = false;
		o.needKey = false;
		o.sincePsi = 1000;
		o.ccIn.clear();
		o.vbuf.clear();
		o.vbad = false;
	}
	if (o.active.empty() && key) {
		o.active = src;
		o.pending.clear();
	}
	if (src != o.active)
		return;
	o.lastData = nowMs();
	o.goneAt = 0;
	o.hevc = ts.hevc;
	if (o.fd < 0) {
		if (o.pid > 0 || nowMs() < o.restartAt)
			return;
		if (!outStart(o))
			return;
	}
	if (o.needKey) {
		if (!key)
			return;
		o.sincePsi = 1000;
	}
	for (size_t off = 0; off + 188 <= len; off += 188) {
		const uint8_t *p = m + off;
		if (p[0] != 0x47)
			continue;
		int pid = ((p[1] & 0x1f) << 8) | p[2];
		bool pusi = p[1] & 0x40;
		int outPid;
		if (pid == ts.videoPid)
			outPid = 0x100;
		else if (pid == ts.audioPid)
			outPid = 0x101;
		else
			continue;  // tabelle e altro: le tabelle le rifà l'uscita
		// Pacchetti persi dalla rete del telefono (oltre il margine di SRT): il video rotto NON va a Twitch,
		// perché i browser di chi guarda si bloccano («errore #3000»). Si salta fino al prossimo fotogramma
		// intero (un attimo fermo invece dell'errore); l'audio salta solo il pezzo rotto.
		if ((p[3] >> 4) & 1) {
			int c = p[3] & 0x0F;
			auto ci = o.ccIn.find(pid);
			if (ci != o.ccIn.end()) {
				if (c == ci->second)
					continue;  // doppione
				if (c != ((ci->second + 1) & 0x0F)) {
					if (getenv("PB_DEBUG"))
						logf("debug: salto pid %d atteso %d arrivato %d", pid, (ci->second + 1) & 15, c);
					if (outPid == 0x100) {
						if (!o.needKey)
							o.lostFrames++;
						o.needKey = true;
						o.vbad = true; // il fotogramma in corso è rotto: non esce
					} else if (!pusi) {
						o.dropAudio = true;
					}
				}
			}
			o.ccIn[pid] = c;
		}
		if (outPid == 0x100 && pusi)
			commitVideo(o); // il fotogramma prima è finito
		if (outPid == 0x100 && o.needKey) {
			// si riparte solo dall'inizio di un fotogramma intero
			if (!(pusi && key))
				continue;
			const uint8_t *pl0 = p + (((p[3] >> 4) & 2) ? 5 + p[4] : 4);
			size_t pn0 = 188 - (pl0 - p);
			if (!(pn0 > 9 && pl0[0] == 0 && pl0[1] == 0 && pl0[2] == 1 &&
			      TsWatch::nalIsKey(pl0 + 9 + pl0[8], pn0 - 9 - pl0[8], ts.hevc)))
				continue;
			o.needKey = false;
		}
		if (outPid == 0x101 && o.dropAudio && !pusi)
			continue;
		if (o.sincePsi++ >= 40)
			outPsi(o);
		uint8_t q[188];
		memcpy(q, p, 188);
		int afc = (q[3] >> 4) & 3;
		size_t pl = 4;
		if (afc & 2) {
			pl = 5 + q[4];
			// PCR spostato come i tempi
			if (q[4] >= 7 && (q[5] & 0x10) && o.haveOffset) {
				int64_t b = ((int64_t)q[6] << 25) | ((int64_t)q[7] << 17) | ((int64_t)q[8] << 9) | ((int64_t)q[9] << 1) |
					    (q[10] >> 7);
				b = (b + o.offset) & TS_MASK;
				q[6] = (uint8_t)(b >> 25);
				q[7] = (uint8_t)(b >> 17);
				q[8] = (uint8_t)(b >> 9);
				q[9] = (uint8_t)(b >> 1);
				q[10] = (uint8_t)(((b & 1) << 7) | 0x7E | (q[10] & 1));
			}
		}
		if (pusi && pl + 14 <= 188 && q[pl] == 0 && q[pl + 1] == 0 && q[pl + 2] == 1 && (q[pl + 7] & 0x80)) {
			int64_t pts = rdTs(q + pl + 9);
			if (!o.haveOffset) {
				// i tempi della sorgente nuova continuano da dove era arrivata l'uscita
				o.offset = o.lastPts >= 0 ? ((o.lastPts + 3003 - pts) & TS_MASK) : 0;
				o.haveOffset = true;
				if (o.lastPts >= 0)
					o.lastAudio = o.lastPts;
			}
			int64_t np = (pts + o.offset) & TS_MASK;
			if (outPid == 0x101) {
				o.dropAudio = o.lastAudio >= 0 && !tsAfter(np, o.lastAudio);
				if (o.dropAudio)
					continue;
				o.lastAudio = np;
			}
			wrTs(q + pl + 9, np);
			if ((q[pl + 7] & 0xC0) == 0xC0 && pl + 19 <= 188)
				wrTs(q + pl + 14, rdTs(q + pl + 14) + o.offset);
			if (o.lastPts < 0 || tsAfter(np, o.lastPts))
				o.lastPts = np;
		} else if (!o.haveOffset) {
			continue;  // pezzi prima del primo inizio con i tempi
		}
		outPacket(o, outPid, q, outPid == 0x100 ? &o.vbuf : nullptr);
	}
	outFlush(o);
}

static std::string acctOf(const std::string &path) { return path.substr(path.find('/') + 1); }
static std::string srcOf(const std::string &path) { return path.substr(0, path.find('/') + 1); }
static bool isOutSrc(const std::string &path)
{
	for (const char *src : OUT_SRC)
		if (path.rfind(src, 0) == 0)
			return true;
	return false;
}

// giro di controllo (ogni secondo): processi finiti, ripartenze, dirette senza più sorgenti
static void outSweep()
{
	std::vector<std::string> dead;
	for (auto &it : outs) {
		Out &o = *it.second;
		if (o.pid > 0) {
			int st;
			if (waitpid(o.pid, &st, WNOHANG) == o.pid) {
				o.pid = -1;
				o.killAt = 0;
				if (o.fd >= 0) {
					close(o.fd);
					o.fd = -1;
					// caduta da sola (rete, Twitch): si riapre tra poco se c'è ancora chi manda
					o.restartAt = nowMs() + 2000;
					o.needKey = true;
					logf("%s: collegamento con Twitch caduto, lo riapro", hidden("out/" + o.acct).c_str());
				}
			} else if (o.killAt && nowMs() > o.killAt) {
				// bloccato (es. Twitch non risponde): a forza, se no l'account non poteva più andare in diretta
				kill(o.pid, SIGKILL);
				o.killAt = nowMs() + 5000;
				logf("%s: uscita bloccata, chiusa a forza", hidden("out/" + o.acct).c_str());
			}
		}
		// sorgenti andate via: OBS dopo 8 s, il telefono dopo 45 s (rete persa, si sta ricollegando)
		if (o.fd >= 0 && o.goneAt && nowMs() - o.goneAt > (o.goneSrc != "tel/" ? 8000 : 45000))
			outStop(o, "nessuna sorgente");
		else if (o.fd >= 0 && nowMs() - o.lastData > 45000)
			outStop(o, "nessun dato");
		if (o.fd < 0 && o.pid <= 0 && nowMs() - o.lastData > 120000)
			dead.push_back(it.first);
	}
	for (auto &k : dead)
		outs.erase(k);
}

// a lock preso
static void removePub(Stream &st, const char *why)
{
	if (st.pub == SRT_INVALID_SOCK)
		return;
	logf("%s: %s staccato (%s)", hidden(st.key).c_str(), chi(srcOf(st.key)), why);
	if (isOutSrc(st.key)) {
		auto oi = outs.find(acctOf(st.key));
		if (oi != outs.end()) {
			Out &o = *oi->second;
			// era quella in onda: se ce n'è un'altra (l'ultima arrivata), si passa a lei al suo primo
			// fotogramma intero
			if (o.active == srcOf(st.key)) {
				std::string other;
				int64_t since = -1;
				for (const char *src : OUT_SRC) {
					if (o.active == src)
						continue;
					auto si = streams.find(src + acctOf(st.key));
					if (si != streams.end() && si->second->pub != SRT_INVALID_SOCK && si->second->pubSince > since) {
						other = src;
						since = si->second->pubSince;
					}
				}
				if (!other.empty()) {
					o.pending = other;
				} else {
					// nessun'altra sorgente: OBS (rete fissa) che si stacca = fine diretta tra poco;
					// il telefono può aver solo perso la rete: si aspetta che torni
					o.goneAt = nowMs();
					o.goneSrc = srcOf(st.key);
				}
			}
		}
	}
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
		logf("%s: %s collegato da %s", hidden(p.key).c_str(), chi(srcOf(p.key)), p.ip.c_str());
		if (isOutSrc(p.key)) {
			Out &o = outFor(acctOf(p.key));
			if (!p.out.empty())
				o.target = p.out;
			// l'ultimo arrivato va in onda (al suo primo fotogramma intero)
			o.pending = srcOf(p.key);
			if (o.target.empty())
				logf("%s: manca dove mandare la diretta", hidden(p.key).c_str());
		}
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
		// «fine diretta» mandata dall'app (pacchetto sul PID 0x1FFE): si chiude subito verso Twitch
		if (isOutSrc(st.key)) {
			for (int off = 0; off + 188 <= n; off += 188) {
				const uint8_t *q = (const uint8_t *)buf + off;
				if (q[0] == 0x47 && (((q[1] & 0x1f) << 8) | q[2]) == 0x1FFE &&
				    memmem(q + 4, 184, "PRIMEBROADCASTER-FINE", 21)) {
					auto oi = outs.find(acctOf(st.key));
					if (oi != outs.end() && oi->second->active == srcOf(st.key)) {
						oi->second->goneAt = 0;
						outStop(*oi->second, "fine diretta dal telefono");
						oi->second->active.clear();
						oi->second->lastData = nowMs();
					}
				}
			}
		}
		if (getenv("PB_DEBUG") && key)
			logf("debug %s: fotogramma intero (video %d, audio %d)", hidden(st.key).c_str(), st.ts.videoPid, st.ts.audioPid);
		if (isOutSrc(st.key))
			outFeed(outFor(acctOf(st.key)), srcOf(st.key), st.ts, (const uint8_t *)buf, n, key);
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
		o += "{\"name\":" + jstr(st.key) + ",\"ready\":" + (ready ? "true" : "false") +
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
		std::string path = st.key;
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
	signal(SIGPIPE, SIG_IGN);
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
					Pending p{c, false, "", peerIp(c), false, ""};
					if (!parseSid(std::string(sid, sidl > 0 ? sidl : 0), p.publish, p.key)) {
						srt_close(c);
						continue;
					}
					authInFlight++;
					std::thread([p]() mutable {
						p.ok = askPortinaio(p.publish, p.key, p.ip, &p.out);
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
			outSweep();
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
