#include "obsprofile.hpp"
#include "safe_file.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <plugin-support.h>
#include <util/config-file.h>

#include <QAction>
#include <QApplication>
#include <QDialog>
#include <QDir>
#include <QDockWidget>
#include <QFile>
#include <QJsonDocument>
#include <QJsonObject>
#include <QListWidget>
#include <QMainWindow>
#include <QPointer>
#include <QRegularExpression>
#include <QSet>
#include <QStackedWidget>
#include <QTimer>

namespace obsprofile {

namespace {

const char *MARK = "PrimeBroadcaster"; // la nostra sezione dentro basic.ini del profilo

// Creazione in corso: OBS fa la cartella vuota, avvisa e solo dopo la apre. In quel momento ci mettiamo i file.
struct Pending {
	bool on = false;
	bool filled = false;
	QString parent;
	QString source;
	QString owner;
	QString platform;
	QSet<QString> before;
} pending;

int ours = 0;
QByteArray savedLayout;

struct Ours {
	Ours() { ours++; }
	~Ours() { ours--; }
};

QMainWindow *mainWindow()
{
	return static_cast<QMainWindow *>(obs_frontend_get_main_window());
}

QString take(char *s)
{
	QString r = QString::fromUtf8(s ? s : "");
	bfree(s);
	return r;
}

QByteArray readFile(const QString &path)
{
	QFile f(path);
	return f.open(QIODevice::ReadOnly) ? f.readAll() : QByteArray();
}

QSet<QString> folders(const QString &parent)
{
	const QStringList l = QDir(parent).entryList(QDir::Dirs | QDir::NoDotAndDotDot);
	return QSet<QString>(l.begin(), l.end());
}

QString keyId(const QString &key)
{
	// le chiavi di Twitch sono live_<numero del canale>_<segreto>
	static const QRegularExpression re("^live_(\\d+)_");
	return re.match(key).captured(1);
}

void readService(Info &i, const QString &type, const QString &service, const QString &server, const QString &key)
{
	const QString s = (service + " " + server).toLower();
	i.service = type == "rtmp_common" ? (s.contains("twitch") ? "twitch" : s.contains("youtube") ? "youtube" : "custom") : "custom";
	i.hasKey = !key.isEmpty();
	i.keyId = keyId(key);
}

Info fromDisk(const QString &dir)
{
	Info i;
	const QByteArray ini = readFile(dir + "/basic.ini");
	if (ini.isEmpty())
		return i;
	i.path = dir;
	i.name = iniValue(ini, "General", "Name");
	if (i.name.isEmpty())
		i.name = QDir(dir).dirName();
	i.authType = iniValue(ini, "Auth", "Type");
	if (i.authType == "Twitch")
		i.channel = iniValue(ini, "Twitch", "Name").toLower();
	i.owner = iniValue(ini, MARK, "Account");
	const QJsonObject o = QJsonDocument::fromJson(readFile(dir + "/service.json")).object();
	const QJsonObject s = o.value("settings").toObject();
	readService(i, o.value("type").toString(), s.value("service").toString(), s.value("server").toString(),
		    s.value("key").toString());
	return i;
}

bool fill(const QString &target)
{
	const QDir src(pending.source);
	for (const QFileInfo &fi : src.entryInfoList(QDir::Files)) {
		const QString n = fi.fileName();
		if (n == "basic.ini" || n == "service.json" || n.endsWith(".bak") || n.endsWith(".tmp"))
			continue;
		QFile::copy(fi.filePath(), target + "/" + n);
	}
	const QByteArray ini = cleanIni(readFile(pending.source + "/basic.ini"), pending.owner);
	const QByteArray svc = cleanService(readFile(pending.source + "/service.json"), pending.platform);
	return pbSaveFile(target + "/basic.ini", ini) && pbSaveFile(target + "/service.json", svc);
}

void onEvent(enum obs_frontend_event event, void *)
{
	if (event != OBS_FRONTEND_EVENT_PROFILE_LIST_CHANGED || !pending.on || pending.filled)
		return;
	const QSet<QString> fresh = folders(pending.parent) - pending.before;
	if (fresh.size() != 1)
		return;
	pending.filled = fill(pending.parent + "/" + *fresh.begin());
}

} // namespace

// ---- file ----

QString iniValue(const QByteArray &ini, const QString &section, const QString &key)
{
	QString cur;
	for (QString line : QString::fromUtf8(ini).split('\n')) {
		line = line.trimmed();
		if (line.startsWith('[') && line.endsWith(']')) {
			cur = line.mid(1, line.size() - 2);
			continue;
		}
		if (cur != section)
			continue;
		const int eq = line.indexOf('=');
		if (eq > 0 && line.left(eq).trimmed() == key)
			return line.mid(eq + 1).trimmed();
	}
	return QString();
}

QByteArray iniSet(const QByteArray &ini, const QString &section, const QString &key, const QString &value)
{
	QStringList out;
	QString cur;
	bool done = false;
	const QString entry = key + "=" + value;
	QStringList lines = QString::fromUtf8(ini).split('\n');
	while (!lines.isEmpty() && lines.last().trimmed().isEmpty())
		lines.removeLast();
	for (const QString &raw : lines) {
		const QString line = raw.trimmed();
		if (line.startsWith('[') && line.endsWith(']')) {
			if (cur == section && !done) {
				while (!out.isEmpty() && out.last().trimmed().isEmpty())
					out.removeLast();
				out << entry << QString();
				done = true;
			}
			cur = line.mid(1, line.size() - 2);
		} else if (cur == section) {
			const int eq = line.indexOf('=');
			if (eq > 0 && line.left(eq).trimmed() == key) {
				if (!done)
					out << entry;
				done = true;
				continue;
			}
		}
		out << line;
	}
	if (!done) {
		if (cur != section)
			out << QString() << "[" + section + "]";
		out << entry;
	}
	return (out.join('\n') + "\n").toUtf8();
}

// Via l'accesso di qualunque piattaforma e i cookie dei pannelli. Restano video, audio, uscita, scorciatoie e la
// posizione dei pannelli.
QByteArray cleanIni(const QByteArray &ini, const QString &owner)
{
	static const QSet<QString> secrets{"RefreshToken", "Token", "ExpireTime", "ScopeVer", "UUID", "ChannelName", "ChannelId"};
	QStringList out;
	QString cur;
	for (const QString &raw : QString::fromUtf8(ini).split('\n')) {
		const QString line = raw.trimmed();
		if (line.startsWith('[') && line.endsWith(']'))
			cur = line.mid(1, line.size() - 2);
		else if (const int eq = line.indexOf('='); eq > 0) {
			const QString key = line.left(eq).trimmed();
			if (secrets.contains(key) || (cur == "Auth" && key == "Type") || (cur == "Panels" && key == "CookieId") ||
			    (key == "Name" && (cur == "Twitch" || cur == "Restream" || cur.startsWith("YouTube"))) ||
			    (cur == "General" && key == "Name")) // il nome del profilo lo scrive OBS
				continue;
		}
		out << line;
	}
	return iniSet(out.join('\n').toUtf8(), MARK, "Account", owner);
}

QByteArray cleanService(const QByteArray &json, const QString &platform)
{
	QJsonObject o = QJsonDocument::fromJson(json).object();
	QJsonObject s = o.value("settings").toObject();
	const QString type = o.value("type").toString();
	const QString name = s.value("service").toString();
	const bool same = type == "rtmp_common" && ((platform == "twitch" && name == "Twitch") ||
						    (platform == "youtube" && name.startsWith("YouTube")));
	if (same) {
		for (const char *k : {"key", "username", "password", "use_auth", "bwtest", "bearer_token", "stream_id"})
			s.remove(k);
	} else if (platform == "twitch") {
		s = QJsonObject{{"service", "Twitch"}, {"server", "auto"}};
	} else if (platform == "youtube") {
		s = QJsonObject{{"service", "YouTube - RTMPS"}, {"server", "rtmps://a.rtmps.youtube.com:443/live2"}};
	} else {
		s = QJsonObject{{"server", ""}, {"key", ""}, {"use_auth", false}};
	}
	o = QJsonObject{{"type", platform == "twitch" || platform == "youtube" ? "rtmp_common" : "rtmp_custom"}, {"settings", s}};
	return QJsonDocument(o).toJson(QJsonDocument::Compact);
}

// ---- OBS ----

void init()
{
	obs_frontend_add_event_callback(onEvent, nullptr);
}

Info current()
{
	const QString path = take(obs_frontend_get_current_profile_path());
	Info i;
	if (path.isEmpty())
		return i;
	i.path = path;
	i.name = take(obs_frontend_get_current_profile());
	if (config_t *c = obs_frontend_get_profile_config()) {
		const char *owner = config_get_string(c, MARK, "Account");
		i.owner = QString::fromUtf8(owner ? owner : "");
		// OBS scrive l'accesso nel file solo quando si chiude o cambia profilo: per quello in uso fanno fede
		// i pannelli e la chiave
		if (twitchPanels()) {
			i.authType = "Twitch";
			const char *n = config_get_string(c, "Twitch", "Name");
			i.channel = QString::fromUtf8(n ? n : "").toLower();
		}
	}
	if (obs_service_t *svc = obs_frontend_get_streaming_service()) {
		obs_data_t *st = obs_service_get_settings(svc);
		readService(i, QString::fromUtf8(obs_service_get_type(svc)), QString::fromUtf8(obs_data_get_string(st, "service")),
			    QString::fromUtf8(obs_data_get_string(st, "server")), QString::fromUtf8(obs_data_get_string(st, "key")));
		obs_data_release(st);
	}
	return i;
}

std::vector<Info> all()
{
	std::vector<Info> list;
	const Info now = current();
	if (!now.valid())
		return list;
	list.push_back(now);
	QDir parent(now.path);
	parent.cdUp();
	const QString mine = QDir(now.path).dirName();
	for (const QString &d : folders(parent.path())) {
		if (d == mine)
			continue;
		Info i = fromDisk(parent.filePath(d));
		if (i.valid())
			list.push_back(i);
	}
	return list;
}

void setOwner(const QString &uid)
{
	config_t *c = obs_frontend_get_profile_config();
	if (!c)
		return;
	config_set_string(c, MARK, "Account", uid.toUtf8().constData());
	config_save_safe(c, "tmp", nullptr);
}

bool busy()
{
	return obs_frontend_streaming_active() || obs_frontend_recording_active() || obs_frontend_replay_buffer_active() ||
	       obs_frontend_virtualcam_active();
}

bool switching()
{
	return ours > 0;
}

bool create(const QString &name, const QString &owner, const QString &platform, QString &err)
{
	Ours guard;
	const Info from = current();
	if (!from.valid() || busy()) {
		err = "OBS occupato";
		return false;
	}
	keepLayout();
	if (config_t *c = obs_frontend_get_profile_config())
		config_save_safe(c, "tmp", nullptr); // si copia dal disco: prima ci va tutto quello che è in memoria
	QDir parent(from.path);
	parent.cdUp();
	pending = Pending();
	pending.parent = parent.path();
	pending.source = from.path;
	pending.owner = owner;
	pending.platform = platform;
	pending.before = folders(pending.parent);
	pending.on = true;
#if LIBOBS_API_MAJOR_VER >= 31
	// OBS qui spegne la spunta «mostra la configurazione guidata» della sua finestra: si rimette com'era
	config_t *user = obs_frontend_get_user_config();
	const bool wizard = user ? config_get_bool(user, "Basic", "ConfigOnNewProfile") : true;
#endif
	obs_frontend_create_profile(name.toUtf8().constData());
#if LIBOBS_API_MAJOR_VER >= 31
	if (user)
		config_set_bool(user, "Basic", "ConfigOnNewProfile", wizard);
#endif
	const bool filled = pending.filled;
	pending = Pending();
	Info now = current();
	if (now.name != name) {
		err = "OBS non ha creato il profilo";
		obs_log(LOG_WARNING, "profili: «%s» non creato", name.toUtf8().constData());
		return false;
	}
	if (!filled || now.owner != owner) {
		// Una versione di OBS che fa le cose in un altro ordine: si torna indietro, si mettono i file e si rientra
		obs_log(LOG_WARNING, "profili: file messi dopo la creazione");
		const QString path = now.path;
		obs_frontend_set_current_profile(from.name.toUtf8().constData());
		if (current().name != from.name) {
			err = "OBS non cambia profilo";
			return false;
		}
		pending.source = from.path;
		pending.owner = owner;
		pending.platform = platform;
		const bool ok = fill(path);
		pending = Pending();
		// il nome lo scrive OBS solo quando attiva il profilo
		pbSaveFile(path + "/basic.ini", iniSet(readFile(path + "/basic.ini"), "General", "Name", name));
		if (ok)
			obs_frontend_set_current_profile(name.toUtf8().constData());
		now = current();
		if (now.name != name || now.owner != owner) {
			err = "profilo non pronto";
			return false;
		}
	}
	obs_log(LOG_INFO, "profili: creato «%s» da «%s»", name.toUtf8().constData(), from.name.toUtf8().constData());
	return true;
}

bool activate(const QString &name, QString &err)
{
	Ours guard;
	const Info from = current();
	if (from.name == name)
		return true;
	if (busy()) {
		err = "OBS occupato";
		return false;
	}
	keepLayout();
	// OBS rimette i pannelli dove stavano l'ultima volta che si è usato quel profilo: gli diciamo dove stanno adesso
	if (!savedLayout.isEmpty()) {
		for (const Info &i : all()) {
			if (i.name != name || i.authType != "Twitch")
				continue;
			const QString file = i.path + "/basic.ini";
			pbSaveFile(file, iniSet(readFile(file), "Twitch", "DockState", QString::fromLatin1(savedLayout.toBase64())));
		}
	}
	obs_frontend_set_current_profile(name.toUtf8().constData());
	if (current().name != name) {
		err = "OBS non ha cambiato profilo";
		obs_log(LOG_WARNING, "profili: «%s» non attivato", name.toUtf8().constData());
		return false;
	}
	obs_log(LOG_INFO, "profili: da «%s» a «%s»", from.name.toUtf8().constData(), name.toUtf8().constData());
	return true;
}

void remove(const QString &name)
{
	if (current().name != name)
		obs_frontend_delete_profile(name.toUtf8().constData());
}

void setCustomServer(const QString &server, const QString &key)
{
	obs_data_t *s = obs_data_create();
	obs_data_set_string(s, "server", server.toUtf8().constData());
	obs_data_set_string(s, "key", key.toUtf8().constData());
	obs_service_t *svc = obs_service_create("rtmp_custom", "default_service", s, nullptr);
	obs_data_release(s);
	if (!svc)
		return;
	obs_frontend_set_streaming_service(svc);
	obs_frontend_save_streaming_service();
	obs_service_release(svc);
}

bool twitchPanels()
{
	QMainWindow *w = mainWindow();
	return w && w->findChild<QDockWidget *>("twitchChat");
}

void keepLayout()
{
	// senza i pannelli di Twitch aperti non si sa dove li vuole: resta l'ultima posizione buona
	QMainWindow *w = mainWindow();
	if (w && w->findChild<QDockWidget *>("twitchInfo"))
		savedLayout = w->saveState();
}

void restoreLayoutLater()
{
	QMainWindow *w = mainWindow();
	if (!w || savedLayout.isEmpty())
		return;
	auto *t = new QTimer(w);
	auto *left = new int(120); // un minuto: Twitch carica i pannelli uno dopo l'altro
	QObject::connect(t, &QObject::destroyed, [left]() { delete left; });
	QObject::connect(t, &QTimer::timeout, w, [w, t, left]() {
		if (w->findChild<QDockWidget *>("twitchInfo")) {
			t->stop();
			t->deleteLater();
			QTimer::singleShot(600, w, [w]() { w->restoreState(savedLayout); });
		} else if (--*left <= 0) {
			t->stop();
			t->deleteLater();
		}
	});
	t->start(500);
}

void openStreamSettings()
{
	QMainWindow *w = mainWindow();
	QAction *a = w ? w->findChild<QAction *>("action_Settings") : nullptr;
	if (!a)
		return;
	auto *t = new QTimer(w);
	auto *left = new int(100);
	QObject::connect(t, &QObject::destroyed, [left]() { delete left; });
	QObject::connect(t, &QTimer::timeout, w, [t, left]() {
		bool found = false;
		for (QWidget *top : QApplication::topLevelWidgets()) {
			if (top->objectName() != "OBSBasicSettings" || !top->isVisible())
				continue;
			auto *list = top->findChild<QListWidget *>("listWidget");
			auto *pages = top->findChild<QStackedWidget *>("settingsPages");
			QWidget *page = top->findChild<QWidget *>("connectAccount");
			// si risale dal tasto «collega» fino alla sua pagina: il numero della pagina cambia tra le versioni di OBS
			while (page && page->parentWidget() && page->parentWidget() != pages)
				page = page->parentWidget();
			const int row = pages && page ? pages->indexOf(page) : -1;
			if (list && row >= 0)
				list->setCurrentRow(row);
			found = true;
		}
		if (found || --*left <= 0) {
			t->stop();
			t->deleteLater();
		}
	});
	t->start(50);
	QTimer::singleShot(0, w, [a]() { a->trigger(); });
}

static QString obsText(const char *key, const char *fallback)
{
	const char *s = obs_frontend_get_locale_string(key);
	const QString t = QString::fromUtf8(s ? s : "");
	return t.isEmpty() || t.startsWith("Basic.") ? QString::fromUtf8(fallback) : t;
}

QString connectButtonText()
{
	return obsText("Basic.AutoConfig.StreamPage.ConnectAccount", "Connetti account");
}

QString disconnectButtonText()
{
	return obsText("Basic.AutoConfig.StreamPage.DisconnectAccount", "Disconnetti account");
}

} // namespace obsprofile
