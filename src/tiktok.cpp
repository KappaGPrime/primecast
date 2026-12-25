#include "tiktok.hpp"

#include "i18n.hpp"
#include "linked.hpp"
#include "multistream.hpp"
#include "settings_window.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <plugin-support.h>

#include <QCheckBox>
#include <QClipboard>
#include <QCoreApplication>
#include <QDateTime>
#include <QDesktopServices>
#include <QDialog>
#include <QGuiApplication>
#include <QHBoxLayout>
#include <QLabel>
#include <QLineEdit>
#include <QMessageBox>
#include <QPointer>
#include <QPushButton>
#include <QTimer>
#include <QUrl>
#include <QVBoxLayout>

#include <functional>

namespace tiktok {
namespace {

// Tutto nel thread dell'interfaccia: i segnali di OBS arrivano da altri thread e passano da qui con invokeMethod
obs_output_t *output = nullptr;
obs_service_t *service = nullptr;
State current = State::Off;
QString lastError;
qint64 liveSince = 0; // secondi
int session = 0;      // i segnali di un invio già chiuso non contano
QPointer<QDialog> dialog;

const char *PRODUCER = "https://livecenter.tiktok.com/producer";

qint64 now()
{
	return QDateTime::currentSecsSinceEpoch();
}

QString reason(int code)
{
	switch (code) {
	case OBS_OUTPUT_BAD_PATH:
		return TR("L’URL del server non è giusto: copialo di nuovo da TikTok.");
	case OBS_OUTPUT_CONNECT_FAILED:
		return TR("Non riesco a collegarmi a TikTok: controlla l’URL del server.");
	case OBS_OUTPUT_INVALID_STREAM:
	case OBS_OUTPUT_DISCONNECTED:
		return TR("TikTok non accetta la chiave: copiane una nuova.");
	default:
		return TR("TikTok non è partito (errore %1).").arg(code);
	}
}

void release();

void onUi(int s, std::function<void()> f)
{
	QMetaObject::invokeMethod(
		qApp,
		[s, f]() {
			if (s == session)
				f();
		},
		Qt::QueuedConnection);
}

int sessionOf(void *param)
{
	return (int)(intptr_t)param;
}

void sigStart(void *param, calldata_t *)
{
	onUi(sessionOf(param), []() {
		current = State::Live;
		liveSince = now();
		obs_log(LOG_INFO, "tiktok: in diretta");
	});
}

void sigReconnect(void *param, calldata_t *)
{
	onUi(sessionOf(param), []() {
		// Chiuso da TikTok appena partito: la chiave non va bene, inutile riprovare con la stessa
		if (now() - liveSince < 15) {
			release();
			current = State::Failed;
			lastError = reason(OBS_OUTPUT_DISCONNECTED);
			obs_log(LOG_WARNING, "tiktok: chiuso subito dopo la partenza");
			return;
		}
		current = State::Reconnecting;
	});
}

void sigReconnected(void *param, calldata_t *)
{
	onUi(sessionOf(param), []() { current = State::Live; });
}

void sigStop(void *param, calldata_t *cd)
{
	int code = (int)calldata_int(cd, "code");
	onUi(sessionOf(param), [code]() {
		const bool wasLive = current == State::Live || current == State::Reconnecting;
		const char *le = output ? obs_output_get_last_error(output) : nullptr;
		obs_log(LOG_WARNING, "tiktok: chiuso (codice %d%s%s)", code, le ? ", " : "", le ? le : "");
		release();
		current = code == OBS_OUTPUT_SUCCESS ? State::Off : State::Failed;
		if (current == State::Failed)
			lastError = wasLive ? TR("TikTok si è scollegato. Per ripartire servono i codici nuovi.") : reason(code);
	});
}

void signals_(bool on, int s)
{
	signal_handler_t *h = obs_output_get_signal_handler(output);
	auto f = on ? signal_handler_connect : signal_handler_disconnect;
	void *p = (void *)(intptr_t)s;
	f(h, "start", sigStart, p);
	f(h, "stop", sigStop, p);
	f(h, "reconnect", sigReconnect, p);
	f(h, "reconnect_success", sigReconnected, p);
}

void release()
{
	if (output) {
		signals_(false, session);
		obs_output_stop(output);
		obs_output_release(output);
		output = nullptr;
	}
	if (service) {
		obs_service_release(service);
		service = nullptr;
	}
	session++;
}

bool enabled()
{
	return linked::multistream("tiktok");
}

bool askOnStart()
{
	return linked::multistream("tiktok-ask");
}

QString elapsed()
{
	qint64 s = qMax<qint64>(0, now() - liveSince);
	return QString("%1:%2:%3").arg(s / 3600, 2, 10, QChar('0')).arg(s / 60 % 60, 2, 10, QChar('0')).arg(s % 60, 2, 10, QChar('0'));
}

// Passo numerato della finestra: cerchio giallo, titolo, spiegazione e quello che serve sotto
QHBoxLayout *step(int n, const QString &title, const QString &text, QLayout *content)
{
	auto *h = new QHBoxLayout();
	h->setSpacing(12);
	auto *num = new QLabel(QString::number(n));
	num->setFixedSize(24, 24);
	num->setAlignment(Qt::AlignCenter);
	num->setStyleSheet("background: #FFC83D; color: #14110A; border-radius: 12px; font-size: 13px; font-weight: 700;");
	h->addWidget(num, 0, Qt::AlignTop);
	auto *v = new QVBoxLayout();
	v->setSpacing(0);
	auto *t = new QLabel(title);
	t->setMinimumHeight(24);
	t->setStyleSheet("font-size: 13px; font-weight: 600;");
	auto *s = new QLabel(text);
	s->setWordWrap(true);
	s->setStyleSheet("color: #A9ABB8; font-size: 12px;");
	v->addWidget(t);
	v->addWidget(s);
	v->addSpacing(9);
	v->addLayout(content);
	h->addLayout(v, 1);
	return h;
}

QLineEdit *field(QVBoxLayout *v, const QString &label, const QString &hint, bool secret)
{
	auto *l = new QLabel(label);
	l->setStyleSheet("font-size: 12px; font-weight: 600;");
	v->addWidget(l);
	auto *h = new QHBoxLayout();
	h->setSpacing(8);
	auto *e = new QLineEdit();
	e->setMinimumHeight(34);
	e->setPlaceholderText(hint);
	if (secret)
		e->setEchoMode(QLineEdit::Password);
	auto *p = new QPushButton(TR("Incolla"));
	p->setObjectName("tkButton");
	h->addWidget(e, 1);
	h->addWidget(p);
	v->addLayout(h);
	QObject::connect(p, &QPushButton::clicked, e, [e]() { e->setText(QGuiApplication::clipboard()->text().trimmed()); });
	return e;
}

} // namespace

State state()
{
	return current;
}

QString error()
{
	return lastError;
}

bool start(const QString &serverIn, const QString &keyIn, QString &err)
{
	const QString server = serverIn.trimmed(), key = keyIn.trimmed();
	if (!server.startsWith("rtmp://", Qt::CaseInsensitive) && !server.startsWith("rtmps://", Qt::CaseInsensitive)) {
		err = TR("L’URL del server deve iniziare con rtmp:// o rtmps://. Hai scambiato i due codici?");
		return false;
	}
	if (key.isEmpty() || key.contains("://")) {
		err = TR("Manca la chiave della live: copiala da TikTok.");
		return false;
	}
	release();
	obs_output_t *main = obs_frontend_get_streaming_output();
	obs_encoder_t *venc = main ? obs_output_get_video_encoder(main) : nullptr;
	obs_encoder_t *aenc = main ? obs_output_get_audio_encoder(main, 0) : nullptr;
	const char *codec = venc ? obs_encoder_get_codec(venc) : nullptr;
	if (!main || !obs_output_active(main))
		err = TR("Prima avvia la diretta in OBS.");
	else if (!venc || !aenc)
		err = TR("La codifica di OBS non si può condividere: togli «Enhanced Broadcasting» dalle impostazioni della diretta.");
	else if (codec && strcmp(codec, "h264") != 0)
		err = TR("TikTok vuole il codificatore H.264: cambialo in OBS, in Impostazioni › Uscita.");
	if (!err.isEmpty()) {
		if (main)
			obs_output_release(main);
		return false;
	}
	obs_data_t *ss = obs_data_create();
	obs_data_set_string(ss, "server", server.toUtf8().constData());
	obs_data_set_string(ss, "key", key.toUtf8().constData());
	service = obs_service_create_private("rtmp_custom", "pb-tiktok", ss);
	obs_data_release(ss);
	output = obs_output_create("rtmp_output", "Prime Broadcaster · TikTok", nullptr, nullptr);
	if (!output || !service) {
		obs_output_release(main);
		release();
		err = TR("OBS non riesce a creare l’uscita per TikTok.");
		return false;
	}
	obs_output_set_service(output, service);
	obs_output_set_video_encoder(output, venc);
	obs_output_set_audio_encoder(output, aenc, 0);
	obs_output_set_reconnect_settings(output, 20, 5);
	obs_output_release(main);
	lastError.clear();
	liveSince = now();
	current = State::Connecting;
	signals_(true, session);
	if (!obs_output_start(output)) {
		const char *le = obs_output_get_last_error(output);
		obs_log(LOG_WARNING, "tiktok: non parte%s%s", le ? ": " : "", le ? le : "");
		release();
		current = State::Off;
		err = reason(OBS_OUTPUT_BAD_PATH);
		return false;
	}
	return true;
}

void stop()
{
	release();
	current = State::Off;
	lastError.clear();
}

void onStreamingStarted()
{
	if (!enabled() || !askOnStart() || multistream::obsStreamsToTikTok())
		return;
	// un attimo dopo: prima parte bene la live principale
	QTimer::singleShot(1500, qApp, []() {
		if (obs_frontend_streaming_active())
			ask();
	});
}

void onStreamingStopping()
{
	stop();
	if (dialog)
		dialog->close();
}

void ask()
{
	if (dialog) {
		dialog->raise();
		dialog->activateWindow();
		return;
	}
	auto *d = new QDialog(static_cast<QWidget *>(obs_frontend_get_main_window()));
	dialog = d;
	d->setAttribute(Qt::WA_DeleteOnClose);
	settingswin::dress(d);
	d->setWindowTitle("Prime Broadcaster");
	d->setFixedWidth(540);
	auto *root = new QVBoxLayout(d);
	root->setContentsMargins(0, 0, 0, 0);
	root->setSpacing(0);
	auto *body = new QVBoxLayout();
	body->setContentsMargins(20, 18, 20, 18);
	body->setSpacing(16);

	const QString main = multistream::mainLabel();
	auto *head = new QVBoxLayout();
	head->setSpacing(8);
	auto *on = new QHBoxLayout();
	on->setSpacing(8);
	auto *dot = new QWidget();
	dot->setFixedSize(8, 8);
	dot->setAttribute(Qt::WA_StyledBackground);
	settingswin::setDot(dot, "#3CDC8C");
	on->addWidget(dot, 0, Qt::AlignVCenter);
	auto *where = new QLabel(main.isEmpty() ? TR("Sei in diretta") : TR("Sei in diretta su %1").arg(main));
	where->setStyleSheet("color: #3CDC8C; font-size: 13px;");
	on->addWidget(where, 1);
	head->addLayout(on);
	auto *title = new QLabel(TR("Vuoi andare anche su TikTok?"));
	title->setStyleSheet("font-size: 19px; font-weight: 700;");
	head->addWidget(title);
	body->addLayout(head);

	auto *l1 = new QHBoxLayout();
	auto *openBtn = new QPushButton(TR("Apri TikTok"));
	openBtn->setObjectName("tkButton");
	l1->addWidget(openBtn);
	l1->addStretch(1);
	body->addLayout(step(1, TR("Apri TikTok e prepara la live"),
			     TR("Metti titolo e argomento, poi premi «Go LIVE»: compaiono i due codici."), l1));
	auto *l2 = new QVBoxLayout();
	l2->setSpacing(5);
	QLineEdit *server = field(l2, TR("URL del server"), QString::fromUtf8("rtmp://…"), false);
	l2->addSpacing(5);
	QLineEdit *key = field(l2, TR("Chiave della live"), QString(), true);
	body->addLayout(step(2, TR("Copia qui i due codici"),
			     TR("Cambiano a ogni live, quindi controlla che siano quelli nuovi."), l2));
	root->addLayout(body);

	auto *foot = new QWidget();
	foot->setObjectName("foot");
	foot->setAttribute(Qt::WA_StyledBackground);
	auto *h = new QHBoxLayout(foot);
	h->setContentsMargins(20, 12, 20, 12);
	h->setSpacing(8);
	const QString calm = main.isEmpty() ? TR("Se TikTok non parte, la tua live continua")
					    : TR("Se TikTok non parte, la live su %1 continua").arg(main);
	auto *note = new QLabel(calm);
	note->setWordWrap(true);
	note->setObjectName("cardHint");
	h->addWidget(note, 1);
	auto *no = new QPushButton(TR("Non oggi"));
	no->setObjectName("tkButton");
	auto *go = new QPushButton(TR("Vai su TikTok"));
	go->setObjectName("tkMain");
	go->setDefault(true);
	h->addWidget(no);
	h->addWidget(go);
	root->addWidget(foot);

	auto say = [note](const QString &t, const char *color) {
		note->setText(t);
		note->setStyleSheet(QString("color: %1;").arg(color));
	};
	auto busy = [server, key, go, no](bool b) {
		for (QWidget *w : {(QWidget *)server, (QWidget *)key, (QWidget *)go, (QWidget *)no})
			w->setEnabled(!b);
	};
	QObject::connect(openBtn, &QPushButton::clicked, d, []() { QDesktopServices::openUrl(QUrl(PRODUCER)); });
	QObject::connect(no, &QPushButton::clicked, d, &QDialog::close);
	auto *watch = new QTimer(d);
	watch->setInterval(300);
	QObject::connect(watch, &QTimer::timeout, d, [d, watch, say, busy]() {
		// con una chiave vecchia può chiudere subito dopo la partenza: si dice «in diretta» solo se regge
		if (current == State::Connecting || current == State::Reconnecting || (current == State::Live && now() - liveSince < 6))
			return;
		watch->stop();
		if (current == State::Live) {
			say(TR("Sei in diretta anche su TikTok"), "#3CDC8C");
			QTimer::singleShot(2500, d, &QDialog::close);
			return;
		}
		busy(false);
		say(lastError.isEmpty() ? reason(OBS_OUTPUT_CONNECT_FAILED) : lastError, "#FF8A98");
	});
	QObject::connect(go, &QPushButton::clicked, d, [server, key, say, busy, watch]() {
		QString err;
		if (!start(server->text(), key->text(), err)) {
			say(err, "#FF8A98");
			return;
		}
		busy(true);
		say(TR("Mi collego a TikTok…"), "#C9CBD6");
		watch->start();
	});
	d->show();
	d->raise();
	d->activateWindow();
}

QWidget *row()
{
	settingswin::Card c = settingswin::card("TikTok", QString(), true, true);
	auto *check = new QCheckBox(TR("Chiedimelo quando avvio la diretta"));
	c.column->addWidget(check);
	QObject::connect(check, &QCheckBox::toggled, check, [](bool on) { linked::setMultistream("tiktok-ask", on); });
	auto refresh = [c, check]() {
		const bool on = enabled(), obsLive = obs_frontend_streaming_active();
		const bool sending = current == State::Live || current == State::Reconnecting || current == State::Connecting;
		QString hint, button;
		const char *dot = "#5C5F6B";
		if (sending) {
			dot = current == State::Live ? "#FF5A6E" : "#FFC83D";
			hint = current == State::Live           ? TR("In diretta da %1").arg(elapsed())
			       : current == State::Reconnecting ? TR("Si ricollega da solo…")
								: TR("Mi collego a TikTok…");
			button = TR("Chiudi solo TikTok");
		} else if (!on) {
			hint = TR("Diretta insieme alle altre. Serve un account TikTok con la chiave per le live");
			button = TR("Imposta");
		} else {
			dot = "#3CDC8C";
			hint = TR("Stessa immagine di OBS");
			button = TR("Togli");
			if (current == State::Failed && obsLive) {
				dot = "#FF5A6E";
				hint = lastError;
			}
			if (obsLive)
				button = TR("Vai su TikTok");
		}
		c.hint->setText(hint);
		c.button->setText(button);
		settingswin::setDot(c.dot, dot);
		settingswin::setMain(c.button, !sending && (!on || obsLive));
		check->setVisible(on && !sending);
		QSignalBlocker quiet(check);
		check->setChecked(askOnStart());
	};
	refresh();
	QWidget *frame = c.frame;
	QObject::connect(c.button, &QPushButton::clicked, frame, [frame, refresh]() {
		const bool obsLive = obs_frontend_streaming_active();
		if (current == State::Live || current == State::Reconnecting || current == State::Connecting) {
			if (QMessageBox::question(frame, "TikTok",
						  TR("Chiudere solo TikTok? Le altre live continuano. Poi controlla su TikTok che la live "
						     "risulti finita.")) == QMessageBox::Yes)
				stop();
		} else if (!enabled()) {
			linked::setMultistream("tiktok", true);
			linked::setMultistream("tiktok-ask", true);
			if (obsLive)
				ask();
		} else if (obsLive) {
			ask();
		} else {
			linked::setMultistream("tiktok", false);
			linked::setMultistream("tiktok-ask", false);
		}
		refresh();
	});
	auto *timer = new QTimer(frame);
	QObject::connect(timer, &QTimer::timeout, frame, refresh);
	timer->start(1000);
	return frame;
}

} // namespace tiktok
