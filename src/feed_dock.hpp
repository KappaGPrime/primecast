#pragma once

#include <QWidget>

class QLabel;
class QVBoxLayout;
class QHBoxLayout;

// Pannello «Feed Prime Broadcaster» (come la bozza): live e spettatori in alto, contatori, filtri a
// pillola, eventi con avatar, footer con i filtri.
class FeedDock : public QWidget {
	Q_OBJECT

public:
	explicit FeedDock(QWidget *parent = nullptr);
	static QWidget *settingsPage(); // pagina «Attività» della finestra Impostazioni

protected:
	void showEvent(class QShowEvent *event) override;
	void contextMenuEvent(class QContextMenuEvent *event) override;
	bool eventFilter(QObject *obj, QEvent *event) override;

private:
	void rebuild();
	bool dirty = false; // eventi arrivati mentre il pannello era nascosto
	void refreshStats();
	void openSettings();
	void askStreamElements();
	void applyZoom();
	void setZoom(double z);

	QWidget *header = nullptr;
	QLabel *liveDot = nullptr;
	QLabel *liveText = nullptr;
	QLabel *viewers = nullptr;
	QWidget *counters = nullptr;
	QLabel *cFollow = nullptr;
	QLabel *cSub = nullptr;
	QLabel *cBits = nullptr;
	QLabel *cPeak = nullptr;
	class QGridLayout *chips = nullptr;
	QVBoxLayout *rows = nullptr;
	QLabel *footer = nullptr;
	QLabel *status = nullptr;
	class QTimer *clock = nullptr;
};
