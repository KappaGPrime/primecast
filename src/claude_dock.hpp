#pragma once

#include <QJsonArray>
#include <QWidget>

#include <atomic>
#include <mutex>
#include <vector>

class QTextBrowser;
class QLineEdit;
class QPushButton;
class QLabel;

// Pannello «Claude (Prime Broadcaster)»: una piccola chat con Claude che comanda OBS e il canale
// (scene, fonti, audio, titolo, categoria, chat). Usa una chiave API di Anthropic, a consumo.
class ClaudeDock : public QWidget {
	Q_OBJECT

public:
	explicit ClaudeDock(QWidget *parent = nullptr);
	~ClaudeDock();

	// Finestra dell'assistente (una sola, creata la prima volta)
	static QWidget *window(QWidget *parent);
	static ClaudeDock *instance();
	// Domanda arrivata dal telefono (Regia): la risposta torna anche al telefono
	void ask(const QString &text);

	// Per l'audio del microfono (chiamata da OBS)
	void pushAudio(const float *p, uint32_t frames, uint32_t rate);

private:
	void send(const QString &text);
	void addLine(const QString &who, const QString &text, const QString &color);
	void openSettings();
	void updateBanner();
	void toggleMic();
	void run(); // giro con l'API, in un thread di lavoro
	QString key() const;

	QTextBrowser *log = nullptr;
	QLineEdit *input = nullptr;
	QPushButton *sendBtn = nullptr;
	QPushButton *micBtn = nullptr;
	QLabel *banner = nullptr;

	QJsonArray history;
	bool expert = false;      // da Haiku a Sonnet quando il problema è difficile
	QPushButton *expertBtn = nullptr;
	std::atomic<bool> busy{false};

	// microfono
	std::mutex audioMx;
	std::vector<short> pcm;
	double pos = 0, next = 0, step = 1;
	float acc = 0;
	int count = 0;
	bool recording = false;
	struct obs_source *micSrc = nullptr;
};
