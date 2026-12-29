/*
Prime Broadcaster - le tue scene di OBS, ovunque
Copyright (C) 2026 KappaGPrime

This program is free software; you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
the Free Software Foundation; either version 2 of the License, or
(at your option) any later version.

This program is distributed in the hope that it will be useful,
but WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
GNU General Public License for more details.

You should have received a copy of the GNU General Public License along
with this program. If not, see <https://www.gnu.org/licenses/>
*/

#include "accounts.hpp"
#include "settings_window.hpp"
#include <functional>
#include "i18n.hpp"
#include <obs-frontend-api.h>
#include <obs-module.h>
#include <QDateTime>
#include <QCoreApplication>
#include <plugin-support.h>

#include <QMainWindow>
#include <QMenu>
#include <QIcon>
#include <QAction>
#include <QDesktopServices>
#include <QUrl>
#include "config.hpp"
#include "help.hpp"
#include "missing_files.hpp"
#include "vod.hpp"
#include <QMenuBar>
#include <QDockWidget>
#include <QTimer>
#include <QScrollArea>

#include "auth.hpp"
#include "dock.hpp"
#include "precheck.hpp"
#include "replay.hpp"
#include "intercom.hpp"
#include <QMessageBox>
#include "phone_source.hpp"
#include "music.hpp"
#include "regia.hpp"
#include "handoff.hpp"
#include "claude_dock.hpp"
#include "assistant.hpp"
#include "marathon.hpp"
#include "subgoal.hpp"
#include "reports.hpp"
#include "switches.hpp"
#include "voice.hpp"
#include "twitch_web.hpp"
#include "feed.hpp"
#include "feed_dock.hpp"
#include "chat_dock.hpp"
#include "setup_wizard.hpp"
#include "pc_sync.hpp"
#ifdef _WIN32
#include "discord.hpp"
#include "multistream.hpp"
#include "tiktok.hpp"
#include "updater.hpp"
#include "two_obs.hpp"
#endif

OBS_DECLARE_MODULE()
OBS_MODULE_USE_DEFAULT_LOCALE(PLUGIN_NAME, "en-US")

MODULE_EXPORT const char *obs_module_description(void)
{
	return obs_module_text("Plugin.Description");
}

static PrimeCastDock *dock = nullptr;

// Quanto dura ogni passaggio dell'avvio: nel log di OBS solo se si sente (così si vede subito chi rallenta)
static void timed(const char *what, const std::function<void()> &work)
{
	const qint64 t0 = QDateTime::currentMSecsSinceEpoch();
	work();
	const qint64 ms = QDateTime::currentMSecsSinceEpoch() - t0;
	if (ms >= 60)
		blog(LOG_INFO, "[prime-broadcaster] avvio lento: %s %lld ms", what, (long long)ms);
}

// Nel menu Pannelli i nostri pannelli stanno tutti sotto «Prime Broadcaster ▸», con «Apri tutto» in cima.
// Pannelli di OBS un po' più comodi: «Transizioni di scena» si può chiudere come gli altri, e
// «Statistiche» si può stringere quanto si vuole (se è piccolo compare la barra per scorrere).
static void freeObsDocks()
{
	auto *main = static_cast<QMainWindow *>(obs_frontend_get_main_window());
	if (!main)
		return;
	// OBS rimette le sue impostazioni ai pannelli (blocco pannelli, ripristino della disposizione):
	// la X delle Transizioni si rimette ogni volta che gliela tolgono
	auto fixTrans = [main]() {
		auto *t = main->findChild<QDockWidget *>("transitionsDock");
		if (!t)
			return;
		if (!(t->features() & QDockWidget::DockWidgetClosable))
			t->setFeatures(t->features() | QDockWidget::DockWidgetClosable);
		if (!t->property("pbHooked").toBool()) {
			t->setProperty("pbHooked", true);
			QObject::connect(t, &QDockWidget::featuresChanged, t, [t](QDockWidget::DockWidgetFeatures f) {
				if (!(f & QDockWidget::DockWidgetClosable))
					QTimer::singleShot(0, t, [t]() { t->setFeatures(t->features() | QDockWidget::DockWidgetClosable); });
			});
		}
	};
	fixTrans();
	auto fixStats = [main]() {
		auto *st = main->findChild<QDockWidget *>("statsDock");
		if (!st || !st->widget() || qobject_cast<QScrollArea *>(st->widget()))
			return;
		QWidget *inner = st->widget();
		auto *scroll = new QScrollArea();
		scroll->setFrameShape(QFrame::NoFrame);
		scroll->setWidgetResizable(true);
		scroll->setWidget(inner);
		scroll->setMinimumSize(60, 40);
		st->setWidget(scroll);
	};
	fixStats();
	// il pannello Statistiche può nascere dopo: si ricontrolla ogni tanto
	auto *t = new QTimer(main);
	QObject::connect(t, &QTimer::timeout, main, fixStats);
	QObject::connect(t, &QTimer::timeout, main, fixTrans);
	t->start(3000);
}

