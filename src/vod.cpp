#include "i18n.hpp"
#include "vod.hpp"
#include "vod_cloud.hpp"
#include "twitch.hpp"
#include <thread>
#include <QApplication>

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <util/config-file.h>

#include <QCheckBox>
#include <QDateTime>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QGroupBox>
#include <QHBoxLayout>
#include <QIcon>
#include <QJsonDocument>
#include <QJsonObject>
#include <QLabel>
#include <QMessageBox>
#include <QPointer>
#include <QPushButton>
#include <QProgressBar>
#include <QMap>
#include <QDesktopServices>
#include <QUrl>
#include <QTimer>
#include <QVBoxLayout>

namespace vod {
QString recordingTitle(const QString &fileName);
void refreshList(bool force);
namespace {

QString stateFile()
{
	char *p = obs_module_config_path("vod.json");
	QString s = QString::fromUtf8(p);
	bfree(p);
	return s;
}

QJsonObject load()
{
	QFile f(stateFile());
	if (!f.open(QIODevice::ReadOnly))
		return {};
	return QJsonDocument::fromJson(f.readAll()).object();
}

void save(const QJsonObject &o)
{
	QDir().mkpath(QFileInfo(stateFile()).absolutePath());
	QFile f(stateFile());
	if (f.open(QIODevice::WriteOnly))
		f.write(QJsonDocument(o).toJson());
}

// Cartella delle registrazioni di OBS (modalità semplice o avanzata)
QString recordFolder()
{
	config_t *cfg = obs_frontend_get_profile_config();
	if (!cfg)
		return {};
	QString mode = QString::fromUtf8(config_get_string(cfg, "Output", "Mode"));
	const char *p = mode == "Advanced" ? config_get_string(cfg, "AdvOut", "RecFilePath")
					   : config_get_string(cfg, "SimpleOutput", "FilePath");
	return QString::fromUtf8(p ? p : "");
}

QIcon serviceIcon(const char *name)
{
	char *p = obs_module_file((QString("cloud/") + name + ".png").toUtf8().constData());
	QIcon i = p ? QIcon(QString::fromUtf8(p)) : QIcon();
	bfree(p);
	return i;
}

struct Service {
	const char *id, *icon, *label;
};
const Service SERVICES[] = {{"gdrive", "googledrive", "Google Drive"},
			    {"onedrive", "onedrive", "OneDrive"},
			    {"dropbox", "dropbox", "Dropbox"},
			    {"youtube", "youtube", "YouTube"}};

// Servizio dove vanno i VOD: quello scelto per ultimo, se è ancora collegato
QString destination()
{
	QString s = load().value("service").toString();
	if (!s.isEmpty() && vodcloud::linked(s))
		return s;
	for (const char *id : {"gdrive", "youtube", "dropbox"})
		if (vodcloud::linked(id))
			return id;
	return {};
}

// Caricamenti in corso (anche quelli partiti da soli): percorso -> {inviati, totale}. Solo thread dell'interfaccia.
QMap<QString, QPair<qint64, qint64>> &active()
{
	static QMap<QString, QPair<qint64, qint64>> m;
	return m;
}

// Carica un file nel servizio scelto (in un thread), aggiornando il tasto con la percentuale
void startUpload(const QString &path, QPointer<QPushButton> btn)
{
	QString dest = destination();
	if (active().contains(path))
		return; // sta già caricando
	if (dest.isEmpty()) {
		QMessageBox::information(btn ? btn->window() : nullptr, QString::fromUtf8("Cloud"),
					 TR("Collega prima un servizio (Google Drive, YouTube o Dropbox)."));
		return;
	}
	active()[path] = {0, QFileInfo(path).size()};
	if (btn) {
		btn->setEnabled(false);
		btn->setText(TR("Carico… 0%"));
		if (auto *bar = qobject_cast<QProgressBar *>(btn->property("bar").value<QObject *>())) {
			bar->setValue(0);
			bar->show();
		}
	}
	std::thread([path, dest, btn]() {
		auto fileId = std::make_shared<QString>();
		QString title = recordingTitle(QFileInfo(path).fileName());
		QString err = vodcloud::upload(dest, path, [path, btn](qint64 done, qint64 total) {
			int per = total ? (int)(done * 1000 / total) : 0;
			QMetaObject::invokeMethod(qApp, [path, btn, per, done, total]() {
				if (active().contains(path))
					active()[path] = {done, total};
				if (!btn)
					return;
				btn->setText(TR("Carico… %1%").arg(per / 10));
				if (auto *bar = qobject_cast<QProgressBar *>(btn->property("bar").value<QObject *>())) {
					bar->setValue(per);
					bar->setToolTip(TR("%1 / %2 MB").arg(done >> 20).arg(total >> 20));
				}
			});
		}, fileId.get(), title);
		QMetaObject::invokeMethod(qApp, [path, dest, err, btn, fileId]() {
			active().remove(path);
			if (btn)
				if (auto *bar = qobject_cast<QProgressBar *>(btn->property("bar").value<QObject *>()))
					bar->setVisible(err.isEmpty() ? false : false);
			if (err.isEmpty()) {
				QJsonObject st = load();
				QJsonObject up = st.value("uploaded").toObject();
				up[QFileInfo(path).fileName()] = QJsonObject{{"at", (double)QDateTime::currentSecsSinceEpoch()}, {"service", dest}, {"id", *fileId},
					{"remove", st.value("uploaded").toObject().value(QFileInfo(path).fileName()).toObject().value("remove").toBool()}};
				st["uploaded"] = up;
				QJsonObject q = st.value("queue").toObject();
				q.remove(QFileInfo(path).fileName());
				st["queue"] = q;
				save(st);
				if (btn) {
					btn->setText(TR("✓ Caricato"));
					btn->setStyleSheet("color: #3cdc8c;");
				}
				refreshList(true); // diventa subito verde (anche se prima era «cancellato dal cloud»)
			} else if (btn) {
				btn->setEnabled(true);
				btn->setText(TR("Riprova"));
				btn->setToolTip(err);
				QMessageBox::warning(btn->window(), QString::fromUtf8("Cloud"),
						     TR("Caricamento non riuscito: %1").arg(err));
			}
		});
	}).detach();
}

} // namespace

void verifyCloud();

// Elenco delle registrazioni (si rifà quando cambia qualcosa: caricamento finito, controllo del cloud)
QPointer<QWidget> g_listHost;
QString g_listSig;

// Una registrazione sul PC: i dati si leggono dal disco in un altro thread (su un disco lento o addormentato
// ci vogliono secondi, e la finestra di OBS restava bloccata)
struct Rec {
	QString name, path;
	qint64 size;
	QDateTime when;
};

QList<Rec> readRecordings(const QString &folder)
{
	QList<Rec> out;
	if (folder.isEmpty())
		return out;
	for (const QFileInfo &fi : QDir(folder).entryInfoList({"*.mkv", "*.mp4", "*.mov", "*.flv", "*.ts"}, QDir::Files, QDir::Time))
		out << Rec{fi.fileName(), fi.absoluteFilePath(), fi.size(), fi.lastModified()};
	return out;
}

QString listSignature(const QList<Rec> &files)
{
	QStringList names;
	for (const Rec &r : files)
		names << r.name + QString::number(r.size);
	QJsonObject st = load();
	QJsonObject up = st.value("uploaded").toObject();
	for (auto it = up.begin(); it != up.end(); ++it) {
		QJsonObject u = it.value().toObject();
		u.remove("check"); // l'ora dell'ultimo controllo non conta
		u.remove("verified");
		it.value() = u;
	}
	return names.join("|") + QJsonDocument(up).toJson(QJsonDocument::Compact) +
	       QJsonDocument(st.value("titles").toObject()).toJson(QJsonDocument::Compact);
}

void fillList(QWidget *host, QVBoxLayout *lay, const QList<Rec> &files)
{
	QJsonObject st = load();
	// Elenco delle registrazioni: spunta verde se è nel cloud, X rossa se no
	auto *listTitle = new QLabel(TR("<b>Registrazioni</b>"));
	lay->addWidget(listTitle);
	QJsonObject uploaded = st.value("uploaded").toObject();
	int shown = 0;
	for (const Rec &fi : files) {
		if (++shown > 15)
			break;
		QJsonObject info = uploaded.value(fi.name).toObject();
		bool gone = info.value("gone").toBool(); // caricato, ma poi cancellato dal cloud
		bool ok = uploaded.contains(fi.name) && !gone;
		auto *row = new QHBoxLayout();
		auto *mark = new QLabel(QString::fromUtf8(ok ? "✓" : gone ? "●" : "✕"));
		mark->setStyleSheet(ok     ? "color: #3cdc8c; font-weight: bold; font-size: 15px;"
				    : gone ? "color: #FFC83D; font-weight: bold; font-size: 15px;"
					   : "color: #ff5a6e; font-weight: bold; font-size: 15px;");
		if (gone)
			mark->setToolTip(TR("Il file è stato cancellato dal cloud"));
		else if (info.contains("check"))
			mark->setToolTip(TR("Ultimo controllo: ") + info.value("check").toString());
		mark->setFixedWidth(18);
		QString when;
		if (ok && !info.value("remove").toBool())
			when = TR(" · <span style='color:#3cdc8c'>nel cloud, resta anche sul PC</span>");
		else if (ok) {
			// il giorno in cui verrà tolto dal PC (3 giorni dopo il caricamento)
			QDateTime del = QDateTime::fromSecsSinceEpoch((qint64)info.value("at").toDouble() + 3 * 24 * 3600);
			when = TR(" · <span style='color:#3cdc8c'>nel cloud, si cancella dal PC il %1</span>").arg(del.toString("dd/MM HH:mm"));
		} else if (gone)
			when = TR(" · <span style='color:#FFC83D'>il file è stato cancellato dal cloud</span>");
		// col titolo della live (se c'è) è più facile riconoscerla; sotto, piccolo, il nome del file
		QString recTitle = recordingTitle(fi.name);
		QString shown = recTitle.isEmpty() ? fi.name.toHtmlEscaped()
						   : "<b>" + recTitle.toHtmlEscaped() + "</b><br><span style='color:#6f7285;font-size:11px'>" +
							     fi.name.toHtmlEscaped() + "</span>";
		auto *name = new QLabel(QString("%1  <span style='color:#8a8d9a'>%2 · %3 GB</span>%4")
						.arg(shown,
						     fi.when.toString("dd/MM HH:mm"),
						     QString::number(fi.size / 1e9, 'f', 1), when));
		name->setWordWrap(true);
		row->addWidget(mark);
		// nome con sotto la barra del caricamento (compare solo mentre carica)
		auto *col = new QVBoxLayout();
		col->setSpacing(3);
		col->addWidget(name);
		auto *bar = new QProgressBar();
		bar->setRange(0, 1000);
		bar->setTextVisible(false);
		bar->setFixedHeight(6);
		bar->setStyleSheet("QProgressBar { background: #2a2c36; border: none; border-radius: 3px; }"
				   "QProgressBar::chunk { background: #FFC83D; border-radius: 3px; }");
		bar->hide();
		col->addWidget(bar);
		row->addLayout(col, 1);
		if (ok) {
			// Sicurezza: di base dal PC non si cancella niente; la spunta va messa apposta
			auto *keep = new QCheckBox(TR("Cancella dal PC dopo 3 giorni"));
			keep->setToolTip(TR("Toglie la registrazione dal PC 3 giorni dopo il caricamento, "
							   "solo se nel cloud c'è davvero"));
			keep->setChecked(info.value("remove").toBool());
			QString fname = fi.name;
			QPointer<QLabel> nameGuard(name);
			QObject::connect(keep, &QCheckBox::toggled, host, [fname](bool on) {
				QJsonObject st = load();
				QJsonObject up = st.value("uploaded").toObject();
				QJsonObject u = up.value(fname).toObject();
				u["remove"] = on;
				u.remove("keep");
				up[fname] = u;
				st["uploaded"] = up;
				save(st);
			});
			row->addWidget(keep);
		}
		if (!ok) {
			auto *up = new QPushButton(QString::fromUtf8(gone ? "Ricarica VOD" : "Carica VOD"));
			QString path = fi.path;
			up->setProperty("bar", QVariant::fromValue<QObject *>(bar));
			QPointer<QPushButton> ub(up);
			// se sta già caricando (es. partito da solo a fine registrazione) si vede l'avanzamento
			auto *tick = new QTimer(up);
			QPointer<QProgressBar> pb(bar);
			QObject::connect(tick, &QTimer::timeout, up, [path, ub, pb, tick]() {
				if (!ub || !pb)
					return;
				if (!active().contains(path)) {
					if (pb->isVisible() && ub->isEnabled() == false && load().value("uploaded").toObject().contains(QFileInfo(path).fileName())) {
						pb->hide();
						ub->setText(TR("✓ Caricato"));
						ub->setStyleSheet("color: #3cdc8c;");
					}
					return;
				}
				auto p = active().value(path);
				int per = p.second ? (int)(p.first * 1000 / p.second) : 0;
				pb->show();
				pb->setValue(per);
				pb->setToolTip(TR("%1 / %2 MB").arg(p.first >> 20).arg(p.second >> 20));
				ub->setEnabled(false);
				ub->setText(TR("Carico… %1%").arg(per / 10));
			});
			tick->start(500);
			QObject::connect(up, &QPushButton::clicked, host, [path, ub]() { startUpload(path, ub); });
			row->addWidget(up);
		}
		lay->addLayout(row);
	}
	if (files.isEmpty()) {
		auto *none = new QLabel(TR("Nessuna registrazione nella cartella di OBS."));
		none->setStyleSheet("color: #8a8d9a;");
		lay->addWidget(none);
	}
}

void showList(const QList<Rec> &files, bool force);

void refreshList(bool force)
{
	if (!g_listHost)
		return;
	if (!force && !g_listHost->isVisible())
		return; // pagina chiusa: il disco si lascia in pace
	static bool reading = false, again = false;
	if (reading) {
		again = again || force;
		return;
	}
	reading = true;
	const QString folder = recordFolder();
	std::thread([folder, force]() {
		QList<Rec> files = readRecordings(folder);
		QMetaObject::invokeMethod(qApp, [files, force]() {
			reading = false;
			showList(files, force);
			if (again) {
				again = false;
				refreshList(true);
			}
		});
	}).detach();
}

void showList(const QList<Rec> &files, bool force)
{
	if (!g_listHost)
		return;
	QString sig = listSignature(files);
	if (!force && sig == g_listSig)
		return;
	g_listSig = sig;
	QLayout *l = g_listHost->layout();
	while (QLayoutItem *it = l->takeAt(0)) {
		if (QWidget *w = it->widget())
			w->deleteLater();
		delete it;
	}
	auto *content = new QWidget(g_listHost);
	auto *cl = new QVBoxLayout(content);
	cl->setContentsMargins(0, 0, 0, 0);
	fillList(content, cl, files);
	l->addWidget(content);
}

QWidget *section(QWidget *parent)
{
	verifyCloud(); // aprendo la sezione si ricontrolla cosa c'è nel cloud
	auto *box = new QGroupBox(TR("VOD nel cloud"), parent);
	auto *lay = new QVBoxLayout(box);
	QJsonObject st = load();

	auto *hint = new QLabel(TR(
		"Google Drive o Dropbox collegato qui serve anche per salvare le scene nel cloud: sul tuo Drive trovi la "
		"cartella «Prime Broadcaster» con dentro «VOD» e «Scene».\n"
		"Le registrazioni vanno nel cloud che scegli e restano anche sul PC. Dal PC non si cancella mai niente "
		"da solo: solo se spunti «Cancella dal PC» su una registrazione, quella si toglie dal PC 3 giorni dopo "
		"il caricamento (e solo se nel cloud c'è davvero)."));
	hint->setWordWrap(true);
	hint->setStyleSheet("color: #8a8d9a;");
	lay->addWidget(hint);

	// Dove salvare: un tasto per servizio, con il suo logo
	auto *where = new QLabel(TR("<b>Dove salvare</b>"));
	lay->addWidget(where);
	QString chosen = st.value("service").toString();
	for (const Service &s : SERVICES) {
		auto *row = new QHBoxLayout();
		auto *b = new QPushButton(serviceIcon(s.icon), QString::fromUtf8(s.label));
		b->setIconSize(QSize(20, 20));
		b->setStyleSheet("QPushButton { text-align: left; padding: 7px 10px; }");
		auto *state = new QLabel();
		state->setStyleSheet("color: #8a8d9a;");
		row->addWidget(b, 1);
		row->addWidget(state);
		lay->addLayout(row);
		QString id = QString::fromUtf8(s.id);
		QPointer<QLabel> stGuard(state);
		auto refresh = [id, stGuard]() {
			if (!stGuard)
				return;
			if (id == "onedrive") {
				stGuard->setText(TR("Arriverà in futuro"));
				return;
			}
			bool on = vodcloud::linked(id);
			bool dest = on && destination() == id;
			stGuard->setText(on ? QString::fromUtf8(dest ? "★ Collegato: %1" : "Collegato: %1").arg(vodcloud::accountName(id))
					    : TR("Non collegato"));
			stGuard->setStyleSheet(on ? "color: #3cdc8c;" : "color: #8a8d9a;");
		};
		refresh();
		QPointer<QGroupBox> guard(box);
		QObject::connect(b, &QPushButton::clicked, box, [guard, id, refresh]() {
			if (id == "onedrive") {
				QMessageBox::information(guard, QString::fromUtf8("Cloud"),
							 TR("Il collegamento con OneDrive arriverà in futuro."));
				return;
			}
			if (vodcloud::linked(id)) {
				QMessageBox m(guard);
				m.setWindowTitle(TR("Cloud"));
				m.setText(TR("Cosa vuoi fare con questo account?"));
				auto *use = m.addButton(TR("Salva qui i VOD"), QMessageBox::AcceptRole);
				auto *web = m.addButton(TR("Apri nel browser"), QMessageBox::ActionRole);
				auto *off = m.addButton(TR("Scollega"), QMessageBox::DestructiveRole);
				m.addButton(TR("Annulla"), QMessageBox::RejectRole);
				m.exec();
				QJsonObject st = load();
				if (m.clickedButton() == web) {
					QDesktopServices::openUrl(QUrl(vodcloud::webUrl(id)));
					return;
				}
				if (m.clickedButton() == use)
					st["service"] = id;
				else if (m.clickedButton() == off)
					vodcloud::unlink(id);
				save(st);
				refresh();
				return;
			}
			vodcloud::link(id, [guard, id, refresh](bool ok, QString err) {
				if (ok) {
					QJsonObject st = load();
					st["service"] = id; // l'ultimo collegato diventa quello dove vanno i VOD
					save(st);
				} else if (guard)
					QMessageBox::warning(guard, QString::fromUtf8("Cloud"),
							     TR("Collegamento non riuscito: %1").arg(err));
				refresh();
			});
		});
	}

	auto *ask = new QCheckBox(TR("Quando avvio la registrazione, chiedimi se salvarla nel cloud"));
	ask->setChecked(st.value("ask").toBool(true));
	QObject::connect(ask, &QCheckBox::toggled, box, [](bool on) {
		QJsonObject o = load();
		o["ask"] = on;
		save(o);
	});
	lay->addWidget(ask);

	auto *listHost = new QWidget(box);
	auto *hostLay = new QVBoxLayout(listHost);
	hostLay->setContentsMargins(0, 0, 0, 0);
	lay->addWidget(listHost);
	g_listHost = listHost;
	refreshList(true);
	// ogni 20 secondi si guarda se è cambiato qualcosa (es. caricamento finito, controllo del cloud)
	auto *refresher = new QTimer(listHost);
	QObject::connect(refresher, &QTimer::timeout, listHost, []() { refreshList(false); });
	refresher->start(20000);
	return box;
}

// Nome della registrazione: titolo della live al momento dell'avvio + data (es. «Just Chatting con voi - 17-12-2026»)
QString recordingTitle(const QString &fileName)
{
	return load().value("titles").toObject().value(fileName).toString();
}

void onRecordingStarted()
{
	QString date = QDateTime::currentDateTime().toString("dd-MM-yyyy");
	{
		QJsonObject st = load();
		st["recTitle"] = QString::fromUtf8("Registrazione - ") + date;
		save(st);
	}
	if (Twitch::instance().linked())
		std::thread([date]() {
			Twitch::Channel ch = Twitch::instance().channel();
			QString t = ch.ok ? ch.title.trimmed() : QString();
			// niente caratteri che i Drive e Windows non accettano nei nomi
			static const QString bad = QString::fromUtf8("<>:\"/\\|?*\n\r\t");
			for (QChar c : bad)
				t.replace(c, ' ');
			t = t.simplified().left(150);
			if (t.isEmpty())
				return;
			QMetaObject::invokeMethod(qApp, [t, date]() {
				QJsonObject st = load();
				st["recTitle"] = t + " - " + date;
				save(st);
			});
		}).detach();
	QJsonObject st = load();
	if (!st.value("ask").toBool(true))
		return;
	auto *main = static_cast<QWidget *>(obs_frontend_get_main_window());
	auto r = QMessageBox::question(main, QString::fromUtf8("Prime Broadcaster"),
				       TR("Vuoi salvare questa registrazione (VOD) nel cloud?"));
	st["pending"] = r == QMessageBox::Yes; // a fine registrazione si carica (quando i servizi sono collegati)
	save(st);
}

void onRecordingStopped()
{
	QJsonObject st = load();
	char *last = obs_frontend_get_last_recording();
	QString file = QString::fromUtf8(last ? last : "");
	bfree(last);
	// il nome con titolo e data resta legato a questo file (anche se il VOD non va nel cloud)
	if (!file.isEmpty() && !st.value("recTitle").toString().isEmpty()) {
		QJsonObject titles = st.value("titles").toObject();
		titles[QFileInfo(file).fileName()] = st.value("recTitle").toString();
		st["titles"] = titles;
		st.remove("recTitle");
		save(st);
	}
	if (!st.value("pending").toBool())
		return;
	QJsonObject queue = st.value("queue").toObject();
	if (!file.isEmpty())
		queue[QFileInfo(file).fileName()] = file; // in coda: si carica appena c'è un servizio collegato
	st["queue"] = queue;
	st["pending"] = false;
	save(st);
	if (!file.isEmpty() && !destination().isEmpty())
		startUpload(file, QPointer<QPushButton>()); // si carica subito, in sottofondo
}

void cleanup();

// Controlla che i VOD caricati ci siano ancora nel cloud (in sottofondo); poi fa la pulizia
void verifyCloud()
{
	static bool running = false;
	if (running)
		return;
	running = true;
	const QJsonObject uploaded = load().value("uploaded").toObject();
	std::thread([uploaded]() {
		QMap<QString, int> res;
		QMap<QString, QString> details;
		for (auto it = uploaded.begin(); it != uploaded.end(); ++it) {
			QJsonObject u = it.value().toObject();
			if (u.value("deleted").toBool() || u.value("gone").toBool())
				continue;
			QString service = u.value("service").toString("gdrive");
			QString d;
			res[it.key()] = vodcloud::exists(service, u.value("id").toString(), it.key(), &d);
			details[it.key()] = d;
		}
		QMetaObject::invokeMethod(qApp, [res, details]() {
			running = false;
			QJsonObject st = load();
			QJsonObject up = st.value("uploaded").toObject();
			qint64 now = QDateTime::currentSecsSinceEpoch();
			for (auto it = res.begin(); it != res.end(); ++it) {
				if (!up.contains(it.key()))
					continue;
				QJsonObject u = up.value(it.key()).toObject();
				u["check"] = QDateTime::currentDateTime().toString("dd/MM HH:mm") + " · " +
					     (it.value() == 1 ? "c'è" : it.value() == 0 ? "cancellato" : "non riuscito") + " · " +
					     details.value(it.key());
				up[it.key()] = u;
				if (it.value() < 0)
					continue;
				if (it.value() == 0)
					u["gone"] = true; // cancellato dal cloud: non si toglie più dal PC
				else
					u["verified"] = (double)now;
				up[it.key()] = u;
			}
			st["uploaded"] = up;
			save(st);
			cleanup();
			refreshList(false); // se qualcosa è cambiato, l'elenco si aggiorna da solo
		});
	}).detach();
}

void startVerifyTimer()
{
	static QTimer *t = nullptr;
	if (t)
		return;
	t = new QTimer(qApp);
	QObject::connect(t, &QTimer::timeout, [] { verifyCloud(); });
	t->start(3 * 3600 * 1000); // ogni 3 ore
	QTimer::singleShot(20000, [] { verifyCloud(); }); // e poco dopo l'avvio
}

void cleanup()
{
	startVerifyTimer();
	// i VOD rimasti in coda (es. OBS chiuso durante il caricamento) ripartono da soli
	{
		const QJsonObject q = load().value("queue").toObject();
		if (!destination().isEmpty())
			for (auto it = q.begin(); it != q.end(); ++it)
				if (QFileInfo::exists(it.value().toString()))
					startUpload(it.value().toString(), QPointer<QPushButton>());
	}
	QJsonObject st = load();
	QJsonObject uploaded = st.value("uploaded").toObject();
	qint64 now = QDateTime::currentSecsSinceEpoch();
	QDir dir(recordFolder());
	bool changed = false;
	for (auto it = uploaded.begin(); it != uploaded.end(); ++it) {
		QJsonObject u = it.value().toObject();
		// dal PC si cancella SOLO quello che hai spuntato tu («Cancella dal PC dopo 3 giorni»)
		if (u.value("deleted").toBool() || !u.value("remove").toBool() || u.value("gone").toBool())
			continue;
		if (now - (qint64)u.value("at").toDouble() >= 3 * 24 * 3600 && u.value("verified").toDouble() > now - 6 * 3600) {
			QFile::remove(dir.filePath(it.key()));
			u["deleted"] = true;
			it.value() = u;
			changed = true;
		}
	}
	if (changed) {
		st["uploaded"] = uploaded;
		save(st);
	}
}

} // namespace vod
