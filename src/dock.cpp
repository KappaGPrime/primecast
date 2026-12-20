#include "i18n.hpp"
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

	auto *accountBox = new QGroupBox(T("Account.Title"), this);
	auto *accountLayout = new QVBoxLayout(accountBox);
	account = new QLabel(accountBox);
	account->setWordWrap(true);
	loginButton = new QPushButton(accountBox);
	accountLayout->addWidget(account);
	accountLayout->addWidget(loginButton);
	root->addWidget(accountBox);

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
	auto *regiaBox = new QGroupBox(T("Regia.Title"), this);
	auto *regiaLayout = new QVBoxLayout(regiaBox);
	regiaCheck = new QCheckBox(T("Regia.Enable"), regiaBox);
	regiaCheck->setToolTip(T("Regia.Tip"));
	regiaLabel = new QLabel(regiaBox);
	regiaLabel->setWordWrap(true);
	regiaLayout->addWidget(regiaCheck);
	regiaLayout->addWidget(regiaLabel);
	root->addWidget(regiaBox);

	// Aiuto in diretta: avvisi, controllo delle fonti, categoria di Twitch, comandi vocali
	auto *helpBox = new QGroupBox(T("Help.Title"), this);
	auto *helpLayout = new QVBoxLayout(helpBox);
	assistCheck = new QCheckBox(T("Help.Alerts"), helpBox);
	assistCheck->setToolTip(T("Help.AlertsTip"));
	twitchButton = new QPushButton(helpBox);
	twitchButton->setToolTip(T("Help.TwitchTip"));
	voiceCheck = new QCheckBox(T("Help.Voice"), helpBox);
	voiceCheck->setToolTip(T("Help.VoiceTip"));
	voiceLabel = new QLabel(helpBox);
	voiceLabel->setWordWrap(true);
	popupCheck = new QCheckBox(T("Help.GamePopup"), helpBox);
	popupCheck->setToolTip(T("Help.GamePopupTip"));
	helpLayout->addWidget(assistCheck);
	helpLayout->addWidget(popupCheck);
	auto *setupButton = new QPushButton(TR("Impostazioni consigliate"), helpBox);
	setupButton->setToolTip(TR("Controlla PC e connessione e prepara OBS per la diretta"));
	connect(setupButton, &QPushButton::clicked, this, [this]() { setupwizard::run(this); });
	helpLayout->addWidget(setupButton);
	helpLayout->addWidget(twitchButton);
	helpLayout->addWidget(voiceCheck);
	helpLayout->addWidget(voiceLabel);
	root->addWidget(helpBox);

	// --- Come nella bozza: il pannello mostra solo lo Stato; Cloud e Impostazioni sono finestre a parte ---
	auto makeDialog = [this, root](const QString &title, std::initializer_list<QWidget *> boxes) {
		auto *dlg = new QDialog(this);
		dlg->setWindowTitle(title + QString::fromUtf8(" · Prime Broadcaster"));
		dlg->resize(460, 560);
		auto *dl = new QVBoxLayout(dlg);
		dl->setContentsMargins(0, 0, 0, 0);
		auto *sa = new QScrollArea(dlg);
		sa->setWidgetResizable(true);
		sa->setFrameShape(QFrame::NoFrame);
		auto *inner = new QWidget(sa);
		auto *il = new QVBoxLayout(inner);
		for (QWidget *b : boxes) {
			root->removeWidget(b);
			b->setParent(inner);
			il->addWidget(b);
		}
		il->addStretch(1);
		sa->setWidget(inner);
		dl->addWidget(sa);
		scrollhint::attach(sa); // freccia che lampeggia se sotto c'è altro
		return dlg;
	};
	localBox->setTitle(TR("Scene · su questo PC"));
	cloudBox->setTitle(TR("Scene · nel cloud"));
	QWidget *vodBox = vod::section(content);
	root->addWidget(vodBox);
	cloudDialog = makeDialog(QString::fromUtf8("Cloud"), {localBox, cloudBox, vodBox});
	QWidget *linkedBox = multistream::section(content);
	root->addWidget(linkedBox);
	settingsDialog = makeDialog(QString::fromUtf8("Impostazioni"), {accountBox, linkedBox, regiaBox, helpBox});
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
			h->setContentsMargins(10, 9, 10, 9);
			h->setSpacing(8);
			dot = new QWidget(w);
			dot->setFixedSize(8, 8);
			h->addWidget(dot);
			h->addWidget(new QLabel(title, w));
			h->addStretch(1);
			value = new QLabel(w);
			value->setStyleSheet("color: #8a8d9a;");
			h->addWidget(value);
			if (title == QString::fromUtf8("Account")) {
				// accesso rapido sulla stessa riga: «Accedi» o «Ricollegati»
				stateLogin = new QPushButton(w);
				stateLogin->setStyleSheet("QPushButton { background: #FFC83D; color: #14110A; font-weight: 600;"
							  " border: 0; border-radius: 6px; padding: 3px 10px; }");
				h->addWidget(stateLogin);
				connect(stateLogin, &QPushButton::clicked, this, [this]() {
					if (Auth::instance().loggedIn())
						Auth::instance().logout(); // si esce e si rientra subito
					onLoginClicked();
				});
			}
			root->addWidget(w);
		};
		row(QString::fromUtf8("Account"), stateAccount, stateAccountDot);
		row(QString::fromUtf8("Regia"), stateRegia, stateRegiaDot);
		row(QString::fromUtf8("Cloud"), stateCloud, stateCloudDot);
		auto *grid = new QGridLayout();
		grid->setSpacing(6);
		grid->setContentsMargins(0, 4, 0, 0);
		const char *names[] = {"Registi", "Passaggio", "Cloud", "Impostazioni"};
		auto *howButton = new QPushButton(TR("Come funziona"), content);
		howButton->setMinimumHeight(30);
		connect(howButton, &QPushButton::clicked, this, [this]() { pbhelp::open(this); });
		for (int i = 0; i < 4; ++i) {
			auto *b = new QPushButton(QString::fromUtf8(names[i]), content);
			b->setMinimumHeight(30);
			grid->addWidget(b, i / 2, i % 2);
			connect(b, &QPushButton::clicked, this, [this, i]() {
				if (i == 0)
					registi::open(this);
				else if (i == 1)
					handoff::settings(this);
				else {
					QDialog *d = i == 2 ? cloudDialog : settingsDialog;
					d->show();
					d->raise();
					d->activateWindow();
				}
			});
		}
		// «Controlla le fonti» in vista, accanto a «Come funziona» (prima era nascosto nelle Impostazioni)
		auto *checkButton = new QPushButton(TR("Controlla le fonti"), content);
		checkButton->setMinimumHeight(30);
		checkButton->setToolTip(TR("Prima della live: microfono, audio del gioco, camere, scena, titolo e categoria"));
		connect(checkButton, &QPushButton::clicked, this, []() { Assistant::instance().showCheck(); });
		grid->addWidget(checkButton, 2, 0);
		grid->addWidget(howButton, 2, 1);
		// sincronia di webcam e microfono del PC (lampo e bip col telefono davanti alla webcam)
		auto *syncButton = new QPushButton(TR("Sincronizza webcam e microfono"), content);
		syncButton->setMinimumHeight(30);
		syncButton->setToolTip(TR("Misura quanto il microfono è avanti o indietro rispetto alla webcam e lo corregge"));
		connect(syncButton, &QPushButton::clicked, this, [this]() { pcSyncOpen(this); });
		grid->addWidget(syncButton, 3, 0, 1, 2);
		root->addLayout(grid);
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
				   "QProgressBar::chunk { background-color: #00c853; border-radius: 4px; }");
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
	connect(twitchButton, &QPushButton::clicked, this, [this]() {
		if (Twitch::instance().linked()) {
			if (QMessageBox::question(this, T("Dock.Title"), T("Help.TwitchUnlinkAsk")) == QMessageBox::Yes)
				Twitch::instance().unlink();
		} else {
			Twitch::instance().startLink();
			setStatus(T("Help.TwitchLinking"), false);
		}
	});
	connect(&Twitch::instance(), &Twitch::changed, this, [this]() { refreshHelp(); });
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

