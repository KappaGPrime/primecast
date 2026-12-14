#include "reports.hpp"
#include "auth.hpp"
#include "config.hpp"
#include "http.hpp"
#include "twitch.hpp"

#include <obs-module.h>
#include <util/platform.h>

#include <QApplication>
#include <QDateTime>
#include <QDialog>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QSysInfo>
#include <plugin-support.h>
#include <QJsonDocument>
#include <QJsonObject>
#include <QLabel>
#include <QMessageBox>
#include <QPlainTextEdit>
#include <QPushButton>
#include <QPointer>
#include <functional>
#include <QVBoxLayout>

#include <thread>

namespace {
QString obsDir(const char *sub)
{
	char *p = os_get_config_path_ptr(sub);
	QString s = QString::fromUtf8(p ? p : "");
	bfree(p);
	return s;
}

QString stateFile()
{
	char *p = obs_module_config_path("reports.json");
	QString s = QString::fromUtf8(p ? p : "");
	bfree(p);
	return s;
}

QString readTail(const QString &path, int maxBytes)
{
	QFile f(path);
	if (!f.open(QIODevice::ReadOnly))
		return {};
	if (f.size() > maxBytes)
		f.seek(f.size() - maxBytes);
	return QString::fromUtf8(f.readAll());
}

// log di OBS: index 0 = sessione attuale, 1 = sessione prima
QString logFile(int index)
{
	QFileInfoList l = QDir(obsDir("obs-studio/logs")).entryInfoList({"*.txt"}, QDir::Files, QDir::Time);
	return index < l.size() ? l[index].absoluteFilePath() : QString();
}

// Manda in un thread; done(ok) sull'interfaccia
void post(QJsonObject body, std::function<void(bool)> done)
{
	body["version"] = PLUGIN_VERSION;
	body["pc"] = QSysInfo::machineHostName();
	body["login"] = Twitch::instance().login();
	std::thread([body, done]() {
		QString err;
		QString token = Auth::instance().accessToken(err);
		bool ok = false;
		if (!token.isEmpty()) {
			HttpResponse r = http_request("POST", std::string(PRIMECAST_FILES_URL) + "/v1/report",
						      {{"Authorization", "Bearer " + token.toStdString()},
						       {"Content-Type", "application/json"}},
						      QJsonDocument(body).toJson(QJsonDocument::Compact).toStdString());
			ok = r.ok();
		}
		if (done)
			QMetaObject::invokeMethod(qApp, [done, ok]() { done(ok); });
	}).detach();
}
} // namespace

void reports::sendPendingCrash()
{
	QFileInfoList crashes = QDir(obsDir("obs-studio/crashes")).entryInfoList({"*.txt"}, QDir::Files, QDir::Time);
	if (crashes.isEmpty())
		return;
	QFile sf(stateFile());
	QJsonObject st;
	if (sf.open(QIODevice::ReadOnly))
		st = QJsonDocument::fromJson(sf.readAll()).object();
	sf.close();
	qint64 last = (qint64)st.value("lastCrash").toDouble();
	QFileInfo newest = crashes.first();
	qint64 when = newest.lastModified().toMSecsSinceEpoch();
	if (when <= last)
		return;
	// la prima volta non si mandano i crash vecchi di giorni
	if (last == 0 && when < QDateTime::currentMSecsSinceEpoch() - 2 * 24 * 3600 * 1000LL) {
		st["lastCrash"] = (double)when;
	} else {
		QJsonObject body{{"kind", "crash"},
				 {"crash", readTail(newest.absoluteFilePath(), 400000)},
				 {"log", readTail(logFile(1), 300000)}}; // la sessione che è crashata
		post(body, [when](bool ok) {
			if (!ok)
				return; // ci si riprova al prossimo avvio
			QFile f(stateFile());
			if (f.open(QIODevice::WriteOnly | QIODevice::Truncate))
				f.write(QJsonDocument(QJsonObject{{"lastCrash", (double)when}}).toJson(QJsonDocument::Compact));
		});
		return;
	}
	if (sf.open(QIODevice::WriteOnly | QIODevice::Truncate))
		sf.write(QJsonDocument(st).toJson(QJsonDocument::Compact));
}

void reports::openDialog(QWidget *parent)
{
	auto *dlg = new QDialog(parent);
	dlg->setAttribute(Qt::WA_DeleteOnClose);
	dlg->setWindowTitle(QString::fromUtf8("Segnala un problema · Prime Broadcaster"));
	dlg->resize(480, 320);
	auto *lay = new QVBoxLayout(dlg);
	auto *info = new QLabel(QString::fromUtf8(
		"Scrivi cosa non va e cosa stavi facendo. Insieme al messaggio mandiamo il log di OBS di questa sessione, "
		"così vediamo da cosa è causato."));
	info->setWordWrap(true);
	lay->addWidget(info);
	auto *text = new QPlainTextEdit();
	text->setPlaceholderText(QString::fromUtf8("es. aprendo il feed OBS si è bloccato per 10 secondi…"));
	lay->addWidget(text, 1);
	auto *send = new QPushButton(QString::fromUtf8("Invia segnalazione"));
	lay->addWidget(send);
	QObject::connect(send, &QPushButton::clicked, dlg, [dlg, text, send]() {
		if (text->toPlainText().trimmed().isEmpty())
			return;
		send->setEnabled(false);
		send->setText(QString::fromUtf8("Invio…"));
		QPointer<QDialog> g(dlg);
		post(QJsonObject{{"kind", "problema"}, {"text", text->toPlainText()}, {"log", readTail(logFile(0), 300000)}},
		     [g, send](bool ok) {
			     if (!g)
				     return;
			     if (ok) {
				     QMessageBox::information(g, QString::fromUtf8("Segnalazione"), QString::fromUtf8("Inviata, grazie!"));
				     g->close();
			     } else {
				     send->setEnabled(true);
				     send->setText(QString::fromUtf8("Invia segnalazione"));
				     QMessageBox::warning(g, QString::fromUtf8("Segnalazione"),
							  QString::fromUtf8("Non sono riuscito a inviarla: controlla di essere entrato con Twitch e la connessione."));
			     }
		     });
	});
	dlg->show();
}
