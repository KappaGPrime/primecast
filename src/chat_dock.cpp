#include "i18n.hpp"
#include "close_button.hpp"
#include <QHBoxLayout>
#include <QDateTime>
#include "chat_dock.hpp"
#include "auth.hpp"
#include "config.hpp"
#include "twitch.hpp"
#include "twitch_web.hpp"

#include <obs-module.h>

#include <QApplication>
#include <QJsonDocument>
#include <QJsonObject>
#include <QLabel>
#include <QPointer>
#include <QTimer>

#include <thread>
#include <QShowEvent>
#include <QUrl>
#include <QVBoxLayout>

ChatDock::ChatDock(QWidget *parent) : QWidget(parent)
{
	auto *layout = new QVBoxLayout(this);
	layout->setContentsMargins(0, 0, 0, 0);
	hint = new QLabel(QString::fromUtf8(obs_module_text("Chat.NeedLogin")), this);
	hint->setWordWrap(true);
	hint->setAlignment(Qt::AlignCenter);
	hint->setStyleSheet("color: #a9abb8; padding: 16px;");
	layout->addWidget(hint);
	connect(&Auth::instance(), &Auth::changed, this, [this]() { load(); });
	connect(&Twitch::instance(), &Twitch::changed, this, [this]() {
		load();
		sendAuth();
	});
	// Il permesso per scrivere e moderare va dato alla pagina (e rinnovato): ogni 20 secondi
	auto *timer = new QTimer(this);
	connect(timer, &QTimer::timeout, this, [this]() { sendAuth(); });
	timer->start(20000);
}

void ChatDock::sendAuth()
{
	if (!browser)
		return;
	QPointer<ChatDock> self(this);
	// Kick: alla pagina basta il token di Kick e l'ID del canale
	if (Auth::instance().platform() == "kick" || Auth::instance().platform() == "youtube") {
		std::thread([self]() {
			QJsonObject a;
			a["token"] = Auth::instance().platformAccessToken();
			a["broadcasterId"] = Auth::instance().platformChannelId();
			if (a["token"].toString().isEmpty())
				return;
			QString js = "window.pbAuthData=" +
				     QString::fromUtf8(QJsonDocument(a).toJson(QJsonDocument::Compact)) +
				     ";if(window.pbAuth)window.pbAuth(window.pbAuthData);";
			QMetaObject::invokeMethod(qApp, [self, js]() {
				if (self && self->browser)
					twitchweb::runScript(self->browser, js);
			});
		}).detach();
		return;
	}
	if (!Twitch::instance().linked())
		return;
	std::thread([self]() {
		QJsonObject a;
		a["token"] = Twitch::instance().wsToken();
		a["clientId"] = Twitch::instance().publicClientId();
		a["userId"] = Twitch::instance().broadcasterId();
		a["broadcasterId"] = Twitch::instance().broadcasterId();
		if (a["token"].toString().isEmpty())
			return;
		QString js = "window.pbAuthData=" + QString::fromUtf8(QJsonDocument(a).toJson(QJsonDocument::Compact)) +
			     ";if(window.pbAuth)window.pbAuth(window.pbAuthData);";
		QMetaObject::invokeMethod(qApp, [self, js]() {
			if (self && self->browser)
				twitchweb::runScript(self->browser, js);
		});
	}).detach();
}

QString ChatDock::channel() const
{
	// Kick: la chat si apre con l'ID del canale
	if (Auth::instance().platform() == "kick") {
		QString id = Auth::instance().platformChannelId();
		return id.isEmpty() ? QString() : "kick:" + id;
	}
	// YouTube: la chat si apre con l'ID del canale (UC...)
	if (Auth::instance().platform() == "youtube") {
		QString id = Auth::instance().platformChannelId();
		return id.isEmpty() ? QString() : "yt:" + id;
	}
	QString c = Twitch::instance().login();
	if (c.isEmpty())
		c = Auth::instance().displayName();
	return c.trimmed().toLower().remove(QChar(0x20));
}

void ChatDock::showEvent(QShowEvent *event)
{
	QWidget::showEvent(event);
	load(); // il browser si crea solo quando il pannello si vede
}

