#pragma once
#include <QDockWidget>
#include <QPushButton>

// Tasto «Chiudi» in fondo ai nostri pannelli: con i pannelli bloccati OBS non mostra la X,
// e non è logico dover sbloccare i pannelli per chiuderne uno. Si riapre da Pannelli › Prime Broadcaster.
inline QPushButton *makeCloseButton(QWidget *panel)
{
	auto *b = new QPushButton(QString::fromUtf8("Chiudi pannello"), panel);
	b->setCursor(Qt::PointingHandCursor);
	b->setStyleSheet("QPushButton { background: transparent; color: #8a8d9a; border: 1px solid #2e313c;"
			 " border-radius: 6px; padding: 4px 10px; font-size: 12px; }"
			 "QPushButton:hover { color: #e6e7ee; border-color: #3a3d4a; }");
	QObject::connect(b, &QPushButton::clicked, panel, [panel]() {
		for (QWidget *w = panel; w; w = w->parentWidget())
			if (auto *dock = qobject_cast<QDockWidget *>(w)) {
				dock->hide(); // hide() e non close(): con i pannelli bloccati OBS rifiuta la chiusura
				return;
			}
	});
	return b;
}
