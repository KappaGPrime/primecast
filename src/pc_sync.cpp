// Sincronia di webcam e microfono di OBS sul PC (lampo e bip col telefono).
//
// Il telefono apre una pagina (QR nella finestra) che lampeggia di bianco e fa bip nello stesso istante;
// lo si tiene davanti alla webcam, vicino al microfono. Il plugin guarda QUELLO CHE ESCE DA OBS:
// l'immagine finale della diretta (dove c'è la webcam) e l'audio del microfono scelto, con i tempi
// della diretta. Misura di quanto il microfono arriva prima (o dopo) della webcam e, se l'utente
// conferma, imposta il «Ritardo di sincronizzazione» del microfono (Proprietà audio avanzate).
#include "pc_sync.hpp"
#include "thirdparty/qrcodegen.hpp"

#include <obs-module.h>
#include <obs-frontend-api.h>
#include <media-io/video-io.h>
#include <util/platform.h>

#include <QComboBox>
#include <QDialog>
#include <QHBoxLayout>
#include <QImage>
#include <QLabel>
#include <QPainter>
#include <QPixmap>
#include <QPointer>
#include <QPushButton>
#include <QTimer>
#include <QVBoxLayout>

#include <algorithm>
#include <cmath>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

namespace {

constexpr double TONE_HZ = 1000.0;
constexpr double PI = 3.14159265358979323846;
constexpr const char *PAGE_URL = "https://prime-broadcaster-files.killitaly.workers.dev/sync";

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

// Istanti in cui la serie sale oltre metà strada tra il fondo e i picchi (un fronte per lampo o bip).
std::vector<uint64_t> risingEdges(const std::vector<Sample> &s, double minSpan)
{
	std::vector<uint64_t> out;
	std::vector<double> vals;
	for (const Sample &x : s)
		vals.push_back(x.v);
	double lo = percentile(vals, 0.10), hi = percentile(vals, 0.97);
	if (hi - lo < minSpan)
		return out;
	double thr = lo + 0.5 * (hi - lo);
	uint64_t last = 0;
	for (size_t i = 1; i < s.size(); i++) {
		if (s[i].v >= thr && s[i - 1].v < thr && (last == 0 || s[i].ts - last > 600000000ULL)) {
			out.push_back(s[i].ts);
			last = s[i].ts;
		}
	}
	return out;
}

QPixmap qrPixmap(const char *text, int px)
{
	using qrcodegen::QrCode;
	QrCode qr = QrCode::encodeText(text, QrCode::Ecc::MEDIUM);
	int n = qr.getSize(), border = 3, total = n + border * 2;
	QImage img(total, total, QImage::Format_RGB32);
	img.fill(Qt::white);
	for (int y = 0; y < n; y++)
		for (int x = 0; x < n; x++)
			if (qr.getModule(x, y))
				img.setPixel(x + border, y + border, qRgb(0, 0, 0));
	return QPixmap::fromImage(img.scaled(px, px, Qt::KeepAspectRatio, Qt::FastTransformation));
}

bool isMicLike(obs_source_t *s)
{
	const char *id = obs_source_get_unversioned_id(s);
	return id && (strstr(id, "input_capture") || strstr(id, "pulse_input") || strstr(id, "coreaudio_input"));
}

class PcSyncDialog : public QDialog {
public:
	explicit PcSyncDialog(QWidget *parent) : QDialog(parent)
	{
		setAttribute(Qt::WA_DeleteOnClose);
		setWindowTitle(QString::fromUtf8("Sincronizza webcam e microfono"));
		setStyleSheet("QDialog{background:#15161c} QLabel{color:#e6e7ee;font-size:14px}"
			      "QComboBox{background:#1e2028;color:#e6e7ee;border:1px solid #2c2f3a;border-radius:6px;padding:6px 8px}"
			      "QPushButton{background:#FFC83D;color:#14110A;border:0;border-radius:8px;padding:9px 22px;"
			      "font-size:14px;font-weight:700} QPushButton:disabled{background:#3a3c46;color:#8a8d9a}"
			      "QPushButton#pbSecondary{background:#2a2c36;color:#e6e7ee}");
		auto *lay = new QVBoxLayout(this);
		lay->setContentsMargins(20, 18, 20, 18);
		lay->setSpacing(12);
		auto *head = new QLabel(QString::fromUtf8("Sincronizza webcam e microfono"), this);
		head->setStyleSheet("font-size:18px;font-weight:700;color:#FFC83D");
		lay->addWidget(head);

		auto *top = new QHBoxLayout();
		top->setSpacing(18);
		auto *qr = new QLabel(this);
		qr->setPixmap(qrPixmap(PAGE_URL, 190));
		qr->setFixedSize(190, 190);
		top->addWidget(qr, 0, Qt::AlignTop);
		auto *steps = new QLabel(this);
		steps->setWordWrap(true);
		steps->setTextFormat(Qt::RichText);
		steps->setText(QString::fromUtf8(
			"<b>1.</b> Inquadra il codice col telefono: si apre la pagina del lampo e bip.<br>"
			"<b>2.</b> Controlla che la webcam sia nella scena in onda.<br>"
			"<b>3.</b> Qui sotto scegli il microfono che usi in diretta.<br>"
			"<b>4.</b> Premi <b>Inizia</b> qui, poi <b>Inizia</b> sul telefono.<br>"
			"<b>5.</b> Tieni il telefono davanti alla webcam, con lo schermo verso di lei, vicino al "
			"microfono, per circa 15 secondi.<br><br>"
			"<span style='color:#8a8d9a'>Se il codice non si legge, sul telefono apri:<br>%1</span>")
				       .arg(QString::fromUtf8(PAGE_URL)));
		top->addWidget(steps, 1);
		lay->addLayout(top);

		auto *micRow = new QHBoxLayout();
		micRow->addWidget(new QLabel(QString::fromUtf8("Microfono:"), this));
		mics = new QComboBox(this);
		micRow->addWidget(mics, 1);
		lay->addLayout(micRow);
		fillMics();

		info = new QLabel(this);
		info->setWordWrap(true);
		info->setStyleSheet("color:#c9cbd6;font-size:14px;background:#1e2028;border-radius:8px;padding:10px");
		info->setText(QString::fromUtf8("Pronto. Premi «Inizia» quando hai la pagina aperta sul telefono."));
		lay->addWidget(info);

		auto *row = new QHBoxLayout();
		row->addStretch();
		apply = new QPushButton(QString::fromUtf8("Applica"), this);
		apply->setVisible(false);
		start = new QPushButton(QString::fromUtf8("Inizia"), this);
		auto *close = new QPushButton(QString::fromUtf8("Chiudi"), this);
		close->setObjectName("pbSecondary");
		row->addWidget(apply);
		row->addWidget(start);
		row->addWidget(close);
		lay->addLayout(row);
		resize(640, 420);

		connect(start, &QPushButton::clicked, this, [this] { begin(); });
		connect(close, &QPushButton::clicked, this, &QDialog::close);
		connect(apply, &QPushButton::clicked, this, [this] { applyResult(); });
		timer.setInterval(500);
		connect(&timer, &QTimer::timeout, this, [this] { tick(); });
	}

