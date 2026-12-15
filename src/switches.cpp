#include "switches.hpp"
#include "config.hpp"
#include "http.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <plugin-support.h>
#include <util/config-file.h>

#include <QApplication>
#include <QJsonDocument>
#include <QJsonObject>
#include <QMainWindow>
#include <QMessageBox>
#include <QStringList>
#include <QTimer>

#include <thread>

namespace switches {
std::atomic<bool> relay{true};
std::atomic<bool> assistant{true};
std::atomic<bool> regia{true};

static bool older(const QString &have, const QString &need)
{
	QStringList a = have.split('.'), b = need.split('.');
	for (int i = 0; i < 3; i++) {
		int x = a.value(i).toInt(), y = b.value(i).toInt();
		if (x != y)
			return x < y;
	}
	return false;
}

static void apply(const QJsonObject &j)
{
	QJsonObject f = j.value("features").toObject();
	relay = f.value("relay").toBool(true);
	assistant = f.value("assistant").toBool(true);
	regia = f.value("regia").toBool(true);
	QString minPlugin = j.value("min").toObject().value("plugin").toString("0.0.0");
	QString message = j.value("message").toString();
	auto *main = static_cast<QMainWindow *>(obs_frontend_get_main_window());
	static bool warnedVersion = false;
	if (!warnedVersion && older(QString::fromUtf8(PLUGIN_VERSION), minPlugin)) {
		warnedVersion = true;
		QMessageBox::warning(main, "Prime Broadcaster",
				     QString::fromUtf8("Questa versione del plugin non funziona più bene: scarica quella nuova da "
						       "https://github.com/KappaGPrime/primecast/releases/download/ultima/PrimeBroadcaster-Setup.exe"));
	}
	config_t *cfg = obs_frontend_get_profile_config();
	QString last = cfg ? QString::fromUtf8(config_get_string(cfg, "PrimeBroadcaster", "LastNotice")) : QString();
	if (!message.isEmpty() && message != last) {
		if (cfg) {
			config_set_string(cfg, "PrimeBroadcaster", "LastNotice", message.toUtf8().constData());
			config_save_safe(cfg, "tmp", nullptr);
		}
		QMessageBox::information(main, "Prime Broadcaster", message);
	}
}

static void fetch()
{
	std::thread([]() {
		HttpResponse r = http_request("GET", std::string(PRIMECAST_FILES_URL) + "/v1/config", {});
		if (!r.ok())
			return;
		QJsonObject j = QJsonDocument::fromJson(QByteArray::fromStdString(r.body)).object();
		QMetaObject::invokeMethod(qApp, [j]() { apply(j); });
	}).detach();
}

void start()
{
	QTimer::singleShot(20000, qApp, []() { fetch(); }); // dopo l'avvio di OBS
	auto *t = new QTimer(qApp);
	QObject::connect(t, &QTimer::timeout, []() { fetch(); });
	t->start(15 * 60 * 1000);
}
} // namespace switches
