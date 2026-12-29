#include "accounts.hpp"
#include "i18n.hpp"
#include "safe_file.hpp"
#include "dock.hpp"
#include "multistream.hpp"
#include "pc_sync.hpp"
#include "auth.hpp"
#include "collections.hpp"
#include "config.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>

#include <QAction>
#include <QApplication>
#include <QDir>
#include <QTimer>
#include <QDirIterator>
#include <QDockWidget>
#include <QDialog>
#include <QGridLayout>
#include "settings_window.hpp"
#include "pb_toggle.hpp"
#include "intercom.hpp"
#include "marathon.hpp"
#include "subgoal.hpp"
#include "precheck.hpp"
#include "reports.hpp"
#include "feed_dock.hpp"
#ifdef _WIN32
#include "discord.hpp"
#endif
#include <plugin-support.h>
#include <QDesktopServices>
#include <QUrl>
#include <initializer_list>
#include "registi.hpp"
#include "help.hpp"
#include "vod.hpp"
#include "close_button.hpp"
#include "scroll_hint.hpp"
#include "handoff.hpp"
#include "extras.hpp"
#include <QBoxLayout>
#include <QMainWindow>
#include <QFile>
#include <QFileDialog>
#include <QFileInfo>
#include <QGroupBox>
#include <QJsonDocument>
#include <QJsonObject>
#include <QToolButton>
#include <QHBoxLayout>
#include <QLabel>
#include <QListWidget>
#include <QLocale>
#include <QMessageBox>
#include <QStringList>
#include <QPointer>
#include <QPushButton>
#include <QIcon>
#include <QSizePolicy>
#include <QSignalBlocker>
#include <QFontMetrics>
#include <QPolygonF>
#include <QPixmap>
#include <QPainter>
#include <QEvent>
#include <QRegularExpression>
#include <QProgressBar>
#include "setup_wizard.hpp"
#include <QVBoxLayout>
#include <QCheckBox>
#include <QScrollArea>
#include <algorithm>
#include <QComboBox>
#include <QCryptographicHash>
#include <QDateTime>
#include <QMainWindow>
#include <QSysInfo>
#include <obs-frontend-api.h>
#include "regia.hpp"
#include "assistant.hpp"
#include "twitch.hpp"
#include "donations.hpp"
#include "feed.hpp"
#include "linked.hpp"
#include "voice.hpp"

#include <memory>
#include <thread>

namespace {

QString T(const char *key)
{
	return QString::fromUtf8(obs_module_text(key));
}

bool configured()
{
	return !QString(PRIMECAST_SUPABASE_URL).contains("DA-IMPOSTARE");
}

} // namespace

