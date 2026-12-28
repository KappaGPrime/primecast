#include "two_obs.hpp"
#include "i18n.hpp"
#include "twitch_web.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <plugin-support.h>

#include <QCoreApplication>
#include <QDir>
#include <QMessageBox>
#include <QProcess>
#include <QPushButton>
#include <QTimer>

#ifdef _WIN32
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <tlhelp32.h>
#endif

#include <vector>

namespace twoobs {

static bool isStuck = false;

bool stuck()
{
	return isStuck;
}

#ifdef _WIN32

namespace {

struct Other {
	DWORD pid = 0;
	bool alive = false;  // la sua finestra risponde: potrebbe essere in diretta, non si tocca
	bool canEnd = false; // Windows permette di chiuderlo da qui
};

struct Look {
	DWORD pid;
	bool alive;
};

// Vale anche con OBS nascosto vicino all'orologio: la finestra c'è e risponde lo stesso
BOOL CALLBACK lookWindow(HWND h, LPARAM p)
{
	auto *l = reinterpret_cast<Look *>(p);
	DWORD pid = 0;
	GetWindowThreadProcessId(h, &pid);
	wchar_t cls[32] = L"", title[8] = L"";
	if (pid != l->pid || !GetClassNameW(h, cls, 32) || wcsncmp(cls, L"Qt", 2) != 0)
		return TRUE;
	InternalGetWindowText(h, title, 8);
	if (wcsncmp(title, L"OBS ", 4) != 0)
		return TRUE;
	DWORD_PTR res = 0;
	SetLastError(ERROR_SUCCESS);
	const bool answered = SendMessageTimeoutW(h, WM_NULL, 0, 0, SMTO_ABORTIFHUNG, 1000, &res) != 0;
	const DWORD err = GetLastError();
	// nel dubbio (errore diverso dal tempo scaduto) lo si considera vivo
	if (answered || (err != ERROR_TIMEOUT && err != ERROR_SUCCESS)) {
		l->alive = true;
		return FALSE;
	}
	return TRUE;
}

std::vector<Other> others()
{
	std::vector<Other> out;
	const QString mine = QDir::toNativeSeparators(QCoreApplication::applicationFilePath());
	DWORD session = 0;
	ProcessIdToSessionId(GetCurrentProcessId(), &session);
	HANDLE snap = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
	if (snap == INVALID_HANDLE_VALUE)
		return out;
	PROCESSENTRY32W e{};
	e.dwSize = sizeof(e);
	for (BOOL ok = Process32FirstW(snap, &e); ok; ok = Process32NextW(snap, &e)) {
		if (e.th32ProcessID == GetCurrentProcessId() || _wcsicmp(e.szExeFile, L"obs64.exe") != 0)
			continue;
		DWORD s = 0;
		if (ProcessIdToSessionId(e.th32ProcessID, &s) && s != session)
			continue; // un altro utente di Windows
		HANDLE h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, FALSE, e.th32ProcessID);
		if (h) {
			wchar_t path[1024];
			DWORD len = 1024;
			const bool known = QueryFullProcessImageNameW(h, 0, path, &len);
			CloseHandle(h);
			if (known && mine.compare(QString::fromWCharArray(path, (int)len), Qt::CaseInsensitive) != 0)
				continue; // un OBS installato altrove (es. portatile): non dà fastidio
		}
		Look l{e.th32ProcessID, false};
		EnumWindows(lookWindow, (LPARAM)&l);
		HANDLE k = OpenProcess(PROCESS_TERMINATE, FALSE, e.th32ProcessID);
		if (k)
			CloseHandle(k);
		out.push_back({e.th32ProcessID, l.alive, k != nullptr});
	}
	CloseHandle(snap);
	return out;
}

QString quoted(QString s)
{
	return s.replace("'", "''");
}

// Li chiude un processo a parte, perché questo OBS da solo non ci riesce; poi, se serve, riapre OBS.
bool endAndReopen(const std::vector<Other> &others, bool reopen)
{
	QStringList ids{QString::number(GetCurrentProcessId())};
	if (reopen)
		for (const Other &o : others)
			ids << QString::number(o.pid);
	const QStringList given = QCoreApplication::arguments();
	const bool portable = given.contains("--portable") || given.contains("-p");
	QString ps = QString("Start-Sleep -Milliseconds 500; Stop-Process -Id %1 -Force -ErrorAction SilentlyContinue; "
			     "Wait-Process -Id %1 -Timeout 20 -ErrorAction SilentlyContinue")
			     .arg(ids.join(","));
	if (reopen)
		ps += QString("; Start-Sleep -Seconds 1; Start-Process -FilePath '%1' -WorkingDirectory '%2'%3")
			      .arg(quoted(QDir::toNativeSeparators(QCoreApplication::applicationFilePath())),
				   quoted(QDir::toNativeSeparators(QCoreApplication::applicationDirPath())),
				   portable ? QString(" -ArgumentList '--portable'") : QString());
	obs_log(LOG_INFO, "due OBS aperti: chiudo %s%s", ids.join(", ").toUtf8().constData(),
		reopen ? " e riapro OBS" : "");
	return QProcess::startDetached("powershell.exe", {"-NoProfile", "-WindowStyle", "Hidden", "-ExecutionPolicy",
							  "Bypass", "-Command", ps});
}

void ask()
{
	const std::vector<Other> list = others();
	if (list.empty() || twitchweb::browserReady())
		return;
	isStuck = true;
	bool alive = false, canEnd = true;
	for (const Other &o : list) {
		alive |= o.alive;
		canEnd &= o.canEnd;
	}
	obs_log(LOG_WARNING, "due OBS aperti: il browser interno non parte (l'altro %s)",
		alive ? "risponde" : "è rimasto bloccato");

	QMessageBox box(static_cast<QWidget *>(obs_frontend_get_main_window()));
	box.setIcon(QMessageBox::Warning);
	box.setWindowTitle(QString::fromUtf8("Prime Broadcaster"));
	box.setText(alive ? TR("C'è già un altro OBS aperto.")
			  : TR("L'OBS di prima è rimasto aperto di nascosto, bloccato."));
	const QString why = TR("Per questo quello che stai guardando è partito a metà: non apre le Impostazioni e non si chiude.");
	QPushButton *go = nullptr;
	if (alive) {
		box.setInformativeText(why + "\n\n" + TR("Chiudi questo e usa l'altro: lo trovi nella barra in basso di Windows o vicino all'orologio."));
		go = box.addButton(TR("Chiudi questo OBS"), QMessageBox::AcceptRole);
	} else if (canEnd) {
		box.setInformativeText(why + "\n\n" + TR("Li chiudo tutti e due e riapro OBS. Se ti chiede della modalità provvisoria, scegli l'avvio normale."));
		go = box.addButton(TR("Chiudi e riapri OBS"), QMessageBox::AcceptRole);
	} else {
		box.setInformativeText(why + "\n\n" + TR("Premi Ctrl + Maiusc + Esc, cerca «obs» e premi «Termina attività» su ogni OBS Studio. Poi riapri OBS."));
	}
	auto *leave = box.addButton(go ? TR("Lascia così") : TR("Ho capito"), QMessageBox::RejectRole);
	box.setEscapeButton(leave);
	if (go && qEnvironmentVariableIsSet("PB_PROVA_DUE")) // prova automatica: preme da sola
		QTimer::singleShot(1500, go, &QPushButton::click);
	box.exec();
	if (!go || box.clickedButton() != go)
		return;
	if (obs_frontend_streaming_active() || obs_frontend_recording_active()) {
		QMessageBox::information(static_cast<QWidget *>(obs_frontend_get_main_window()),
					 QString::fromUtf8("Prime Broadcaster"),
					 TR("Sei in diretta o stai registrando: prima fermala, poi riprova."));
		return;
	}
	// l'altro può essersi ripreso mentre la finestra era aperta: si ricontrolla prima di chiudere qualcosa
	std::vector<Other> now = others();
	if (!alive)
		for (const Other &o : now)
			if (o.alive)
				return ask();
	if (!alive)
		obs_frontend_save(); // le scene di questo OBS; con l'altro vivo sono le sue quelle buone
	endAndReopen(now, !alive);
}

} // namespace

void checkLater()
{
	const QStringList given = QCoreApplication::arguments();
	if ((given.contains("--multi") || given.contains("-m")) && !qEnvironmentVariableIsSet("PB_PROVA_DUE"))
		return; // aperti in due apposta
	if (qEnvironmentVariableIsSet("PB_PROVA_DUE"))
		twitchweb::browserReady(); // prova automatica: accende il browser interno, come con una fonte browser
	if (others().empty())
		return;
	isStuck = !twitchweb::browserReady(); // intanto niente aggiornamenti: OBS non riuscirebbe a chiudersi
	QTimer::singleShot(4000, []() {
		isStuck = false;
		ask();
	});
}

#else
void checkLater() {}
#endif

} // namespace twoobs
