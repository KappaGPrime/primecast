#include "i18n.hpp"
#include "updater.hpp"
#include "two_obs.hpp"

#include "config.hpp"
#include "http.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <plugin-support.h>

#include <QCoreApplication>
#include <QDateTime>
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

#ifdef _WIN32
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <shellapi.h>
#endif

#include <atomic>
#include <memory>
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

// L'installatore, finché è aperto, tiene questo segno: vale anche se gira da amministratore (accesso negato = c'è)
bool installerOpen()
{
#ifdef _WIN32
	HANDLE h = OpenMutexW(SYNCHRONIZE, FALSE, L"Global\\PrimeBroadcasterInstallazione");
	if (h) {
		CloseHandle(h);
		return true;
	}
	return GetLastError() == ERROR_ACCESS_DENIED;
#else
	return false;
#endif
}

// Fa partire l'installazione adesso, con OBS ancora aperto e davanti: il permesso di Windows si vede subito.
// L'installatore poi aspetta che OBS si chiuda. Torna il suo numero di processo, 0 se il permesso è negato.
unsigned long startInstaller(const QString &file)
{
#ifdef _WIN32
	const std::wstring path = QDir::toNativeSeparators(file).toStdWString();
	const std::wstring args = QString("/AGGIORNA /ATTENDI=%1").arg(GetCurrentProcessId()).toStdWString();
	SHELLEXECUTEINFOW info{};
	info.cbSize = sizeof(info);
	info.fMask = SEE_MASK_NOCLOSEPROCESS | SEE_MASK_NOASYNC;
	info.hwnd = (HWND)mainWindow()->winId();
	info.lpVerb = L"runas";
	info.lpFile = path.c_str();
	info.lpParameters = args.c_str();
	info.nShow = SW_SHOWNORMAL;
	if (!ShellExecuteExW(&info)) {
		obs_log(LOG_WARNING, "aggiornamento: installazione non partita (codice %lu)", GetLastError());
		return 0;
	}
	if (!info.hProcess)
		return 1; // partita, ma senza sapere quale processo è: OBS non si riapre da solo
	const unsigned long pid = GetProcessId(info.hProcess);
	CloseHandle(info.hProcess);
	return pid ? pid : 1;
#else
	(void)file;
	return 0;
#endif
}

// Quando l'installazione è finita riapre OBS. Lo fa un processo normale (non amministratore), così OBS non
// si ritrova con permessi diversi dal solito.
void reopenAfter(unsigned long installer)
{
	if (installer <= 1)
		return;
	const QString exe = QDir::toNativeSeparators(QCoreApplication::applicationFilePath());
	const QString dir = QDir::toNativeSeparators(QCoreApplication::applicationDirPath());
	const QStringList given = QCoreApplication::arguments();
	const bool portable = given.contains("--portable") || given.contains("-p");
	const QString ps = QString("while (Get-Process -Id %1 -ErrorAction SilentlyContinue) { Start-Sleep -Milliseconds 300 }; "
				   "Wait-Process -Id %2 -ErrorAction SilentlyContinue; "
				   "if (-not (Get-Process -Name obs64 -ErrorAction SilentlyContinue)) "
				   "{ Start-Process -FilePath '%3' -WorkingDirectory '%4'%5 }")
				   .arg(installer)
				   .arg(QCoreApplication::applicationPid())
				   .arg(QString(exe).replace("'", "''"), QString(dir).replace("'", "''"),
					portable ? QString(" -ArgumentList '--portable'") : QString());
	if (!QProcess::startDetached("powershell.exe",
				     {"-NoProfile", "-WindowStyle", "Hidden", "-ExecutionPolicy", "Bypass", "-Command", ps}))
		obs_log(LOG_WARNING, "aggiornamento: OBS non si riaprirà da solo");
}