PrimeCastDock::PrimeCastDock(QWidget *parent) : QWidget(parent)
{
	// Tutto dentro un'area che scorre: il pannello si può stringere quanto si vuole (anche in altezza)
	auto *outer = new QVBoxLayout(this);
	outer->setContentsMargins(0, 0, 0, 0);
	auto *scrollArea = new QScrollArea(this);
	scrollArea->setWidgetResizable(true);
	scrollArea->setFrameShape(QFrame::NoFrame);
	scrollArea->setHorizontalScrollBarPolicy(Qt::ScrollBarAlwaysOff);
	auto *content = new QWidget(scrollArea);
	auto *root = new QVBoxLayout(content);
	scrollArea->setWidget(content);
	scrollhint::attach(scrollArea);
	outer->addWidget(scrollArea);
	setMinimumSize(120, 60);

	auto *top = new QHBoxLayout();
	top->addStretch(1);
	auto *closeButton = new QToolButton(this);
	closeButton->setText(QString::fromUtf8("\u2715"));
	closeButton->setToolTip(T("Dock.CloseTip"));
	closeButton->setAutoRaise(true);
	top->addWidget(closeButton);
	root->addLayout(top);
	connect(closeButton, &QToolButton::clicked, this, [this]() {
		// hide() e non close(): con i pannelli bloccati OBS rifiuta la chiusura
		if (auto *dock = qobject_cast<QDockWidget *>(parentWidget()))
			dock->hide();
	});

	// «Il tuo canale»: con chi si è entrati (Impostazioni → Account e piattaforme)
	settingswin::Card accountCard = settingswin::card(QString(), QString(), true, true);
	accountTitle = accountCard.title;
	account = accountCard.hint;
	accountDot = accountCard.dot;
	loginButton = accountCard.button;
	accountColumn = accountCard.column;
	QWidget *accountBox = accountCard.frame;

	auto *localBox = new QGroupBox(T("Local.Title"), this);
	auto *localLayout = new QVBoxLayout(localBox);
	currentLabel = new QLabel(localBox);
	currentLabel->setWordWrap(true);
	uploadButton = new QPushButton(T("Local.Upload"), localBox);
	repairButton = new QPushButton(T("Local.Repair"), localBox);
	repairButton->setToolTip(T("Local.RepairTip"));
	backupCombo = new QComboBox(localBox);
	backupCombo->setToolTip(T("Backup.Tip"));
	backupCombo->addItem(T("Backup.Off"), 0);
	for (int h : {1, 3, 6, 12, 24})
		backupCombo->addItem(T(h == 1 ? "Backup.EveryHour" : "Backup.EveryHours").arg(h), h);
	localLayout->addWidget(currentLabel);
	localLayout->addWidget(uploadButton);
	localLayout->addWidget(repairButton);
	localLayout->addWidget(backupCombo);
	root->addWidget(localBox);

	auto *cloudBox = new QGroupBox(T("Cloud.Title"), this);
	auto *cloudLayout = new QVBoxLayout(cloudBox);
	list = new QListWidget(cloudBox);
	list->setMinimumHeight(90);
	refreshButton = new QPushButton(T("Cloud.Refresh"), cloudBox);
	useButton = new QPushButton(T("Cloud.Use"), cloudBox);
	deleteButton = new QPushButton(T("Cloud.Delete"), cloudBox);
	auto *buttons = new QHBoxLayout();
	buttons->addWidget(useButton);
	buttons->addWidget(deleteButton);
	cloudLayout->addWidget(list);
	cloudLayout->addLayout(buttons);
	cloudLayout->addWidget(refreshButton);
	root->addWidget(cloudBox, 1);

	// Regia dal telefono: scene, audio e fonti comandati dall'app (anche dai registi autorizzati)
	regiaCheck = new PbToggle(this);
	regiaCheck->setToolTip(T("Regia.Tip"));
	QWidget *regiaRow = settingswin::row(TR("Permetti la regia"), QString(), regiaCheck, &regiaLabel);

	// Aiuto in diretta: avvisi, controllo delle fonti, categoria di Twitch, comandi vocali
	assistCheck = new PbToggle(this);
	popupCheck = new PbToggle(this);
	voiceCheck = new PbToggle(this);
	auto *setupButton = new QPushButton(TR("Apri"), this);
	connect(setupButton, &QPushButton::clicked, this, [this]() { setupwizard::run(this); });
	QWidget *alertsPage = settingswin::column({
		settingswin::row(T("Help.Alerts"), T("Help.AlertsTip"), assistCheck),
		settingswin::row(T("Help.GamePopup"), T("Help.GamePopupTip"), popupCheck),
		settingswin::row(TR("Impostazioni consigliate"), TR("Controlla PC e connessione e prepara OBS per la diretta"), setupButton),
	});
	QWidget *voicePage = settingswin::column({
		settingswin::row(T("Help.Voice"), QString(), voiceCheck, &voiceLabel),
		settingswin::text(T("Help.VoiceTip")),
	});

	// --- Il pannello mostra solo lo Stato; tutto il resto sta nella finestra Impostazioni (voci a sinistra) ---
	localBox->setTitle(TR("Scene · su questo PC"));
	cloudBox->setTitle(TR("Scene · nel cloud"));
	for (QWidget *w : std::initializer_list<QWidget *>{accountBox, localBox, cloudBox, regiaRow, alertsPage, voicePage}) {
		root->removeWidget(w);
		w->setParent(this);
		w->hide(); // si vedono solo nella loro pagina
	}
	const QString general = TR("Generale"), phone = TR("Con il telefono"), inObs = TR("In OBS"), saves = TR("Salvataggi");
	auto opener = [](const QString &title, const QString &hint, std::function<void()> go) {
		auto *b = new QPushButton(TR("Apri"));
		QObject::connect(b, &QPushButton::clicked, b, go);
		return settingswin::row(title, hint, b);
	};
	auto mainWindow = []() { return static_cast<QWidget *>(obs_frontend_get_main_window()); };
	settingswin::addPage({"account", general, "user", TR("Account e piattaforme"),
			      TR("Tutti gli accessi del plugin sono qui, in un posto solo."),
			      [accountBox]() {
				      return settingswin::column({settingswin::section(TR("Il tuo canale")), accountBox, donations::cards(),
								  multistream::section()});
			      },
			      true});
	settingswin::addPage({"avvisi", general, "bell", TR("Avvisi in diretta"),
			      TR("OBS ti avvisa quando qualcosa non va, prima che te lo dica la chat."), [alertsPage]() { return alertsPage; }, true});
	settingswin::addPage({"voce", general, "audio", TR("Comandi vocali"), TR("Comandi OBS parlando, senza toccare niente."),
			      [voicePage]() { return voicePage; }, true});
	settingswin::addPage({"regia", phone, "team", TR("Regia e registi"),
			      TR("Chi può comandare questo OBS dal telefono o dal browser, e cosa può fare."),
			      [regiaRow]() { return settingswin::column({regiaRow, registi::page()}); }, true});
	settingswin::addPage({"passaggio", phone, "swap", TR("Passaggio"),
			      TR("Cosa vede il pubblico mentre la diretta passa da un dispositivo all'altro."), []() { return handoff::page(); }, false});
	settingswin::addPage({"interfono", phone, "head", TR("Interfono"), TR("La voce del regista nelle tue cuffie, mai in diretta."),
			      []() { return intercom::page(); }, false});
	settingswin::addPage({"attivita", inObs, "feed", TR("Attività"), TR("Cosa si vede nel pannello Attività."),
			      []() { return FeedDock::settingsPage(); }, false});
#ifdef _WIN32
	settingswin::addPage({"discord", inObs, "chat", "Discord", TR("Gli amici in chiamata, ognuno nel suo riquadro."),
			      [opener, mainWindow]() {
				      return opener(TR("Posti, griglia e condivisioni"),
						    TR("Si apre in una finestra sua, da tenere accanto a OBS."),
						    [mainWindow]() { discord::openPanel(mainWindow()); });
			      },
			      true});
#endif
	settingswin::addPage({"subgoal", inObs, "goal", "Subgoal", TR("La barra degli abbonati da mettere in live, coi tuoi obiettivi e premi."),
			      [opener, mainWindow]() {
				      return opener(TR("Stile, cosa conta, obiettivi e premi"), TR("Si apre in una finestra sua, con l'anteprima dal vivo."),
						    [mainWindow]() { subgoal::open(mainWindow()); });
			      },
			      true});
	settingswin::addPage({"timer", inObs, "timer", TR("Timer maratona"), TR("Il conto alla rovescia che sale con sub, bit e donazioni."),
			      [opener, mainWindow]() {
				      return opener(TR("Regole, aspetto e barra obiettivo"), TR("Si apre in una finestra sua, con l'anteprima dal vivo."),
						    [mainWindow]() { Marathon::instance().openWindow(mainWindow()); });
			      },
			      true});
	settingswin::addPage({"cloud", saves, "cloud", TR("Scene e registrazioni"), TR("Copie delle tue scene e dei VOD, da ritrovare su ogni PC."),
			      [this, localBox, cloudBox]() { return settingswin::column({localBox, cloudBox, vod::section(this)}); }, true});
	settingswin::addPage({"info", QString(), "info", TR("Informazioni"), QString("Prime Broadcaster %1").arg(PLUGIN_VERSION),
			      [this]() {
				      auto link = [](const QString &title, const QString &label, std::function<void()> go) {
					      auto *b = new QPushButton(label);
					      QObject::connect(b, &QPushButton::clicked, b, go);
					      return settingswin::row(title, QString(), b);
				      };
				      auto web = [](const char *path) {
					      return [path]() { QDesktopServices::openUrl(QUrl(QString(PRIMECAST_FILES_URL) + path)); };
				      };
				      return settingswin::column({
					      link(TR("Come funziona"), TR("Apri"), [this]() { pbhelp::open(this); }),
					      link(TR("Segnala un problema"), TR("Scrivi"), [this]() { reports::openDialog(this); }),
					      link(TR("Informativa sulla privacy"), TR("Leggi"), web("/v1/privacy")),
					      link(TR("Termini di servizio"), TR("Leggi"), web("/v1/termini")),
				      });
			      },
			      true});
	closeButton->hide();

	{
		auto *alertsBox = new QWidget(content);
		stateAlerts = new QVBoxLayout(alertsBox);
		stateAlerts->setContentsMargins(0, 0, 0, 0);
		stateAlerts->setSpacing(8);
		root->addWidget(alertsBox);
		auto row = [&](const QString &title, QLabel *&value, QWidget *&dot) {
			auto *w = new QWidget(content);
			w->setObjectName("pbRow");
			w->setAttribute(Qt::WA_StyledBackground);
			w->setStyleSheet("#pbRow { background: #272a34; border-radius: 6px; }");
			auto *h = new QHBoxLayout(w);
			h->setContentsMargins(10, 6, 10, 6); // le righe col tasto sono alte come le altre
			w->setMinimumHeight(36);
			h->setSpacing(8);
			dot = new QWidget(w);
			dot->setFixedSize(8, 8);
			h->addWidget(dot);
			h->addWidget(new QLabel(title, w));
			h->addStretch(1);
			value = new QLabel(w);
			value->setStyleSheet("color: #A9ABB8;");
			h->addWidget(value);
			root->addWidget(w);
			return w;
		};
		// tasto giallo sulla stessa riga: entrare, o collegare le donazioni
		auto quick = [](QWidget *w) {
			auto *b = new QPushButton(w);
			b->setCursor(Qt::PointingHandCursor);
			b->setStyleSheet("QPushButton { background: #FFC83D; color: #14110A; font-size: 12px; font-weight: 600;"
					 " border: 0; border-radius: 6px; padding: 0 10px; min-height: 24px; max-height: 24px; }"
					 "QPushButton:hover { background: #FFD666; }");
			w->layout()->addWidget(b);
			return b;
		};
		stateLogin = quick(row(QString::fromUtf8("Account"), stateAccount, stateAccountDot));
		connect(stateLogin, &QPushButton::clicked, this, [this]() { onLoginClicked(); });
		{ // OBS su un altro canale: riquadro rosso sotto l'account
			stateChannel = new QFrame(content);
			stateChannel->setObjectName("pbChannel");
			stateChannel->setStyleSheet("#pbChannel { background: rgba(255,90,110,31); border: 1px solid #FF5A6E; border-radius: 6px; }");
			auto *v = new QVBoxLayout(stateChannel);
			v->setContentsMargins(10, 9, 10, 9);
			v->setSpacing(8);
			stateChannelText = new QLabel(stateChannel);
			stateChannelText->setWordWrap(true);
			stateChannelText->setTextFormat(Qt::RichText);
			stateChannelText->setStyleSheet("font-size: 12px; color: #E6E7EE; border: 0; background: transparent;");
			v->addWidget(stateChannelText);
			auto *line = new QWidget(stateChannel);
			auto *h = new QHBoxLayout(line);
			h->setContentsMargins(0, 0, 0, 0);
			QPushButton *fixButton = quick(line);
			fixButton->setText(TR("Sistema"));
			h->addStretch(1);
			connect(fixButton, &QPushButton::clicked, this, []() { accounts::fix(); });
			v->addWidget(line);
			stateChannel->hide();
			root->addWidget(stateChannel);
		}
		accounts::setLogin([this]() { chooseLogin(); });
		stateDonationsRow = row(TR("Donazioni"), stateDonations, stateDonationsDot);
		stateDonationsButton = quick(stateDonationsRow);
		connect(stateDonationsButton, &QPushButton::clicked, this,
			[]() { donations::reconnect(static_cast<QWidget *>(obs_frontend_get_main_window())); });
		connect(&Feed::instance(), &Feed::changed, this, [this]() { refreshDonations(); });
		row(QString::fromUtf8("Regia"), stateRegia, stateRegiaDot);
		row(QString::fromUtf8("Cloud"), stateCloud, stateCloudDot);
		// un tasto solo per i due controlli di prima (fonti e prova prima della live)
		auto *readyButton = new QPushButton(TR("Sono pronto per la diretta?"), content);
		readyButton->setMinimumHeight(36);
		readyButton->setCursor(Qt::PointingHandCursor);
		readyButton->setStyleSheet("QPushButton { background: #FFC83D; color: #14110A; font-weight: 600; border: 0; border-radius: 6px; }"
					   "QPushButton:hover { background: #FFD666; }");
		readyButton->setToolTip(TR("Prima della live: account, microfono, audio del gioco, webcam, scena, titolo e categoria, PC"));
		connect(readyButton, &QPushButton::clicked, this,
			[]() { precheck::showWindow(static_cast<QWidget *>(obs_frontend_get_main_window())); });
		root->addWidget(readyButton);
		auto *grid = new QGridLayout();
		grid->setSpacing(6);
		grid->setContentsMargins(0, 0, 0, 0);
		auto *passButton = new QPushButton(TR("Passaggio"), content);
		auto *setButton = new QPushButton(TR("Impostazioni"), content);
		passButton->setMinimumHeight(30);
		setButton->setMinimumHeight(30);
		connect(passButton, &QPushButton::clicked, this, []() { settingswin::open("passaggio"); });
		connect(setButton, &QPushButton::clicked, this, []() { settingswin::open(); });
		grid->addWidget(passButton, 0, 0);
		grid->addWidget(setButton, 0, 1);
		root->addLayout(grid);
		auto *links = new QLabel(QString("<a style='color:#A9ABB8; text-decoration:none' href='help'>%1</a> · "
						 "<a style='color:#A9ABB8; text-decoration:none' href='report'>%2</a>")
						 .arg(TR("Come funziona"), TR("Segnala un problema")),
					 content);
		links->setAlignment(Qt::AlignCenter);
		links->setWordWrap(true);
		links->setStyleSheet("color: #A9ABB8; font-size: 12px;");
		connect(links, &QLabel::linkActivated, this, [this](const QString &l) {
			if (l == "help")
				pbhelp::open(this);
			else
				reports::openDialog(this);
		});
		root->addWidget(links);
		root->addStretch(1);
		root->addWidget(makeCloseButton(this));
		root->setSpacing(8);
		root->setContentsMargins(12, 12, 12, 12);
		connect(&Assistant::instance(), &Assistant::alertsChanged, this, [this]() { refreshState(); });
		connect(&Regia::instance(), &Regia::statusChanged, this, [this]() { refreshState(); });
		connect(&Auth::instance(), &Auth::changed, this, [this]() { refreshState(); });
		connect(&Twitch::instance(), &Twitch::changed, this, [this]() { refreshState(); });
		auto *t = new QTimer(this);
		connect(t, &QTimer::timeout, this, [this]() { refreshState(); });
		t->start(5000);
	}

	status = new QLabel(this);
	status->setWordWrap(true);
	status->setTextInteractionFlags(Qt::TextSelectableByMouse);
	// Stato e barra in alto, fuori dall'area che scorre: si vedono subito senza scorrere
	status->setContentsMargins(8, 4, 8, 0);
	outer->insertWidget(0, status);

	// Barra verde dell'avanzamento: si vede subito che sta lavorando.
	progressBar = new QProgressBar(this);
	progressBar->setTextVisible(true);
	progressBar->setMinimumHeight(20);
	progressBar->setStyleSheet("QProgressBar { border: 1px solid #3a3a3a; border-radius: 5px; background: #1f1f23;"
				   " color: white; text-align: center; font-weight: bold; }"
				   "QProgressBar::chunk { background-color: #3cdc8c; border-radius: 4px; }");
	progressBar->hide();
	outer->insertWidget(1, progressBar);

	if (QWidget *main = static_cast<QWidget *>(obs_frontend_get_main_window()))
		main->installEventFilter(this);

	connect(loginButton, &QPushButton::clicked, this, &PrimeCastDock::onLoginClicked);
	connect(uploadButton, &QPushButton::clicked, this, &PrimeCastDock::onUploadClicked);
	connect(repairButton, &QPushButton::clicked, this, [this]() { repairMissing(true); });
	connect(useButton, &QPushButton::clicked, this, &PrimeCastDock::onUseClicked);
	connect(deleteButton, &QPushButton::clicked, this, &PrimeCastDock::onDeleteClicked);
	connect(refreshButton, &QPushButton::clicked, this, [this]() { refreshCloud(); });
	connect(list, &QListWidget::itemSelectionChanged, this, [this]() { setBusy(busy); });
	connect(&Auth::instance(), &Auth::changed, this, [this]() {
		refreshAccount();
		refreshCloud();
	});

	assistCheck->setChecked(Assistant::instance().enabled());
	popupCheck->setChecked(Assistant::instance().gamePopup());
	connect(popupCheck, &QCheckBox::toggled, this, [](bool on) { Assistant::instance().setGamePopup(on); });

	// Backup automatico delle scene nel cloud
	loadBackupSettings();
	backupCombo->setCurrentIndex(std::max(0, backupCombo->findData(backupHours)));
	connect(backupCombo, &QComboBox::currentIndexChanged, this, [this](int) {
		backupHours = backupCombo->currentData().toInt();
		saveBackupSettings();
	});
	auto *backupTimer = new QTimer(this);
	connect(backupTimer, &QTimer::timeout, this, [this]() { autoBackup(); });
	backupTimer->start(5 * 60 * 1000);
	connect(assistCheck, &QCheckBox::toggled, this, [](bool on) { Assistant::instance().setEnabled(on); });
	connect(&Twitch::instance(), &Twitch::changed, this, [this]() { refreshAccount(); });
	accountAlso = multistream::alsoHere(Auth::instance().platform(), accountBox);
	accountAlso->hide();
	accountColumn->addWidget(accountAlso);
	connect(&Twitch::instance(), &Twitch::message, this, [this](const QString &m) { setStatus(m, true); });
	voiceCheck->setChecked(Voice::instance().enabled());
	connect(voiceCheck, &QCheckBox::toggled, this, [](bool on) { Voice::instance().setEnabled(on); });
	connect(&Voice::instance(), &Voice::statusChanged, this, [this]() { refreshHelp(); });
	refreshHelp();

	regiaCheck->setChecked(Regia::instance().enabled());
	connect(regiaCheck, &QCheckBox::toggled, this, [](bool on) { Regia::instance().setEnabled(on); });
	connect(&Regia::instance(), &Regia::statusChanged, this, [this]() { refreshRegia(); });
	connect(&Auth::instance(), &Auth::changed, this, [this]() { refreshRegia(); });
	refreshRegia();
	registi::refreshCount([]() {});
	connect(&Auth::instance(), &Auth::changed, this, []() { registi::refreshCount([]() {}); });

	refreshAccount();
	refreshState();
	refreshLocal();
	if (!configured())
		setStatus(T("Error.NotConfigured"), true);
	else
		refreshCloud();
}

