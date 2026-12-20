#include "phone_receiver.hpp"

#include <plugin-support.h>
#include <util/platform.h>
#include <media-io/video-io.h>

#ifdef _WIN32

#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <bcrypt.h>
#include "websocket.hpp"
#include <mfapi.h>
#include <mferror.h>
#include <mfidl.h>
#include <mftransform.h>
#include <strmif.h>

#include <algorithm>
#include <cstring>
#include <functional>
#include <mutex>
#include <string>
#include <vector>


#ifndef STATUS_SUCCESS
#define STATUS_SUCCESS ((NTSTATUS)0x00000000L)
#endif

namespace {

// Decodificatore H.264 di Microsoft (incluso in Windows) e modalità a bassa latenza.
const GUID CLSID_PB_MSH264Decoder = {0x62CE7E72, 0x4C71, 0x4d20, {0xB1, 0x5D, 0x45, 0x28, 0x31, 0xA8, 0x7D, 0x9D}};
const GUID PB_CODECAPI_AVLowLatencyMode = {0x9c27891a, 0xed7a, 0x40e1, {0x88, 0xe8, 0xb2, 0x27, 0x27, 0xa0, 0x24, 0xee}};

constexpr uint8_t TYPE_VIDEO = 2;
constexpr uint8_t TYPE_AUDIO = 3;
constexpr uint8_t TYPE_KEYFRAME_REQUEST = 10;
constexpr uint32_t MAX_MESSAGE = 16 * 1024 * 1024;

void startupOnce()
{
	static std::once_flag once;
	std::call_once(once, [] {
		WSADATA wsa;
		WSAStartup(MAKEWORD(2, 2), &wsa);
		MFStartup(MF_VERSION, MFSTARTUP_LITE);
	});
}

template<typename T> void safeRelease(T *&p)
{
	if (p) {
		p->Release();
		p = nullptr;
	}
}

// ------------------------------------------------------------------------------- cifratura

bool sha256(const std::vector<uint8_t> &data, uint8_t out[32])
{
	BCRYPT_ALG_HANDLE alg = nullptr;
	BCRYPT_HASH_HANDLE hash = nullptr;
	bool ok = false;
	if (BCryptOpenAlgorithmProvider(&alg, BCRYPT_SHA256_ALGORITHM, nullptr, 0) == STATUS_SUCCESS &&
	    BCryptCreateHash(alg, &hash, nullptr, 0, nullptr, 0, 0) == STATUS_SUCCESS &&
	    BCryptHashData(hash, (PUCHAR)data.data(), (ULONG)data.size(), 0) == STATUS_SUCCESS &&
	    BCryptFinishHash(hash, out, 32, 0) == STATUS_SUCCESS)
		ok = true;
	if (hash)
		BCryptDestroyHash(hash);
	if (alg)
		BCryptCloseAlgorithmProvider(alg, 0);
	return ok;
}

class Gcm {
public:
	~Gcm()
	{
		if (key)
			BCryptDestroyKey(key);
		if (alg)
			BCryptCloseAlgorithmProvider(alg, 0);
	}

	bool init(const uint8_t k[16])
	{
		if (BCryptOpenAlgorithmProvider(&alg, BCRYPT_AES_ALGORITHM, nullptr, 0) != STATUS_SUCCESS)
			return false;
		if (BCryptSetProperty(alg, BCRYPT_CHAINING_MODE, (PUCHAR)BCRYPT_CHAIN_MODE_GCM,
				      (ULONG)sizeof(BCRYPT_CHAIN_MODE_GCM), 0) != STATUS_SUCCESS)
			return false;
		return BCryptGenerateSymmetricKey(alg, &key, nullptr, 0, (PUCHAR)k, 16, 0) == STATUS_SUCCESS;
	}

	bool open(uint8_t direction, uint64_t counter, const uint8_t *in, size_t len, std::vector<uint8_t> &out)
	{
		if (len < 16)
			return false;
		uint8_t iv[12];
		makeIv(iv, direction, counter);
		BCRYPT_AUTHENTICATED_CIPHER_MODE_INFO info;
		BCRYPT_INIT_AUTH_MODE_INFO(info);
		info.pbNonce = iv;
		info.cbNonce = sizeof(iv);
		info.pbTag = (PUCHAR)(in + len - 16);
		info.cbTag = 16;
		out.resize(len - 16);
		ULONG got = 0;
		NTSTATUS st = BCryptDecrypt(key, (PUCHAR)in, (ULONG)(len - 16), &info, nullptr, 0,
					    out.empty() ? nullptr : out.data(), (ULONG)out.size(), &got, 0);
		return st == STATUS_SUCCESS;
	}

	bool seal(uint8_t direction, uint64_t counter, const uint8_t *in, size_t len, std::vector<uint8_t> &out)
	{
		uint8_t iv[12];
		makeIv(iv, direction, counter);
		out.resize(len + 16);
		BCRYPT_AUTHENTICATED_CIPHER_MODE_INFO info;
		BCRYPT_INIT_AUTH_MODE_INFO(info);
		info.pbNonce = iv;
		info.cbNonce = sizeof(iv);
		info.pbTag = out.data() + len;
		info.cbTag = 16;
		ULONG got = 0;
		NTSTATUS st =
			BCryptEncrypt(key, (PUCHAR)in, (ULONG)len, &info, nullptr, 0, out.data(), (ULONG)len, &got, 0);
		return st == STATUS_SUCCESS;
	}

private:
	static void makeIv(uint8_t iv[12], uint8_t direction, uint64_t counter)
	{
		iv[0] = 'P';
		iv[1] = 'B';
		iv[2] = direction;
		iv[3] = 0;
		for (int i = 0; i < 8; i++)
			iv[4 + i] = (uint8_t)(counter >> (56 - 8 * i));
	}

	BCRYPT_ALG_HANDLE alg = nullptr;
	BCRYPT_KEY_HANDLE key = nullptr;
};

// ------------------------------------------------------------------------------- decodifica

class H264Decoder {
public:
	~H264Decoder()
	{
		if (mft) {
			mft->ProcessMessage(MFT_MESSAGE_NOTIFY_END_OF_STREAM, 0);
			mft->ProcessMessage(MFT_MESSAGE_COMMAND_FLUSH, 0);
		}
		safeRelease(mft);
	}

	bool init(std::string &error)
	{
		HRESULT hr =
			CoCreateInstance(CLSID_PB_MSH264Decoder, nullptr, CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&mft));
		if (FAILED(hr)) {
			error = "decodificatore H.264 di Windows non disponibile";
			return false;
		}