static const char *PB_DOCKS[] = {"prime-broadcaster", "prime-broadcaster-feed", "prime-broadcaster-chat",
				 "prime-broadcaster-chat-all", "prime-broadcaster-assistant"};

// Logo giallo di Prime Broadcaster (accanto alle voci nei menu di OBS)
static QIcon pbLogoIcon()
{
	static QIcon icon;
	if (icon.isNull()) {
		char *path = obs_module_file("logo.png");
		if (path) {
			icon = QIcon(QString::fromUtf8(path));
			bfree(path);
		}
	}
	return icon;
}

static void groupDocksMenu()
{
	auto *main = static_cast<QMainWindow *>(obs_frontend_get_main_window());
	if (!main)
		return;
	QMenu *docksMenu = nullptr;
	for (QMenu *m : main->menuBar()->findChildren<QMenu *>())
		if (m->objectName() == "menuDocks" || m->objectName() == "viewMenuDocks") {
			docksMenu = m;
			break;
		}
	if (!docksMenu)
		return;
	auto regroup = [main, docksMenu]() {
		QList<QDockWidget *> ours;
		for (const char *id : PB_DOCKS)
			if (auto *d = main->findChild<QDockWidget *>(QString::fromUtf8(id)))
				ours << d;
		if (ours.isEmpty())
			return;
		// via le voci sparse
		for (QDockWidget *d : ours)
			docksMenu->removeAction(d->toggleViewAction());
		QMenu *sub = docksMenu->findChild<QMenu *>("pbDocksMenu", Qt::FindDirectChildrenOnly);
		if (!sub) {
			sub = new QMenu(QString::fromUtf8("Prime Broadcaster"), docksMenu);
			sub->setObjectName("pbDocksMenu");
			sub->setIcon(pbLogoIcon());
		}
		// Posto fisso: ultima voce dei pannelli di OBS (sotto «Feed attività di Twitch»), prima del
		// gruppo dei pannelli browser personalizzati. Nel menu di OBS i gruppi sono divisi da linee:
		// comandi / pannelli browser personalizzati / pannelli di OBS e dei plugin / pannelli personalizzati.
		docksMenu->removeAction(sub->menuAction());
		QList<QAction *> acts = docksMenu->actions();
		int seps = 0;
		QAction *before = nullptr;
		for (QAction *a : acts) {
			if (a->isSeparator() && ++seps == 3) {
				before = a;
				break;
			}
		}
		docksMenu->insertMenu(before, sub); // nullptr = in fondo (se non ci sono pannelli personalizzati)
		sub->clear();
		QAction *all = sub->addAction(TR("Apri tutto"));
		QObject::connect(all, &QAction::triggered, [ours]() {
			for (QDockWidget *d : ours) {
				d->setVisible(true);
				d->raise();
			}
		});
		sub->addSeparator();
		for (QDockWidget *d : ours)
			sub->addAction(d->toggleViewAction());
	};
	regroup();
	// OBS ricostruisce il menu: si rimette in ordine ogni volta che si apre
	QObject::connect(docksMenu, &QMenu::aboutToShow, docksMenu, regroup);
}