	~PcSyncDialog() override
	{
		finishCapture();
		obs_source_release(mic);
	}

private:
	void fillMics()
	{
		struct Ctx {
			QComboBox *box;
			int preferred = -1;
		} ctx{mics};
		obs_enum_sources(
			[](void *p, obs_source_t *s) {
				auto *c = static_cast<Ctx *>(p);
				uint32_t flags = obs_source_get_output_flags(s);
				if (!(flags & OBS_SOURCE_AUDIO))
					return true;
				const char *id = obs_source_get_unversioned_id(s);
				// niente fonti nostre (telefono) né audio del desktop
				if (id && (strstr(id, "output_capture") || strstr(id, "prime")))
					return true;
				QString name = QString::fromUtf8(obs_source_get_name(s));
				c->box->addItem(name, name);
				if (c->preferred < 0 && isMicLike(s) && obs_source_active(s))
					c->preferred = c->box->count() - 1;
				return true;
			},
			&ctx);
		if (ctx.preferred >= 0)
			mics->setCurrentIndex(ctx.preferred);
		if (mics->count() == 0)
			mics->addItem(QString::fromUtf8("(nessun microfono in OBS)"), QString());
	}

	void begin()
	{
		finishCapture();
		obs_source_release(mic);
		mic = nullptr;
		QString name = mics->currentData().toString();
		if (!name.isEmpty())
			mic = obs_get_source_by_name(name.toUtf8().constData());
		if (!mic) {
			info->setText(QString::fromUtf8("Scegli il microfono che usi in diretta."));
			return;
		}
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
		obs_source_add_audio_capture_callback(mic, onAudio, this);
		capturing = true;
		startedAt = os_gettime_ns();
		apply->setVisible(false);
		start->setEnabled(false);
		mics->setEnabled(false);
		info->setText(QString::fromUtf8("Ora premi «Inizia» sul telefono e tienilo davanti alla webcam…"));
		timer.start();
	}

	// Ogni mezzo secondo si guarda quanti lampi e bip combaciano: con 7 coppie la misura è fatta.
	void tick()
	{
		std::vector<double> d = pairs();
		double secs = (double)(os_gettime_ns() - startedAt) / 1e9;
		if (d.size() >= 7) {
			done(d);
			return;
		}
		if (!d.empty())
			info->setText(QString::fromUtf8("Misuro… %1 lampi su 7. Tieni il telefono fermo.").arg(d.size()));
		if (secs > 45) {
			timer.stop();
			finishCapture();
			start->setEnabled(true);
			mics->setEnabled(true);
			start->setText(QString::fromUtf8("Riprova"));
			info->setText(failText());
		}
	}