PrimeCastDock::~PrimeCastDock()
{
	Auth::instance().cancelLogin();
}

void PrimeCastDock::showDock()
{
	if (auto *dock = qobject_cast<QDockWidget *>(parentWidget())) {
		dock->show();
		dock->raise();
		dock->activateWindow();
	}
}

QMap<QString, QString> PrimeCastDock::locateLargeFiles(const std::vector<LocalFile> &missing, QStringList &warnings)
{
	QMap<QString, QString> fixes;
	QString folder = cloud::largeFilesFolder();
	for (const LocalFile &lf : missing) {
		QString found = cloud::findByNameAndSize(folder, lf.name, lf.size);
		if (found.isEmpty() &&
		    QMessageBox::question(this, T("Dock.Title"),
					  T("Confirm.FindLarge").arg(lf.name, cloud::humanSize(lf.size))) ==
			    QMessageBox::Yes) {
			found = QFileDialog::getOpenFileName(this, T("Dialog.FindLarge").arg(lf.name), folder,
							     lf.name + " (" + lf.name + ");;* (*)");
			if (!found.isEmpty()) {
				folder = QFileInfo(found).absolutePath();
				cloud::setLargeFilesFolder(folder);
			}
		}
		if (found.isEmpty())
			warnings << T("Warn.LargeMissing").arg(lf.name);
		else
			fixes.insert(lf.path, QDir::fromNativeSeparators(found));
	}
	return fixes;
}

