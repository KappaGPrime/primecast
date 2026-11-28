#pragma once

#include "cloud.hpp"

#include <QMap>
#include <QWidget>

#include <functional>
#include <vector>

class QLabel;
class QListWidget;
class QPushButton;

class PrimeCastDock : public QWidget {
	Q_OBJECT

public:
	explicit PrimeCastDock(QWidget *parent = nullptr);
	~PrimeCastDock() override;

	void refreshLocal();
	void showDock();

private:
	void refreshAccount();
	void refreshCloud(bool quiet = false);
	void onLoginClicked();
	void onUploadClicked();
	void onUseClicked();
	void onDeleteClicked();

	void setBusy(bool busy);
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
	QListWidget *list;
	QPushButton *refreshButton;
	QPushButton *useButton;
	QPushButton *deleteButton;
	QLabel *status;

	std::vector<CloudCollection> cloudItems;
	bool busy = false;
	bool loggingIn = false;
};
