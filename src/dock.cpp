#include "dock.hpp"
#include "auth.hpp"
#include "collections.hpp"
#include "config.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>

#include <QDir>
#include <QDirIterator>
#include <QDockWidget>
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
#include <QPointer>
#include <QPushButton>
#include <QVBoxLayout>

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

QString settingsFile()
{
	char *path = obs_module_config_path("settings.json");
	QString out = QString::fromUtf8(path ? path : "");
	bfree(path);
	return out;
}

QString largeFilesFolder()
{
	QFile f(settingsFile());
	if (!f.open(QIODevice::ReadOnly))
		return QString();
	return QJsonDocument::fromJson(f.readAll()).object().value("large_files_folder").toString();
}

void setLargeFilesFolder(const QString &folder)
{
	QJsonObject o;
	QFile in(settingsFile());
	if (in.open(QIODevice::ReadOnly))
		o = QJsonDocument::fromJson(in.readAll()).object();
	in.close();
	o["large_files_folder"] = folder;
	QFile out(settingsFile());
	if (out.open(QIODevice::WriteOnly | QIODevice::Truncate))
		out.write(QJsonDocument(o).toJson());
}

QString findByNameAndSize(const QString &folder, const QString &name, qint64 size)
{
	if (folder.isEmpty() || !QFileInfo(folder).isDir())
		return QString();
	QDirIterator it(folder, {name}, QDir::Files, QDirIterator::Subdirectories);
	while (it.hasNext()) {
		QString path = it.next();
		if (QFileInfo(path).size() == size)
			return path;
	}
	return QString();
}

} // namespace

PrimeCastDock::PrimeCastDock(QWidget *parent) : QWidget(parent)
{
	auto *root = new QVBoxLayout(this);

	auto *top = new QHBoxLayout();
	top->addStretch(1);
	auto *closeButton = new QToolButton(this);
	closeButton->setText(QString::fromUtf8("\u2715"));
	closeButton->setToolTip(T("Dock.CloseTip"));
	closeButton->setAutoRaise(true);
	top->addWidget(closeButton);
	root->addLayout(top);
	connect(closeButton, &QToolButton::clicked, this, [this]() {
		if (auto *dock = qobject_cast<QDockWidget *>(parentWidget()))
			dock->close();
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
	localLayout->addWidget(currentLabel);
	localLayout->addWidget(uploadButton);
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

	status = new QLabel(this);
	status->setWordWrap(true);
	status->setTextInteractionFlags(Qt::TextSelectableByMouse);
	root->addWidget(status);

	connect(loginButton, &QPushButton::clicked, this, &PrimeCastDock::onLoginClicked);
	connect(uploadButton, &QPushButton::clicked, this, &PrimeCastDock::onUploadClicked);
	connect(useButton, &QPushButton::clicked, this, &PrimeCastDock::onUseClicked);
	connect(deleteButton, &QPushButton::clicked, this, &PrimeCastDock::onDeleteClicked);
	connect(refreshButton, &QPushButton::clicked, this, [this]() { refreshCloud(); });
	connect(list, &QListWidget::itemSelectionChanged, this, [this]() { setBusy(busy); });
	connect(&Auth::instance(), &Auth::changed, this, [this]() {
		refreshAccount();
		refreshCloud();
	});

	refreshAccount();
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
	QString folder = largeFilesFolder();
	for (const LocalFile &lf : missing) {
		QString found = findByNameAndSize(folder, lf.name, lf.size);
		if (found.isEmpty() &&
		    QMessageBox::question(this, T("Dock.Title"),
					  T("Confirm.FindLarge").arg(lf.name, cloud::humanSize(lf.size))) == QMessageBox::Yes) {
			found = QFileDialog::getOpenFileName(this, T("Dialog.FindLarge").arg(lf.name), folder,
							     lf.name + " (" + lf.name + ");;* (*)");
			if (!found.isEmpty()) {
				folder = QFileInfo(found).absolutePath();
				setLargeFilesFolder(folder);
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
	refreshButton->setEnabled(ok && logged && !busy && !loggingIn);
	useButton->setEnabled(ok && logged && !busy && !loggingIn && selected);
	deleteButton->setEnabled(ok && logged && !busy && !loggingIn && selected);
}

void PrimeCastDock::setStatus(const QString &text, bool error)
{
	status->setStyleSheet(error ? "color: #ff6b6b;" : "");
	status->setText(text);
}

void PrimeCastDock::showResult(const QString &message, const QStringList &warnings)
{
	if (warnings.isEmpty()) {
		setStatus(message);
		return;
	}
	setStatus(message + "\n" + T("Warn.Header") + "\n• " + warnings.join("\n• "), true);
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
		account->setText(T("Account.Logged").arg(auth.displayName()));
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
				 list->addItem(T("Cloud.Item").arg(c.name, c.device,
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
		setStatus(QString());
		return;
	}

	loggingIn = true;
	refreshAccount();
	setStatus(T("Account.BrowserOpened"));
	QPointer<PrimeCastDock> self(this);
	auth.startLogin([self](bool ok, QString error) {
		if (!self)
			return;
		self->loggingIn = false;
		self->refreshAccount();
		if (ok)
			self->setStatus(T("Done.Login"));
		else
			self->setStatus(error, true);
	});
}

void PrimeCastDock::onUploadClicked()
{
	QString name = collections::current();
	for (const CloudCollection &c : cloudItems) {
		if (c.name != name)
			continue;
		QString question = T("Confirm.Overwrite")
					   .arg(name, c.device, QLocale().toString(c.updated, QLocale::ShortFormat));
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
		self->runAsync([=]() { *ok = cloud::upload(name, json, progress, *warnings, *error); },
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

	if (exists &&
	    QMessageBox::question(this, T("Dock.Title"), T("Confirm.Replace").arg(name)) != QMessageBox::Yes)
		return;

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
		 [this, name, json, warnings, error, ok, missing]() {
			 setBusy(false);
			 if (!*ok) {
				 setStatus(*error, true);
				 return;
			 }
			 if (!missing->empty())
				 *json = cloud::replacePaths(*json, locateLargeFiles(*missing, *warnings));
			 QString applyError;
			 if (!collections::apply(name, *json, applyError)) {
				 setStatus(applyError, true);
				 return;
			 }
			 refreshLocal();
			 showResult(T("Done.Download").arg(name), *warnings);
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
