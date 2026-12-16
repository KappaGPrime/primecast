// Sincronia audio-video della fonte «Telefono» (lampo e bip).
//
// Il PC mostra un riquadro che lampeggia di bianco e, nello stesso istante, suona un bip dalle casse.
// Il telefono riprende lo schermo e sente il bip: il plugin guarda QUELLO CHE ESCE DA OBS (l'immagine
// finale e l'audio della fonte, con i tempi che usa la diretta) e misura di quanto l'audio arriva
// prima o dopo il video. Così conta tutto: fotocamera, microfono, rete, decodifica e OBS.
// Alla fine imposta da solo il «Ritardo di sincronizzazione» della fonte (Proprietà audio avanzate).
#include "phone_sync.hpp"

#include <obs-module.h>
#include <obs-frontend-api.h>
#include <media-io/video-io.h>
#include <util/platform.h>

#include <QDialog>
#include <QLabel>
#include <QPainter>
#include <QPushButton>
#include <QScreen>
#include <QTimer>
#include <QVBoxLayout>
#include <QHBoxLayout>
#include <QWindow>

#include <algorithm>
#include <cmath>
#include <mutex>
#include <string>
#include <vector>

#ifdef _WIN32
#include <windows.h>
#include <mmsystem.h>
#endif

namespace {

constexpr int RATE = 48000;
constexpr int BURSTS = 9;                // lampi + bip
constexpr double FIRST_S = 1.5;          // primo lampo
constexpr double PERIOD_S = 1.3;         // distanza tra i lampi
constexpr double BURST_S = 0.15;         // durata di lampo e bip
constexpr double TONE_HZ = 1000.0;
constexpr double PI = 3.14159265358979323846;
constexpr double TOTAL_S = FIRST_S + PERIOD_S * BURSTS + 0.8;

struct Sample {
	uint64_t ts;
	double v;
};

double percentile(std::vector<double> v, double p)
{
	if (v.empty())
		return 0;
	std::sort(v.begin(), v.end());
	size_t i = (size_t)std::clamp(p * (double)(v.size() - 1), 0.0, (double)(v.size() - 1));
	return v[i];
}

// Istanti in cui la serie sale oltre metà strada tra il fondo e i picchi (un fronte per lampo/bip).
std::vector<uint64_t> risingEdges(const std::vector<Sample> &s, double minSpan, double &span)
{
	std::vector<uint64_t> out;
	std::vector<double> vals;
	for (const Sample &x : s)
		vals.push_back(x.v);
	double lo = percentile(vals, 0.10), hi = percentile(vals, 0.97);
	span = hi - lo;
	if (span < minSpan)
		return out;
	double thr = lo + 0.5 * span;
	uint64_t last = 0;
	for (size_t i = 1; i < s.size(); i++) {
		if (s[i].v >= thr && s[i - 1].v < thr && (last == 0 || s[i].ts - last > 600000000ULL)) {
			out.push_back(s[i].ts);
			last = s[i].ts;
		}
	}
	return out;
}

class SyncDialog : public QDialog {
public:
	SyncDialog(obs_source_t *src, const char *key, QWidget *parent) : QDialog(parent), settingKey(key)
	{
		source = obs_source_get_ref(src);
		setAttribute(Qt::WA_DeleteOnClose);
		setWindowTitle(QString::fromUtf8("Sincronizza audio e video — ") +
			       QString::fromUtf8(obs_source_get_name(src)));
		setStyleSheet("QDialog{background:#000} QLabel{color:#eee;font-size:15px}"
			      "QPushButton{background:#ffcc33;color:#111;border:0;border-radius:8px;padding:10px 22px;"
			      "font-size:15px;font-weight:600} QPushButton:disabled{background:#555;color:#999}");
		auto *lay = new QVBoxLayout(this);
		info = new QLabel(this);
		info->setWordWrap(true);
		info->setAlignment(Qt::AlignCenter);
		info->setText(QString::fromUtf8(
			"1. Metti la fonte «Telefono» nella scena in onda, abbastanza grande.\n"
			"2. Alza il volume delle casse del PC (non le cuffie).\n"
			"3. Punta la fotocamera del telefono su questo riquadro nero, da vicino, così che lo riempia.\n"
			"4. Premi «Inizia» e resta fermo una quindicina di secondi."));
		pad = new QWidget(this);
		pad->setMinimumSize(640, 400);
		pad->setAutoFillBackground(true);
		setFlash(false);
		start = new QPushButton(QString::fromUtf8("Inizia"), this);
		auto *row = new QHBoxLayout();
		row->addStretch();
		row->addWidget(start);
		row->addStretch();
		lay->addWidget(info);
		lay->addWidget(pad, 1);
		lay->addLayout(row);
		resize(900, 700);
		connect(start, &QPushButton::clicked, this, [this] { begin(); });
		timer.setTimerType(Qt::PreciseTimer);
		timer.setInterval(3);
		connect(&timer, &QTimer::timeout, this, [this] { tick(); });
	}

