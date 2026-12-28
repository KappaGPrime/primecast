#include "twitch_web.hpp"
#include "thirdparty/browser-panel.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <plugin-support.h>

#include <QApplication>
#include <QDesktopServices>
#include <memory>
#include <QTimer>
#include <QUrl>
#include <QDockWidget>
#include <QVBoxLayout>

namespace {

QCef *cef = nullptr;
QCefCookieManager *cookies = nullptr;

bool ensureCef()
{
	if (!cef) {
		cef = obs_browser_init_panel();
		if (!cef)
			return false;
	}
	if (!cef->init_browser() && !cef->initialized())
		return false;
	cef->wait_for_browser_init();
	if (!cookies)
		cookies = cef->create_cookie_manager("prime_broadcaster_twitch", true);
	return cookies != nullptr;
}

} // namespace

// Una sola finestra alla volta: se è già aperta (es. dopo l'accesso) si cambia pagina lì dentro,
// invece di chiudere e riaprire il browser interno (che va chiuso in un modo solo, come fa OBS).
struct WebWindow {
	QPointer<QDialog> dialog;
	QPointer<QCefWidget> web;
	QString closeOnPrefix;
	std::function<void(bool)> onClosed;
	bool reached = false;
	int closeSeq = 0;
};
static bool closing = false; // OBS si sta chiudendo: nessun browser va più toccato
static WebWindow win;

static void finishCurrent(bool reached)
{
	auto cb = std::move(win.onClosed);
	win.onClosed = nullptr;
	if (cb)
		cb(reached);
}

QDialog *twitchweb::open(const QString &url, const QString &title, const QString &closeOnPrefix,
			 std::function<void(bool reached)> onClosed)
{
	if (win.dialog && win.web) {
		// Pagina nuova nella stessa finestra: la richiesta di prima è finita (arrivata o no)
		finishCurrent(win.reached);
		win.closeSeq++; // annulla una chiusura programmata
		win.closeOnPrefix = closeOnPrefix;
		win.onClosed = std::move(onClosed);
		win.reached = false;
		win.dialog->setWindowTitle(title);
		win.web->setURL(url.toStdString());
		win.dialog->show();
		win.dialog->raise();
		win.dialog->activateWindow();
		return win.dialog;
	}
	if (!ensureCef()) {
		obs_log(LOG_WARNING, "browser di OBS non disponibile: uso quello di Windows");
		QDesktopServices::openUrl(QUrl(url));
		return nullptr;
	}
	// Sopra la finestra aperta in quel momento (es. «Filtri e impostazioni»), mai dietro
	QWidget *parent = QApplication::activeModalWidget();
	if (!parent)
		parent = static_cast<QWidget *>(obs_frontend_get_main_window());
	auto *dialog = new QDialog(parent);
	if (QApplication::activeModalWidget())
		dialog->setWindowModality(Qt::WindowModal);
	dialog->setAttribute(Qt::WA_DeleteOnClose);
	dialog->setWindowTitle(title);
	dialog->resize(520, 760);
	auto *layout = new QVBoxLayout(dialog);
	layout->setContentsMargins(0, 0, 0, 0);
	QCefWidget *web = cef->create_widget(dialog, url.toStdString(), cookies);
	layout->addWidget(web);

	win.dialog = dialog;
	win.web = web;
	win.closeOnPrefix = closeOnPrefix;
	win.onClosed = std::move(onClosed);
	win.reached = false;

	auto *watcher = new TwitchUrlWatcher();
	watcher->setParent(dialog);
	watcher->onUrl = [](const QString &u) {
		if (win.closeOnPrefix.isEmpty() || !u.startsWith(win.closeOnPrefix) || win.reached)
			return;
		win.reached = true;
		// Si lascia il tempo di passare alla pagina successiva (es. «Autorizza»); se non arriva, si chiude
		int seq = ++win.closeSeq;
		QTimer::singleShot(3000, win.dialog, [seq]() {
			if (win.dialog && seq == win.closeSeq)
				win.dialog->close();
		});
	};
	QObject::connect(web, SIGNAL(urlChanged(const QString &)), watcher, SLOT(urlChanged(const QString &)));
	QObject::connect(dialog, &QDialog::finished, dialog, [](int) {
		// Il browser interno si chiude solo distruggendolo (come nelle finestre di accesso di OBS)
		if (win.web)
			delete win.web.data();
		if (cookies)
			cookies->FlushStore();
		finishCurrent(win.reached);
	});
	dialog->show();
	dialog->raise();
	dialog->activateWindow();
	return dialog;
}