		// Bassa latenza: ogni fotogramma esce appena è decodificato, senza aspettare i successivi.
		IMFAttributes *attr = nullptr;
		if (SUCCEEDED(mft->GetAttributes(&attr)) && attr) {
			attr->SetUINT32(MF_LOW_LATENCY, TRUE);
			attr->Release();
		}
		ICodecAPI *api = nullptr;
		if (SUCCEEDED(mft->QueryInterface(IID_PPV_ARGS(&api))) && api) {
			VARIANT v;
			VariantInit(&v);
			v.vt = VT_UI4;
			v.ulVal = 1;
			api->SetValue(&PB_CODECAPI_AVLowLatencyMode, &v);
			api->Release();
		}

		IMFMediaType *in = nullptr;
		MFCreateMediaType(&in);
		in->SetGUID(MF_MT_MAJOR_TYPE, MFMediaType_Video);
		in->SetGUID(MF_MT_SUBTYPE, MFVideoFormat_H264);
		in->SetUINT32(MF_MT_INTERLACE_MODE, MFVideoInterlace_Progressive);
		hr = mft->SetInputType(0, in, 0);
		in->Release();
		if (FAILED(hr)) {
			error = "il decodificatore non accetta H.264";
			return false;
		}
		if (!setOutput()) {
			error = "il decodificatore non dà immagini NV12";
			return false;
		}
		mft->ProcessMessage(MFT_MESSAGE_NOTIFY_BEGIN_STREAMING, 0);
		mft->ProcessMessage(MFT_MESSAGE_NOTIFY_START_OF_STREAM, 0);
		return true;
	}

	// Un fotogramma (Annex B, con SPS/PPS davanti ai fotogrammi chiave). Timestamp in ns.
	bool decode(const uint8_t *data, size_t len, uint64_t ts, const std::function<void(obs_source_frame *)> &out)
	{
		// Telefono girato (verticale <-> orizzontale): arrivano intestazioni nuove con un'altra misura.
		// Si riparte con un decodificatore pulito, così l'immagine nuova compare subito (prima a volte
		// il decodificatore restava sulla misura vecchia).
		std::string sps = findSps(data, len);
		if (!sps.empty()) {
			if (!lastSps.empty() && sps != lastSps) {
				if (mft) {
					mft->ProcessMessage(MFT_MESSAGE_COMMAND_FLUSH, 0);
					safeRelease(mft);
				}
				std::string err;
				if (!init(err))
					return false;
			}
			lastSps = sps;
		}
		IMFSample *sample = nullptr;
		IMFMediaBuffer *buf = nullptr;
		if (FAILED(MFCreateSample(&sample)) || FAILED(MFCreateMemoryBuffer((DWORD)len, &buf))) {
			safeRelease(sample);
			return false;
		}
		BYTE *p = nullptr;
		buf->Lock(&p, nullptr, nullptr);
		memcpy(p, data, len);
		buf->Unlock();
		buf->SetCurrentLength((DWORD)len);
		sample->AddBuffer(buf);
		buf->Release();
		sample->SetSampleTime((LONGLONG)(ts / 100));

		HRESULT hr = mft->ProcessInput(0, sample, 0);
		if (hr == MF_E_NOTACCEPTING) {
			drain(out);
			hr = mft->ProcessInput(0, sample, 0);
		}
		sample->Release();
		if (FAILED(hr))
			return false;
		return drain(out);
	}

private:
	std::string lastSps;

	static std::string findSps(const uint8_t *d, size_t n)
	{
		for (size_t i = 0; i + 4 < n; i++) {
			if (d[i] == 0 && d[i + 1] == 0 && d[i + 2] == 1 && (d[i + 3] & 0x1F) == 7) {
				size_t start = i + 3, end = start + 1;
				while (end + 2 < n && !(d[end] == 0 && d[end + 1] == 0 && (d[end + 2] == 1 || d[end + 2] == 0)))
					end++;
				if (end + 2 >= n)
					end = n;
				return std::string((const char *)d + start, end - start);
			}
		}
		return {};
	}

	bool setOutput()
	{
		for (DWORD i = 0;; i++) {
			IMFMediaType *t = nullptr;
			if (FAILED(mft->GetOutputAvailableType(0, i, &t)))
				return false;
			GUID sub = GUID_NULL;
			t->GetGUID(MF_MT_SUBTYPE, &sub);
			if (sub == MFVideoFormat_NV12 && SUCCEEDED(mft->SetOutputType(0, t, 0))) {
				UINT32 w = 0, h = 0;
				MFGetAttributeSize(t, MF_MT_FRAME_SIZE, &w, &h);
				frameW = w;
				frameH = h;
				dispW = w;
				dispH = h;
				MFVideoArea area = {};
				if (SUCCEEDED(t->GetBlob(MF_MT_MINIMUM_DISPLAY_APERTURE, (UINT8 *)&area, sizeof(area),
							 nullptr)) &&
				    area.Area.cx > 0 && area.Area.cy > 0) {
					dispW = (uint32_t)area.Area.cx;
					dispH = (uint32_t)area.Area.cy;
				}
				UINT32 st = 0;
				stride = SUCCEEDED(t->GetUINT32(MF_MT_DEFAULT_STRIDE, &st)) && (INT32)st > 0 ? (LONG)st
													     : (LONG)w;
				t->Release();
				MFT_OUTPUT_STREAM_INFO info = {};
				mft->GetOutputStreamInfo(0, &info);
				outSize = info.cbSize;
				providesSamples = (info.dwFlags & MFT_OUTPUT_STREAM_PROVIDES_SAMPLES) != 0;
				return true;
			}
			t->Release();
		}
	}

	bool drain(const std::function<void(obs_source_frame *)> &out)
	{
		for (int guard = 0; guard < 16; guard++) {
			MFT_OUTPUT_DATA_BUFFER ob = {};
			ob.dwStreamID = 0;
			IMFSample *own = nullptr;
			if (!providesSamples) {
				IMFMediaBuffer *b = nullptr;
				if (FAILED(MFCreateSample(&own)) || FAILED(MFCreateMemoryBuffer(outSize, &b))) {
					safeRelease(own);
					return false;
				}
				own->AddBuffer(b);
				b->Release();
				ob.pSample = own;
			}
			DWORD status = 0;
			HRESULT hr = mft->ProcessOutput(0, 1, &ob, &status);
			if (ob.pEvents)
				ob.pEvents->Release();

			if (hr == MF_E_TRANSFORM_STREAM_CHANGE) {
				// Nuova misura (es. telefono ruotato): si rilegge il formato e si continua.
				if (own)
					own->Release();
				else if (ob.pSample)
					ob.pSample->Release();
				if (!setOutput())
					return false;
				continue;
			}
			if (FAILED(hr)) {
				if (own)
					own->Release();
				else if (ob.pSample)
					ob.pSample->Release();
				return hr == MF_E_TRANSFORM_NEED_MORE_INPUT;
			}
			deliver(ob.pSample, out);
			if (own)
				own->Release();
			else if (ob.pSample)
				ob.pSample->Release();
		}
		return true;
	}