	~SyncDialog() override
	{
		finishCapture();
		closeAudio();
		obs_source_release(source);
	}

private:
	void setFlash(bool on)
	{
		QPalette p = pad->palette();
		p.setColor(QPalette::Window, on ? Qt::white : Qt::black);
		pad->setPalette(p);
		pad->repaint(); // subito, non al prossimo giro
		flashOn = on;
	}

	void begin()
	{
		if (!obs_source_active(source)) {
			info->setText(QString::fromUtf8("La fonte «Telefono» non è in onda: mettila nella scena attiva e riprova."));
			return;
		}
#ifdef _WIN32
		if (!openAudio()) {
			info->setText(QString::fromUtf8("Non riesco a suonare il bip dalle casse del PC."));
			return;
		}
#else
		info->setText(QString::fromUtf8("Disponibile solo su Windows."));
		return;
#endif
		{
			std::lock_guard<std::mutex> lock(m);
			luma.clear();
			tone.clear();
		}
		obs_audio_info ai = {};
		obs_get_audio_info(&ai);
		audioRate = ai.samples_per_sec ? (int)ai.samples_per_sec : 48000;
		video_scale_info conv = {};
		conv.format = VIDEO_FORMAT_NV12;
		conv.width = 160;
		conv.height = 90;
		conv.range = VIDEO_RANGE_DEFAULT;
		conv.colorspace = VIDEO_CS_DEFAULT;
		obs_add_raw_video_callback(&conv, onVideo, this);
		obs_source_add_audio_capture_callback(source, onAudio, this);
		capturing = true;
		start->setEnabled(false);
		info->setText(QString::fromUtf8("Misuro… tieni il telefono fermo verso il riquadro."));
#ifdef _WIN32
		waveOutWrite(wo, &hdr, sizeof(hdr));
#endif
		startedAt = os_gettime_ns();
		timer.start();
	}

	void tick()
	{
#ifdef _WIN32
		// il lampo segue la posizione reale dell'audio che sta uscendo dalle casse
		MMTIME t = {};
		t.wType = TIME_SAMPLES;
		waveOutGetPosition(wo, &t, sizeof(t));
		double pos = (double)t.u.sample / RATE;
		bool on = false;
		for (int i = 0; i < BURSTS; i++) {
			double b = FIRST_S + PERIOD_S * i;
			if (pos >= b && pos < b + BURST_S)
				on = true;
		}
		if (on != flashOn)
			setFlash(on);
		if (pos >= TOTAL_S || os_gettime_ns() - startedAt > (uint64_t)((TOTAL_S + 3.0) * 1e9)) {
			timer.stop();
			setFlash(false);
			finishCapture();
			analyse();
		}
#endif
	}

	void finishCapture()
	{
		if (!capturing)
			return;
		capturing = false;
		obs_remove_raw_video_callback(onVideo, this);
		obs_source_remove_audio_capture_callback(source, onAudio, this);
	}

