#pragma once

#include <QString>
#include <QWidget>

// Pannello «Chat Prime Broadcaster»: la chat di Twitch con le emote di Twitch, 7TV, BetterTTV e
// FrankerFaceZ (anche animate), dentro il browser di OBS.
class ChatDock : public QWidget {
	Q_OBJECT

public:
	explicit ChatDock(QWidget *parent = nullptr);

protected:
	void showEvent(class QShowEvent *event) override;

private:
	void load();
	void sendAuth();
	QString channel() const;

	QWidget *browser = nullptr;
	class QLabel *hint = nullptr;
	QString loaded;
};
