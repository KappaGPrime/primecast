#include "intercom.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <util/config-file.h>

#include <QComboBox>
#include <QDateTime>
#include <QJsonArray>
#include <QDialog>
#include <QHBoxLayout>
#include <QLabel>
#include <QPushButton>
#include <QTimer>
#include <QVBoxLayout>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstring>
#include <deque>
#include <mutex>
#include <thread>
#include <vector>

#ifdef _WIN32
#include <windows.h>
#include <audioclient.h>
#include <mmdeviceapi.h>
#endif

namespace {

[[maybe_unused]] QString chosenDevice()
{
	config_t *prof = obs_frontend_get_profile_config();
	const char *v = prof ? config_get_string(prof, "PrimeBroadcaster", "IntercomOutput") : nullptr;
	return QString::fromUtf8(v ? v : "");
}

std::function<void()> changedFn;

[[maybe_unused]] void setChosen(const QString &id)
{
	if (changedFn)
		QTimer::singleShot(0, [] {
			if (changedFn)
				changedFn();
		});
	if (config_t *prof = obs_frontend_get_profile_config()) {
		config_set_string(prof, "PrimeBroadcaster", "IntercomOutput", id.toUtf8().constData());
		config_save_safe(prof, "tmp", nullptr);
	}
}

#ifdef _WIN32
// nome leggibile dell'uscita (PKEY_Device_FriendlyName), scritto qui per non dipendere da altre librerie
const PROPERTYKEY kFriendlyName = {{0xa45c254e, 0xdf1c, 0x4efd, {0x80, 0x20, 0x67, 0xd1, 0x46, 0xa8, 0x50, 0xe0}}, 14};

struct Device {
	QString id, name;
};

std::wstring widen(const QString &s)
{
	return s.toStdWString();
}

IMMDeviceEnumerator *enumerator()
{
	IMMDeviceEnumerator *e = nullptr;
	CoCreateInstance(__uuidof(MMDeviceEnumerator), nullptr, CLSCTX_ALL, __uuidof(IMMDeviceEnumerator), (void **)&e);
	return e;
}

QString deviceId(IMMDevice *d)
{
	LPWSTR id = nullptr;
	QString out;
	if (SUCCEEDED(d->GetId(&id)) && id) {
		out = QString::fromWCharArray(id);
		CoTaskMemFree(id);
	}
	return out;
}

std::vector<Device> outputs()
{
	std::vector<Device> list;
	CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
	IMMDeviceEnumerator *e = enumerator();
	if (!e)
		return list;
	IMMDeviceCollection *col = nullptr;
	if (SUCCEEDED(e->EnumAudioEndpoints(eRender, DEVICE_STATE_ACTIVE, &col)) && col) {
		UINT n = 0;
		col->GetCount(&n);
		for (UINT i = 0; i < n; i++) {
			IMMDevice *d = nullptr;
			if (FAILED(col->Item(i, &d)) || !d)
				continue;
			Device dev;
			dev.id = deviceId(d);
			IPropertyStore *ps = nullptr;
			if (SUCCEEDED(d->OpenPropertyStore(STGM_READ, &ps)) && ps) {
				PROPVARIANT v;
				PropVariantInit(&v);
				if (SUCCEEDED(ps->GetValue(kFriendlyName, &v)) && v.vt == VT_LPWSTR)
					dev.name = QString::fromWCharArray(v.pwszVal);
				PropVariantClear(&v);
				ps->Release();
			}
			list.push_back(dev);
			d->Release();
		}
		col->Release();
	}
	e->Release();
	return list;
}

QString defaultOutput()
{
	CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
	IMMDeviceEnumerator *e = enumerator();
	if (!e)
		return QString();
	IMMDevice *d = nullptr;
	QString id;
	if (SUCCEEDED(e->GetDefaultAudioEndpoint(eRender, eConsole, &d)) && d) {
		id = deviceId(d);
		d->Release();
	}
	e->Release();
	return id;
}

// --- riproduzione: un thread suona la coda di voce sull'uscita scelta (modalità condivisa di Windows) ---
std::mutex mx;
std::deque<int16_t> queue;
std::atomic<bool> running{false};
std::thread worker;
QString workerDevice;

void playerLoop(std::wstring id)
{
	CoInitializeEx(nullptr, COINIT_MULTITHREADED);
	IMMDeviceEnumerator *e = enumerator();
	IMMDevice *dev = nullptr;
	IAudioClient *client = nullptr;
	IAudioRenderClient *render = nullptr;
	WAVEFORMATEX *fmt = nullptr;
	if (e && SUCCEEDED(e->GetDevice(id.c_str(), &dev)) && dev &&
	    SUCCEEDED(dev->Activate(__uuidof(IAudioClient), CLSCTX_ALL, nullptr, (void **)&client)) && client &&
	    SUCCEEDED(client->GetMixFormat(&fmt)) &&
	    SUCCEEDED(client->Initialize(AUDCLNT_SHAREMODE_SHARED, 0, 2000000 /* 200 ms */, 0, fmt, nullptr)) &&
	    SUCCEEDED(client->GetService(__uuidof(IAudioRenderClient), (void **)&render))) {
		UINT32 bufFrames = 0;
		client->GetBufferSize(&bufFrames);
		const int ch = fmt->nChannels;
		const double rate = fmt->nSamplesPerSec;
		bool isFloat = fmt->wBitsPerSample == 32; // formato di mix di Windows: quasi sempre float a 32 bit
		client->Start();
		double pos = 0; // posizione nella voce a 16 kHz
		auto idleSince = std::chrono::steady_clock::now();
		while (running) {
			std::this_thread::sleep_for(std::chrono::milliseconds(15));
			UINT32 pad = 0;
			if (FAILED(client->GetCurrentPadding(&pad)))
				break;
			UINT32 avail = bufFrames - pad;
			if (!avail)
				continue;
			BYTE *data = nullptr;
			if (FAILED(render->GetBuffer(avail, &data)))
				break;
			bool any = false;
			{
				std::lock_guard<std::mutex> l(mx);
				const double step = 16000.0 / rate;
				for (UINT32 f = 0; f < avail; f++) {
					float s = 0;
					if (queue.size() >= 2) { // altrimenti silenzio, in attesa del pezzo successivo
						double frac = pos - (size_t)pos;
						s = (float)((queue[0] * (1 - frac) + queue[1] * frac) / 32768.0);
						any = true;
						pos += step;
						size_t drop = std::min((size_t)pos, queue.size() - 1);
						if (drop > 0) {
							queue.erase(queue.begin(), queue.begin() + drop);
							pos -= drop;
						}
					}
					for (int c = 0; c < ch; c++) {
						if (isFloat)
							reinterpret_cast<float *>(data)[f * ch + c] = s;
						else
							reinterpret_cast<int16_t *>(data)[f * ch + c] = (int16_t)(s * 32767);
					}
				}
			}
			render->ReleaseBuffer(avail, 0);
			if (any)
				idleSince = std::chrono::steady_clock::now();
			else if (std::chrono::steady_clock::now() - idleSince > std::chrono::seconds(15))
				break; // niente voce da un po': si libera l'uscita
		}
		client->Stop();
	}
	if (fmt)
		CoTaskMemFree(fmt);
	if (render)
		render->Release();
	if (client)
		client->Release();
	if (dev)
		dev->Release();
	if (e)
		e->Release();
	running = false;
	CoUninitialize();
}
#endif

// Le fonti di OBS che catturano l'audio di un'uscita (audio del desktop): se è la stessa dell'interfono,
// la voce del regista finirebbe in diretta.
[[maybe_unused]] bool capturedByObs(const QString &deviceIdChosen, const QString &defaultId)
{
	struct Ctx {
		QString chosen, def;
		bool hit = false;
	} c{deviceIdChosen, defaultId};
	auto check = [](void *param, obs_source_t *s) {
		auto *c = static_cast<Ctx *>(param);
		const char *id = obs_source_get_id(s);
		if (strcmp(id, "wasapi_output_capture") != 0)
			return true;
		obs_data_t *st = obs_source_get_settings(s);
		QString dev = QString::fromUtf8(obs_data_get_string(st, "device_id"));
		obs_data_release(st);
		if (dev.isEmpty() || dev == "default")
			dev = c->def;
		if (dev == c->chosen)
			c->hit = true;
		return true;
	};
	obs_enum_sources(check, &c);
	for (int ch = 1; ch <= 6 && !c.hit; ch++)
		if (obs_source_t *s = obs_get_output_source(ch)) {
			check(&c, s);
			obs_source_release(s);
		}
	return c.hit;
}

} // namespace