	void analyse()
	{
		std::vector<Sample> l, a;
		{
			std::lock_guard<std::mutex> lock(m);
			l = luma;
			a = tone;
		}
		double spanV = 0, spanA = 0;
		std::vector<uint64_t> flashes = risingEdges(l, 6.0, spanV);
		std::vector<uint64_t> beeps = risingEdges(a, 12.0, spanA); // in dB
		std::vector<double> diffs;
		for (uint64_t v : flashes) {
			double best = 1e9;
			for (uint64_t b : beeps) {
				double d = ((double)b - (double)v) / 1e6;
				if (std::fabs(d) < std::fabs(best))
					best = d;
			}
			if (std::fabs(best) < 700.0)
				diffs.push_back(best);
		}
		start->setEnabled(true);
		start->setText(QString::fromUtf8("Rifai la misura"));
		if (flashes.size() < 4) {
			info->setText(QString::fromUtf8("Non vedo i lampi nel video del telefono: avvicinalo al riquadro "
							 "(deve riempire quasi tutta l'inquadratura) e controlla che la fonte "
							 "sia grande nella scena in onda. Poi riprova."));
			return;
		}
		if (beeps.size() < 4) {
			info->setText(QString::fromUtf8("Non sento i bip nell'audio del telefono: alza il volume delle casse "
							 "del PC (non le cuffie) e controlla che il microfono del telefono non "
							 "sia muto. Poi riprova."));
			return;
		}
		if (diffs.size() < 4) {
			info->setText(QString::fromUtf8("Misura non riuscita: lampi e bip non coincidono. Riprova tenendo "
							 "il telefono fermo."));
			return;
		}
		double x = percentile(diffs, 0.5);
		// Il bip esce un poco dopo la posizione letta (casse) e il lampo compare dopo 1-2 immagini dello
		// schermo: si toglie questa piccola differenza del PC, che non c'entra col telefono.
		double hz = 60.0;
		if (QWindow *w = windowHandle())
			if (QScreen *sc = w->screen())
				hz = std::max(30.0, sc->refreshRate());
		double pcLag = 1500.0 / hz + 5.0 - 10.0;
		double late = x + pcLag; // >0: l'audio del telefono arriva dopo il video (prima di correggere)
		double cur = (double)obs_source_get_sync_offset(source) / 1e6;
		double now = late + cur; // com'è adesso, con il ritardo già impostato
		double target = std::clamp(-late, -950.0, 20000.0);
		obs_source_set_sync_offset(source, (int64_t)std::llround(target) * 1000000LL);
		// si ricorda per questa rete: tornando su Casa o su IRL si rimette da sola
		if (obs_data_t *st = obs_source_get_settings(source)) {
			obs_data_set_int(st, settingKey.c_str(), (long long)std::llround(target));
			obs_data_release(st);
		}

		QString before;
		int n = (int)std::lround(std::fabs(now));
		if (n < 25)
			before = QString::fromUtf8("Audio e video erano già allineati");
		else if (now > 0)
			before = QString::fromUtf8("L'audio arrivava %1 ms dopo il video").arg(n);
		else
			before = QString::fromUtf8("L'audio arrivava %1 ms prima del video").arg(n);
		double spread = percentile(diffs, 0.8) - percentile(diffs, 0.2);
		QString warn = spread > 60 ? QString::fromUtf8("\nLa misura era un po' ballerina: se senti ancora lo "
								  "sfasamento, rifalla col telefono più fermo.")
					   : QString();
		info->setText(before + QString::fromUtf8(": ora è corretto (ritardo di sincronizzazione della fonte: %1 ms).")
					       .arg((int)std::llround(target)) +
			      warn);
	}

	static void onVideo(void *param, struct video_data *frame)
	{
		auto *d = static_cast<SyncDialog *>(param);
		const uint8_t *y = frame->data[0];
		if (!y)
			return;
		uint64_t sum = 0;
		for (int r = 0; r < 90; r += 2)
			for (int c = 0; c < 160; c += 2)
				sum += y[r * frame->linesize[0] + c];
		double mean = (double)sum / (45.0 * 80.0);
		std::lock_guard<std::mutex> lock(d->m);
		d->luma.push_back({frame->timestamp, mean});
	}