	void deliver(IMFSample *sample, const std::function<void(obs_source_frame *)> &out)
	{
		if (!sample)
			return;
		IMFMediaBuffer *buf = nullptr;
		if (FAILED(sample->ConvertToContiguousBuffer(&buf)))
			return;
		IMF2DBuffer *b2 = nullptr;
		BYTE *base = nullptr;
		LONG pitch = stride;
		bool locked2d = false;
		if (SUCCEEDED(buf->QueryInterface(IID_PPV_ARGS(&b2))) && b2 && SUCCEEDED(b2->Lock2D(&base, &pitch))) {
			locked2d = true;
		} else {
			DWORD maxLen = 0, cur = 0;
			if (FAILED(buf->Lock(&base, &maxLen, &cur)))
				base = nullptr;
		}
		if (base && pitch > 0) {
			LONGLONG t = 0;
			sample->GetSampleTime(&t);
			struct obs_source_frame f = {};
			f.format = VIDEO_FORMAT_NV12;
			f.width = dispW;
			f.height = dispH;
			f.data[0] = base;
			f.linesize[0] = (uint32_t)pitch;
			f.data[1] = base + (size_t)pitch * frameH;
			f.linesize[1] = (uint32_t)pitch;
			f.timestamp = (uint64_t)t * 100;
			f.full_range = false;
			video_format_get_parameters_for_format(VIDEO_CS_709, VIDEO_RANGE_PARTIAL, VIDEO_FORMAT_NV12,
							       f.color_matrix, f.color_range_min, f.color_range_max);
			out(&f);
		}
		if (locked2d)
			b2->Unlock2D();
		else if (base)
			buf->Unlock();
		safeRelease(b2);
		buf->Release();
	}

	IMFTransform *mft = nullptr;
	uint32_t frameW = 0, frameH = 0, dispW = 0, dispH = 0;
	LONG stride = 0;
	DWORD outSize = 0;
	bool providesSamples = false;
};

// ------------------------------------------------------------------------------- rete

bool recvAll(SOCKET s, uint8_t *buf, size_t len, const std::atomic<bool> &aborted)
{
	size_t got = 0;
	while (got < len) {
		if (aborted)
			return false;
		int n = recv(s, (char *)buf + got, (int)std::min<size_t>(len - got, 1 << 20), 0);
		if (n <= 0)
			return false;
		got += (size_t)n;
	}
	return true;
}

bool sendAll(SOCKET s, const uint8_t *buf, size_t len)
{
	size_t sent = 0;
	while (sent < len) {
		int n = send(s, (const char *)buf + sent, (int)(len - sent), 0);
		if (n <= 0)
			return false;
		sent += (size_t)n;
	}
	return true;
}

SOCKET connectWithTimeout(const std::string &ip, int port, int timeoutMs)
{
	sockaddr_in addr = {};
	addr.sin_family = AF_INET;
	addr.sin_port = htons((u_short)port);
	if (inet_pton(AF_INET, ip.c_str(), &addr.sin_addr) != 1)
		return INVALID_SOCKET;

	SOCKET s = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
	if (s == INVALID_SOCKET)
		return s;
	u_long nb = 1;
	ioctlsocket(s, FIONBIO, &nb);
	connect(s, (sockaddr *)&addr, sizeof(addr));
	fd_set wr, ex;
	FD_ZERO(&wr);
	FD_ZERO(&ex);
	FD_SET(s, &wr);
	FD_SET(s, &ex);
	timeval tv = {timeoutMs / 1000, (timeoutMs % 1000) * 1000};
	int r = select(0, nullptr, &wr, &ex, &tv);
	int err = 0;
	int errLen = sizeof(err);
	if (r <= 0 || FD_ISSET(s, &ex) || getsockopt(s, SOL_SOCKET, SO_ERROR, (char *)&err, &errLen) != 0 || err) {
		closesocket(s);
		return INVALID_SOCKET;
	}
	nb = 0;
	ioctlsocket(s, FIONBIO, &nb);
	BOOL noDelay = TRUE;
	setsockopt(s, IPPROTO_TCP, TCP_NODELAY, (const char *)&noDelay, sizeof(noDelay));
	int rcvBuf = 4 * 1024 * 1024;
	setsockopt(s, SOL_SOCKET, SO_RCVBUF, (const char *)&rcvBuf, sizeof(rcvBuf));
	DWORD timeout = 5000; // il telefono manda audio di continuo: 5 s di silenzio = collegamento perso
	setsockopt(s, SOL_SOCKET, SO_RCVTIMEO, (const char *)&timeout, sizeof(timeout));
	return s;
}

uint32_t readU32(const uint8_t *p)
{
	return ((uint32_t)p[0] << 24) | ((uint32_t)p[1] << 16) | ((uint32_t)p[2] << 8) | p[3];
}

void writeU32(uint8_t *p, uint32_t v)
{
	p[0] = (uint8_t)(v >> 24);
	p[1] = (uint8_t)(v >> 16);
	p[2] = (uint8_t)(v >> 8);
	p[3] = (uint8_t)v;
}

// Allinea l'orologio del telefono a quello di OBS: si prende il ritardo minimo osservato
// (rinnovato ogni pochi secondi), così i tempi restano regolari anche se la rete ha sbalzi.
class ClockMap {
public:
	uint64_t map(int64_t phoneNs)
	{
		int64_t now = (int64_t)os_gettime_ns();
		int64_t d = now - phoneNs;
		// tempi del telefono ripartiti da capo (il telefono si è ricollegato alla VPS mentre OBS restava
		// collegato): si riparte da qui invece di mettere i fotogrammi nel passato
		if (have && d - offset > 2000000000LL) {
			have = false;
			windowMin = INT64_MAX;
			windowStart = 0;
		}
		if (!have || d < offset) {
			offset = d;
			have = true;
		}
		if (!windowStart)
			windowStart = now;
		if (d < windowMin)
			windowMin = d;
		if (now - windowStart > 3000000000LL) {
			// segue lentamente le derive tra i due orologi
			offset = windowMin;
			windowMin = INT64_MAX;
			windowStart = now;
		}
		int64_t ts = phoneNs + offset;
		return ts > 0 ? (uint64_t)ts : (uint64_t)now;
	}

private:
	bool have = false;
	int64_t offset = 0;
	int64_t windowStart = 0;
	int64_t windowMin = INT64_MAX;
};

} // namespace

// Il canale con il telefono: sulla rete locale (TCP) o attraverso il ponte del cloud (WebSocket).
// Il contenuto è identico e cifrato dall'inizio alla fine: il ponte non può leggerlo.
struct Link {
	virtual ~Link() {}
	virtual bool recvAll(uint8_t *buf, size_t len, const std::atomic<bool> &aborted) = 0;
	virtual bool sendAll(const uint8_t *buf, size_t len) = 0;
};

