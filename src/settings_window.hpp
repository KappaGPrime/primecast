#pragma once

#include <QString>
#include <functional>

class QDialog;
class QFrame;
class QLabel;
class QPushButton;
class QVBoxLayout;
class QWidget;

// Impostazioni del plugin in una finestra sola: le voci a sinistra, la pagina a destra. Ogni modifica si salva da sola.
namespace settingswin {
struct Page {
	const char *id;
	QString group; // titolo del gruppo a sinistra (vuoto = staccata in fondo)
	const char *icon;
	QString title;
	QString hint;
	std::function<QWidget *()> make;
	bool keep; // false = si rifà ogni volta che si apre (dati che cambiano fuori da qui)
};
void addPage(const Page &page);
void open(const char *id = nullptr); // nullptr = l'ultima aperta
void shutdown();

// Pezzi per le pagine
QWidget *row(const QString &title, const QString &hint, QWidget *control, QLabel **hintLabel = nullptr);
QWidget *column(std::initializer_list<QWidget *> widgets);
QLabel *text(const QString &t);
QLabel *section(const QString &t); // titoletto sopra un gruppo di schede
// Scheda di un account: pallino, nome, riga sotto, tasto. Lo stile vale nelle finestre con dress()
struct Card {
	QFrame *frame = nullptr;
	QWidget *dot = nullptr;
	QLabel *title = nullptr;
	QLabel *hint = nullptr;
	QPushButton *button = nullptr;
	QVBoxLayout *column = nullptr; // sotto la riga si può aggiungere altro (es. una spunta)
};
Card card(const QString &title, const QString &hint, bool withDot, bool withButton);
void setDot(QWidget *dot, const char *color);
void setMain(QPushButton *b, bool yellow); // tasto giallo (la cosa da fare) o normale
void dress(QDialog *d);                    // stesso aspetto delle Impostazioni
}
