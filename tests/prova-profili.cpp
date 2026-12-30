// Prova del cambio account dentro OBS vero (solo su GitHub, non finisce nell'installazione): crea un profilo come
// fa il plugin, controlla i file, va avanti e indietro e apre le Impostazioni sulla pagina Dirette.
#include "../src/obsprofile.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <plugin-support.h>
#include <util/config-file.h>

#include <QAction>
#include <QApplication>
#include <QDialog>
#include <QElapsedTimer>
#include <QFile>
#include <QMainWindow>
#include <QPushButton>
#include <QScreen>
#include <QTextStream>
#include <QTimer>

OBS_DECLARE_MODULE()

namespace {

QStringList lines;
int bad = 0;

void check(bool ok, const QString &what)
{
	lines << (ok ? "OK  " : "NON VA  ") + what;
	bad += !ok;
}

QByteArray file(const QString &p)
{
	QFile f(p);
	return f.open(QIODevice::ReadOnly) ? f.readAll() : QByteArray();
}

void finish()
{
	lines << (bad ? "CI SONO ERRORI" : "TUTTO A POSTO");
	QFile f(qEnvironmentVariable("PB_PROVA"));
	if (f.open(QIODevice::WriteOnly))
		f.write(lines.join("\n").toUtf8());
	f.close();
	static_cast<QMainWindow *>(obs_frontend_get_main_window())->close();
}

// La finestra del subgoal col browser vero di OBS: si apre dal menu, si fotografa, si chiude
void subgoalWindow()
{
	QAction *open = nullptr;
	for (QAction *a : static_cast<QMainWindow *>(obs_frontend_get_main_window())->findChildren<QAction *>())
		if (a->text() == "Subgoal")
			open = a;
	check(open, "voce Subgoal nel menu Strumenti");
	if (!open)
		return finish();
	open->trigger();
	auto find = []() -> QDialog * {
		for (QWidget *w : QApplication::topLevelWidgets())
			if (auto *d = qobject_cast<QDialog *>(w); d && d->isVisible() && d->windowTitle().startsWith("Subgoal"))
				return d;
		return nullptr;
	};
	QTimer::singleShot(9000, [find]() {
		QDialog *d = find();
		check(d, "finestra del subgoal aperta");
		bool web = false;
		if (d)
			for (QWidget *w : d->findChildren<QWidget *>())
				web |= QString::fromLatin1(w->metaObject()->className()).startsWith("QCef");
		check(web, "anteprima col browser di OBS");
		if (!d)
			return finish();
		d->raise();
		for (QPushButton *b : d->findChildren<QPushButton *>())
			if (b->text() == "Prova la festa")
				b->click();
		QTimer::singleShot(3200, [find]() {
			if (QDialog *d = find()) {
				const QRect g = d->frameGeometry();
				d->screen()->grabWindow(0, g.x(), g.y(), g.width(), g.height()).save(qEnvironmentVariable("PB_PROVA") + ".jpg", "JPG", 72);
				auto press = [d](const char *t) {
					for (QPushButton *b : d->findChildren<QPushButton *>())
						if (b->text() == t && b->isVisible() && b->isEnabled())
							return b->click(), true;
					return false;
				};
				check(press("Metti nella scena"), "si mette il subgoal nella scena");
				obs_source_t *src = obs_get_source_by_name("Subgoal");
				check(src, "la fonte Subgoal c'è");
				obs_source_release(src);
				QTimer::singleShot(1500, [find, press]() {
					QDialog *d = find();
					bool shown = false;
					if (d)
						for (QPushButton *b : d->findChildren<QPushButton *>())
							shown |= b->text() == "Metti nella scena" && b->isVisible();
					check(d && !shown, "già in scena: il tasto sparisce");
					if (d)
						press("Neon");
					QTimer::singleShot(300, [find, press]() {
						check(press("Salva le modifiche"), "le modifiche si salvano");
						if (QDialog *d = find())
							d->close();
					});
				});
			}
			QTimer::singleShot(3500, [find]() {
				check(!find(), "finestra del subgoal chiusa senza problemi");
				finish();
			});
		});
	});
}

void run()
{
	const obsprofile::Info a = obsprofile::current();
	check(a.valid(), "profilo di partenza: " + a.name);
	config_t *c = obs_frontend_get_profile_config();
	config_set_string(c, "Twitch", "RefreshToken", "SEGRETO1");
	config_set_string(c, "Twitch", "Name", "canale_a");
	config_set_string(c, "Panels", "CookieId", "AAAA1111");
	config_set_uint(c, "SimpleOutput", "VBitrate", 4321);
	obs_data_t *s = obs_data_create();
	obs_data_set_string(s, "service", "Twitch");
	obs_data_set_string(s, "server", "auto");
	obs_data_set_string(s, "key", "live_100_segreto");
	obs_service_t *svc = obs_service_create("rtmp_common", "default_service", s, nullptr);
	obs_frontend_set_streaming_service(svc);
	obs_frontend_save_streaming_service();
	obs_service_release(svc);
	obs_data_release(s);
	obsprofile::setOwner("UTENTE-A");
	check(obsprofile::current().keyId == "100", "legge su quale canale va la live");

	QString err;
	QElapsedTimer t;
	t.start();
	const bool made = obsprofile::create("Canale B è qui", "UTENTE-B", "twitch", err);
	check(made, QString("crea il profilo nuovo in %1 ms %2").arg(t.elapsed()).arg(err));
	const obsprofile::Info b = obsprofile::current();
	check(b.name == QString::fromUtf8("Canale B è qui") && b.owner == "UTENTE-B", "è quello in uso, segnato con l'account");
	check(!b.hasKey && b.service == "twitch", "Twitch senza chiave: la live non può partire sul canale di prima");
	const QByteArray ini = file(b.path + "/basic.ini"), old = file(a.path + "/basic.ini");
	check(!ini.contains("SEGRETO1") && !ini.contains("canale_a") && !ini.contains("AAAA1111") &&
		      !file(b.path + "/service.json").contains("live_100"),
	      "nessun accesso, chiave o cookie dell'altro");
	check(config_get_uint(obs_frontend_get_profile_config(), "SimpleOutput", "VBitrate") == 4321, "bitrate copiato");
	check(old.contains("SEGRETO1") && old.contains("AAAA1111") && old.contains("UTENTE-A") &&
		      file(a.path + "/service.json").contains("live_100"),
	      "il profilo di prima è intatto");
	check(obsprofile::all().size() >= 2, "li vede tutti e due");

	qint64 worst = 0;
	bool all = true;
	for (int i = 0; i < 10; i++) {
		t.restart();
		all = all && obsprofile::activate(i % 2 ? b.name : a.name, err);
		worst = qMax(worst, t.elapsed());
		all = all && obsprofile::current().keyId == (i % 2 ? "" : "100");
		QApplication::processEvents();
	}
	check(all, QString("dieci cambi avanti e indietro, il più lento %1 ms").arg(worst));

	QTimer::singleShot(3000, []() {
		bool page = false;
		for (QWidget *w : QApplication::topLevelWidgets()) {
			auto *d = qobject_cast<QDialog *>(w);
			if (!d || d->objectName() != "OBSBasicSettings" || !d->isVisible())
				continue;
			for (const char *n : {"connectAccount", "connectAccount2"}) {
				auto *x = d->findChild<QPushButton *>(n);
				if (x && x->isVisible()) {
					page = true;
					lines << "    tasto: «" + x->text() + "», nel plugin: «" + obsprofile::connectButtonText() + "»";
				}
			}
			d->reject();
		}
		check(page, "Impostazioni aperte sulla pagina Dirette, col tasto per collegare l'account");
		QTimer::singleShot(500, []() {
			QString e;
			for (const obsprofile::Info &p : obsprofile::all())
				if (p.owner == "UTENTE-A")
					obsprofile::activate(p.name, e);
			obsprofile::remove(QString::fromUtf8("Canale B è qui"));
			check(obsprofile::all().size() == 1, "il profilo di prova si cancella");
			subgoalWindow();
		});
	});
	obsprofile::openStreamSettings();
}

} // namespace

bool obs_module_load(void)
{
	obsprofile::init();
	obs_frontend_add_event_callback(
		[](enum obs_frontend_event e, void *) {
			if (e == OBS_FRONTEND_EVENT_FINISHED_LOADING && qEnvironmentVariableIsSet("PB_PROVA"))
				QTimer::singleShot(8000, qApp, run);
		},
		nullptr);
	return true;
}