namespace {
struct TcpLink : Link {
	SOCKET s;
	explicit TcpLink(SOCKET x) : s(x) {}
	bool recvAll(uint8_t *buf, size_t len, const std::atomic<bool> &aborted) override
	{
		return ::recvAll(s, buf, len, aborted);
	}
	bool sendAll(const uint8_t *buf, size_t len) override { return ::sendAll(s, buf, len); }
};

struct RelayLink : Link {
	pbws::WebSocket &ws;
	std::string in;
	size_t pos = 0;
	std::vector<uint8_t> out; // i pezzi piccoli (lunghezza + dati) partono insieme
	explicit RelayLink(pbws::WebSocket &w) : ws(w) {}
	bool recvAll(uint8_t *buf, size_t len, const std::atomic<bool> &aborted) override
	{
		while (in.size() - pos < len) {
			if (aborted)
				return false;
			if (pos > 0) {
				in.erase(0, pos);
				pos = 0;
			}
			std::string m;
			if (!ws.receive(m))
				return false;
			if (m == "end")
				return false; // il telefono ha chiuso
			in += m;
		}
		memcpy(buf, in.data() + pos, len);
		pos += len;
		return true;
	}
	bool sendAll(const uint8_t *buf, size_t len) override { return ws.sendBinary(buf, len); }
};
} // namespace

void PhoneReceiver::abort()
{
	aborted = true;
	uintptr_t s = sock.load();
	if (s != ~(uintptr_t)0)
		shutdown((SOCKET)s, SD_BOTH);
	if (void *w = relay.load())
		static_cast<pbws::WebSocket *>(w)->abort();
}

bool PhoneReceiver::runRelay(const std::string &url, const std::string &auth, const std::string &passphrase,
			     const ReceiverCallbacks &cb, std::string &error)
{
	startupOnce();
	pbws::WebSocket ws;
	relay = &ws;
	if (aborted) {
		relay = nullptr;
		error = "interrotto";
		return false;
	}
	bool ok = false;
	if (!ws.open(url, auth, error)) {
		if (error.empty())
			error = "ponte via internet non raggiungibile";
	} else {
		RelayLink link(ws);
		HRESULT coHr = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
		ok = session(link, passphrase, cb, error);
		if (SUCCEEDED(coHr))
			CoUninitialize();
	}
	relay = nullptr;
	ws.abort();
	return ok;
}

bool PhoneReceiver::run(const std::vector<std::string> &ips, int port, const std::string &passphrase,
			const ReceiverCallbacks &cb, std::string &error)
{
	startupOnce();

	SOCKET s = INVALID_SOCKET;
	for (const std::string &ip : ips) {
		if (aborted)
			return false;
		s = connectWithTimeout(ip, port, 1500);
		if (s != INVALID_SOCKET)
			break;
	}
	if (s == INVALID_SOCKET) {
		error = "il telefono non risponde sulla rete locale";
		return false;
	}
	sock = (uintptr_t)s;
	if (aborted) {
		sock = ~(uintptr_t)0;
		closesocket(s);
		error = "interrotto";
		return false;
	}

	HRESULT coHr = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
	TcpLink link(s);
	bool connectedOk = session(link, passphrase, cb, error);
	sock = ~(uintptr_t)0;
	closesocket(s);
	if (SUCCEEDED(coHr))
		CoUninitialize();
	return connectedOk;
}

bool PhoneReceiver::session(Link &link, const std::string &passphrase, const ReceiverCallbacks &cb, std::string &error)
{
	bool connectedOk = false;
	do {
		// Saluto: "PBR2" + 16 byte del telefono
		uint8_t hello[20];
		if (!link.recvAll(hello, sizeof(hello), aborted) || memcmp(hello, "PBR2", 4) != 0) {
			error = "risposta del telefono non valida (aggiorna l'app)";
			break;
		}
		uint8_t nonceC[16];
		BCryptGenRandom(nullptr, nonceC, sizeof(nonceC), BCRYPT_USE_SYSTEM_PREFERRED_RNG);

		std::vector<uint8_t> material(passphrase.begin(), passphrase.end());
		material.insert(material.end(), hello + 4, hello + 20);
		material.insert(material.end(), nonceC, nonceC + 16);
		uint8_t digest[32];
		Gcm gcm;
		if (!sha256(material, digest) || !gcm.init(digest)) {
			error = "cifratura non disponibile";
			break;
		}

		static const char HELLO[] = "HELLO-OBS";
		std::vector<uint8_t> sealed;
		gcm.seal(2, 0, (const uint8_t *)HELLO, sizeof(HELLO) - 1, sealed);
		std::vector<uint8_t> first(16 + 4);
		memcpy(first.data(), nonceC, 16);
		writeU32(first.data() + 16, (uint32_t)sealed.size());
		first.insert(first.end(), sealed.begin(), sealed.end());
		if (!link.sendAll(first.data(), first.size())) {
			error = "collegamento interrotto";
			break;
		}

		H264Decoder decoder;
		if (!decoder.init(error))
			break;

		connectedOk = true;
		if (cb.connected)
			cb.connected();

		ClockMap clock;
		uint64_t rx = 0;
		uint64_t tx = 0;
		uint64_t lastKeyRequest = 0;
		std::vector<uint8_t> cipher;
		std::vector<uint8_t> plain;
		uint8_t lenBuf[4];

		auto requestKeyFrame = [&]() {
			uint64_t now = os_gettime_ns();
			if (now - lastKeyRequest < 1000000000ULL)
				return;
			lastKeyRequest = now;
			uint8_t msg[12] = {TYPE_KEYFRAME_REQUEST};
			std::vector<uint8_t> out;
			if (!gcm.seal(2, ++tx, msg, sizeof(msg), out))
				return;
			uint8_t l[4];
			writeU32(l, (uint32_t)out.size());
			link.sendAll(l, 4);
			link.sendAll(out.data(), out.size());
		};

		while (!aborted) {
			if (!link.recvAll(lenBuf, 4, aborted))
				break;
			uint32_t len = readU32(lenBuf);
			if (len < 16 || len > MAX_MESSAGE)
				break;
			cipher.resize(len);
			if (!link.recvAll(cipher.data(), len, aborted))
				break;
			if (!gcm.open(1, rx++, cipher.data(), len, plain) || plain.size() < 12)
				break;

			uint8_t type = plain[0];
			int64_t tsUs = 0;
			for (int i = 0; i < 8; i++)
				tsUs = (tsUs << 8) | plain[4 + i];
			uint64_t ts = clock.map(tsUs * 1000);
			const uint8_t *payload = plain.data() + 12;
			size_t payloadLen = plain.size() - 12;

			if (type == TYPE_VIDEO) {
				if (!decoder.decode(payload, payloadLen, ts, cb.video))
					requestKeyFrame();
			} else if (type == TYPE_AUDIO) {
				int channels = plain[2] ? plain[2] : 2;
				uint32_t frames = (uint32_t)(payloadLen / (2 * (size_t)channels));
				if (frames && cb.audio)
					cb.audio(payload, frames, channels, ts);
			}
		}
	} while (false);
	if (!connectedOk && error.empty())
		error = "collegamento non riuscito";
	return connectedOk;
}