void PrimeCastDock::setBusy(bool b)
{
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
	if (event->type() == QEvent::Close && busy && watched != this) {
		if (QMessageBox::warning(nullptr, T("Dock.Title"), T("Confirm.CloseWhileBusy"),
					 QMessageBox::Yes | QMessageBox::No, QMessageBox::No) != QMessageBox::Yes) {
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
	if (loggingIn) {
		account->setText(T("Account.Waiting"));
		loginButton->setText(T("Account.Cancel"));
	} else if (auth.loggedIn()) {
		account->setText(T("Account.Logged").arg(auth.displayName()) + " · " + Auth::platformLabel(auth.platform()));
		loginButton->setText(T("Account.Logout"));
	} else {
		account->setText(T("Account.NotLogged"));
		loginButton->setText(T("Account.Login"));
	}
	setBusy(busy);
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
	if (auth.loggedIn()) {
		auth.logout();
		// Anche il collegamento per categoria e titolo va via: il prossimo account avrà il suo
		Twitch::instance().unlink();
		setStatus(QString());
		return;
	}

	// Si sceglie la piattaforma con cui si fanno le dirette (Twitch, Kick o YouTube)
	QMessageBox choose(this);
	choose.setWindowTitle(T("Dock.Title"));
	choose.setText(T("Account.Choose"));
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
	auth.startLogin(platform, [self](bool ok, QString error) {
		if (!self)
			return;
		self->loggingIn = false;
		self->refreshAccount();
		if (ok) {
			self->setStatus(T("Done.Login"));
			// Il permesso per categoria e titolo arriva già insieme all'accesso
		} else {
			self->setStatus(error, true);
		}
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

	setBusy(true);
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

	setBusy(true);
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

	setBusy(true);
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
		regiaLabel->setText(T("Regia.On"));
	else
		regiaLabel->setText(T("Regia.Connecting"));
}

void PrimeCastDock::refreshHelp()
{
	if (Twitch::instance().linking())
		twitchButton->setText(T("Help.TwitchWaiting"));
	else if (Twitch::instance().linked())
		twitchButton->setText(T("Help.TwitchUnlink").arg(Twitch::instance().login()));
	else
		twitchButton->setText(T("Help.TwitchLink"));
	twitchButton->setEnabled(!Twitch::instance().linking());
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
	QFile f(backupSettingsPath());
	if (f.open(QIODevice::WriteOnly | QIODevice::Truncate))
		f.write(QJsonDocument(o).toJson());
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
		self->setBusy(true);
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
									    : Twitch::instance().login())
				     : TR("non collegato"));
	dot(stateAccountDot, logged ? "#3cdc8c" : "#5c5f6b");
	if (stateLogin)
	{
		// «Aggiorna accesso»: rinnova il collegamento (prima diceva «Ricollegati» e sembrava che fossi scollegato)
		stateLogin->setText(logged ? QString::fromUtf8("↻ Aggiorna accesso") : QString::fromUtf8("Accedi"));
		stateLogin->setToolTip(logged ? TR("Sei collegato. Se qualcosa non va con l'account, rinnova l'accesso da qui.")
					      : QString());
	}
	bool on = Regia::instance().enabled(), conn = Regia::instance().connected();
	stateRegia->setText(!on ? QString::fromUtf8("spenta") : conn ? TR("OBS pronto per i telefoni") : TR("mi collego…"));
	dot(stateRegiaDot, !on ? "#5c5f6b" : conn ? "#3cdc8c" : "#ffc94a");
	bool working = progressBar && progressBar->isVisible();
	stateCloud->setText(working ? QString::fromUtf8("sto lavorando…")
			    : !logged ? QString::fromUtf8("—")
				      : QString::fromUtf8("%1 salvataggi").arg((int)cloudItems.size()));
	dot(stateCloudDot, working ? "#ffc94a" : logged ? "#3cdc8c" : "#5c5f6b");
}