// Difetto di OBS (visto con la 33.0.3, crash del 29/12 alla chiusura): se l'«Audio del desktop» usa lo stesso
// dispositivo del monitoraggio, il motore audio ne tiene l'indirizzo senza bloccarlo. Quando la fonte viene eliminata
// OBS mette in coda «dimenticala», ma intanto la libera: se il motore passa in quel momento legge memoria sparita
// (obs-audio.c, should_silence_monitored_source). Qui glielo si fa dimenticare prima, e si aspetta che l'abbia fatto.
// Con la raccolta nuova ci pensa OBS a segnarla di nuovo.
static void forgetMonitoredDevice()
{
	if (!obs_get_audio())
		return;
	uint8_t stack[128];
	calldata_t cd;
	calldata_init_fixed(&cd, stack, sizeof(stack));
	calldata_set_ptr(&cd, "source", nullptr);
	signal_handler_signal(obs_get_signal_handler(), "deduplication_changed", &cd);
	// il motore audio fa i lavori in ordine: quando è arrivato a questo, l'altro è fatto
	obs_queue_task(OBS_TASK_AUDIO, [](void *) {}, nullptr, true);
}

static void on_frontend_event(enum obs_frontend_event event, void *)
{
	replay::onEvent(event);
	switch (event) {
	case OBS_FRONTEND_EVENT_STREAMING_STOPPING:
		multistream::onStreamingStopping();
		tiktok::onStreamingStopping();
		Assistant::userStoppedStream = true; // fermata da te: non è una live saltata
		if (dock)
			dock->updateStreamButton(1);
		break;
	case OBS_FRONTEND_EVENT_STREAMING_STARTING:
		if (dock)
			dock->updateStreamButton(1);
		break;
	case OBS_FRONTEND_EVENT_STREAMING_STARTED:
		multistream::onStreamingStarted();
		tiktok::onStreamingStarted();
		Assistant::userStoppedStream = false;
		Assistant::streamDroppedAt = 0;
		if (dock)
			dock->updateStreamButton(2);
		break;
	case OBS_FRONTEND_EVENT_STREAMING_STOPPED:
		tiktok::onStreamingStopping();
		multistream::onStreamingStopping(); // anche se la diretta si è chiusa da sola
		// diretta passata dalla VPS: si rimettono le impostazioni di diretta di prima (Twitch...)
		QTimer::singleShot(500, []() { handoff::restoreService(); });
		if (!Assistant::userStoppedStream)
			Assistant::streamDroppedAt = QDateTime::currentSecsSinceEpoch(); // si è chiusa da sola
		Assistant::userStoppedStream = false;
		if (dock)
			dock->updateStreamButton(0);
		break;
	case OBS_FRONTEND_EVENT_RECORDING_STARTED:
		QTimer::singleShot(0, [] { vod::onRecordingStarted(); });
		if (dock)
			dock->updateStreamButton();
		break;
	case OBS_FRONTEND_EVENT_RECORDING_STOPPED:
		QTimer::singleShot(0, [] { vod::onRecordingStopped(); });
		if (dock)
			dock->updateStreamButton();
		break;
	case OBS_FRONTEND_EVENT_FINISHED_LOADING:
		timed("ripristino diretta", []() { handoff::restoreService(); }); // OBS chiuso male durante una diretta dalla VPS
		handoff::guardStopButton(); // «Interrompi diretta»: chiudere o passarla al telefono
		timed("registrazioni", []() { vod::cleanup(); });
		if (dock) {
			dock->installControlsButton();
			dock->updateStreamButton();
		}
		timed("menu e pannelli", []() {
			groupDocksMenu();
			freeObsDocks();
		});
#ifdef _WIN32
		discord::gridStart(); // griglie automatiche di Discord
#endif
		twoobs::checkLater();  // un altro OBS rimasto aperto?
		updater::checkLater(); // versione nuova del plugin?
		// Prima apertura col plugin: proposta delle impostazioni consigliate
		QTimer::singleShot(2500, [] {
			setupwizard::askOnFirstRun(static_cast<QWidget *>(obs_frontend_get_main_window()));
		});
		[[fallthrough]];
	case OBS_FRONTEND_EVENT_SCENE_COLLECTION_CHANGED:
#ifdef _WIN32
		discord::undoClear(); // l'annulla vale solo per la raccolta di scene in cui è stato fatto
#endif
		if (dock) {
			dock->refreshLocal();
			// dopo il caricamento, così la finestra dei file mancanti di OBS è già aperta
			QTimer::singleShot(800, dock, [] {
				if (dock)
					timed("file mancanti", []() { dock->repairMissing(false); });
			});
		}
		break;
	case OBS_FRONTEND_EVENT_PROFILE_CHANGED: // un altro profilo può voler dire un altro canale
		if (dock)
			dock->refreshState();
		break;
	case OBS_FRONTEND_EVENT_SCENE_COLLECTION_LIST_CHANGED:
	case OBS_FRONTEND_EVENT_SCENE_COLLECTION_RENAMED:
		if (dock)
			dock->refreshLocal();
		break;
	case OBS_FRONTEND_EVENT_SCRIPTING_SHUTDOWN:
	case OBS_FRONTEND_EVENT_SCENE_COLLECTION_CHANGING:
		forgetMonitoredDevice();
		break;
	case OBS_FRONTEND_EVENT_EXIT:
		// Il browser interno va liberato prima che OBS chiuda il suo (altrimenti crash in chiusura)
		twitchweb::shutdown();
		Feed::instance().shutdown();
		subgoal::shutdown();
		Marathon::instance().shutdown();
		Regia::instance().shutdown();
		intercom::stop();
#ifdef _WIN32
		discord::gridStop();
		discord::shutdown();
#endif
		Voice::instance().shutdown();
		Assistant::instance().shutdown();
		dock = nullptr;
		break;
	default:
		break;
	}
}