void PrimeCastDock::runAsync(std::function<void()> work, std::function<void()> done)
{
	QPointer<PrimeCastDock> self(this);
	std::thread([self, work, done]() {
		work();
		if (!self)
			return;
		QMetaObject::invokeMethod(
			self.data(),
			[self, done]() {
				if (self)
					done();
			},
			Qt::QueuedConnection);
	}).detach();
}

void PrimeCastDock::setBusy(bool b, bool saves)
{
	saving = b && (saves || saving);
	busy = b;
	bool logged = Auth::instance().loggedIn();
	bool ok = configured();
	bool selected = !selectedName().isEmpty();
	loginButton->setEnabled(ok && !busy);
	uploadButton->setEnabled(ok && logged && !busy && !loggingIn);
	repairButton->setEnabled(!busy && !loggingIn);
	refreshButton->setEnabled(ok && logged && !busy && !loggingIn);
	useButton->setEnabled(ok && logged && !busy && !loggingIn && selected);
	deleteButton->setEnabled(ok && logged && !busy && !loggingIn && selected);
	if (!busy)
		progressBar->hide();
}

bool PrimeCastDock::eventFilter(QObject *watched, QEvent *event)
{
	if (event->type() == QEvent::Close && saving && watched != this) {
		QMessageBox box(QMessageBox::Warning, T("Dock.Title"), T("Confirm.CloseWhileBusy"), QMessageBox::NoButton,
				static_cast<QWidget *>(obs_frontend_get_main_window()));
		auto *yes = box.addButton(TR("Chiudi lo stesso"), QMessageBox::AcceptRole);
		auto *no = box.addButton(TR("Annulla"), QMessageBox::RejectRole);
		box.setDefaultButton(no);
		box.setEscapeButton(no);
		box.exec();
		if (box.clickedButton() != yes) {
			event->ignore();
			return true;
		}
	}
	return QWidget::eventFilter(watched, event);
}

void PrimeCastDock::setStatus(const QString &text, bool error)
{
	status->setStyleSheet(error ? "color: #ff6b6b;" : "");
	status->setText(text);

	if (!busy || error) {
		progressBar->hide();
		return;
	}
	// Se il messaggio ha una percentuale la barra la segue, altrimenti scorre (lavoro in corso).
	static const QRegularExpression pctRe("(\\d{1,3})%");
	QRegularExpressionMatch m = pctRe.match(text);
	if (m.hasMatch()) {
		progressBar->setRange(0, 100);
		progressBar->setValue(qBound(0, m.captured(1).toInt(), 100));
		progressBar->setFormat("%p%");
	} else {
		progressBar->setRange(0, 0);
		progressBar->setFormat("");
	}
	progressBar->show();
}

void PrimeCastDock::showResult(const QString &message, const QStringList &warnings)
{
	if (warnings.isEmpty()) {
		setStatus(message);
		return;
	}
	// sono avvisi, non errori: in giallo (il rosso resta solo per quando qualcosa non è riuscito)
	setStatus(message + "\n" + T("Warn.Header") + "\n• " + warnings.join("\n• "));
	status->setStyleSheet("color: #FFC83D;");
}

QString PrimeCastDock::selectedName() const
{
	int row = list->currentRow();
	if (row < 0 || row >= (int)cloudItems.size() || !list->currentItem() || !list->currentItem()->isSelected())
		return QString();
	return cloudItems[row].name;
}

void PrimeCastDock::refreshAccount()
{
	Auth &auth = Auth::instance();
	const bool logged = auth.loggedIn();
	const QString platform = auth.platform();
	const QString label = Auth::platformLabel(platform);
	accountRelink = false;
	accountTitle->setText(logged ? auth.displayName() : T("Account.NotLogged"));
	if (loggingIn) {
		account->setText(T("Account.Waiting"));
		loginButton->setText(T("Account.Cancel"));
	} else if (!logged) {
		account->setText(TR("Entra con Twitch, Kick o YouTube: è l’unico accesso che serve per usare il plugin"));
		loginButton->setText(T("Account.Login"));
	} else if (platform == "twitch" && !Twitch::instance().linked()) {
		// il permesso di Twitch è scaduto o è stato tolto: si rimette da qui
		accountRelink = true;
		account->setText(TR("Twitch · permesso scaduto: senza non arrivano follow e sub, e titolo e categoria non si cambiano"));
		loginButton->setText(Twitch::instance().linking() ? TR("In attesa…") : TR("Ricollega"));
	} else {
		account->setText(label + QString::fromUtf8(" · ") +
				 (platform == "twitch" ? TR("follow, sub, bit, raid, chat, titolo e categoria") : TR("chat e diretta")));
		loginButton->setText(TR("Cambia account"));
	}
	settingswin::setDot(accountDot, !logged ? "#5C5F6B" : accountRelink ? "#FFC83D" : "#3CDC8C");
	settingswin::setMain(loginButton, !loggingIn && (!logged || accountRelink));
	// OBS manda la diretta altrove: si può mandarla anche al canale con cui si è entrati
	if (accountAlso) {
		QSignalBlocker quiet(accountAlso);
		if (accountAlso->property("p").toString() != platform) {
			auto *fresh = multistream::alsoHere(platform, accountAlso->parentWidget());
			fresh->setProperty("p", platform);
			accountColumn->replaceWidget(accountAlso, fresh);
			quiet.unblock();
			accountAlso->deleteLater();
			accountAlso = fresh;
		}
		accountAlso->setVisible(logged && linked::has(platform) && multistream::obsStreamsElsewhere(platform));
	}
	refreshDonations();
	setBusy(busy);
}

// Riga «Donazioni» del pannello Stato: si vede che manca il collegamento, o che è scaduto
void PrimeCastDock::refreshDonations()
{
	if (!stateDonationsRow)
		return;
	donations::State st = donations::state();
	bool none = st == donations::State::None, expired = st == donations::State::Expired;
	bool wait = none && !Feed::instance().seSynced; // all'avvio: non si sa ancora se nell'account c'è già
	stateDonationsRow->setVisible(Auth::instance().loggedIn() && !(none && donations::notWanted()));
	stateDonations->setText(wait ? QString::fromUtf8("…") : expired ? TR("scaduto") : donations::summary());
	stateDonations->setVisible(!none || wait);
	stateDonationsButton->setText(expired ? TR("Rientra") : TR("Collega"));
	stateDonationsButton->setVisible(expired || (none && !wait));
	settingswin::setDot(stateDonationsDot, expired ? "#FF5A6E" : wait ? "#5C5F6B" : none ? "#FFC83D" : "#3CDC8C");
}

void PrimeCastDock::refreshLocal()
{
	currentLabel->setText(T("Local.Current").arg(collections::current()));
}