// ------------------------------------------------------------------------------- SRT (rete IRL)
//
// SRT con la libreria srt.dll che OBS ha sempre accanto a sé (interfaccia C stabile da anni), MPEG-TS
// separato qui sotto e audio AAC decodificato dal decodificatore di Windows. Così l'IRL non dipende
// dalla versione di FFmpeg dentro OBS (OBS 32 è passato a FFmpeg 8 e con le DLL di FFmpeg 7 non andava).

namespace {

typedef int SRTSOCK;
struct SrtApi {
	int (*startup)() = nullptr;
	SRTSOCK (*create_socket)() = nullptr;
	int (*setsockflag)(SRTSOCK, int, const void *, int) = nullptr;
	int (*connect)(SRTSOCK, const sockaddr *, int) = nullptr;
	int (*bind)(SRTSOCK, const sockaddr *, int) = nullptr;
	int (*listen)(SRTSOCK, int) = nullptr;
	SRTSOCK (*accept)(SRTSOCK, sockaddr *, int *) = nullptr;
	int (*recvmsg)(SRTSOCK, char *, int) = nullptr;
	int (*close)(SRTSOCK) = nullptr;
	int (*getsockstate)(SRTSOCK) = nullptr;
	const char *(*getlasterror_str)() = nullptr;
	bool ok = false;
};

// valori di srt.h (stabili in tutte le versioni 1.4 / 1.5)
enum : int {
	PB_SRTO_RCVSYN = 2,
	PB_SRTO_RCVTIMEO = 14,
	PB_SRTO_LATENCY = 23,
	PB_SRTO_PASSPHRASE = 26,
	PB_SRTO_PBKEYLEN = 27,
	PB_SRTO_CONNTIMEO = 36,
	PB_SRTO_STREAMID = 46,
};
enum : int { PB_SRTS_CONNECTED = 5 };

const SrtApi &srtApi(std::string &error)
{
	static SrtApi api;
	static std::once_flag once;
	std::call_once(once, [] {
		HMODULE m = LoadLibraryW(L"srt.dll");
		if (!m)
			return;
		auto get = [m](const char *n) { return (void *)GetProcAddress(m, n); };
		api.startup = (int (*)())get("srt_startup");
		api.create_socket = (SRTSOCK(*)())get("srt_create_socket");
		api.setsockflag = (int (*)(SRTSOCK, int, const void *, int))get("srt_setsockflag");
		api.connect = (int (*)(SRTSOCK, const sockaddr *, int))get("srt_connect");
		api.bind = (int (*)(SRTSOCK, const sockaddr *, int))get("srt_bind");
		api.listen = (int (*)(SRTSOCK, int))get("srt_listen");
		api.accept = (SRTSOCK(*)(SRTSOCK, sockaddr *, int *))get("srt_accept");
		api.recvmsg = (int (*)(SRTSOCK, char *, int))get("srt_recvmsg");
		api.close = (int (*)(SRTSOCK))get("srt_close");
		api.getsockstate = (int (*)(SRTSOCK))get("srt_getsockstate");
		api.getlasterror_str = (const char *(*)())get("srt_getlasterror_str");
		api.ok = api.startup && api.create_socket && api.setsockflag && api.connect && api.bind && api.listen &&
			 api.accept && api.recvmsg && api.close && api.getsockstate && api.getlasterror_str;
		if (api.ok)
			api.startup();
	});
	if (!api.ok)
		error = "in questa versione di OBS manca srt.dll: aggiorna OBS";
	return api;
}

// Indirizzo «srt://host:porta?chiave=valore&...» (lo stesso formato usato finora con FFmpeg)
struct SrtUrl {
	std::string host;
	int port = 0;
	bool listener = false;
	std::string passphrase, streamid;
	int pbkeylen = 0;
	int latencyMs = 120;
	int64_t listenTimeoutUs = 20000000;
	int connectTimeoutMs = 5000;
};

bool parseSrtUrl(const std::string &url, SrtUrl &u)
{
	if (url.rfind("srt://", 0) != 0)
		return false;
	std::string rest = url.substr(6);
	size_t q = rest.find('?');
	std::string hp = rest.substr(0, q);
	size_t colon = hp.rfind(':');
	if (colon == std::string::npos)
		return false;
	u.host = hp.substr(0, colon);
	u.port = atoi(hp.c_str() + colon + 1);
	if (q != std::string::npos) {
		std::string qs = rest.substr(q + 1);
		size_t pos = 0;
		while (pos <= qs.size()) {
			size_t amp = qs.find('&', pos);
			std::string kv = qs.substr(pos, amp == std::string::npos ? std::string::npos : amp - pos);
			size_t eq = kv.find('=');
			std::string k = kv.substr(0, eq), v = eq == std::string::npos ? "" : kv.substr(eq + 1);
			if (k == "mode")
				u.listener = v == "listener";
			else if (k == "passphrase")
				u.passphrase = v;
			else if (k == "streamid")
				u.streamid = v;
			else if (k == "pbkeylen")
				u.pbkeylen = atoi(v.c_str());
			else if (k == "latency") // in microsecondi, come in FFmpeg
				u.latencyMs = (int)(atoll(v.c_str()) / 1000);
			else if (k == "listen_timeout")
				u.listenTimeoutUs = atoll(v.c_str());
			else if (k == "connect_timeout")
				u.connectTimeoutMs = atoi(v.c_str());
			if (amp == std::string::npos)
				break;
			pos = amp + 1;
		}
	}
	return u.port > 0;
}

// ---- MPEG-TS: video H.264 (Annex B) e audio AAC (ADTS) con il loro PTS
class TsDemux {
public:
	std::function<void(const uint8_t *, size_t, int64_t)> onVideo, onAudio; // PTS in ns (-1 se manca)
	// per il log: cosa sta arrivando
	uint64_t packets = 0, badSync = 0, videoPes = 0, audioPes = 0;
	int pmtPid = -1, videoPid = -1, audioPid = -1;
	std::string streams; // tipi trovati nella PMT

	void feed(const uint8_t *d, size_t n)
	{
		// di solito ogni messaggio SRT porta 7 pacchetti interi; se no si ricompone qui
		if (rest.empty() && n % 188 == 0 && n && d[0] == 0x47) {
			for (size_t i = 0; i < n; i += 188)
				packet(d + i);
			return;
		}
		rest.insert(rest.end(), d, d + n);
		size_t i = 0;
		while (i + 188 <= rest.size()) {
			if (rest[i] != 0x47) {
				i++;
				badSync++;
				continue;
			}
			packet(rest.data() + i);
			i += 188;
		}
		rest.erase(rest.begin(), rest.begin() + (std::ptrdiff_t)i);
	}

private:
	struct Pes {
		std::vector<uint8_t> buf;
		bool active = false;
	};
	Pes video, audio;
	std::vector<uint8_t> rest;
	int64_t lastPts = -1, wrapAdd = 0;

