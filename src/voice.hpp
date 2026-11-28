#pragma once

#include <QObject>
#include <QString>

// Comandi vocali in OBS: "OBS, scena Gioco", "OBS, scena numero due", "OBS, muta il microfono".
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
	void rebuild();
	void handle(const QString &tag);

	bool on = false;
	bool started = false;
	QString sceneKey;
	QString statusText;
	class QTimer *timer = nullptr;
};