void PrimeCastDock::refreshCloud(bool quiet)
{
	if (!configured() || !Auth::instance().loggedIn()) {
		cloudItems.clear();
		list->clear();
		setBusy(busy);
		return;
	}
	if (busy)
		return;

	setBusy(true);
	if (!quiet)
		setStatus(T("Progress.List"));
	auto items = std::make_shared<std::vector<CloudCollection>>();
	auto error = std::make_shared<QString>();
	runAsync([items, error]() { cloud::list(*items, *error); },
		 [this, items, error, quiet]() {
			 cloudItems = *items;
			 list->clear();
			 QLocale locale;
			 for (const CloudCollection &c : cloudItems)
				 list->addItem(T("Cloud.Item")
						       .arg(c.name, c.device,
							    locale.toString(c.updated, QLocale::ShortFormat)));
			 if (!error->isEmpty())
				 setStatus(*error, true);
			 else if (!quiet)
				 setStatus(cloudItems.empty() ? T("Cloud.Empty") : QString());
			 setBusy(false);
		 });
}

void PrimeCastDock::onLoginClicked()
{
	Auth &auth = Auth::instance();
	if (loggingIn) {
		auth.cancelLogin();
		loggingIn = false;
		refreshAccount();
		setStatus(QString());
		return;
	}
	if (accountRelink) {
		if (!Twitch::instance().linking()) {
			Twitch::instance().startLink();
			setStatus(T("Help.TwitchLinking"), false);
			refreshAccount();
		}
		return;
	}
	// più account su questo PC: si passa dall'uno all'altro senza rifare l'accesso
	if (accounts::any())
		accounts::open(this);
	else
		chooseLogin();
}

// Accesso nuovo: si sceglie la piattaforma con cui si fanno le dirette (Twitch, Kick o YouTube)
void PrimeCastDock::chooseLogin()
{
	Auth &auth = Auth::instance();
	if (loggingIn)
		return;
	if (auth.loggedIn() && obs_frontend_streaming_active()) {
		QMessageBox::information(this, T("Dock.Title"), TR("Sei in diretta: l’account si cambia a live finita."));
		return;
	}
	QMessageBox choose(this);
	choose.setWindowTitle(T("Dock.Title"));
	choose.setText(auth.loggedIn() ? TR("Con quale account vuoi entrare?") : T("Account.Choose"));
	QPushButton *bTwitch = choose.addButton("Twitch", QMessageBox::AcceptRole);
	QPushButton *bKick = choose.addButton("Kick", QMessageBox::AcceptRole);
	QPushButton *bYoutube = choose.addButton("YouTube", QMessageBox::AcceptRole);
	choose.addButton(T("Account.ChooseCancel"), QMessageBox::RejectRole);
	bTwitch->setStyleSheet("QPushButton{background:#9146FF;color:white;font-weight:bold;padding:6px 14px;}");
	bKick->setStyleSheet("QPushButton{background:#53FC18;color:#0B0B0B;font-weight:bold;padding:6px 14px;}");
	bYoutube->setStyleSheet("QPushButton{background:#FF0033;color:white;font-weight:bold;padding:6px 14px;}");
	choose.exec();
	QString platform;
	if (choose.clickedButton() == bTwitch)
		platform = "twitch";
	else if (choose.clickedButton() == bKick)
		platform = "kick";
	else if (choose.clickedButton() == bYoutube)
		platform = "youtube";
	if (platform.isEmpty())
		return;

	loggingIn = true;
	refreshAccount();
	setStatus(T("Account.BrowserOpened"));
	QPointer<PrimeCastDock> self(this);
	const QString before = auth.userId();
	auth.startLogin(platform, [self, before](bool ok, QString error) {
		if (!self)
			return;
		self->loggingIn = false;
		self->refreshAccount();
		if (!ok) {
			self->setStatus(error, true);
			return;
		}
		self->setStatus(T("Done.Login"));
		// prima OBS sull'account nuovo; il permesso per categoria e titolo arriva già insieme all'accesso, restano
		// solo le donazioni
		accounts::afterLogin(before, []() {
			donations::askAfterLogin(static_cast<QWidget *>(obs_frontend_get_main_window()));
		});
	});
}

void PrimeCastDock::onUploadClicked()
{
	QString name = collections::current();
	for (const CloudCollection &c : cloudItems) {
		if (c.name != name)
			continue;
		QString question =
			T("Confirm.Overwrite").arg(name, c.device, QLocale().toString(c.updated, QLocale::ShortFormat));
		if (QMessageBox::question(this, T("Dock.Title"), question) != QMessageBox::Yes)
			return;
		break;
	}

	setBusy(true, true);
	setStatus(T("Progress.Saving"));
	QPointer<PrimeCastDock> self(this);
	collections::readCurrent(this, [self](QString name, QByteArray json, QString readError) {
		if (!self)
			return;
		if (!readError.isEmpty()) {
			self->setStatus(readError, true);
			self->setBusy(false);
			return;
		}
		// Video troppo grandi per il cloud normale: si chiede se comprimerli per lo spazio dei file grandi.
		bool compress = false;
		std::vector<LocalFile> big = cloud::largeFiles(json);
		bool anyVideo = false;
		QString list;
		for (const LocalFile &lf : big) {
			list += QString("\n• %1 (%2)").arg(lf.name, cloud::humanSize(lf.size));
			QString ext = QFileInfo(lf.name).suffix().toLower();
			anyVideo = anyVideo || QStringList{"mp4", "mov", "mkv",  "webm", "avi", "flv", "m4v",
							   "ts",  "mts", "m2ts", "wmv",  "mpg", "mpeg"}
						       .contains(ext);
		}
		if (!big.empty()) {
			QMessageBox box(self);
			box.setWindowTitle(T("Dock.Title"));
			box.setIcon(QMessageBox::Question);
			box.setText(T(anyVideo ? "Confirm.BigVideos" : "Confirm.BigFiles").arg(list));
			QPushButton *yes = box.addButton(T(anyVideo ? "Button.Compress" : "Button.UploadBig"),
							 QMessageBox::AcceptRole);
			QPushButton *keep = box.addButton(T("Button.KeepLocal"), QMessageBox::NoRole);
			// La X (o Esc) annulla il caricamento: non parte niente
			QPushButton *cancel = box.addButton(TR("Annulla"), QMessageBox::RejectRole);
			box.setEscapeButton(cancel);
			box.setDefaultButton(yes);
			box.exec();
			if (!self)
				return;
			if (box.clickedButton() != yes && box.clickedButton() != keep) {
				self->setBusy(false);
				self->setStatus(QString::fromUtf8("Caricamento annullato."));
				return;
			}
			compress = box.clickedButton() == yes;
		}

		auto warnings = std::make_shared<QStringList>();
		auto error = std::make_shared<QString>();
		auto ok = std::make_shared<bool>(false);
		Progress progress = [self](const QString &text) {
			if (!self)
				return;
			QMetaObject::invokeMethod(
				self.data(),
				[self, text]() {
					if (self)
						self->setStatus(text);
				},
				Qt::QueuedConnection);
		};
		self->runAsync([=]() { *ok = cloud::upload(name, json, progress, *warnings, *error, compress); },
			       [self, name, warnings, error, ok]() {
				       self->setBusy(false);
				       if (!*ok) {
					       self->setStatus(*error, true);
					       return;
				       }
				       self->refreshCloud(true);
				       self->showResult(T("Done.Upload").arg(name), *warnings);
			       });
	});
}

