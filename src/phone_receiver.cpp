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
#include <mutex>

// FFmpeg di OBS (con SRT dentro): riceve il telefono in SRT e separa video e audio (MPEG-TS)
extern "C" {
#include <libavformat/avformat.h>
#include <libavcodec/avcodec.h>
#include <libavutil/channel_layout.h>
}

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

namespace {

// Le DLL di FFmpeg si caricano solo qui (DELAYLOAD): se mancano, niente SRT ma il plugin funziona.
bool ffmpegReady(std::string &error)
{
	static int state = -1;
	static std::mutex m;
	std::lock_guard<std::mutex> lock(m);
	if (state < 0)
		state = LoadLibraryW(L"avutil-59.dll") && LoadLibraryW(L"avcodec-61.dll") && LoadLibraryW(L"avformat-61.dll")
				? 1
				: 0;
	if (!state)
		error = "questa versione di OBS non ha l'SRT che serve: aggiorna OBS";
	return state == 1;
}

int srtInterrupt(void *opaque)
{
	return static_cast<std::atomic<bool> *>(opaque)->load() ? 1 : 0;
}

std::string avError(int code)
{
	char buf[256] = {};
	av_strerror(code, buf, sizeof(buf));
	return buf;
}

} // namespace

bool PhoneReceiver::runSrt(const std::string &url, const ReceiverCallbacks &cb, std::string &error, bool *waited)
{
	startupOnce();
	if (waited)
		*waited = false;
	if (!ffmpegReady(error))
		return false;

	uint64_t openStart = os_gettime_ns();
	AVFormatContext *fmt = avformat_alloc_context();
	fmt->interrupt_callback.callback = srtInterrupt;
	fmt->interrupt_callback.opaque = &aborted;
	fmt->flags |= AVFMT_FLAG_NOBUFFER;
	fmt->probesize = 512 * 1024;
	fmt->max_analyze_duration = AV_TIME_BASE; // si parte entro un secondo
	const AVInputFormat *ts = av_find_input_format("mpegts");
	int r = avformat_open_input(&fmt, url.c_str(), ts, nullptr);
	if (r < 0) {
		// in ascolto: dopo un po' senza nessuno si torna indietro da soli (non è un errore della porta)
		if (waited)
			*waited = os_gettime_ns() - openStart > 3000000000ULL;
		error = aborted ? "interrotto" : "SRT: " + avError(r);
		return false;
	}

	HRESULT coHr = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
	bool connectedOk = false;
	AVCodecContext *audio = nullptr;
	AVPacket *pkt = av_packet_alloc();
	AVFrame *frm = av_frame_alloc();
	do {
		if (avformat_find_stream_info(fmt, nullptr) < 0 && aborted)
			break;
		int vIdx = -1, aIdx = -1;
		for (unsigned i = 0; i < fmt->nb_streams; i++) {
			const AVCodecParameters *par = fmt->streams[i]->codecpar;
			if (par->codec_type == AVMEDIA_TYPE_VIDEO && par->codec_id == AV_CODEC_ID_H264 && vIdx < 0)
				vIdx = (int)i;
			else if (par->codec_type == AVMEDIA_TYPE_AUDIO && par->codec_id == AV_CODEC_ID_AAC && aIdx < 0)
				aIdx = (int)i;
		}
		if (vIdx < 0) {
			error = "nel segnale del telefono non c'è il video H.264";
			break;
		}
		if (aIdx >= 0) {
			const AVCodec *dec = avcodec_find_decoder(AV_CODEC_ID_AAC);
			audio = dec ? avcodec_alloc_context3(dec) : nullptr;
			if (audio && (avcodec_parameters_to_context(audio, fmt->streams[aIdx]->codecpar) < 0 ||
				      avcodec_open2(audio, dec, nullptr) < 0))
				avcodec_free_context(&audio);
		}
		H264Decoder decoder;
		if (!decoder.init(error))
			break;

		connectedOk = true;
		if (cb.connected)
			cb.connected();

		ClockMap clock;
		const AVRational ns{1, 1000000000};
		std::vector<int16_t> pcm;
		while (!aborted) {
			r = av_read_frame(fmt, pkt);
			if (r == AVERROR(EAGAIN))
				continue;
			if (r < 0)
				break;
			const AVStream *st = fmt->streams[pkt->stream_index];
			int64_t pts = pkt->pts != AV_NOPTS_VALUE ? pkt->pts : pkt->dts;
			// stesso orologio per video e audio (quello del telefono): restano allineati
			uint64_t when = pts == AV_NOPTS_VALUE ? os_gettime_ns() : clock.map(av_rescale_q(pts, st->time_base, ns));
			if (pkt->stream_index == vIdx) {
				decoder.decode(pkt->data, (size_t)pkt->size, when, cb.video);
			} else if (pkt->stream_index == aIdx && audio && cb.audio) {
				if (avcodec_send_packet(audio, pkt) >= 0) {
					while (avcodec_receive_frame(audio, frm) >= 0) {
						int ch = std::clamp(frm->ch_layout.nb_channels, 1, 2);
						int n = frm->nb_samples;
						pcm.resize((size_t)n * ch);
						for (int i = 0; i < n; i++) {
							for (int c = 0; c < ch; c++) {
								float v = 0.0f;
								switch (frm->format) {
								case AV_SAMPLE_FMT_FLTP:
									v = ((const float *)frm->extended_data[c])[i];
									break;
								case AV_SAMPLE_FMT_FLT:
									v = ((const float *)frm->data[0])[i * frm->ch_layout.nb_channels + c];
									break;
								case AV_SAMPLE_FMT_S16P:
									v = ((const int16_t *)frm->extended_data[c])[i] / 32768.0f;
									break;
								case AV_SAMPLE_FMT_S16:
									v = ((const int16_t *)frm->data[0])[i * frm->ch_layout.nb_channels + c] / 32768.0f;
									break;
								default:
									break;
								}
								v = std::clamp(v, -1.0f, 1.0f);
								pcm[(size_t)i * ch + c] = (int16_t)(v * 32767.0f);
							}
						}
						if (n > 0)
							cb.audio((const uint8_t *)pcm.data(), (uint32_t)n, ch, when);
						av_frame_unref(frm);
					}
				}
			}
			av_packet_unref(pkt);
		}
	} while (false);

	av_packet_free(&pkt);
	av_frame_free(&frm);
	if (audio)
		avcodec_free_context(&audio);
	avformat_close_input(&fmt);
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
