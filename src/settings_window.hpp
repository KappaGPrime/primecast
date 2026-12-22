#pragma once

#include <QString>
#include <functional>

class QLabel;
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
}