	// Potenza del tono a 1000 Hz (Goertzel) a blocchi di 5 ms, in dB.
	static void onAudio(void *param, obs_source_t *, const struct audio_data *data, bool)
	{
		auto *d = static_cast<SyncDialog *>(param);
		const float *ch = (const float *)data->data[0];
		if (!ch || !data->frames)
			return;
		int rate = d->audioRate;
		int block = rate / 200;
		double k = 2.0 * std::cos(2.0 * PI * TONE_HZ / rate);
		std::vector<Sample> out;
		for (uint32_t off = 0; off + (uint32_t)block <= data->frames; off += (uint32_t)block) {
			double s1 = 0, s2 = 0;
			for (int i = 0; i < block; i++) {
				double s0 = ch[off + i] + k * s1 - s2;
				s2 = s1;
				s1 = s0;
			}
			double p = (s1 * s1 + s2 * s2 - k * s1 * s2) / ((double)block * block);
			uint64_t ts = data->timestamp + (uint64_t)((double)off * 1e9 / rate);
			out.push_back({ts, 10.0 * std::log10(p + 1e-12)});
		}
		std::lock_guard<std::mutex> lock(d->m);
		d->tone.insert(d->tone.end(), out.begin(), out.end());
	}

#ifdef _WIN32
	bool openAudio()
	{
		closeAudio();
		WAVEFORMATEX fmt = {};
		fmt.wFormatTag = WAVE_FORMAT_PCM;
		fmt.nChannels = 1;
		fmt.nSamplesPerSec = RATE;
		fmt.wBitsPerSample = 16;
		fmt.nBlockAlign = 2;
		fmt.nAvgBytesPerSec = RATE * 2;
		if (waveOutOpen(&wo, WAVE_MAPPER, &fmt, 0, 0, CALLBACK_NULL) != MMSYSERR_NOERROR) {
			wo = nullptr;
			return false;
		}
		pcm.assign((size_t)(TOTAL_S * RATE), 0);
		int fade = RATE / 500; // 2 ms: niente «clic», l'inizio resta netto
		for (int b = 0; b < BURSTS; b++) {
			int s0 = (int)((FIRST_S + PERIOD_S * b) * RATE), len = (int)(BURST_S * RATE);
			for (int i = 0; i < len && s0 + i < (int)pcm.size(); i++) {
				double env = std::min({1.0, (double)i / fade, (double)(len - i) / fade});
				pcm[(size_t)(s0 + i)] = (int16_t)(std::sin(2.0 * PI * TONE_HZ * i / RATE) * env * 26000.0);
			}
		}
		hdr = {};
		hdr.lpData = (LPSTR)pcm.data();
		hdr.dwBufferLength = (DWORD)(pcm.size() * sizeof(int16_t));
		waveOutPrepareHeader(wo, &hdr, sizeof(hdr));
		return true;
	}

	void closeAudio()
	{
		if (!wo)
			return;
		waveOutReset(wo);
		waveOutUnprepareHeader(wo, &hdr, sizeof(hdr));
		waveOutClose(wo);
		wo = nullptr;
	}

	HWAVEOUT wo = nullptr;
	WAVEHDR hdr = {};
	std::vector<int16_t> pcm;
#else
	void closeAudio() {}
#endif

	obs_source_t *source = nullptr;
	std::string settingKey;
	QLabel *info = nullptr;
	QWidget *pad = nullptr;
	QPushButton *start = nullptr;
	QTimer timer;
	bool flashOn = false;
	bool capturing = false;
	uint64_t startedAt = 0;
	int audioRate = 48000;
	std::mutex m;
	std::vector<Sample> luma, tone;
};

} // namespace

void phoneSyncOpen(obs_source_t *source, const char *settingKey)
{
	if (!source)
		return;
	auto *parent = static_cast<QWidget *>(obs_frontend_get_main_window());
	auto *dlg = new SyncDialog(source, settingKey, parent);
	dlg->show();
	dlg->raise();
	dlg->activateWindow();
}
