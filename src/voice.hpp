#pragma once

#include <QObject>
#include <QString>
#include <QStringList>

#include <functional>

class QTimer;

// Comandi vocali in OBS: "Regia, scena Gioco", "Regia, scena numero due", "Regia, muta il microfono".
class Voice : public QObject {
	Q_OBJECT

public:
	static Voice &instance();

	void start();
	void shutdown();

	bool enabled() const { return on; }
	void setEnabled(bool enable);
	QString status() const { return statusText; }

signals:
	void statusChanged();

private:
	Voice() = default;
	void startEngine();
	void stopEngine();
	void attachMic();
	void updatePrompt();
	void ensureWhisper();
	void startWhisperServer();
	void stopWhisperServer();
	class QProcess *server = nullptr;
	qint64 serverStartedMs = 0;
	bool serverGpuBad = false;
	void updateGrammar();
	QString sceneKey;
	void setStatus(const QString &text);
	void handle(const QString &heard, bool trusted);
	void confirmAction(const QString &text, int seconds, std::function<void()> action, bool editable = false);
	void runPending();
	void cancelPending();
	void editPending();
	void applyTitle(const QString &title, bool now);
	void applyCategory(const QString &said, bool now);
	void startDictation(int mode);
	bool tryQuick(const QString &heard, bool execute);
	void handlePartial(const QString &text);
	QString lastPartial;
	qint64 lastPartialMs = 0;
	QTimer *partialTimer = nullptr;
	void offerChoices(const QString &said, const QStringList &names, std::function<void(const QString &)> exec);
	std::function<void()> pendingAction;
	QString pendingText;
	QString pendingValue;
	int pendingLeft = 0;
	int pendingEditMode = 0; // 1 titolo, 2 categoria
	bool pendingEditable = false;
	QTimer *pendingTimer = nullptr;
	int dictationMode = 0; // 1 titolo, 2 categoria
	qint64 dictationUntil = 0;
	qint64 lastCommandMs = 0;

	bool on = false;
	bool started = false;
	bool ready = false;
	QString micName;
	QString statusText;
	QTimer *timer = nullptr;
};