namespace intercom {

bool canHear(QString &why)
{
#ifdef _WIN32
	QString dev = chosenDevice();
	if (dev.isEmpty()) {
		why = QString::fromUtf8("uscita non scelta (Strumenti › Prime Broadcaster › Interfono)");
		return false;
	}
	bool exists = false;
	for (const Device &d : outputs())
		exists = exists || d.id == dev;
	if (!exists) {
		why = QString::fromUtf8("l'uscita scelta non è collegata");
		return false;
	}
	if (capturedByObs(dev, defaultOutput())) {
		why = QString::fromUtf8("uscita catturata da OBS: andrebbe in diretta");
		return false;
	}
	why.clear();
	return true;
#else
	why = QString::fromUtf8("solo su Windows");
	return false;
#endif
}

void play(const QByteArray &pcm16)
{
#ifdef _WIN32
	QString why;
	if (!canHear(why))
		return; // controllo anche qui: le fonti di OBS possono cambiare in qualsiasi momento
	QString dev = chosenDevice();
	{
		std::lock_guard<std::mutex> l(mx);
		const int16_t *p = reinterpret_cast<const int16_t *>(pcm16.constData());
		for (int i = 0; i < pcm16.size() / 2; i++)
			queue.push_back(p[i]);
		while (queue.size() > 16000 * 3) // al massimo 3 secondi di ritardo
			queue.pop_front();
	}
	if (!running || workerDevice != dev) {
		stop();
		running = true;
		workerDevice = dev;
		worker = std::thread(playerLoop, widen(dev));
	}
#else
	(void)pcm16;
#endif
}

void stop()
{
#ifdef _WIN32
	running = false;
	if (worker.joinable())
		worker.join();
#endif
}

void settings(QWidget *parent)
{
	auto *dlg = new QDialog(parent);
	dlg->setAttribute(Qt::WA_DeleteOnClose);
	dlg->setWindowTitle(QString::fromUtf8("Interfono · Prime Broadcaster"));
	dlg->setStyleSheet("QDialog { background: #16171D; color: #E6E7EE; } QLabel { color: #E6E7EE; }"
			   "QComboBox { background: #1E2028; color: #E6E7EE; border: 1px solid #3A3D4A; border-radius: 6px; padding: 6px; }"
			   "QPushButton { background: #272A34; border: 1px solid #3A3D4A; border-radius: 6px; padding: 7px 14px; color: #E6E7EE; }"
			   "QPushButton#main { background: #FFC83D; border: 0; color: #14110A; font-weight: 600; }");
	auto *lay = new QVBoxLayout(dlg);
	auto *intro = new QLabel(QString::fromUtf8(
		"Il regista ti parla dalla regia (telefono o browser) e la voce esce solo dall'uscita che scegli qui: "
		"per esempio un secondo paio di cuffie o un auricolare.<br><br>"
		"<b>Non scegliere l'uscita che OBS cattura come «Audio del desktop»</b>: la voce finirebbe in diretta. "
		"In quel caso l'interfono resta spento da solo."));
	intro->setWordWrap(true);
	lay->addWidget(intro);
	auto *combo = new QComboBox;
	combo->addItem(QString::fromUtf8("— nessuna (interfono spento) —"), QString());
#ifdef _WIN32
	for (const Device &d : outputs())
		combo->addItem(d.name.isEmpty() ? d.id : d.name, d.id);
#endif
	int idx = combo->findData(chosenDevice());
	combo->setCurrentIndex(idx < 0 ? 0 : idx);
	lay->addWidget(combo);
	auto *state = new QLabel;
	state->setWordWrap(true);
	lay->addWidget(state);
	auto refresh = [state]() {
		QString why;
		bool ok = canHear(why);
		state->setText(ok ? QString::fromUtf8("<span style='color:#3CDC8C'>● Interfono pronto: la voce del regista esce da qui e non va in diretta.</span>")
				  : QString::fromUtf8("<span style='color:#FFC83D'>● Interfono spento: %1.</span>").arg(why.toHtmlEscaped()));
	};
	refresh();
	QObject::connect(combo, &QComboBox::currentIndexChanged, dlg, [combo, refresh]() {
		setChosen(combo->currentData().toString());
		refresh();
	});
	auto *row = new QHBoxLayout;
	row->addStretch(1);
	auto *close = new QPushButton(QString::fromUtf8("Fatto"));
	close->setObjectName("main");
	row->addWidget(close);
	lay->addLayout(row);
	QObject::connect(close, &QPushButton::clicked, dlg, &QDialog::close);
	dlg->resize(520, 260);
	dlg->show();
}

void onChanged(std::function<void()> fn)
{
	changedFn = std::move(fn);
}

QJsonObject stateJson()
{
	QJsonObject o;
	QString why;
	o["canHear"] = canHear(why);
	o["why"] = why;
	o["chosen"] = chosenDevice();
#ifdef _WIN32
	// l'elenco delle uscite si rilegge al massimo ogni 5 secondi (cuffie Bluetooth accese o spente comprese)
	static qint64 at = 0;
	static std::vector<Device> cache;
	qint64 now = QDateTime::currentMSecsSinceEpoch();
	if (now - at > 5000) {
		cache = outputs();
		at = now;
	}
	QString def = defaultOutput();
	QJsonArray list;
	for (const Device &d : cache)
		list.append(QJsonObject{{"id", d.id}, {"name", d.name.isEmpty() ? d.id : d.name}, {"live", capturedByObs(d.id, def)}});
	o["outputs"] = list;
#endif
	return o;
}

bool choose(const QString &id, QString &error)
{
#ifdef _WIN32
	if (!id.isEmpty()) {
		bool exists = false;
		for (const Device &d : outputs())
			exists = exists || d.id == id;
		if (!exists) {
			error = QString::fromUtf8("quell'uscita non è più collegata al PC");
			return false;
		}
		if (capturedByObs(id, defaultOutput())) {
			error = QString::fromUtf8("quell'uscita è catturata da OBS: la voce andrebbe in diretta");
			return false;
		}
	}
	setChosen(id);
	return true;
#else
	(void)id;
	error = QString::fromUtf8("solo su Windows");
	return false;
#endif
}

} // namespace intercom