void ChatDock::load()
{
	if (!isVisible())
		return;
	QString c = channel();
	hint->setVisible(c.isEmpty());
	if (c.isEmpty() || c == loaded)
		return;
	QString url = c.startsWith("kick:")
			      ? QString(PRIMECAST_FILES_URL) + "/v1/chat?platform=kick&channel=" + c.mid(5) +
					"&name=" + QUrl::toPercentEncoding(Auth::instance().displayName())
		      : c.startsWith("yt:")
			      ? QString(PRIMECAST_FILES_URL) + "/v1/chat?platform=youtube&channel=" + c.mid(3) +
					"&name=" + QUrl::toPercentEncoding(Auth::instance().displayName())
			      : QString(PRIMECAST_FILES_URL) + "/v1/chat?channel=" + QUrl::toPercentEncoding(c);
	url += "&v=" + QString::number(QDateTime::currentSecsSinceEpoch()); // sempre la pagina nuova, mai quella vecchia salvata
	if (!browser) {
		browser = twitchweb::createBrowser(this, url);
		if (!browser) {
			hint->setText(QString::fromUtf8(obs_module_text("Chat.NoBrowser")));
			hint->show();
			return;
		}
		layout()->addWidget(browser);
		// La pagina della chat chiede di aprire una finestra di Twitch cambiando il titolo in «pbopen:<indirizzo>»
		auto *watch = new TwitchUrlWatcher();
		watch->setParent(this);
		watch->onTitle = [](const QString &t) {
			if (!t.startsWith("pbopen:"))
				return;
			QString u = t.mid(7);
			if (u.startsWith("https://www.twitch.tv/") || u.startsWith("https://dashboard.twitch.tv/"))
				twitchweb::open(u, QString::fromUtf8("Twitch"), QString(), nullptr);
		};
		QObject::connect(browser, SIGNAL(titleChanged(const QString &)), watch, SLOT(titleChanged(const QString &)));
	} else {
		twitchweb::setUrl(browser, url);
	}
	loaded = c;
	// La pagina ci mette un attimo a caricarsi: il permesso si manda poco dopo
	QTimer::singleShot(2500, this, [this]() { sendAuth(); });
	QTimer::singleShot(6000, this, [this]() { sendAuth(); });
}

// ---------------------------------------------------------------------------------------------
// Chat unificata

#include "linked.hpp"

UnifiedChatDock::UnifiedChatDock(QWidget *parent) : QWidget(parent)
{
	auto *layout = new QVBoxLayout(this);
	layout->setContentsMargins(0, 0, 0, 0);
	hint = new QLabel(TR("Collega le piattaforme da Prime Broadcaster → Impostazioni → Account e piattaforme: "
					    "qui compaiono le loro chat insieme."),
			  this);
	hint->setWordWrap(true);
	hint->setAlignment(Qt::AlignCenter);
	hint->setStyleSheet("color: #a9abb8; padding: 16px;");
	layout->addWidget(hint);
	// gli account si collegano dalle Impostazioni: la pagina si rifà quando cambiano, e i permessi si rinnovano
	auto *timer = new QTimer(this);
	connect(timer, &QTimer::timeout, this, [this]() {
		load();
		sendAuth();
	});
	timer->start(20000);
	connect(&Auth::instance(), &Auth::changed, this, [this]() { load(); });
	connect(&Twitch::instance(), &Twitch::changed, this, [this]() { load(); });
}

QString UnifiedChatDock::pageUrl() const
{
	QString tw = linked::has("twitch") ? linked::login("twitch") : QString();
	QString kick = linked::has("kick") ? linked::channelId("kick") : QString();
	QString yt = linked::has("youtube") ? linked::channelId("youtube") : QString();
	if (tw.isEmpty() && kick.isEmpty() && yt.isEmpty())
		return QString();
	return QString(PRIMECAST_FILES_URL) + "/v1/chat?platform=all&tw=" + QUrl::toPercentEncoding(tw.toLower()) +
	       "&kick=" + QUrl::toPercentEncoding(kick) + "&yt=" + QUrl::toPercentEncoding(yt);
}

void UnifiedChatDock::showEvent(QShowEvent *event)
{
	QWidget::showEvent(event);
	load();
}

void UnifiedChatDock::load()
{
	if (!isVisible())
		return;
	QString url = pageUrl();
	hint->setVisible(url.isEmpty());
	if (url.isEmpty() || url == loaded)
		return;
	QString full = url + "&v=" + QString::number(QDateTime::currentSecsSinceEpoch());
	if (!browser) {
		browser = twitchweb::createBrowser(this, full);
		if (!browser) {
			hint->setText(QString::fromUtf8(obs_module_text("Chat.NoBrowser")));
			hint->show();
			return;
		}
		layout()->addWidget(browser);
	} else {
		twitchweb::setUrl(browser, full);
	}
	loaded = url;
	QTimer::singleShot(2500, this, [this]() { sendAuth(); });
	QTimer::singleShot(6000, this, [this]() { sendAuth(); });
}

void UnifiedChatDock::sendAuth()
{
	if (!browser)
		return;
	QPointer<UnifiedChatDock> self(this);
	std::thread([self]() {
		QJsonObject a;
		if (linked::has("twitch")) {
			QJsonObject t;
			t["token"] = Twitch::instance().wsToken();
			t["clientId"] = Twitch::instance().publicClientId();
			t["userId"] = Twitch::instance().broadcasterId();
			a["twitch"] = t;
		}
		for (const char *p : {"kick", "youtube"})
			if (linked::has(p)) {
				QJsonObject t;
				t["token"] = linked::token(p);
				a[p] = t;
			}
		QString js = "window.pbAuthData=" + QString::fromUtf8(QJsonDocument(a).toJson(QJsonDocument::Compact)) +
			     ";if(window.pbAuth)window.pbAuth(window.pbAuthData);";
		QMetaObject::invokeMethod(qApp, [self, js]() {
			if (self && self->browser)
				twitchweb::runScript(self->browser, js);
		});
	}).detach();
}
