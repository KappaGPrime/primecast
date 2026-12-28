#pragma once

#include "cloud.hpp"

#include <QMap>
#include <QJsonObject>
#include <QWidget>

#include <functional>
#include <vector>

class QFrame;
class QLabel;
class QCheckBox;
class QListWidget;
class QPushButton;
class QProgressBar;

class PrimeCastDock : public QWidget {
	Q_OBJECT

public:
	void installControlsButton();
	void installPauseButton();
	// -1 = in base allo stato attuale, 0 fuori onda, 1 in partenza/fermata, 2 in diretta
	void updateStreamButton(int state = -1);
	explicit PrimeCastDock(QWidget *parent = nullptr);
	~PrimeCastDock() override;

	void refreshLocal();
	void refreshState(); // pannello Stato
	void showDock();
	// Ripristina i file mancanti delle fonti dal cloud o dalla cartella dei file grandi.
	void repairMissing(bool manual);
	void repairFound(bool manual); // il secondo passo, quando un file manca davvero

protected:
	// Avvisa se si prova a chiudere OBS mentre si comprime o si carica.
	bool eventFilter(QObject *watched, QEvent *event) override;

private:
	void refreshAccount();
	void refreshCloud(bool quiet = false);
	void onLoginClicked();
	void chooseLogin(); // accesso nuovo con Twitch, Kick o YouTube
	void onUploadClicked();
	void onUseClicked();
	void onDeleteClicked();

	void setBusy(bool busy, bool saves = false); // saves: un lavoro che si perde chiudendo OBS
	void setStatus(const QString &text, bool error = false);
	void showResult(const QString &message, const QStringList &warnings);
	QString selectedName() const;
	// Ritrova sul PC i file grandi rimasti fuori dal cloud (cartella ricordata o scelta dall'utente).
	QMap<QString, QString> locateLargeFiles(const std::vector<LocalFile> &missing, QStringList &warnings);

	// Esegue work in un thread di lavoro e poi done nel thread dell'interfaccia.
	void runAsync(std::function<void()> work, std::function<void()> done);

	QLabel *account;
	QPushButton *loginButton;
	QLabel *currentLabel;
	QPushButton *uploadButton;
	QPushButton *repairButton;
	QListWidget *list;
	QPushButton *refreshButton;
	QPushButton *useButton;
	QPushButton *deleteButton;
	QLabel *status;
	QCheckBox *regiaCheck;
	QLabel *regiaLabel;
	void refreshRegia();
	// Pannello «Stato» (come la bozza): avvisi in rosso, righe di stato e quattro tasti
	class QVBoxLayout *stateAlerts = nullptr;
	QPushButton *stateLogin = nullptr;
	QFrame *stateChannel = nullptr; // OBS e Prime Broadcaster su due canali diversi
	QLabel *stateChannelText = nullptr;
	QWidget *stateDonationsRow = nullptr, *stateDonationsDot = nullptr;
	QLabel *stateDonations = nullptr;
	QPushButton *stateDonationsButton = nullptr;
	QLabel *accountTitle = nullptr;
	QWidget *accountDot = nullptr;
	class QVBoxLayout *accountColumn = nullptr;
	class QCheckBox *accountAlso = nullptr;
	bool accountRelink = false; // il tasto dell'account rimette il permesso di Twitch
	void refreshDonations();
	QLabel *stateAccount = nullptr, *stateRegia = nullptr, *stateCloud = nullptr;
	QWidget *stateAccountDot = nullptr, *stateRegiaDot = nullptr, *stateCloudDot = nullptr;
	QCheckBox *assistCheck;
	QCheckBox *voiceCheck;
	QLabel *voiceLabel;
	void refreshHelp();
	QCheckBox *popupCheck;
	class QComboBox *backupCombo;
	int backupHours = 0;
	QJsonObject backupState;
	void loadBackupSettings();
	void saveBackupSettings();
	void autoBackup();
	QProgressBar *progressBar;

	std::vector<CloudCollection> cloudItems;
	bool busy = false;
	bool saving = false;
	bool loggingIn = false;
	bool repairing = false;
};
