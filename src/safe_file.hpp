#pragma once

#include <QByteArray>
#include <QSaveFile>
#include <QString>

// Salva un file per intero o per niente: prima si scrive accanto, poi si sostituisce. Se il PC si spegne o OBS si
// chiude a metà, resta la versione di prima (scrivendo direttamente sopra, il file restava vuoto: accesso perso,
// timer della maratona azzerato...).
inline bool pbSaveFile(const QString &path, const QByteArray &data)
{
	QSaveFile f(path);
	f.setDirectWriteFallback(true);
	if (!f.open(QIODevice::WriteOnly))
		return false;
	f.write(data);
	return f.commit();
}
