#include "twitch_web.hpp"
#include "thirdparty/browser-panel.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <plugin-support.h>

#include <QDesktopServices>
#include <memory>
#include <QTimer>
#include <QUrl>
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

QDialog *twitchweb::open(const QString &url, const QString &title, const QString &closeOnPrefix,
			 std::function<void(bool reached)> onClosed)
{
	if (!ensureCef()) {
		obs_log(LOG_WARNING, "browser di OBS non disponibile: uso quello di Windows");
		QDesktopServices::openUrl(QUrl(url));
		return nullptr;
	}
	auto *parent = static_cast<QWidget *>(obs_frontend_get_main_window());
	auto *dialog = new QDialog(parent);
	dialog->setAttribute(Qt::WA_DeleteOnClose);
	dialog->setWindowTitle(title);
	dialog->resize(520, 760);
	auto *layout = new QVBoxLayout(dialog);
	layout->setContentsMargins(0, 0, 0, 0);
	QCefWidget *web = cef->create_widget(dialog, url.toStdString(), cookies);
	layout->addWidget(web);

	auto reached = std::make_shared<bool>(false);
	auto *watcher = new TwitchUrlWatcher();
	watcher->setParent(dialog);
	QPointer<QDialog> self(dialog);
	watcher->onUrl = [self, closeOnPrefix, reached](const QString &u) {
		if (closeOnPrefix.isEmpty() || !u.startsWith(closeOnPrefix) || *reached)
			return;
		*reached = true;
		// Un attimo per far vedere la pagina di conferma, poi si chiude
		QTimer::singleShot(1200, self, [self]() {
			if (self)
				self->close();
		});
	};
	QObject::connect(web, SIGNAL(urlChanged(const QString &)), watcher, SLOT(urlChanged(const QString &)));
	QObject::connect(dialog, &QDialog::finished, dialog, [web, reached, onClosed](int) {
		web->closeBrowser();
		if (cookies)
			cookies->FlushStore();
		if (onClosed)
			onClosed(*reached);
	});
	dialog->show();
	dialog->raise();
	dialog->activateWindow();
	return dialog;
}
