#include "vod.hpp"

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
#include <QVBoxLayout>

namespace vod {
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

void notReady(QWidget *w)
{
	QMessageBox::information(w, QString::fromUtf8("Cloud"),
				 QString::fromUtf8("Il collegamento con questo servizio arriva a breve."));
}

} // namespace

QWidget *section(QWidget *parent)
{
	auto *box = new QGroupBox(QString::fromUtf8("VOD nel cloud"), parent);
	auto *lay = new QVBoxLayout(box);
	QJsonObject st = load();

	auto *hint = new QLabel(QString::fromUtf8(
		"Le registrazioni vanno nel cloud che scegli. Dopo il caricamento restano sul PC ancora 3 giorni, poi "
		"si cancellano da sole per liberare spazio."));
	hint->setWordWrap(true);
	hint->setStyleSheet("color: #8a8d9a;");
	lay->addWidget(hint);

	// Dove salvare: un tasto per servizio, con il suo logo
	auto *where = new QLabel(QString::fromUtf8("<b>Dove salvare</b>"));
	lay->addWidget(where);
	QString chosen = st.value("service").toString();
	for (const Service &s : SERVICES) {
		auto *row = new QHBoxLayout();
		auto *b = new QPushButton(serviceIcon(s.icon), QString::fromUtf8(s.label));
		b->setIconSize(QSize(20, 20));
		b->setStyleSheet("QPushButton { text-align: left; padding: 7px 10px; }");
		auto *state = new QLabel(QString::fromUtf8("Non collegato"));
		state->setStyleSheet("color: #8a8d9a;");
		row->addWidget(b, 1);
		row->addWidget(state);
		lay->addLayout(row);
		QPointer<QGroupBox> guard(box);
		QObject::connect(b, &QPushButton::clicked, box, [guard]() { notReady(guard); });
	}

	auto *ask = new QCheckBox(QString::fromUtf8("Quando avvio la registrazione, chiedimi se salvarla nel cloud"));
	ask->setChecked(st.value("ask").toBool(true));
	QObject::connect(ask, &QCheckBox::toggled, box, [](bool on) {
		QJsonObject o = load();
		o["ask"] = on;
		save(o);
	});
	lay->addWidget(ask);

	// Elenco delle registrazioni: spunta verde se è nel cloud, X rossa se no
	auto *listTitle = new QLabel(QString::fromUtf8("<b>Registrazioni</b>"));
	lay->addWidget(listTitle);
	QDir dir(recordFolder());
	QFileInfoList files = dir.entryInfoList({"*.mkv", "*.mp4", "*.mov", "*.flv", "*.ts"}, QDir::Files, QDir::Time);
	QJsonObject uploaded = st.value("uploaded").toObject();
	int shown = 0;
	for (const QFileInfo &fi : files) {
		if (++shown > 15)
			break;
		bool ok = uploaded.contains(fi.fileName());
		auto *row = new QHBoxLayout();
		auto *mark = new QLabel(QString::fromUtf8(ok ? "✓" : "✕"));
		mark->setStyleSheet(ok ? "color: #3cdc8c; font-weight: bold; font-size: 15px;"
				       : "color: #ff5a6e; font-weight: bold; font-size: 15px;");
		mark->setFixedWidth(18);
		auto *name = new QLabel(QString("%1  <span style='color:#8a8d9a'>%2 · %3 GB</span>")
						.arg(fi.fileName().toHtmlEscaped(),
						     fi.lastModified().toString("dd/MM HH:mm"),
						     QString::number(fi.size() / 1e9, 'f', 1)));
		row->addWidget(mark);
		row->addWidget(name, 1);
		if (!ok) {
			auto *up = new QPushButton(QString::fromUtf8("Carica VOD"));
			QPointer<QGroupBox> guard(box);
			QObject::connect(up, &QPushButton::clicked, box, [guard]() { notReady(guard); });
			row->addWidget(up);
		}
		lay->addLayout(row);
	}
	if (files.isEmpty()) {
		auto *none = new QLabel(QString::fromUtf8("Nessuna registrazione nella cartella di OBS."));
		none->setStyleSheet("color: #8a8d9a;");
		lay->addWidget(none);
	}
	return box;
}

void onRecordingStarted()
{
	QJsonObject st = load();
	if (!st.value("ask").toBool(true))
		return;
	auto *main = static_cast<QWidget *>(obs_frontend_get_main_window());
	auto r = QMessageBox::question(main, QString::fromUtf8("Prime Broadcaster"),
				       QString::fromUtf8("Vuoi salvare questa registrazione (VOD) nel cloud?"));
	st["pending"] = r == QMessageBox::Yes; // a fine registrazione si carica (quando i servizi sono collegati)
	save(st);
}

void onRecordingStopped()
{
	QJsonObject st = load();
	if (!st.value("pending").toBool())
		return;
	char *last = obs_frontend_get_last_recording();
	QString file = QString::fromUtf8(last ? last : "");
	bfree(last);
	QJsonObject queue = st.value("queue").toObject();
	if (!file.isEmpty())
		queue[QFileInfo(file).fileName()] = file; // in coda: si carica appena c'è un servizio collegato
	st["queue"] = queue;
	st["pending"] = false;
	save(st);
}

void cleanup()
{
	QJsonObject st = load();
	QJsonObject uploaded = st.value("uploaded").toObject();
	qint64 now = QDateTime::currentSecsSinceEpoch();
	QDir dir(recordFolder());
	bool changed = false;
	for (auto it = uploaded.begin(); it != uploaded.end(); ++it) {
		QJsonObject u = it.value().toObject();
		if (u.value("deleted").toBool())
			continue;
		if (now - (qint64)u.value("at").toDouble() >= 3 * 24 * 3600) {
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