void PrimeCastDock::onUseClicked()
{
	QString name = selectedName();
	if (name.isEmpty())
		return;

	char **names = obs_frontend_get_scene_collections();
	bool exists = false;
	for (char **n = names; n && *n; n++)
		exists = exists || QString::fromUtf8(*n) == name;
	bfree(names);

	QString target = name;
	if (exists) {
		QMessageBox box(this);
		box.setWindowTitle(T("Dock.Title"));
		box.setIcon(QMessageBox::Question);
		box.setText(T("Confirm.ReplaceOrKeep").arg(name));
		QPushButton *keep = box.addButton(T("Button.KeepBoth"), QMessageBox::AcceptRole);
		QPushButton *replace = box.addButton(T("Button.Replace"), QMessageBox::DestructiveRole);
		box.addButton(QMessageBox::Cancel);
		box.setDefaultButton(keep);
		box.exec();
		if (box.clickedButton() == keep) {
			// Nome libero: "Nome (dal cloud)", "Nome (dal cloud 2)", ...
			char **all = obs_frontend_get_scene_collections();
			QStringList names;
			for (char **n = all; n && *n; n++)
				names << QString::fromUtf8(*n);
			bfree(all);
			target = T("Collection.FromCloud").arg(name);
			for (int i = 2; names.contains(target); i++)
				target = T("Collection.FromCloudN").arg(name).arg(i);
		} else if (box.clickedButton() != replace) {
			return;
		}
	}

	setBusy(true, true);
	auto json = std::make_shared<QByteArray>();
	auto warnings = std::make_shared<QStringList>();
	auto error = std::make_shared<QString>();
	auto ok = std::make_shared<bool>(false);
	auto missing = std::make_shared<std::vector<LocalFile>>();
	QPointer<PrimeCastDock> self(this);
	Progress progress = [self](const QString &text) {
		if (!self)
			return;
		QMetaObject::invokeMethod(
			self.data(),
			[self, text]() {
				if (self)
					self->setStatus(text);
			},
			Qt::QueuedConnection);
	};
	runAsync([=]() { *ok = cloud::download(name, *json, progress, *warnings, *missing, *error); },
		 [this, name, target, json, warnings, error, ok, missing]() {
			 setBusy(false);
			 if (!*ok) {
				 setStatus(*error, true);
				 return;
			 }
			 if (!missing->empty())
				 *json = cloud::replacePaths(*json, locateLargeFiles(*missing, *warnings));
			 QString applyError;
			 if (target != name) {
				 QJsonObject o = QJsonDocument::fromJson(*json).object();
				 o["name"] = target;
				 *json = QJsonDocument(o).toJson(QJsonDocument::Indented);
			 }
			 if (!collections::apply(target, *json, applyError)) {
				 setStatus(applyError, true);
				 return;
			 }
			 refreshLocal();
			 showResult(T("Done.Download").arg(target), *warnings);
		 });
}

void PrimeCastDock::onDeleteClicked()
{
	QString name = selectedName();
	if (name.isEmpty())
		return;
	if (QMessageBox::question(this, T("Dock.Title"), T("Confirm.Delete").arg(name)) != QMessageBox::Yes)
		return;

	setBusy(true, true);
	auto error = std::make_shared<QString>();
	auto ok = std::make_shared<bool>(false);
	runAsync([=]() { *ok = cloud::remove(name, *error); },
		 [this, name, error, ok]() {
			 setBusy(false);
			 if (!*ok) {
				 setStatus(*error, true);
				 return;
			 }
			 refreshCloud(true);
			 setStatus(T("Done.Delete").arg(name));
		 });
}

namespace {

bool collectSource(void *param, obs_source_t *source)
{
	auto *list = static_cast<std::vector<obs_source_t *> *>(param);
	if (obs_source_t *ref = obs_source_get_ref(source))
		list->push_back(ref);
	return true;
}

void collectFilter(obs_source_t *, obs_source_t *filter, void *param)
{
	auto *list = static_cast<std::vector<obs_source_t *> *>(param);
	if (obs_source_t *ref = obs_source_get_ref(filter))
		list->push_back(ref);
}

size_t missingCount(const std::vector<obs_source_t *> &sources)
{
	size_t count = 0;
	for (obs_source_t *src : sources) {
		obs_missing_files_t *files = obs_source_get_missing_files(src);
		count += obs_missing_files_count(files);
		obs_missing_files_destroy(files);
	}
	return count;
}

std::vector<obs_source_t *> allSources()
{
	std::vector<obs_source_t *> sources;
	obs_enum_all_sources(collectSource, &sources);
	size_t n = sources.size();
	for (size_t i = 0; i < n; i++)
		obs_source_enum_filters(sources[i], collectFilter, &sources);
	return sources;
}

void releaseAll(std::vector<obs_source_t *> &sources)
{
	for (obs_source_t *src : sources)
		obs_source_release(src);
	sources.clear();
}

} // namespace

void PrimeCastDock::repairMissing(bool manual)
{
	if (busy || repairing)
		return;

	// All'avvio si guarda prima, in un altro thread, se manca qualcosa: il controllo di OBS cerca ogni file sul
	// disco e bloccava la finestra (se non manca niente, che è il caso normale, qui si finisce subito)
	if (!manual) {
		auto json = std::make_shared<std::vector<QByteArray>>();
		std::vector<obs_source_t *> all = allSources();
		for (obs_source_t *src : all) {
			obs_data_t *data = obs_source_get_settings(src);
			json->push_back(QByteArray(obs_data_get_json(data)));
			obs_data_release(data);
		}
		releaseAll(all);
		auto missing = std::make_shared<bool>(false);
		runAsync([json, missing]() { *missing = cloud::anyMissing(*json); },
			 [this, missing]() {
				 if (*missing)
					 repairFound(false);
			 });
		return;
	}
	repairFound(manual);
}

void PrimeCastDock::repairFound(bool manual)
{
	if (busy || repairing)
		return;
	std::vector<obs_source_t *> sources = allSources();
	if (missingCount(sources) == 0) {
		releaseAll(sources);
		if (manual)
			setStatus(T("Repair.NothingMissing"));
		return;
	}

	auto weak = std::make_shared<std::vector<obs_weak_source_t *>>();
	auto settings = std::make_shared<std::vector<QByteArray>>();
	for (obs_source_t *src : sources) {
		obs_data_t *data = obs_source_get_settings(src);
		settings->push_back(QByteArray(obs_data_get_json(data)));
		obs_data_release(data);
		weak->push_back(obs_source_get_weak_source(src));
	}
	releaseAll(sources);

	repairing = true;
	setBusy(busy);
	setStatus(T("Repair.Working"));
	auto changed = std::make_shared<std::vector<bool>>();
	auto fixed = std::make_shared<int>(0);
	auto unresolved = std::make_shared<QStringList>();
	auto error = std::make_shared<QString>();
	runAsync([=]() { cloud::repairSettings(*settings, *changed, *fixed, *unresolved, *error); },
		 [this, weak, settings, changed, fixed, unresolved, error, manual]() {
			 for (size_t i = 0; i < weak->size(); i++) {
				 obs_source_t *src = obs_weak_source_get_source((*weak)[i]);
				 if (src && i < changed->size() && (*changed)[i]) {
					 obs_data_t *data = obs_data_create_from_json((*settings)[i].constData());
					 obs_source_update(src, data);
					 obs_data_release(data);
				 }
				 obs_source_release(src);
				 obs_weak_source_release((*weak)[i]);
			 }
			 repairing = false;
			 setBusy(busy);

			 if (*fixed > 0) {
				 obs_frontend_save();
				 // la finestra "File non trovati" di OBS ora è superata: la chiudo e,
				 // se manca ancora qualcosa, la riapro aggiornata
				 for (QWidget *w : QApplication::topLevelWidgets()) {
					 if (QString(w->metaObject()->className()) == "OBSMissingFiles")
						 w->close();
				 }
				 std::vector<obs_source_t *> after = allSources();
				 size_t still = missingCount(after);
				 releaseAll(after);
				 if (still > 0) {
					 auto *main = static_cast<QWidget *>(obs_frontend_get_main_window());
					 if (QAction *show = main ? main->findChild<QAction *>("actionShowMissingFiles")
								  : nullptr)
						 QTimer::singleShot(300, show, &QAction::trigger);
				 }
			 }

			 QString msg = *fixed > 0 ? T("Repair.Done").arg(*fixed) : T("Repair.NoneFound");
			 if (!error->isEmpty())
				 msg += "\n" + *error;
			 if (*fixed > 0 || manual || !unresolved->isEmpty())
				 showResult(msg,
					    unresolved->isEmpty()
						    ? QStringList()
						    : QStringList{T("Repair.Unresolved").arg(unresolved->join(", "))});
		 });
}

