#pragma once

#include <QString>

#include <functional>

// Compressione dei video troppo grandi per il cloud, con FFmpeg (scaricato la prima volta che serve).
// Tutte le funzioni sono bloccanti: vanno chiamate da un thread di lavoro.
namespace media {

using Percent = std::function<void(int percent)>;

struct VideoInfo {
	bool ok = false;       // FFmpeg è riuscito a leggerlo
	bool isVideo = false;  // c'è una traccia video vera (non solo una copertina)
	bool hasAlpha = false; // trasparenza: non si comprime, si perderebbe
	double duration = 0;   // secondi
	int height = 0;
};

bool isVideoFile(const QString &path);

// Cartella degli strumenti scaricati (FFmpeg, riconoscimento vocale, ...).
QString toolsDirPath();

// Scarica uno zip e lo estrae in destDir (che viene ricreata). Bloccante.
bool downloadAndExtract(const QString &url, const QString &destDir, const Percent &progress, QString &error);

// Percorso di ffmpeg.exe, scaricandolo se manca. Vuoto in caso di errore.
QString ensureFfmpeg(const Percent &progress, QString &error);

VideoInfo probe(const QString &ffmpeg, const QString &path);

// Comprime in H.265 (MP4) con la scheda video se possibile, altrimenti con il processore.
// La risoluzione scende a 1080p se è più alta. Restituisce il nome del codificatore usato.
bool compress(const QString &ffmpeg, const QString &input, const QString &output, const VideoInfo &info,
	      const Percent &progress, QString &encoderUsed, QString &error);

// Cartella dove restano le copie compresse (così non si ricomprime a ogni caricamento).
QString compressedDir();

} // namespace media