	void packet(const uint8_t *p)
	{
		packets++;
		if (p[0] != 0x47) {
			badSync++;
			return;
		}
		bool pusi = (p[1] & 0x40) != 0;
		int pid = ((p[1] & 0x1F) << 8) | p[2];
		int afc = (p[3] >> 4) & 3;
		size_t off = 4;
		if (afc == 2 || afc == 0)
			return; // solo adattamento, niente dati
		if (afc == 3)
			off += 1 + (size_t)p[4];
		if (off >= 188)
			return;
		const uint8_t *pl = p + off;
		size_t len = 188 - off;
		if (pid == 0) {
			if (pusi)
				pat(pl, len);
		} else if (pid == pmtPid) {
			if (pusi)
				pmt(pl, len);
		} else if (pid == videoPid) {
			pes(video, pusi, pl, len, true);
		} else if (pid == audioPid) {
			pes(audio, pusi, pl, len, false);
		}
	}

	static const uint8_t *section(const uint8_t *pl, size_t len, size_t &slen)
	{
		size_t ptr = pl[0];
		if (1 + ptr + 3 > len)
			return nullptr;
		const uint8_t *s = pl + 1 + ptr;
		slen = std::min<size_t>(3 + (((size_t)(s[1] & 0x0F) << 8) | s[2]), len - 1 - ptr);
		return s;
	}

	void pat(const uint8_t *pl, size_t len)
	{
		size_t sl = 0;
		const uint8_t *s = section(pl, len, sl);
		if (!s || s[0] != 0x00 || sl < 12)
			return;
		for (size_t i = 8; i + 4 <= sl - 4; i += 4) {
			int prog = (s[i] << 8) | s[i + 1];
			int pid = ((s[i + 2] & 0x1F) << 8) | s[i + 3];
			if (prog != 0) {
				pmtPid = pid;
				return;
			}
		}
	}

	void pmt(const uint8_t *pl, size_t len)
	{
		size_t sl = 0;
		const uint8_t *s = section(pl, len, sl);
		if (!s || s[0] != 0x02 || sl < 16)
			return;
		size_t infoLen = ((size_t)(s[10] & 0x0F) << 8) | s[11];
		size_t i = 12 + infoLen;
		while (i + 5 <= sl - 4) {
			int type = s[i];
			int pid = ((s[i + 1] & 0x1F) << 8) | s[i + 2];
			size_t esLen = ((size_t)(s[i + 3] & 0x0F) << 8) | s[i + 4];
			if (streams.size() < 60)
				streams += std::to_string(type) + "@" + std::to_string(pid) + " ";
			if (type == 0x1B && videoPid < 0)
				videoPid = pid;
			else if (type == 0x0F && audioPid < 0)
				audioPid = pid;
			i += 5 + esLen;
		}
	}

	void pes(Pes &e, bool pusi, const uint8_t *pl, size_t len, bool isVideo)
	{
		if (pusi) {
			flush(e, isVideo);
			e.buf.assign(pl, pl + len);
			e.active = true;
		} else if (e.active) {
			e.buf.insert(e.buf.end(), pl, pl + len);
		}
		// audio: il PES ha la sua lunghezza, appena è completo si consegna (meno ritardo)
		if (!isVideo && e.active && e.buf.size() >= 6) {
			size_t plen = ((size_t)e.buf[4] << 8) | e.buf[5];
			if (plen && e.buf.size() >= 6 + plen)
				flush(e, false);
		}
	}

	void flush(Pes &e, bool isVideo)
	{
		if (!e.active)
			return;
		e.active = false;
		const std::vector<uint8_t> &b = e.buf;
		if (b.size() < 9 || b[0] != 0 || b[1] != 0 || b[2] != 1)
			return;
		size_t hlen = b[8];
		size_t start = 9 + hlen;
		if (start > b.size())
			return;
		size_t end = b.size();
		size_t plen = ((size_t)b[4] << 8) | b[5];
		if (plen && 6 + plen < end)
			end = 6 + plen;
		int64_t ptsNs = -1;
		if ((b[7] & 0x80) && hlen >= 5) {
			int64_t pts = ((int64_t)(b[9] & 0x0E) << 29) | ((int64_t)b[10] << 22) | ((int64_t)(b[11] & 0xFE) << 14) |
				      ((int64_t)b[12] << 7) | (b[13] >> 1);
			pts = unwrap(pts);
			ptsNs = pts * 100000 / 9; // 90 kHz -> ns
		}
		if (end <= start)
			return;
		if (isVideo)
			videoPes++;
		else
			audioPes++;
		if (isVideo && onVideo)
			onVideo(b.data() + start, end - start, ptsNs);
		else if (!isVideo && onAudio)
			onAudio(b.data() + start, end - start, ptsNs);
	}

	int64_t unwrap(int64_t pts)
	{
		const int64_t wrap = 1LL << 33;
		if (lastPts >= 0) {
			int64_t prev = lastPts % wrap;
			if (pts + wrap / 2 < prev)
				wrapAdd += wrap;
			else if (pts > prev + wrap / 2 && wrapAdd >= wrap)
				wrapAdd -= wrap;
		}
		lastPts = pts + wrapAdd;
		return lastPts;
	}
};

// ---- AAC (ADTS) -> PCM 16 bit con il decodificatore AAC di Windows
const GUID CLSID_PB_MSAACDecMFT = {0x32D186A7, 0x218F, 0x4C75, {0x88, 0x76, 0xDD, 0x77, 0x27, 0x3A, 0x89, 0x99}};

class AacDecoder {
public:
	~AacDecoder() { safeRelease(mft); }

	// Uno o più frame ADTS; il PCM esce interlacciato a 16 bit
	void decode(const uint8_t *d, size_t n, const std::function<void(const int16_t *, uint32_t, int)> &out)
	{
		size_t i = 0;
		while (i + 7 <= n) {
			if (d[i] != 0xFF || (d[i + 1] & 0xF0) != 0xF0) {
				i++;
				continue;
			}
			size_t flen = ((size_t)(d[i + 3] & 0x03) << 11) | ((size_t)d[i + 4] << 3) | (d[i + 5] >> 5);
			if (flen < 7 || i + flen > n)
				break;
			int srIdx = (d[i + 2] >> 2) & 0x0F;
			int ch = ((d[i + 2] & 0x01) << 2) | (d[i + 3] >> 6);
			static const int rates[] = {96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350};
			int rate = srIdx < 13 ? rates[srIdx] : 48000;
			if (ch < 1 || ch > 2)
				ch = 2;
			if (!mft || rate != curRate || ch != curCh) {
				if (!init(rate, ch))
					return;
			}
			frame(d + i, flen, out);
			i += flen;
		}
	}

private:
	IMFTransform *mft = nullptr;
	int curRate = 0, curCh = 0;
	DWORD outSize = 0;
	bool providesSamples = false;

