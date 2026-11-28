#pragma once

#include <QObject>
#include <QString>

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
	void updateGrammar();
	QString sceneKey;
	void setStatus(const QString &text);
	void handle(const QString &heard, bool trusted);
	qint64 lastCommandMs = 0;

	bool on = false;
	bool started = false;
	bool ready = false;
	QString micName;
	QString statusText;
	QTimer *timer = nullptr;
};
