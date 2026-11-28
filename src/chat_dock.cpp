#include "chat_dock.hpp"
#include "auth.hpp"
#include "config.hpp"
#include "twitch.hpp"
#include "twitch_web.hpp"

#include <obs-module.h>

#include <QLabel>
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
	connect(&Twitch::instance(), &Twitch::changed, this, [this]() { load(); });
}

QString ChatDock::channel() const
{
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
	QString url = QString(PRIMECAST_FILES_URL) + "/v1/chat?channel=" + QUrl::toPercentEncoding(c);
	if (!browser) {
		browser = twitchweb::createBrowser(this, url);
		if (!browser) {
			hint->setText(QString::fromUtf8(obs_module_text("Chat.NoBrowser")));
			hint->show();
			return;
		}
		layout()->addWidget(browser);
	} else {
		twitchweb::setUrl(browser, url);
	}
	loaded = c;
}
