#include "updater.hpp"

#include "config.hpp"
#include "http.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <plugin-support.h>

#include <QCoreApplication>
#include <QDir>
#include <QJsonDocument>
#include <QJsonObject>
#include <QMainWindow>
#include <QMessageBox>
#include <QPointer>
#include <QProcess>
#include <QProgressDialog>
#include <QPushButton>
#include <QStandardPaths>
#include <QTimer>

#include <atomic>
#include <thread>

#ifndef PB_COMMIT
#define PB_COMMIT ""
#endif
#ifndef PB_CHANNEL
#define PB_CHANNEL "prova"
#endif

namespace updater {

namespace {

const char *REPO = "https://github.com/KappaGPrime/primecast/releases/download/";

QWidget *mainWindow()
{
	return static_cast<QWidget *>(obs_frontend_get_main_window());
}

void install(const QString &file)
{
	// L'installazione parte da sola appena OBS è chiuso (i file del plugin in uso non si possono sostituire)
	QString ps = QString("$p='%1'; Wait-Process -Name obs64 -ErrorAction SilentlyContinue; Start-Process -FilePath $p")
			     .arg(QDir::toNativeSeparators(file).replace("'", "''"));
	bool ok = QProcess::startDetached("powershell.exe",
					  {"-NoProfile", "-WindowStyle", "Hidden", "-ExecutionPolicy", "Bypass", "-Command", ps});
	if (!ok) {
		QMessageBox::warning(mainWindow(), QString::fromUtf8("Prime Broadcaster"),
				     QString::fromUtf8("Non riesco a preparare l'installazione. Il file è qui:\n%1").arg(file));
		return;
	}
	QMessageBox box(mainWindow());
	box.setWindowTitle(QString::fromUtf8("Aggiornamento pronto"));
	box.setText(QString::fromUtf8("L'aggiornamento è scaricato. Si installa da solo appena chiudi OBS: poi riaprilo."));
	auto *now = box.addButton(QString::fromUtf8("Chiudi OBS adesso"), QMessageBox::AcceptRole);
	box.addButton(QString::fromUtf8("Più tardi"), QMessageBox::RejectRole);
	box.exec();
	if (box.clickedButton() == now) {
		if (obs_frontend_streaming_active() || obs_frontend_recording_active()) {
			QMessageBox::information(mainWindow(), QString::fromUtf8("Prime Broadcaster"),
						 QString::fromUtf8("Sei in diretta o stai registrando: chiudi OBS quando hai finito, "
								   "l'aggiornamento si installa allora."));
			return;
		}
		if (auto *w = qobject_cast<QMainWindow *>(mainWindow()))
			w->close();
	}
}

void download(const QString &url)
{
	QString dir = QStandardPaths::writableLocation(QStandardPaths::TempLocation);
	QString file = dir + "/PrimeBroadcaster-Setup-aggiornamento.exe";
	auto *dlg = new QProgressDialog(QString::fromUtf8("Scarico l'aggiornamento di Prime Broadcaster…"),
					QString::fromUtf8("Annulla"), 0, 100, mainWindow());
	dlg->setWindowTitle(QString::fromUtf8("Prime Broadcaster"));
	dlg->setMinimumDuration(0);
	dlg->setValue(0);
	auto cancelled = std::make_shared<std::atomic<bool>>(false);
	QObject::connect(dlg, &QProgressDialog::canceled, dlg, [cancelled]() { *cancelled = true; });
	QPointer<QProgressDialog> pd(dlg);
	std::thread([url, file, pd, cancelled]() {
		HttpResponse r = http_download(url.toStdString(), {}, file.toStdWString(), [pd](long long got, long long total) {
			if (total > 0)
				QMetaObject::invokeMethod(qApp, [pd, got, total]() {
					if (pd)
						pd->setValue((int)(got * 100 / total));
				});
		});
		QMetaObject::invokeMethod(qApp, [pd, r, file, cancelled]() {
			if (pd)
				pd->deleteLater();
			if (*cancelled)
				return;
			if (!r.ok()) {
				QMessageBox::warning(mainWindow(), QString::fromUtf8("Prime Broadcaster"),
						     QString::fromUtf8("Aggiornamento non scaricato (%1). Riprovo al prossimo avvio.")
							     .arg(QString::fromStdString(r.error.empty() ? "errore " + std::to_string(r.status)
													  : r.error)));
				return;
			}
			install(file);
		});
	}).detach();
}

} // namespace

void checkLater()
{
	if (std::string(PB_COMMIT).empty())
		return; // compilato a mano: niente aggiornamenti
	QTimer::singleShot(15000, []() {
		std::thread([]() {
			std::string url = std::string(REPO) + PB_CHANNEL + "/plugin-" + PB_CHANNEL + ".json";
			HttpResponse r = http_request("GET", url, {});
			if (!r.ok())
				return;
			QJsonObject o = QJsonDocument::fromJson(QByteArray::fromStdString(r.body)).object();
			QString sha = o.value("sha").toString();
			QString setup = o.value("url").toString();
			if (sha.isEmpty() || setup.isEmpty() || sha == QString(PB_COMMIT))
				return;
			obs_log(LOG_INFO, "aggiornamento disponibile: %s", sha.left(9).toUtf8().constData());
			QMetaObject::invokeMethod(qApp, [setup]() {
				QMessageBox box(mainWindow());
				box.setWindowTitle(QString::fromUtf8("Prime Broadcaster"));
				box.setText(QString::fromUtf8("C'è una versione nuova di Prime Broadcaster. Aggiorno adesso?"));
				box.setInformativeText(QString::fromUtf8(
					"Si scarica in un attimo; poi si installa da sola quando chiudi OBS."));
				auto *yes = box.addButton(QString::fromUtf8("Aggiorna"), QMessageBox::AcceptRole);
				box.addButton(QString::fromUtf8("Più tardi"), QMessageBox::RejectRole);
				box.exec();
				if (box.clickedButton() == yes)
					download(setup);
			});
		}).detach();
	});
}

} // namespace updater