void install(const QString &file)
{
	const bool busy = obs_frontend_streaming_active() || obs_frontend_recording_active();
	QMessageBox box(mainWindow());
	box.setWindowTitle(TR("Aggiornamento pronto"));
	box.setText(busy ? TR("L'aggiornamento è scaricato. Sei in diretta o stai registrando: si installa quando chiudi OBS.")
			 : TR("L'aggiornamento è scaricato. OBS si chiude, si aggiorna e si riapre da solo."));
	box.setInformativeText(TR("Windows adesso ti chiede il permesso: premi Sì."));
	auto *now = busy ? nullptr : box.addButton(TR("Aggiorna e riapri OBS"), QMessageBox::AcceptRole);
	auto *atClose = box.addButton(TR("Quando chiudo OBS"), busy ? QMessageBox::AcceptRole : QMessageBox::ActionRole);
	auto *no = box.addButton(TR("Annulla"), QMessageBox::RejectRole);
	box.setEscapeButton(no);
	box.exec();
	if (box.clickedButton() != atClose && (!now || box.clickedButton() != now))
		return;
	const bool reopen = now && box.clickedButton() == now;

	const unsigned long pid = startInstaller(file);
	if (!pid) {
		QMessageBox::information(mainWindow(), QString::fromUtf8("Prime Broadcaster"),
					 TR("Aggiornamento non installato: Windows non ha avuto il permesso. Te lo richiedo al prossimo avvio."));
		return;
	}
	obs_log(LOG_INFO, "aggiornamento: installazione pronta, parte alla chiusura di OBS");
	// la diretta può essere partita mentre la finestra era aperta: in quel caso OBS non si tocca
	if (!reopen || obs_frontend_streaming_active() || obs_frontend_recording_active())
		return;
	reopenAfter(pid);
	if (auto *w = qobject_cast<QMainWindow *>(mainWindow()))
		w->close();
}

void download(const QString &url)
{
	// Un nome nuovo ogni volta: quello di prima può essere ancora aperto da un'installazione (codice 32).
	// I vecchi si cancellano; quelli in uso restano lì e si riprova la volta dopo.
	QDir temp(QStandardPaths::writableLocation(QStandardPaths::TempLocation));
	for (const QString &old : temp.entryList({"PrimeBroadcaster-Setup-*.exe"}, QDir::Files))
		temp.remove(old);
	const QString file = temp.filePath(
		QString("PrimeBroadcaster-Setup-%1.exe").arg(QDateTime::currentMSecsSinceEpoch()));
	auto *dlg = new QProgressDialog(TR("Scarico l'aggiornamento di Prime Broadcaster…"),
					QString::fromUtf8("Annulla"), 0, 100, mainWindow());
	dlg->setWindowTitle(TR("Prime Broadcaster"));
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
						     TR("Aggiornamento non scaricato (%1). Riprovo al prossimo avvio.")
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
	// subito dopo l'apertura (prima aspettava 15 s dopo il caricamento di OBS: la domanda arrivava
	// mezzo minuto dopo l'avvio); il controllo gira in un thread, OBS non rallenta
	QTimer::singleShot(1500, []() {
		if (installerOpen()) {
			obs_log(LOG_INFO, "aggiornamento: un'installazione è già aperta");
			QMessageBox::information(mainWindow(), QString::fromUtf8("Prime Broadcaster"),
						 TR("L'installazione di Prime Broadcaster è ancora aperta. Chiudi OBS e aspetta che "
						    "finisca: la trovi nella barra in basso di Windows."));
			return;
		}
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
				if (twoobs::stuck())
					return; // questo OBS non riesce a chiudersi: si aggiorna alla prossima apertura
				QMessageBox box(mainWindow());
				box.setWindowTitle(TR("Prime Broadcaster"));
				box.setText(TR("C'è una versione nuova di Prime Broadcaster. Aggiorno adesso?"));
				box.setInformativeText(TR(
					"Si scarica in un attimo, poi OBS si chiude, si aggiorna e si riapre da solo."));
				auto *yes = box.addButton(TR("Aggiorna"), QMessageBox::AcceptRole);
				box.addButton(TR("Più tardi"), QMessageBox::RejectRole);
				box.exec();
				if (box.clickedButton() == yes)
					download(setup);
			});
		}).detach();
	});
}

} // namespace updater