void PrimeCastDock::refreshRegia()
{
	if (!Regia::instance().enabled())
		regiaLabel->setText(T("Regia.Off"));
	else if (!Auth::instance().loggedIn())
		regiaLabel->setText(T("Regia.NeedLogin"));
	else if (Regia::instance().connected())
			regiaLabel->setText("<span style='color:#3CDC8C'>" + TR("● Collegata") + "</span>");
	else
		regiaLabel->setText(T("Regia.Connecting"));
}

void PrimeCastDock::refreshHelp()
{
	voiceLabel->setText(Voice::instance().enabled() ? Voice::instance().status() : T("Help.VoiceHint"));
}

// --- backup automatico ------------------------------------------------------------------------

static QString backupSettingsPath()
{
	char *path = obs_module_config_path("backup.json");
	QString out = QString::fromUtf8(path ? path : "");
	bfree(path);
	return out;
}

void PrimeCastDock::loadBackupSettings()
{
	QFile f(backupSettingsPath());
	if (!f.open(QIODevice::ReadOnly))
		return;
	QJsonObject o = QJsonDocument::fromJson(f.readAll()).object();
	backupHours = o.value("hours").toInt(0);
	backupState = o.value("collections").toObject();
}

void PrimeCastDock::saveBackupSettings()
{
	QJsonObject o;
	o["hours"] = backupHours;
	o["collections"] = backupState;
	pbSaveFile(backupSettingsPath(), QJsonDocument(o).toJson());
}

// Ogni tot ore carica la raccolta di scene attuale, solo se è cambiata. Mai durante la diretta o la
// registrazione (la compressione dei video pesa) e mai sopra una copia più nuova fatta da un altro PC.
void PrimeCastDock::autoBackup()
{
	if (backupHours <= 0 || busy || !Auth::instance().loggedIn() || obs_frontend_streaming_active() ||
	    obs_frontend_recording_active())
		return;
	QString name = collections::current();
	QJsonObject st = backupState.value(name).toObject();
	qint64 now = QDateTime::currentSecsSinceEpoch();
	qint64 last = (qint64)st.value("time").toDouble();
	if (now - last < (qint64)backupHours * 3600)
		return;
	for (const CloudCollection &c : cloudItems) {
		if (c.name == name && c.device != QSysInfo::machineHostName() && c.updated.toSecsSinceEpoch() > last) {
			setStatus(T("Backup.NewerElsewhere").arg(name, c.device), true);
			st["time"] = (double)now; // si riprova al prossimo giro
			backupState[name] = st;
			saveBackupSettings();
			return;
		}
	}
	QPointer<PrimeCastDock> self(this);
	collections::readCurrent(this, [self, name, now](QString current, QByteArray json, QString readError) {
		if (!self || !readError.isEmpty() || current != name)
			return;
		QString hash = QString::fromLatin1(QCryptographicHash::hash(json, QCryptographicHash::Sha1).toHex());
		QJsonObject st = self->backupState.value(name).toObject();
		if (st.value("hash").toString() == hash) {
			st["time"] = (double)now;
			self->backupState[name] = st;
			self->saveBackupSettings();
			return;
		}
		self->setBusy(true, true);
		self->setStatus(T("Backup.Running").arg(name));
		auto warnings = std::make_shared<QStringList>();
		auto error = std::make_shared<QString>();
		auto ok = std::make_shared<bool>(false);
		Progress progress = [self](const QString &text) {
			QMetaObject::invokeMethod(
				self.data(),
				[self, text]() {
					if (self)
						self->setStatus(text);
				},
				Qt::QueuedConnection);
		};
		self->runAsync([=]() { *ok = cloud::upload(name, json, progress, *warnings, *error, true); },
			       [self, name, hash, now, error, ok]() {
				       self->setBusy(false);
				       if (!*ok) {
					       self->setStatus(T("Backup.Failed").arg(*error), true);
					       return;
				       }
				       QJsonObject st;
				       st["time"] = (double)now;
				       st["hash"] = hash;
				       self->backupState[name] = st;
				       self->saveBackupSettings();
				       self->refreshCloud(true);
				       self->setStatus(
					       T("Backup.Done")
						       .arg(name, QLocale().toString(QDateTime::currentDateTime(),
										     QLocale::ShortFormat)));
			       });
	});
}

// --- tasto nei Controlli di OBS -----------------------------------------------------------------

void PrimeCastDock::installControlsButton()
{
	auto *main = static_cast<QMainWindow *>(obs_frontend_get_main_window());
	if (!main || main->findChild<QPushButton *>("primeBroadcasterButton"))
		return;
	QPushButton *settings = main->findChild<QPushButton *>("settingsButton");
	if (!settings || !settings->parentWidget())
		return;
	auto *box = qobject_cast<QBoxLayout *>(settings->parentWidget()->layout());
	if (!box) {
		// Il tasto può essere dentro un sotto-layout: si cerca quello che lo contiene
		for (QBoxLayout *l : settings->parentWidget()->findChildren<QBoxLayout *>())
			if (l->indexOf(settings) >= 0)
				box = l;
	}
	if (!box || box->indexOf(settings) < 0)
		return;
	auto *button = new QPushButton(TR("Prime Broadcaster"), settings->parentWidget());
	button->setObjectName("primeBroadcasterButton");
	button->setCursor(Qt::PointingHandCursor);
	button->setMinimumHeight(settings->minimumHeight());
	// Giallo come il logo
	button->setStyleSheet("QPushButton { background-color: #ffc83d; color: #14110a; font-weight: bold;"
			      " border: none; border-radius: 4px; padding: 4px 8px; }"
			      "QPushButton:hover { background-color: #ffd666; }"
			      "QPushButton:pressed { background-color: #e6b02e; }");
	box->insertWidget(box->indexOf(settings), button);
	QPointer<PrimeCastDock> self(this);
	connect(button, &QPushButton::clicked, this, [self]() {
		if (!self)
			return;
		auto *dock = qobject_cast<QDockWidget *>(self->parentWidget());
		if (dock && dock->isVisible() && !dock->isFloating())
			dock->raise();
		self->showDock();
	});
	installPauseButton();
}