bool obs_module_load(void)
{
	const qint64 loadStart = QDateTime::currentMSecsSinceEpoch();
	register_phone_source();
#ifdef _WIN32
	discord::registerSource();
#endif
	missingfiles::install();
	accounts::init();
	QObject::connect(&Auth::instance(), &Auth::changed, [] {
		phone_sources_poke();
		Feed::instance().syncDonations(); // StreamElements e Streamlabs uguali su tutti i PC
	});
	// Sentinella: scrive nel log quando l'interfaccia resta bloccata, così si vede chi la blocca
	{
		auto *last = new qint64(QDateTime::currentMSecsSinceEpoch());
		auto *t = new QTimer(QCoreApplication::instance());
		QObject::connect(t, &QTimer::timeout, [last]() {
			qint64 now = QDateTime::currentMSecsSinceEpoch();
			if (now - *last > 700)
				blog(LOG_WARNING, "[prime-broadcaster] interfaccia bloccata per %lld ms", (long long)(now - *last - 200));
			*last = now;
		});
		t->start(200);
	}
	// OBS si apre prima: i servizi partono dopo, uno alla volta, a OBS già aperto
	Assistant::instance().start();
	QTimer::singleShot(2000, [] { qint64 t0 = QDateTime::currentMSecsSinceEpoch(); Regia::instance().start(); blog(LOG_INFO, "[prime-broadcaster] avvio Regia %lld ms", (long long)(QDateTime::currentMSecsSinceEpoch() - t0)); });
	QTimer::singleShot(3000, [] {
		Marathon::instance().start();
		subgoal::start();
	});
	QTimer::singleShot(15000, [] { reports::sendPendingCrash(); }); // crash della volta prima: si manda da solo
	QTimer::singleShot(4000, [] { qint64 t0 = QDateTime::currentMSecsSinceEpoch(); Feed::instance().start(); blog(LOG_INFO, "[prime-broadcaster] avvio Feed %lld ms", (long long)(QDateTime::currentMSecsSinceEpoch() - t0)); });
	QTimer::singleShot(7000, [] { Feed::instance().syncDonations(); });
	QTimer::singleShot(10000, [] { qint64 t0 = QDateTime::currentMSecsSinceEpoch(); Voice::instance().start(); blog(LOG_INFO, "[prime-broadcaster] avvio Voice %lld ms", (long long)(QDateTime::currentMSecsSinceEpoch() - t0)); }); // il riconoscimento vocale è il più pesante

	auto *main = static_cast<QMainWindow *>(obs_frontend_get_main_window());
	timed("pannello Stato", [&]() { dock = new PrimeCastDock(main); });
	if (!obs_frontend_add_dock_by_id("prime-broadcaster", "Stato \xC2\xB7 Prime Broadcaster", dock)) {
		obs_log(LOG_ERROR, "impossibile aggiungere il pannello");
		delete dock;
		dock = nullptr;
		return false;
	}
	obs_frontend_add_event_callback(on_frontend_event, nullptr);
	// Pannelli in più (Pannelli → Feed / Chat Prime Broadcaster)
	timed("pannello Attività", [&]() {
		obs_frontend_add_dock_by_id("prime-broadcaster-feed", "Attivit\xC3\xA0 \xC2\xB7 Prime Broadcaster", new FeedDock(main));
	});
	timed("pannelli Chat", [&]() {
		obs_frontend_add_dock_by_id("prime-broadcaster-chat", "Chat \xC2\xB7 Prime Broadcaster", new ChatDock(main));
		obs_frontend_add_dock_by_id("prime-broadcaster-chat-all", "Chat unificata \xC2\xB7 Prime Broadcaster",
					    new UnifiedChatDock(main));
	});
	// L'assistente non è più un pannello: si apre da Strumenti → Prime Broadcaster → Assistente
	timed("finestra Assistente", [&]() { ClaudeDock::window(main); });
	// Strumenti → Prime Broadcaster ▸ (una voce sola con il sottomenu)
	{
		auto *action = static_cast<QAction *>(obs_frontend_add_tools_menu_qaction("Prime Broadcaster"));
		auto *menu = new QMenu(main);
		auto item = [menu](const QString &text, std::function<void()> go) {
			QObject::connect(menu->addAction(text), &QAction::triggered, menu, [go]() { go(); });
		};
		// prima quello che si usa in diretta, poi gli extra, in fondo impostazioni e aiuto
		item(TR("Sono pronto per la diretta?"), [main]() { precheck::showWindow(main); });
		item(TR("Passaggio telefono ↔ PC"), []() { settingswin::open("passaggio"); });
		menu->addSeparator();
#ifdef _WIN32
		item("Discord", [main]() { discord::openPanel(main); });
#endif
		item("Subgoal", [main]() { subgoal::open(main); });
		item(TR("Timer maratona"), [main]() { Marathon::instance().openWindow(main); });
		item(TR("Assistente"), [main]() {
			QWidget *d = ClaudeDock::window(main);
			d->show();
			d->raise();
		});
		item(TR("Sincronizza webcam e microfono"), [main]() { pcSyncOpen(main); });
		menu->addSeparator();
		item(TR("Impostazioni…"), []() { settingswin::open(); });
		item(TR("Come funziona"), [main]() { pbhelp::open(main); });
		item(TR("Segnala un problema"), [main]() { reports::openDialog(main); });
		action->setMenu(menu);
		action->setIcon(pbLogoIcon());
	}
	switches::start();
	// la versione può restare uguale tra due prove: il commit dice quale build è davvero
	obs_log(LOG_INFO, "plugin caricato (versione %s, build %.7s) in %lld ms", PLUGIN_VERSION, PB_COMMIT,
		(long long)(QDateTime::currentMSecsSinceEpoch() - loadStart));
	return true;
}

void obs_module_unload(void)
{
	obs_frontend_remove_event_callback(on_frontend_event, nullptr);
	Regia::instance().unload();
	music::shutdown();
	Feed::instance().shutdown();
	Voice::instance().shutdown();
	Assistant::instance().unload();
	dock = nullptr;
}
