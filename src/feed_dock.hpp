#pragma once

#include <QHash>
#include <QWidget>

struct FeedEvent;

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
	QWidget *makeCard(const FeedEvent &e);
	void refreshTimes();
	void applyZoom();
	static void zoomWidget(QWidget *w, double z);
	static void zoomTree(QWidget *w, double z);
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
	struct Row {
		QWidget *card = nullptr;
		QString sig; // tutto quello che si vede: se cambia, la riga si rifà
		qint64 time = 0;
	};
	QHash<QString, Row> cards;
	QString lastChips;
	double lastZoom = 0;
	int ticks = 0;
	QLabel *footer = nullptr;
	QLabel *status = nullptr;
	class QTimer *clock = nullptr;
};