// Tasto «Pausa» accanto ad «Avvia la trasmissione»: scena «Torno subito» e tutto l'audio spento,
// la diretta resta collegata. Lo stesso comando della pausa dal telefono e dalla regia.
void PrimeCastDock::installPauseButton()
{
	auto *main = static_cast<QMainWindow *>(obs_frontend_get_main_window());
	if (!main || main->findChild<QPushButton *>("primeBroadcasterPause"))
		return;
	QPushButton *stream = main->findChild<QPushButton *>("streamButton");
	if (!stream || !stream->parentWidget())
		return;
	QBoxLayout *box = qobject_cast<QBoxLayout *>(stream->parentWidget()->layout());
	if (!box || box->indexOf(stream) < 0) {
		box = nullptr;
		for (QBoxLayout *l : stream->parentWidget()->findChildren<QBoxLayout *>())
			if (l->indexOf(stream) >= 0)
				box = l;
	}
	if (!box)
		return;
	auto *pause = new QPushButton(TR("Pausa"), stream->parentWidget());
	pause->setObjectName("primeBroadcasterPause");
	pause->setCursor(Qt::PointingHandCursor);
	pause->setMinimumHeight(stream->minimumHeight());
	pause->setToolTip(TR("Mette «Torno subito» e spegne tutto l'audio; la diretta resta collegata. "
					    "«Riprendi» rimette la scena e l'audio di prima."));
	// stretto: lo spazio resta ad «Avvia la trasmissione»
	pause->setSizePolicy(QSizePolicy::Fixed, QSizePolicy::Preferred);
	pause->setIconSize(QSize(12, 12));
	// a DESTRA di «Avvia la trasmissione»: nei Controlli di OBS i tasti stanno in colonna, quindi il
	// tasto di OBS e la pausa si mettono insieme in una riga (prima la pausa finiva sotto, a tutta riga)
	bool vertical = box->direction() == QBoxLayout::TopToBottom || box->direction() == QBoxLayout::BottomToTop;
	if (vertical) {
		int idx = box->indexOf(stream);
		auto *row = new QWidget(stream->parentWidget());
		row->setObjectName("primeBroadcasterStreamRow");
		auto *h = new QHBoxLayout(row);
		h->setContentsMargins(0, 0, 0, 0);
		h->setSpacing(box->spacing() >= 0 ? box->spacing() : 4);
		box->removeWidget(stream);
		box->insertWidget(idx, row);
		h->addWidget(stream, 1);
		h->addWidget(pause, 0);
	} else {
		box->insertWidget(box->indexOf(stream) + 1, pause, 0);
	}
	// simbolo disegnato (due barre per la pausa, triangolo per riprendere): uguale su ogni Windows
	auto icon = [](bool play, const QColor &c) {
		qreal dpr = 2.0;
		QPixmap pm(QSize(12, 12) * dpr);
		pm.setDevicePixelRatio(dpr);
		pm.fill(Qt::transparent);
		QPainter p(&pm);
		p.setRenderHint(QPainter::Antialiasing);
		p.setPen(Qt::NoPen);
		p.setBrush(c);
		if (play) {
			QPolygonF tri;
			tri << QPointF(2.5, 1.5) << QPointF(10.5, 6.0) << QPointF(2.5, 10.5);
			p.drawPolygon(tri);
		} else {
			p.drawRoundedRect(QRectF(2.0, 1.5, 3.0, 9.0), 1.0, 1.0);
			p.drawRoundedRect(QRectF(7.0, 1.5, 3.0, 9.0), 1.0, 1.0);
		}
		return QIcon(pm);
	};
	auto paint = [pause, icon]() {
		bool on = extras::emergencyOn();
		// c'è solo in diretta (o mentre la pausa è attiva, per poterla togliere)
		pause->setVisible(on || obs_frontend_streaming_active());
		QColor fg = on ? QColor(0x14, 0x11, 0x0a) : pause->palette().color(QPalette::ButtonText);
		pause->setIcon(icon(on, fg));
		pause->setText(on ? QString::fromUtf8("Riprendi") : QString::fromUtf8("Pausa"));
		pause->setStyleSheet(on ? "QPushButton { background-color: #ff9f1a; color: #14110a; font-weight: bold;"
					  " border: none; border-radius: 4px; padding: 4px 8px; }"
					: QString("QPushButton { padding: 4px 8px; }"));
		// larghezza giusta per la scritta più lunga, così non salta passando da Pausa a Riprendi
		QFont f = pause->font();
		f.setBold(true);
		int w = QFontMetrics(f).horizontalAdvance(QString::fromUtf8("Riprendi")) + 12 + 6 + 20;
		pause->setFixedWidth(w);
	};
	connect(pause, &QPushButton::clicked, pause, [paint]() {
		extras::emergency(!extras::emergencyOn());
		paint();
	});
	// la pausa si può mettere anche dal telefono o dalla regia: il tasto si aggiorna da solo
	auto *t = new QTimer(pause);
	connect(t, &QTimer::timeout, pause, paint);
	t->start(500);
	paint();
}

// Tasto «Avvia la trasmissione» di OBS: verde quando sei fuori onda, rosso quando sei in diretta,
// arancione mentre parte o si ferma.
void PrimeCastDock::updateStreamButton(int state)
{
	auto *main = static_cast<QMainWindow *>(obs_frontend_get_main_window());
	QPushButton *button = main ? main->findChild<QPushButton *>("streamButton") : nullptr;
	// Registrazione: colore di OBS da ferma, rossa solo mentre registra
	if (QPushButton *rec = main ? main->findChild<QPushButton *>("recordButton") : nullptr)
		rec->setStyleSheet(obs_frontend_recording_active()
					   ? "QPushButton, QPushButton:checked { background-color: #c62828; color: white; font-weight: bold;"
					     " border: none; border-radius: 4px; padding: 4px 8px; }"
					     "QPushButton:hover, QPushButton:checked:hover { background-color: #d84343; }"
					   : "");
	if (!button)
		return;
	if (state < 0)
		state = obs_frontend_streaming_active() ? 2 : 0;
	if (state == 0) {
		button->setStyleSheet(""); // ferma: colore normale di OBS, così non sembra di essere in live
		return;
	}
	const char *color = state == 2 ? "#c62828" : "#ef6c00";
	const char *hover = state == 2 ? "#d84343" : "#f57c00";
	button->setStyleSheet(QString("QPushButton, QPushButton:checked { background-color: %1; color: white;"
				      " font-weight: bold; border: none; border-radius: 4px; padding: 4px 8px; }"
				      "QPushButton:hover, QPushButton:checked:hover { background-color: %2; }")
				      .arg(color, hover));
}

// Pannello Stato: avvisi dell'assistente in rosso, poi le righe (pallino verde/giallo/grigio)
void PrimeCastDock::refreshState()
{
	if (!stateAlerts)
		return;
	while (QLayoutItem *it = stateAlerts->takeAt(0)) {
		delete it->widget();
		delete it;
	}
	for (const QString &a : Assistant::instance().alerts()) {
		auto *l = new QLabel(a);
		l->setWordWrap(true);
		l->setTextFormat(Qt::RichText);
		l->setStyleSheet("background: #4a1820; color: #ffb3bf; border-radius: 6px; padding: 9px 10px;");
		stateAlerts->addWidget(l);
	}
	auto dot = [](QWidget *d, const char *c) {
		d->setStyleSheet(QString("background: %1; border-radius: 4px;").arg(c));
	};
	bool logged = Auth::instance().loggedIn();
	stateAccount->setText(logged ? (Twitch::instance().login().isEmpty() ? Auth::instance().displayName()
									    : Twitch::instance().login()) +
						QString::fromUtf8(" · ") + Auth::platformLabel(Auth::instance().platform())
			     : TR("non collegato"));
	const accounts::Problem wrong = accounts::problem();
	const bool bad = wrong.kind != accounts::Problem::None;
	dot(stateAccountDot, !logged ? "#5c5f6b" : bad ? "#ff5a6e" : "#3cdc8c");
	if (stateChannel) {
		if (bad)
			stateChannelText->setText(wrong.kind == accounts::Problem::OtherChannel
							  ? TR("<b>OBS va in live su %1</b>, ma qui sei entrato con %2.")
								    .arg(wrong.obs.toHtmlEscaped(), wrong.me.toHtmlEscaped())
							  : TR("<b>OBS non è ancora collegato a %1</b>: la live non parte.").arg(wrong.me.toHtmlEscaped()));
		stateChannel->setVisible(bad);
	}
	if (stateLogin) {
		stateLogin->setText(TR("Accedi"));
		stateLogin->setVisible(!logged);
	}
	refreshDonations();
	bool on = Regia::instance().enabled(), conn = Regia::instance().connected();
	int team = registi::count();
	stateRegia->setText(!on       ? TR("spenta")
			    : !conn   ? TR("mi collego…")
			    : team > 1 ? TR("%1 registi").arg(team)
			    : team == 1 ? TR("1 regista")
					: TR("collegata"));
	dot(stateRegiaDot, !on ? "#5c5f6b" : conn ? "#3cdc8c" : "#ffc94a");
	bool working = progressBar && progressBar->isVisible();
	stateCloud->setText(working              ? TR("sto lavorando…")
			    : !logged            ? QString::fromUtf8("—")
			    : cloudItems.empty() ? TR("nessun salvataggio")
						 : TR("aggiornato"));
	dot(stateCloudDot, working ? "#ffc94a" : logged ? "#3cdc8c" : "#5c5f6b");
}
