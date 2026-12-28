#include "i18n.hpp"
#include "accounts.hpp"

#include "assistant.hpp"
#include "auth.hpp"
#include "feed.hpp"
#include "linked.hpp"
#include "multistream.hpp"
#include "obsprofile.hpp"
#include "safe_file.hpp"
#include "settings_window.hpp"
#include "twitch.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <plugin-support.h>
#include <util/platform.h>

#include <QApplication>
#include <QDialog>
#include <QFile>
#include <QHBoxLayout>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QLabel>
#include <QMessageBox>
#include <QPainter>
#include <QPointer>
#include <QPushButton>
#include <QTimer>
#include <QVBoxLayout>

#include <algorithm>
#include <chrono>
#include <memory>
#include <mutex>
#include <thread>
#include <vector>

#ifdef _WIN32
#include <windows.h>
#include <wincrypt.h>
#include <dpapi.h>
#endif

namespace accounts {

namespace {

struct Entry {
	QString uid;
	QString name;
	QString platform;
	QString login;    // nome del canale su Twitch
	QString twitchId; // numero del canale su Twitch
	QString picture;  // indirizzo della foto del canale
	QString profile;  // ultimo profilo di OBS usato con questo account
	QJsonObject auth, twitch, linked;
	bool canEnter() const { return !auth.isEmpty(); }
};

std::mutex mtx; // protegge list: lo scambio avviene in un thread di lavoro
std::vector<Entry> list;
bool exchanging = false;
std::function<void()> loginCb;
QPointer<QDialog> picker, connectWin, liveWin;

QWidget *mainWindow()
{
	return static_cast<QWidget *>(obs_frontend_get_main_window());
}

// ---- salvataggio (cifrato con l'account Windows, come la sessione) ----

QByteArray crypt(const QByteArray &data, bool protect)
{
#ifdef _WIN32
	DATA_BLOB in{(DWORD)data.size(), (BYTE *)data.data()};
	DATA_BLOB out{};
	const BOOL ok = protect ? CryptProtectData(&in, L"Prime Broadcaster", nullptr, nullptr, nullptr, CRYPTPROTECT_UI_FORBIDDEN, &out)
				: CryptUnprotectData(&in, nullptr, nullptr, nullptr, nullptr, CRYPTPROTECT_UI_FORBIDDEN, &out);
	if (!ok)
		return QByteArray();
	QByteArray r((const char *)out.pbData, (int)out.cbData);
	LocalFree(out.pbData);
	return r;
#else
	(void)protect;
	return data;
#endif
}

QString file()
{
	char *dir = obs_module_config_path("");
	if (dir) {
		os_mkdirs(dir);
		bfree(dir);
	}
	char *p = obs_module_config_path("accounts.dat");
	QString f = QString::fromUtf8(p ? p : "");
	bfree(p);
	return f;
}

void loadList()
{
	QFile f(file());
	if (!f.open(QIODevice::ReadOnly))
		return;
	std::lock_guard<std::mutex> lk(mtx);
	list.clear();
	for (const QJsonValue &v : QJsonDocument::fromJson(crypt(f.readAll(), false)).array()) {
		const QJsonObject o = v.toObject();
		Entry e;
		e.uid = o.value("uid").toString();
		e.name = o.value("name").toString();
		e.platform = o.value("platform").toString("twitch");
		e.login = o.value("login").toString();
		e.twitchId = o.value("twitch_id").toString();
		e.picture = o.value("picture").toString();
		e.profile = o.value("profile").toString();
		e.auth = o.value("auth").toObject();
		e.twitch = o.value("twitch").toObject();
		e.linked = o.value("linked").toObject();
		if (!e.uid.isEmpty())
			list.push_back(e);
	}
}

void saveLocked()
{
	QJsonArray a;
	for (const Entry &e : list)
		a.append(QJsonObject{{"uid", e.uid},
				     {"name", e.name},
				     {"platform", e.platform},
				     {"login", e.login},
				     {"twitch_id", e.twitchId},
				     {"picture", e.picture},
				     {"profile", e.profile},
				     {"auth", e.auth},
				     {"twitch", e.twitch},
				     {"linked", e.linked}});
	const QByteArray data = crypt(QJsonDocument(a).toJson(QJsonDocument::Compact), true);
	if (!data.isEmpty())
		pbSaveFile(file(), data);
}

Entry *findLocked(const QString &uid)
{
	for (Entry &e : list)
		if (e.uid == uid)
			return &e;
	return nullptr;
}

Entry get(const QString &uid)
{
	std::lock_guard<std::mutex> lk(mtx);
	Entry *e = findLocked(uid);
	return e ? *e : Entry();
}

// Il collegamento a Twitch è di questo account? Subito dopo un accesso c'è ancora per un attimo quello di prima
bool twitchIsMine()
{
	const QString id = Twitch::instance().broadcasterId(), pid = Auth::instance().platformUserId();
	if (id.isEmpty() || Auth::instance().platform() != "twitch")
		return false;
	return pid.isEmpty() ? Twitch::instance().login().compare(Auth::instance().displayName(), Qt::CaseInsensitive) == 0 : pid == id;
}

// Scrive nell'elenco l'account in uso; con sessions anche i suoi accessi
void remember(bool sessions)
{
	Auth &a = Auth::instance();
	if (!a.loggedIn())
		return;
	const QString uid = a.userId();
	const bool mine = twitchIsMine();
	const QJsonObject auth = sessions ? a.session() : QJsonObject();
	const QJsonObject tw = sessions && mine ? Twitch::instance().session() : QJsonObject();
	const QJsonObject lk = sessions ? linked::session() : QJsonObject();
	std::lock_guard<std::mutex> lock(mtx);
	Entry *e = findLocked(uid);
	if (!e) {
		list.push_back(Entry());
		e = &list.back();
		e->uid = uid;
	}
	e->name = a.displayName();
	if (!a.picture().isEmpty())
		e->picture = a.picture();
	e->platform = a.platform();
	if (mine) {
		e->login = Twitch::instance().login();
		e->twitchId = Twitch::instance().broadcasterId();
	}
	if (sessions) {
		e->auth = auth;
		if (mine)
			e->twitch = tw;
		e->linked = lk;
	}
	saveLocked();
}

// I quattro rinnovi fermi, sempre in questo ordine (lo stesso con cui si chiamano tra loro). Un rinnovo in corso si
// aspetta: il suo codice nuovo deve finire nell'account giusto.
struct Still {
	std::mutex *m[4] = {&linked::renewing(), &Twitch::instance().renewing(), &Auth::instance().renewingPlatform(),
			    &Auth::instance().renewingSession()};
	int held = 0;
	explicit Still(int maxMs)
	{
		for (int waited = 0; held < 4;) {
			if (m[held]->try_lock()) {
				held++;
			} else if (maxMs >= 0 && waited >= maxMs) {
				return;
			} else {
				std::this_thread::sleep_for(std::chrono::milliseconds(20));
				waited += 20;
			}
		}
	}
	~Still()
	{
		while (held > 0)
			m[--held]->unlock();
	}
};

// Mette da parte l'account in uso e riprende l'altro
void exchange(const QString &uid, std::function<void()> done)
{
	if (exchanging)
		return;
	exchanging = true;
	std::thread([uid, done]() {
		{
			Still still(-1);
			remember(true);
			const Entry n = get(uid);
			Auth::instance().setSession(n.auth);
			Twitch::instance().setSession(n.twitch);
			linked::setSession(n.linked);
		}
		QMetaObject::invokeMethod(qApp, [uid, done]() {
			exchanging = false;
			obs_log(LOG_INFO, "account: passato a %s", get(uid).name.toUtf8().constData());
			emit Twitch::instance().changed();
			emit Auth::instance().changed();
			done();
		});
	}).detach();
}

// ---- quale profilo di OBS è di quale account ----

bool matches(const obsprofile::Info &p, const Entry &e)
{
	if (e.platform == "twitch") {
		// fa fede dove va davvero la live
		if (!p.keyId.isEmpty() && !e.twitchId.isEmpty())
			return p.keyId == e.twitchId;
		if (p.authType == "Twitch" && !p.channel.isEmpty() && !e.login.isEmpty())
			return p.channel == e.login.toLower();
	}
	return p.owner == e.uid;
}

// OBS è entrato con questo account (o ha la sua chiave)
bool connected(const obsprofile::Info &p, const Entry &e)
{
	if (e.platform == "twitch")
		return !p.keyId.isEmpty() && p.keyId == e.twitchId;
	if (e.platform == "youtube")
		return p.service == "youtube" && p.hasKey;
	return p.hasKey;
}

QString findProfile(const Entry &e)
{
	QString first;
	for (const obsprofile::Info &p : obsprofile::all()) {
		if (!matches(p, e))
			continue;
		if (p.name == e.profile)
			return p.name;
		if (first.isEmpty())
			first = p.name;
	}
	return first;
}

QString freeName(const QString &wanted)
{
	QStringList used;
	for (const obsprofile::Info &p : obsprofile::all())
		used << p.name.toLower();
	QString n = wanted.trimmed().isEmpty() ? QString("Prime Broadcaster") : wanted.trimmed();
	const QString base = n;
	for (int i = 2; used.contains(n.toLower()); i++)
		n = QString("%1 %2").arg(base).arg(i);
	return n;
}

void setProfile(const QString &uid, const QString &name)
{
	std::lock_guard<std::mutex> lk(mtx);
	if (Entry *e = findLocked(uid)) {
		e->profile = name;
		saveLocked();
	}
}

// ---- pezzi delle finestre ----

// La foto del canale; finché non è arrivata (o se non c'è) l'iniziale su un cerchio colorato
QPixmap avatar(const Entry &e)
{
	const QString &name = e.name;
	const bool tw = !e.twitchId.isEmpty();
	const QPixmap photo = Feed::instance().channelAvatar(tw ? e.twitchId : e.picture.isEmpty() ? QString() : e.uid, e.picture);
	static const char *colors[] = {"#B5453E", "#7A4FD0", "#2F7D5B", "#2F6FB5", "#B06A1F", "#A63D7C"};
	unsigned sum = 0;
	for (QChar c : name)
		sum = sum * 31 + c.toLower().unicode();
	// iFoderi → iF, KappaG Prime → K
	QString l = name.left(1);
	if (name.size() > 1 && name[0].isLower() && name[1].isUpper())
		l = name.left(2);
	const qreal dpr = qApp->devicePixelRatio();
	QPixmap pm(QSize(38, 38) * dpr);
	pm.setDevicePixelRatio(dpr);
	if (!photo.isNull()) {
		QPixmap f = photo.scaled(pm.size(), Qt::KeepAspectRatio, Qt::SmoothTransformation);
		f.setDevicePixelRatio(dpr);
		return f;
	}
	pm.fill(Qt::transparent);
	QPainter p(&pm);
	p.setRenderHint(QPainter::Antialiasing);
	p.setPen(Qt::NoPen);
	p.setBrush(QColor(colors[sum % 6]));
	p.drawEllipse(QRectF(0, 0, 38, 38));
	QFont f = qApp->font();
	f.setPixelSize(16);
	f.setBold(true);
	p.setFont(f);
	p.setPen(Qt::white);
	p.drawText(QRectF(0, 0, 38, 38), Qt::AlignCenter, l);
	return pm;
}

QDialog *window(const QString &title, int width)
{
	auto *d = new QDialog(mainWindow());
	d->setAttribute(Qt::WA_DeleteOnClose);
	settingswin::dress(d);
	d->setWindowTitle(title);
	d->setFixedWidth(width);
	auto *root = new QVBoxLayout(d);
	root->setContentsMargins(0, 0, 0, 0);
	root->setSpacing(0);
	return d;
}

// Alta giusta giusta per quello che c'è dentro (adjustSize con i testi su più righe lascia spazio vuoto)
void fit(QDialog *d)
{
	d->layout()->activate();
	const int h = d->layout()->heightForWidth(d->width());
	if (h > 0)
		d->setFixedHeight(h);
}

QLabel *heading(const QString &t)
{
	auto *l = new QLabel(t);
	l->setWordWrap(true);
	l->setTextFormat(Qt::PlainText);
	l->setStyleSheet("font-size: 19px; font-weight: 700;");
	return l;
}

QLabel *para(const QString &t)
{
	auto *l = new QLabel(t);
	l->setWordWrap(true);
	l->setTextFormat(Qt::PlainText);
	l->setStyleSheet("color: #C9CBD6; font-size: 13px;");
	return l;
}

QHBoxLayout *footer(QDialog *d, const QString &text)
{
	auto *foot = new QWidget();
	foot->setObjectName("foot");
	foot->setAttribute(Qt::WA_StyledBackground);
	auto *h = new QHBoxLayout(foot);
	h->setContentsMargins(20, 11, 20, 11);
	h->setSpacing(8);
	auto *l = new QLabel(text);
	l->setObjectName("cardHint");
	h->addWidget(l, 1);
	d->layout()->addWidget(foot);
	return h;
}

QPushButton *button(const QString &t, const char *style)
{
	auto *b = new QPushButton(t);
	b->setObjectName(style);
	b->setCursor(Qt::PointingHandCursor);
	return b;
}

QPushButton *wide(const QString &t, int height, const QString &css)
{
	auto *b = new QPushButton(t);
	b->setCursor(Qt::PointingHandCursor);
	b->setStyleSheet(QString("QPushButton { min-height: %1px; max-height: %1px; padding: 0; %2 }").arg(height).arg(css));
	return b;
}

void show(QDialog *d)
{
	fit(d);
	d->show();
	d->raise();
	d->activateWindow();
}

bool blocked(QWidget *parent)
{
	if (!obsprofile::busy())
		return false;
	QMessageBox::information(parent, "Prime Broadcaster",
				 obs_frontend_streaming_active()
					 ? TR("Sei in diretta: l’account si cambia a live finita.")
					 : TR("Prima ferma la registrazione, il replay o la camera virtuale: OBS non può cambiare account mentre girano."));
	return true;
}

// ---- «Manca un accesso: quello di OBS» ----

void switchTo(const QString &uid);

void showConnect(const Entry &e, const QString &before, bool created, std::function<void(bool)> done)
{
	if (connectWin)
		connectWin->close();
	auto finished = std::make_shared<bool>(false);
	auto finish = [finished, done](bool ok) {
		if (*finished)
			return;
		*finished = true;
		if (done)
			done(ok);
	};
	auto *d = window(TR("Account nuovo") + QString::fromUtf8(" · Prime Broadcaster"), 520);
	connectWin = d;
	auto *body = new QVBoxLayout();
	body->setContentsMargins(20, 18, 20, 18);
	body->setSpacing(16);
	auto *top = new QVBoxLayout();
	top->setSpacing(6);
	top->addWidget(heading(TR("Manca un accesso: quello di OBS")));
	const bool twitch = e.platform == "twitch";
	top->addWidget(para((twitch ? TR("Serve per mandare la live su %1 e per i pannelli di Twitch.").arg(e.name)
				    : TR("Serve per mandare la live su %1.").arg(e.name)) +
			    " " + TR("Si fa una volta sola: poi per passare da un account all’altro basta un clic.")));
	body->addLayout(top);

	auto step = [](const QString &mark, const char *color, const QString &title, const QString &text, QWidget *extra) {
		auto *h = new QHBoxLayout();
		h->setSpacing(12);
		auto *n = new QLabel(mark);
		n->setFixedSize(24, 24);
		n->setAlignment(Qt::AlignCenter);
		n->setStyleSheet(QString("background: %1; color: #14110A; border-radius: 12px; font-size: 13px; font-weight: 700;").arg(color));
		h->addWidget(n, 0, Qt::AlignTop);
		auto *v = new QVBoxLayout();
		v->setSpacing(0);
		auto *t = new QLabel(title);
		t->setMinimumHeight(24);
		t->setTextFormat(Qt::PlainText);
		t->setStyleSheet("font-size: 13px; font-weight: 600;");
		v->addWidget(t);
		if (!text.isEmpty()) {
			auto *s = new QLabel(text);
			s->setWordWrap(true);
			s->setTextFormat(Qt::PlainText);
			s->setStyleSheet("color: #A9ABB8; font-size: 12px;");
			v->addWidget(s);
		}
		if (extra) {
			v->addSpacing(10);
			v->addWidget(extra, 0, Qt::AlignLeft);
		}
		h->addLayout(v, 1);
		return h;
	};
	body->addLayout(step(QString::fromUtf8("✓"), "#3CDC8C", TR("Prime Broadcaster: sei dentro come %1").arg(e.name), QString(), nullptr));
	auto *go = button(TR("Apri le Impostazioni di OBS"), "tkMain");
	body->addLayout(step("2", "#FFC83D", TR("OBS: collega %1").arg(e.name),
			     TR("Si aprono le Impostazioni di OBS, già sulla pagina Dirette. Premi «%1», entra con %2, poi premi OK.")
				     .arg(obsprofile::connectButtonText(), e.name),
			     go));
	auto *wrong = new QLabel();
	wrong->setWordWrap(true);
	wrong->setTextFormat(Qt::PlainText);
	wrong->setStyleSheet("background: #4a1820; color: #ffb3bf; border-radius: 6px; padding: 9px 10px;");
	wrong->hide();
	body->addWidget(wrong);
	static_cast<QVBoxLayout *>(d->layout())->addLayout(body);

	const Entry prev = get(before);
	auto *foot = footer(d, prev.uid.isEmpty() ? TR("Bitrate, risoluzione e audio restano quelli di adesso")
						  : TR("Bitrate, risoluzione e audio sono copiati da %1").arg(prev.name));
	if (!prev.uid.isEmpty() && prev.canEnter()) {
		auto *back = button(TR("Torna a %1").arg(prev.name), "cardButton");
		foot->addWidget(back);
		const QString mine = obsprofile::current().name;
		QObject::connect(back, &QPushButton::clicked, d, [d, before, created, mine, finish]() {
			if (blocked(d))
				return;
			d->hide();
			exchange(before, [before, created, mine, finish]() {
				const QString p = findProfile(get(before));
				QString err;
				// il profilo appena fatto, senza accesso, non serve a niente: via
				if (!p.isEmpty() && obsprofile::activate(p, err) && created && p != mine)
					obsprofile::remove(mine);
				finish(false);
			});
			d->close();
		});
	} else {
		auto *close = button(TR("Chiudi"), "cardButton");
		foot->addWidget(close);
		QObject::connect(close, &QPushButton::clicked, d, &QDialog::close);
	}
	QObject::connect(go, &QPushButton::clicked, d, []() { obsprofile::openStreamSettings(); });
	auto *t = new QTimer(d);
	QObject::connect(t, &QTimer::timeout, d, [d, e, wrong, finish]() {
		const obsprofile::Info p = obsprofile::current();
		if (connected(p, e)) {
			setProfile(e.uid, p.name);
			obsprofile::restoreLayoutLater(); // i pannelli nuovi di Twitch vanno dove stavano gli altri
			obs_log(LOG_INFO, "account: OBS collegato a %s", e.name.toUtf8().constData());
			Assistant::instance().toast(TR("Fatto: adesso per passare da un account all’altro basta un clic."));
			finish(true);
			d->close();
			return;
		}
		const bool other = e.platform == "twitch" && !p.keyId.isEmpty();
		if (other && wrong->isHidden()) {
			wrong->setText(TR("In OBS hai collegato un altro account%1. Riapri le Impostazioni, premi «%2» ed entra con %3.")
					       .arg(p.channel.isEmpty() ? QString() : " (" + p.channel + ")",
						    obsprofile::disconnectButtonText(), e.name));
			wrong->show();
			QTimer::singleShot(0, d, [d]() { fit(d); });
		} else if (!other && !wrong->isHidden()) {
			wrong->hide();
			QTimer::singleShot(0, d, [d]() { fit(d); });
		}
	});
	t->start(700);
	QObject::connect(d, &QObject::destroyed, qApp, [finish]() { finish(false); });
	show(d);
}

// ---- OBS sull'account giusto ----

void ensureProfile(const QString &uid, const QString &before, std::function<void(bool)> done)
{
	const Entry e = get(uid);
	auto fail = [done](const QString &why) {
		obs_log(LOG_WARNING, "account: OBS non segue: %s", why.toUtf8().constData());
		QMessageBox::warning(mainWindow(), "Prime Broadcaster",
				     TR("OBS è rimasto sull’account di prima (%1). Controlla in Impostazioni › Dirette prima di andare in live.").arg(why));
		if (done)
			done(false);
	};
	if (obsprofile::busy())
		return fail(TR("sta trasmettendo o registrando"));
	bool created = false;
	QString err;
	const obsprofile::Info now = obsprofile::current();
	if (!matches(now, e)) {
		const QString p = findProfile(e);
		if (!p.isEmpty()) {
			if (!obsprofile::activate(p, err))
				return fail(err);
		} else {
			// il profilo in uso resta dell'account che ci va in live
			QString owner;
			if (!now.keyId.isEmpty()) {
				std::lock_guard<std::mutex> lk(mtx);
				for (const Entry &x : list)
					if (x.twitchId == now.keyId)
						owner = x.uid;
			} else if (now.owner.isEmpty() || now.owner == uid) {
				owner = before;
			} else {
				owner = now.owner;
			}
			if (owner != now.owner)
				obsprofile::setOwner(owner);
			if (!obsprofile::create(freeName(e.name), uid, e.platform, err))
				return fail(err);
			created = true;
		}
	} else if (now.owner != uid) {
		obsprofile::setOwner(uid);
	}
	const obsprofile::Info p = obsprofile::current();
	setProfile(uid, p.name);
	if (connected(p, e)) {
		if (done)
			done(true);
		return;
	}
	if (e.platform != "kick") {
		showConnect(e, before, created, done);
		return;
	}
	// Kick: OBS non ha un accesso suo, server e chiave li mettiamo noi
	std::thread([uid, done, fail]() {
		QString server, key, why;
		const bool ok = multistream::streamKey("kick", server, key, why);
		QMetaObject::invokeMethod(qApp, [uid, ok, server, key, why, done, fail]() {
			if (Auth::instance().userId() != uid || obsprofile::current().owner != uid)
				return;
			if (!ok)
				return fail(why);
			obsprofile::setCustomServer(server, key);
			if (done)
				done(true);
		});
	}).detach();
}

// Dopo un accesso il collegamento a Twitch arriva un attimo dopo: senza non si sa qual è il canale
void whenReady(const QString &uid, int left, std::function<void()> go)
{
	if (Auth::instance().userId() != uid)
		return;
	if (Auth::instance().platform() != "twitch" || twitchIsMine() || left <= 0) {
		remember(false);
		go();
		return;
	}
	QTimer::singleShot(200, qApp, [uid, left, go]() { whenReady(uid, left - 1, go); });
}

void switchTo(const QString &uid)
{
	const QString before = Auth::instance().userId();
	if (uid == before || exchanging || blocked(picker ? static_cast<QWidget *>(picker) : mainWindow()))
		return;
	exchange(uid, [uid, before]() {
		if (picker)
			picker->close();
		ensureProfile(uid, before, [uid](bool ok) {
			if (ok)
				Assistant::instance().toast(TR("Adesso sei %1").arg(get(uid).name));
		});
	});
}

void fillPicker(QVBoxLayout *rows, QDialog *d)
{
	while (QLayoutItem *it = rows->takeAt(0)) {
		if (it->widget())
			it->widget()->deleteLater();
		delete it;
	}
	const QString me = Auth::instance().userId();
	std::vector<Entry> all;
	{
		std::lock_guard<std::mutex> lk(mtx);
		all = list;
	}
	// quello in uso per primo
	std::stable_sort(all.begin(), all.end(), [me](const Entry &a, const Entry &b) { return (a.uid == me) > (b.uid == me); });
	for (const Entry &e : all) {
		const bool on = e.uid == me;
		auto *f = new QFrame();
		f->setObjectName("card");
		f->setStyleSheet(on ? "QFrame#card { background: #332F28; border: 1px solid #FFC83D; border-radius: 8px; }"
				    : "QFrame#card { border-radius: 8px; }");
		auto *h = new QHBoxLayout(f);
		h->setContentsMargins(12, 11, 12, 11);
		h->setSpacing(12);
		auto *pic = new QLabel();
		pic->setObjectName("pbPhoto");
		pic->setProperty("uid", e.uid);
		pic->setPixmap(avatar(e));
		h->addWidget(pic);
		auto *v = new QVBoxLayout();
		v->setSpacing(2);
		auto *n = new QLabel(e.name);
		n->setTextFormat(Qt::PlainText);
		n->setStyleSheet("font-size: 14px; font-weight: 600;");
		auto *s = new QLabel(Auth::platformLabel(e.platform) + (on || e.canEnter() ? QString() : " · " + TR("accesso scaduto")));
		s->setObjectName("cardHint");
		v->addWidget(n);
		v->addWidget(s);
		h->addLayout(v, 1);
		if (on) {
			auto *use = new QLabel(TR("In uso"));
			use->setStyleSheet("color: #FFC83D; font-size: 12px; font-weight: 600;");
			h->addWidget(use);
		} else {
			auto *b = button(e.canEnter() ? TR("Passa a questo") : TR("Rientra"), "tkButton");
			h->addWidget(b);
			const QString uid = e.uid;
			const bool enter = e.canEnter();
			QObject::connect(b, &QPushButton::clicked, d, [d, uid, enter, b]() {
				if (!enter) {
					d->close();
					if (loginCb)
						loginCb();
					return;
				}
				if (blocked(d))
					return;
				b->setText(TR("Cambio…"));
				b->setEnabled(false);
				switchTo(uid);
			});
		}
		rows->addWidget(f);
	}
	QTimer::singleShot(0, d, [d]() { fit(d); });
}

// Il profilo di OBS cambiato dal menu Profilo: Prime Broadcaster lo segue
void onEvent(enum obs_frontend_event event, void *)
{
	if (event != OBS_FRONTEND_EVENT_PROFILE_CHANGED || obsprofile::switching())
		return;
	QTimer::singleShot(0, qApp, []() {
		if (exchanging || obsprofile::busy() || !Auth::instance().loggedIn())
			return;
		const obsprofile::Info p = obsprofile::current();
		const Entry me = get(Auth::instance().userId());
		if (matches(p, me))
			return;
		QString to;
		{
			std::lock_guard<std::mutex> lk(mtx);
			for (const Entry &e : list)
				if (e.canEnter() && matches(p, e))
					to = e.uid;
		}
		if (to.isEmpty() || to == me.uid)
			return;
		exchange(to, [to, p]() {
			setProfile(to, p.name);
			Assistant::instance().toast(TR("Adesso sei %1").arg(get(to).name));
		});
	});
}

} // namespace

void init()
{
	obsprofile::init();
	loadList();
	remember(false);
	QObject::connect(&Auth::instance(), &Auth::changed, []() { remember(false); });
	QObject::connect(&Twitch::instance(), &Twitch::changed, []() { remember(false); });
	QObject::connect(&Auth::instance(), &Auth::expired, [](const QString &uid) {
		std::lock_guard<std::mutex> lk(mtx);
		if (Entry *e = findLocked(uid)) {
			e->auth = QJsonObject();
			saveLocked();
		}
	});
	obs_frontend_add_event_callback(onEvent, nullptr);
}

bool any()
{
	std::lock_guard<std::mutex> lk(mtx);
	return !list.empty();
}

void setLogin(std::function<void()> login)
{
	loginCb = std::move(login);
}

void keepCurrent()
{
	Still still(3000);
	remember(true);
}

void open(QWidget *)
{
	if (picker) {
		show(picker);
		return;
	}
	auto *d = window(TR("Cambia account") + QString::fromUtf8(" · Prime Broadcaster"), 520);
	picker = d;
	auto *body = new QVBoxLayout();
	body->setContentsMargins(20, 18, 20, 18);
	body->setSpacing(9);
	body->addWidget(heading(TR("Con quale canale vai in live?")));
	body->addWidget(para(TR("Cambia tutto insieme: canale della diretta, pannelli di Twitch, chat, feed e donazioni.")));
	body->addSpacing(3);
	auto *rows = new QVBoxLayout();
	rows->setSpacing(9);
	body->addLayout(rows);
	auto *add = wide(TR("Aggiungi un altro account"), 38,
			 "border: 1px dashed #3A3D4A; border-radius: 8px; background: transparent; color: #E6E7EE; font-size: 13px; font-weight: 600;");
	body->addSpacing(3);
	body->addWidget(add);
	static_cast<QVBoxLayout *>(d->layout())->addLayout(body);
	auto *foot = footer(d, TR("Le scene restano le stesse per tutti"));
	auto *out = button(TR("Esci dall’account"), "cardButton");
	auto *close = button(TR("Chiudi"), "cardButton");
	foot->addWidget(out);
	foot->addWidget(close);
	auto refresh = [rows, d, out]() {
		out->setVisible(Auth::instance().loggedIn());
		fillPicker(rows, d);
	};
	refresh();
	QObject::connect(&Auth::instance(), &Auth::changed, d, refresh);
	// le foto arrivano un attimo dopo: si cambiano solo quelle, senza rifare l'elenco sotto il mouse
	QObject::connect(&Feed::instance(), &Feed::changed, d, [d]() {
		for (QLabel *l : d->findChildren<QLabel *>("pbPhoto"))
			l->setPixmap(avatar(get(l->property("uid").toString())));
	});
	QObject::connect(close, &QPushButton::clicked, d, &QDialog::close);
	QObject::connect(out, &QPushButton::clicked, d, [d]() {
		if (blocked(d))
			return;
		const QString who = Auth::instance().displayName();
		if (QMessageBox::question(d, "Prime Broadcaster",
					  TR("Esci da %1? Sparisce dall’elenco e per tornarci dovrai rifare l’accesso.").arg(who)) != QMessageBox::Yes)
			return;
		logout();
	});
	QObject::connect(add, &QPushButton::clicked, d, [d]() {
		if (blocked(d))
			return;
		d->close();
		if (loginCb)
			loginCb();
	});
	show(d);
}

void logout()
{
	const QString uid = Auth::instance().userId();
	{
		std::lock_guard<std::mutex> lk(mtx);
		for (size_t i = 0; i < list.size(); i++)
			if (list[i].uid == uid)
				list.erase(list.begin() + i--);
		saveLocked();
	}
	Auth::instance().logout();
}

void afterLogin(const QString &before, std::function<void()> done)
{
	const QString uid = Auth::instance().userId();
	if (uid.isEmpty() || uid == before) {
		remember(false);
		done();
		return;
	}
	// i collegamenti Kick/YouTube del multistream sono di ogni account: quelli di prima manderebbero la live di
	// questo sul canale dell'altro
	if (!before.isEmpty())
		linked::setSession(get(uid).linked);
	whenReady(uid, 40, [uid, before, done]() {
		const Entry e = get(uid);
		// primo accesso su questo PC: OBS resta com'è (se va su un altro canale lo dice il pannello Stato)
		if (before.isEmpty() && (matches(obsprofile::current(), e) || findProfile(e).isEmpty())) {
			done();
			return;
		}
		ensureProfile(uid, before, [done](bool) { done(); });
	});
}

Problem problem()
{
	Problem r;
	Auth &a = Auth::instance();
	if (!a.loggedIn() || exchanging || a.platform() != "twitch" || !twitchIsMine())
		return r;
	const obsprofile::Info p = obsprofile::current();
	if (p.service != "twitch")
		return r;
	r.me = a.displayName();
	const QString id = Twitch::instance().broadcasterId();
	if (!p.keyId.isEmpty() && p.keyId != id) {
		r.kind = Problem::OtherChannel;
		std::lock_guard<std::mutex> lk(mtx);
		for (const Entry &e : list)
			if (e.twitchId == p.keyId)
				r.obs = e.name;
		if (r.obs.isEmpty())
			r.obs = p.channel.isEmpty() ? TR("un altro canale") : p.channel;
	} else if (!p.hasKey && p.owner == a.userId()) {
		r.kind = Problem::NotConnected;
	}
	return r;
}

void fix(std::function<void(bool)> done)
{
	const QString uid = Auth::instance().userId();
	if (uid.isEmpty() || blocked(mainWindow()))
		return;
	remember(false);
	// l'account che OBS sta usando, se è uno dei nostri: è quello a cui si può tornare
	QString before;
	const QString id = obsprofile::current().keyId;
	{
		std::lock_guard<std::mutex> lk(mtx);
		for (const Entry &e : list)
			if (!id.isEmpty() && e.twitchId == id && e.uid != uid)
				before = e.uid;
	}
	ensureProfile(uid, before, done);
}

void askBeforeLive(QWidget *, std::function<void()> go)
{
	const Problem p = problem();
	if (p.kind == Problem::None) {
		go();
		return;
	}
	if (p.kind == Problem::NotConnected) {
		fix();
		return;
	}
	if (liveWin) {
		show(liveWin);
		return;
	}
	auto *d = window("Prime Broadcaster", 480);
	liveWin = d;
	auto *body = new QVBoxLayout();
	body->setContentsMargins(20, 18, 20, 20);
	body->setSpacing(12);
	body->addWidget(heading(TR("Stai per andare in live su %1").arg(p.obs)));
	body->addWidget(para(TR("In Prime Broadcaster sei entrato con %1. Su quale canale vuoi andare in live?").arg(p.me)));
	auto *v = new QVBoxLayout();
	v->setSpacing(8);
	auto *mine = wide(TR("Vai in live su %1").arg(p.me), 40,
			  "border: 0; border-radius: 8px; background: #FFC83D; color: #14110A; font-size: 13px; font-weight: 700;");
	auto *other = wide(TR("Vai in live su %1").arg(p.obs), 38,
			   "border: 1px solid #3A3D4A; border-radius: 8px; background: #272A34; color: #E6E7EE; font-size: 13px;");
	auto *no = wide(TR("Annulla"), 34, "border: 0; background: transparent; color: #A9ABB8; font-size: 13px;");
	v->addWidget(mine);
	v->addWidget(other);
	v->addWidget(no);
	body->addSpacing(4);
	body->addLayout(v);
	static_cast<QVBoxLayout *>(d->layout())->addLayout(body);
	QObject::connect(no, &QPushButton::clicked, d, &QDialog::close);
	QObject::connect(other, &QPushButton::clicked, d, [d, go]() {
		d->close();
		go();
	});
	QObject::connect(mine, &QPushButton::clicked, d, [d, go]() {
		d->close();
		fix([go](bool ok) {
			// OBS ha appena ricaricato servizio e uscite: un attimo e poi si parte, solo se il canale è quello giusto
			if (ok)
				QTimer::singleShot(1500, qApp, [go]() {
					if (problem().kind == Problem::None && !obs_frontend_streaming_active())
						go();
				});
		});
	});
	show(d);
}

} // namespace accounts