	bool init(int rate, int ch)
	{
		safeRelease(mft);
		if (FAILED(CoCreateInstance(CLSID_PB_MSAACDecMFT, nullptr, CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&mft))))
			return false;
		IMFMediaType *in = nullptr;
		MFCreateMediaType(&in);
		in->SetGUID(MF_MT_MAJOR_TYPE, MFMediaType_Audio);
		in->SetGUID(MF_MT_SUBTYPE, MFAudioFormat_AAC);
		in->SetUINT32(MF_MT_AUDIO_SAMPLES_PER_SECOND, (UINT32)rate);
		in->SetUINT32(MF_MT_AUDIO_NUM_CHANNELS, (UINT32)ch);
		in->SetUINT32(MF_MT_AUDIO_BITS_PER_SAMPLE, 16);
		in->SetUINT32(MF_MT_AAC_PAYLOAD_TYPE, 1); // ADTS
		// coda di HEAACWAVEINFO: tipo di contenuto 1 (ADTS), profilo non indicato
		const uint8_t heaac[12] = {0x01, 0x00, 0xFE, 0x00, 0, 0, 0, 0, 0, 0, 0, 0};
		in->SetBlob(MF_MT_USER_DATA, heaac, sizeof(heaac));
		HRESULT hr = mft->SetInputType(0, in, 0);
		in->Release();
		if (FAILED(hr)) {
			safeRelease(mft);
			return false;
		}
		bool okOut = false;
		for (DWORD i = 0; !okOut; i++) {
			IMFMediaType *t = nullptr;
			if (FAILED(mft->GetOutputAvailableType(0, i, &t)))
				break;
			GUID sub = GUID_NULL;
			t->GetGUID(MF_MT_SUBTYPE, &sub);
			UINT32 bits = 0;
			t->GetUINT32(MF_MT_AUDIO_BITS_PER_SAMPLE, &bits);
			if (sub == MFAudioFormat_PCM && bits == 16 && SUCCEEDED(mft->SetOutputType(0, t, 0)))
				okOut = true;
			t->Release();
		}
		if (!okOut) {
			safeRelease(mft);
			return false;
		}
		MFT_OUTPUT_STREAM_INFO info = {};
		mft->GetOutputStreamInfo(0, &info);
		outSize = info.cbSize ? info.cbSize : 8192 * 4;
		providesSamples = (info.dwFlags & MFT_OUTPUT_STREAM_PROVIDES_SAMPLES) != 0;
		mft->ProcessMessage(MFT_MESSAGE_NOTIFY_BEGIN_STREAMING, 0);
		mft->ProcessMessage(MFT_MESSAGE_NOTIFY_START_OF_STREAM, 0);
		curRate = rate;
		curCh = ch;
		return true;
	}

	void frame(const uint8_t *d, size_t n, const std::function<void(const int16_t *, uint32_t, int)> &out)
	{
		IMFSample *sample = nullptr;
		IMFMediaBuffer *buf = nullptr;
		if (FAILED(MFCreateSample(&sample)) || FAILED(MFCreateMemoryBuffer((DWORD)n, &buf))) {
			safeRelease(sample);
			return;
		}
		BYTE *p = nullptr;
		buf->Lock(&p, nullptr, nullptr);
		memcpy(p, d, n);
		buf->Unlock();
		buf->SetCurrentLength((DWORD)n);
		sample->AddBuffer(buf);
		buf->Release();
		HRESULT hr = mft->ProcessInput(0, sample, 0);
		if (hr == MF_E_NOTACCEPTING) {
			drain(out);
			hr = mft->ProcessInput(0, sample, 0);
		}
		sample->Release();
		if (SUCCEEDED(hr))
			drain(out);
	}

	void drain(const std::function<void(const int16_t *, uint32_t, int)> &out)
	{
		for (int guard = 0; guard < 8; guard++) {
			MFT_OUTPUT_DATA_BUFFER ob = {};
			IMFSample *own = nullptr;
			if (!providesSamples) {
				IMFMediaBuffer *b = nullptr;
				if (FAILED(MFCreateSample(&own)) || FAILED(MFCreateMemoryBuffer(outSize, &b))) {
					safeRelease(own);
					return;
				}
				own->AddBuffer(b);
				b->Release();
				ob.pSample = own;
			}
			DWORD status = 0;
			HRESULT hr = mft->ProcessOutput(0, 1, &ob, &status);
			if (ob.pEvents)
				ob.pEvents->Release();
			IMFSample *got = ob.pSample;
			if (SUCCEEDED(hr) && got) {
				IMFMediaBuffer *b = nullptr;
				if (SUCCEEDED(got->ConvertToContiguousBuffer(&b))) {
					BYTE *p = nullptr;
					DWORD cur = 0;
					if (SUCCEEDED(b->Lock(&p, nullptr, &cur))) {
						uint32_t frames = cur / (2 * (DWORD)curCh);
						if (frames)
							out((const int16_t *)p, frames, curCh);
						b->Unlock();
					}
					b->Release();
				}
			}
			if (own)
				own->Release();
			else if (got)
				got->Release();
			if (FAILED(hr))
				return;
		}
	}
};

bool resolveSrtHost(const std::string &host, int port, sockaddr_storage &out, int &outLen)
{
	addrinfo hints = {}, *res = nullptr;
	hints.ai_family = AF_INET;
	hints.ai_socktype = SOCK_DGRAM;
	if (getaddrinfo(host.c_str(), std::to_string(port).c_str(), &hints, &res) != 0 || !res)
		return false;
	memcpy(&out, res->ai_addr, res->ai_addrlen);
	outLen = (int)res->ai_addrlen;
	freeaddrinfo(res);
	return true;
}

} // namespace