	std::vector<double> pairs()
	{
		std::vector<Sample> l, a;
		{
			std::lock_guard<std::mutex> lock(m);
			l = luma;
			a = tone;
		}
		lastFlashes = risingEdges(l, 6.0);
		lastBeeps = risingEdges(a, 12.0);
		std::vector<double> diffs;
		for (uint64_t v : lastFlashes) {
			double best = 1e9;
			for (uint64_t b : lastBeeps) {
				double dd = ((double)b - (double)v) / 1e6;
				if (std::fabs(dd) < std::fabs(best))
					best = dd;
			}
			if (std::fabs(best) < 700.0)
				diffs.push_back(best);
		}
		return diffs;
	}

	QString failText() const
	{
		if (lastFlashes.size() < 3)
			return QString::fromUtf8("Non vedo i lampi: tieni lo schermo del telefono vicino alla webcam e "
						 "controlla che la webcam sia nella scena in onda. Poi premi «Riprova».");
		if (lastBeeps.size() < 3)
			return QString::fromUtf8("Non sento i bip nel microfono scelto: alza il volume del telefono, "
						 "avvicinalo al microfono e controlla di aver scelto quello giusto. Poi «Riprova».");
		return QString::fromUtf8("Lampi e bip non combaciano: riprova tenendo il telefono fermo.");
	}

	void done(const std::vector<double> &diffs)
	{
		timer.stop();
		finishCapture();
		start->setEnabled(true);
		mics->setEnabled(true);
		start->setText(QString::fromUtf8("Rifai la misura"));
		// >0: il microfono arriva dopo la webcam; <0: arriva prima (il caso solito: la webcam è più lenta)
		double late = percentile(diffs, 0.5);
		double cur = (double)obs_source_get_sync_offset(mic) / 1e6;
		double now = late + cur; // com'è adesso, col ritardo già messo
		target = std::clamp(-late, -950.0, 20000.0);
		int n = (int)std::lround(std::fabs(now));
		QString micName = QString::fromUtf8(obs_source_get_name(mic));
		double spread = percentile(diffs, 0.8) - percentile(diffs, 0.2);
		QString warn = spread > 60 ? QString::fromUtf8("<br><span style='color:#FFC83D'>La misura era un po' ballerina: "
								  "se vuoi, rifalla col telefono più fermo.</span>")
					   : QString();
		if (n < 20) {
			info->setText(QString::fromUtf8("<span style='color:#3ddc84'><b>Webcam e microfono sono già "
							 "sincronizzati.</b></span> Non serve cambiare niente.") +
				      warn);
			apply->setVisible(false);
			return;
		}
		QString what = now < 0 ? QString::fromUtf8("Il microfono «%1» arriva <b>%2 ms prima</b> della webcam.")
				       : QString::fromUtf8("Il microfono «%1» arriva <b>%2 ms dopo</b> la webcam.");
		info->setText(what.arg(micName.toHtmlEscaped()).arg(n) +
			      QString::fromUtf8("<br>Vuoi applicare la correzione? Il ritardo del microfono diventa "
						"<b>%1 ms</b> (Proprietà audio avanzate → Ritardo di sincronizzazione).")
				      .arg((int)std::llround(target)) +
			      warn);
		apply->setVisible(true);
	}

	void applyResult()
	{
		if (!mic)
			return;
		obs_source_set_sync_offset(mic, (int64_t)std::llround(target) * 1000000LL);
		apply->setVisible(false);
		info->setText(QString::fromUtf8("<span style='color:#3ddc84'><b>Fatto:</b></span> ritardo del microfono «%1» "
						 "impostato a %2 ms. Webcam e microfono ora sono sincronizzati.")
				      .arg(QString::fromUtf8(obs_source_get_name(mic)).toHtmlEscaped())
				      .arg((int)std::llround(target)));
	}

	void finishCapture()
	{
		if (!capturing)
			return;
		capturing = false;
		obs_remove_raw_video_callback(onVideo, this);
		if (mic)
			obs_source_remove_audio_capture_callback(mic, onAudio, this);
	}

	static void onVideo(void *param, struct video_data *frame)
	{
		auto *d = static_cast<PcSyncDialog *>(param);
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
		auto *d = static_cast<PcSyncDialog *>(param);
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

	obs_source_t *mic = nullptr;
	QComboBox *mics = nullptr;
	QLabel *info = nullptr;
	QPushButton *start = nullptr;
	QPushButton *apply = nullptr;
	QTimer timer;
	bool capturing = false;
	uint64_t startedAt = 0;
	int audioRate = 48000;
	double target = 0;
	std::vector<uint64_t> lastFlashes, lastBeeps;
	std::mutex m;
	std::vector<Sample> luma, tone;
};

QPointer<PcSyncDialog> g_dialog;

} // namespace

void pcSyncOpen(QWidget *parent)
{
	if (!g_dialog)
		g_dialog = new PcSyncDialog(parent ? parent : static_cast<QWidget *>(obs_frontend_get_main_window()));
	g_dialog->show();
	g_dialog->raise();
	g_dialog->activateWindow();
}