QDialog *twitchweb::openWithScript(const QString &url, const QString &title, const QString &script,
				   std::function<bool(const QString &)> onTitle, std::function<void(bool)> onClosed)
{
	auto done = std::make_shared<bool>(false);
	QDialog *dialog = open(url, title, QString(), [done, onClosed](bool) {
		if (onClosed)
			onClosed(*done);
	});
	if (!dialog || !win.web)
		return dialog;
	QPointer<QCefWidget> web = win.web;
	auto *watcher = new TwitchUrlWatcher();
	watcher->setParent(dialog);
	QPointer<QDialog> self(dialog);
	watcher->onTitle = [self, done, onTitle](const QString &t) {
		if (*done || !onTitle)
			return;
		if (onTitle(t)) {
			*done = true;
			QTimer::singleShot(300, self, [self]() {
				if (self)
					self->close();
			});
		}
	};
	QObject::connect(web, SIGNAL(titleChanged(const QString &)), watcher, SLOT(titleChanged(const QString &)));
	auto *timer = new QTimer(dialog);
	QObject::connect(timer, &QTimer::timeout, dialog, [web, script, done]() {
		if (web && !*done && !closing)
			web->executeJavaScript(script.toStdString());
	});
	timer->start(2000);
	return dialog;
}

void twitchweb::clearCookies(const QStringList &urls)
{
	if (!ensureCef())
		return;
	for (const QString &u : urls)
		cookies->DeleteCookies(u.toStdString(), std::string());
	cookies->FlushStore();
}

bool twitchweb::browserReady()
{
	if (closing)
		return true;
	if (!cef)
		cef = obs_browser_init_panel();
	return !cef || cef->init_browser() || cef->initialized(); // senza browser in OBS non c'è niente da aspettare
}

void twitchweb::close()
{
	if (win.dialog)
		win.dialog->close();
}

static QList<QPointer<QCefWidget>> panels;

QWidget *twitchweb::createBrowser(QWidget *parent, const QString &url)
{
	if (!ensureCef())
		return nullptr;
	QCefWidget *web = cef->create_widget(parent, url.toStdString(), cookies);
	panels << web;
	return web;
}

void twitchweb::setUrl(QWidget *browser, const QString &url)
{
	for (const auto &p : panels)
		if (p && p.data() == browser)
			p->setURL(url.toStdString());
}


void twitchweb::shutdown()
{
	closing = true;
	// Prima i pannelli con il browser (es. la chat), poi la finestra e i cookie
	for (const auto &p : panels)
		if (p)
			delete p.data();
	panels.clear();
	if (win.dialog) {
		if (win.web)
			delete win.web.data();
		delete win.dialog.data();
	}
	win.onClosed = nullptr;
	if (cookies) {
		cookies->FlushStore();
		delete cookies;
		cookies = nullptr;
	}
	delete cef;
	cef = nullptr;
}

void twitchweb::runScript(QWidget *browser, const QString &js)
{
	if (closing)
		return; // alla chiusura (eliminando i browser) Qt esegue ancora eventi in sospeso: crash
	for (const auto &p : panels)
		if (p && p.data() == browser)
			p->executeJavaScript(js.toStdString());
}

// Ricarica i pannelli browser di OBS per Twitch (es. «Informazioni sulla diretta») dopo un cambio
// di titolo o categoria, così si vede subito.
void twitchweb::reloadTwitchDocks()
{
	auto *main = static_cast<QWidget *>(obs_frontend_get_main_window());
	if (!main)
		return;
	for (QDockWidget *dock : main->findChildren<QDockWidget *>()) {
		QString id = dock->objectName().toLower();
		QString title = dock->windowTitle().toLower();
		if (!id.contains("twitchinfo") && !title.contains("informazioni sulla diretta") &&
		    !title.contains("stream information"))
			continue;
		for (QWidget *w : dock->findChildren<QWidget *>()) {
			QString cls = QString::fromLatin1(w->metaObject()->className());
			if (cls.startsWith("QCefWidget"))
				static_cast<QCefWidget *>(w)->reloadPage();
		}
	}
}