bool PhoneReceiver::runSrt(const std::string &url, const ReceiverCallbacks &cb, std::string &error, bool *waited)
{
	startupOnce();
	if (waited)
		*waited = false;
	const SrtApi &srt = srtApi(error);
	if (!srt.ok)
		return false;
	SrtUrl u;
	if (!parseSrtUrl(url, u)) {
		error = "indirizzo SRT non valido";
		return false;
	}

	auto lastError = [&srt]() { return std::string(srt.getlasterror_str ? srt.getlasterror_str() : "errore SRT"); };
	auto setOpts = [&](SRTSOCK s) {
		int latency = u.latencyMs, rcvTimeout = 200, connTimeout = u.connectTimeoutMs;
		srt.setsockflag(s, PB_SRTO_LATENCY, &latency, sizeof(latency));
		srt.setsockflag(s, PB_SRTO_RCVTIMEO, &rcvTimeout, sizeof(rcvTimeout));
		srt.setsockflag(s, PB_SRTO_CONNTIMEO, &connTimeout, sizeof(connTimeout));
		if (!u.passphrase.empty()) {
			srt.setsockflag(s, PB_SRTO_PASSPHRASE, u.passphrase.c_str(), (int)u.passphrase.size());
			if (u.pbkeylen)
				srt.setsockflag(s, PB_SRTO_PBKEYLEN, &u.pbkeylen, sizeof(u.pbkeylen));
		}
		if (!u.streamid.empty())
			srt.setsockflag(s, PB_SRTO_STREAMID, u.streamid.c_str(), (int)u.streamid.size());
	};

	SRTSOCK sock = -1;
	if (u.listener) {
		// OBS in ascolto, il telefono si collega (rete IRL senza VPS)
		SRTSOCK lsn = srt.create_socket();
		if (lsn == -1) {
			error = "SRT: " + lastError();
			return false;
		}
		setOpts(lsn);
		int no = 0;
		srt.setsockflag(lsn, PB_SRTO_RCVSYN, &no, sizeof(no)); // accept senza bloccare: si controlla l'interruzione
		sockaddr_in a = {};
		a.sin_family = AF_INET;
		a.sin_port = htons((u_short)u.port);
		a.sin_addr.s_addr = INADDR_ANY;
		if (srt.bind(lsn, (sockaddr *)&a, sizeof(a)) == -1 || srt.listen(lsn, 1) == -1) {
			error = "SRT: " + lastError();
			srt.close(lsn);
			return false;
		}
		uint64_t until = os_gettime_ns() + (uint64_t)std::max<int64_t>(u.listenTimeoutUs, 1000000) * (uint64_t)1000;
		while (!aborted && os_gettime_ns() < until) {
			sockaddr_storage peer = {};
			int plen = sizeof(peer);
			sock = srt.accept(lsn, (sockaddr *)&peer, &plen);
			if (sock != -1)
				break;
			Sleep(100);
		}
		srt.close(lsn);
		if (sock == -1) {
			if (waited)
				*waited = !aborted;
			error = aborted ? "interrotto" : "";
			return false;
		}
		int yes = 1;
		srt.setsockflag(sock, PB_SRTO_RCVSYN, &yes, sizeof(yes));
		int rcvTimeout = 200;
		srt.setsockflag(sock, PB_SRTO_RCVTIMEO, &rcvTimeout, sizeof(rcvTimeout));
	} else {
		// OBS si collega (VPS IRL)
		sockaddr_storage addr = {};
		int alen = 0;
		if (!resolveSrtHost(u.host, u.port, addr, alen)) {
			error = "SRT: indirizzo " + u.host + " non trovato";
			return false;
		}
		sock = srt.create_socket();
		if (sock == -1) {
			error = "SRT: " + lastError();
			return false;
		}
		setOpts(sock);
		if (srt.connect(sock, (sockaddr *)&addr, alen) == -1) {
			error = "SRT: " + lastError();
			srt.close(sock);
			return false;
		}
	}

	HRESULT coHr = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
	bool connectedOk = false;
	{
		H264Decoder decoder;
		if (decoder.init(error)) {
			AacDecoder aac;
			ClockMap clock;
			TsDemux ts;
			// stesso orologio per video e audio (quello del telefono): restano allineati
			auto when = [&clock](int64_t ptsNs) {
				return ptsNs < 0 ? os_gettime_ns() : clock.map(ptsNs);
			};
			ts.onVideo = [&](const uint8_t *d, size_t n, int64_t pts) {
				if (!connectedOk) {
					connectedOk = true;
					if (cb.connected)
						cb.connected();
				}
				decoder.decode(d, n, when(pts), cb.video);
			};
			ts.onAudio = [&](const uint8_t *d, size_t n, int64_t pts) {
				if (!cb.audio)
					return;
				uint64_t t = when(pts);
				aac.decode(d, n, [&](const int16_t *pcm, uint32_t frames, int ch) {
					cb.audio((const uint8_t *)pcm, frames, ch, t);
					t += (uint64_t)frames * 1000000000ULL / 48000ULL;
				});
			};
			std::vector<char> buf(1500);
			uint64_t start = os_gettime_ns(), lastData = start, lastLog = start, bytes = 0;
			obs_log(LOG_INFO, "SRT: collegato a %s:%d", u.host.c_str(), u.port);
			FILE *dump = nullptr;
			if (char *p = os_get_config_path_ptr("obs-studio/logs/prime-irl-arrivo.ts")) {
				dump = os_fopen(p, "wb");
				bfree(p);
			}
			auto logStats = [&](const char *why) {
				obs_log(LOG_INFO,
					"SRT %s: %llu byte, %llu pacchetti TS (%llu fuori posto), PMT %d, flussi [%s], video %d (%llu), audio %d (%llu)",
					why, (unsigned long long)bytes, (unsigned long long)ts.packets,
					(unsigned long long)ts.badSync, ts.pmtPid, ts.streams.c_str(), ts.videoPid,
					(unsigned long long)ts.videoPes, ts.audioPid, (unsigned long long)ts.audioPes);
			};
			while (!aborted) {
				int n = srt.recvmsg(sock, buf.data(), (int)buf.size());
				uint64_t now = os_gettime_ns();
				if (n > 0) {
					lastData = now;
					bytes += (uint64_t)n;
					// copia dei primi MB nella cartella dei log di OBS, per capire cosa arriva se il video non parte
					if (dump && bytes <= 4u * 1024 * 1024)
						fwrite(buf.data(), 1, (size_t)n, dump);
					ts.feed((const uint8_t *)buf.data(), (size_t)n);
				} else if (srt.getsockstate(sock) != PB_SRTS_CONNECTED) {
					logStats("chiuso");
					break;
				}
				if (!connectedOk && now - lastLog > 3000000000ULL) {
					lastLog = now;
					logStats("in arrivo");
				}
				if (now - lastData > 10000000000ULL) {
					logStats("fermo");
					error = "SRT: non arriva più niente";
					break;
				}
				// collegato ma senza immagine: non si resta appesi (si ricontrolla il telefono)
				if (!connectedOk && now - start > 15000000000ULL) {
					logStats("senza video");
					error = "SRT: arrivano dati ma non il video";
					break;
				}
			}
			if (dump)
				fclose(dump);
		}
	}
	srt.close(sock);
	if (SUCCEEDED(coHr))
		CoUninitialize();
	if (!connectedOk && error.empty())
		error = "collegamento SRT non riuscito";
	return connectedOk;
}

#else

void PhoneReceiver::abort()
{
	aborted = true;
}

bool PhoneReceiver::run(const std::vector<std::string> &, int, const std::string &, const ReceiverCallbacks &,
			std::string &error)
{
	error = "disponibile solo su Windows";
	return false;
}

bool PhoneReceiver::runRelay(const std::string &, const std::string &, const std::string &, const ReceiverCallbacks &,
			     std::string &error)
{
	error = "disponibile solo su Windows";
	return false;
}

bool PhoneReceiver::runSrt(const std::string &, const ReceiverCallbacks &, std::string &error, bool *)
{
	error = "disponibile solo su Windows";
	return false;
}

#endif
