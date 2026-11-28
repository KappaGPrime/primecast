#include "media_tools.hpp"
#include "config.hpp"
#include "http.hpp"

#include <obs-module.h>
#include <plugin-support.h>

#include <QDateTime>
#include <QDir>
#include <QDirIterator>
#include <QFile>
#include <QFileInfo>
#include <QProcess>
#include <QRegularExpression>
#include <QStringList>

namespace media {

namespace {

QString toolsDir()
{
	char *path = obs_module_config_path("tools");
	QString out = QString::fromUtf8(path ? path : "");
	bfree(path);
	QDir().mkpath(out);
	return out;
}

double parseTime(const QString &s)
{
	QStringList p = s.split(':');
	if (p.size() != 3)
		return 0;
	return p[0].toDouble() * 3600 + p[1].toDouble() * 60 + p[2].toDouble();
}

// Esegue FFmpeg e segue l'avanzamento dalla sua uscita ("time=00:01:23.45").
bool runFfmpeg(const QString &ffmpeg, const QStringList &args, double duration, const Percent &progress, QString &log)
{
	QProcess p;
	p.setProcessChannelMode(QProcess::MergedChannels);
	p.start(ffmpeg, args);
	if (!p.waitForStarted(15000)) {
		log = "FFmpeg non parte";
		return false;
	}
	static const QRegularExpression timeRe("time=(\\d+:\\d+:\\d+(?:\\.\\d+)?)");
	QString tail;
	int last = -1;
	while (!p.waitForFinished(500)) {
		QString chunk = QString::fromUtf8(p.readAll());
		tail = (tail + chunk).right(4000);
		auto it = timeRe.globalMatch(chunk);
		QString lastTime;
		while (it.hasNext())
			lastTime = it.next().captured(1);
		if (!lastTime.isEmpty() && duration > 0 && progress) {
			int pct = qBound(0, (int)(parseTime(lastTime) * 100 / duration), 99);
			if (pct != last) {
				last = pct;
				progress(pct);
			}
		}
		if (p.state() == QProcess::NotRunning)
			break;
	}
	tail = (tail + QString::fromUtf8(p.readAll())).right(4000);
	log = tail;
	return p.exitStatus() == QProcess::NormalExit && p.exitCode() == 0;
}

} // namespace

bool isVideoFile(const QString &path)
{
	static const QStringList exts = {"mp4", "mov", "mkv",  "webm", "avi", "flv", "m4v",
					 "ts",  "mts", "m2ts", "wmv",  "mpg", "mpeg"};
	return exts.contains(QFileInfo(path).suffix().toLower());
}

QString compressedDir()
{
	char *path = obs_module_config_path("compressed");
	QString out = QString::fromUtf8(path ? path : "");
	bfree(path);
	QDir().mkpath(out);
	return out;
}

QString ensureFfmpeg(const Percent &progress, QString &error)
{
	QString dir = toolsDir();
	QString exe = dir + "/ffmpeg.exe";
	if (QFileInfo(exe).isFile())
		return exe;

	obs_log(LOG_INFO, "scarico FFmpeg per comprimere i video");
	QString zip = dir + "/ffmpeg-download.zip";
	HttpResponse res = http_download(PRIMECAST_FFMPEG_URL, {}, QDir::toNativeSeparators(zip).toStdWString(),
					 [&](long long done, long long total) {
						 if (progress && total > 0)
							 progress((int)(done * 100 / total));
					 });
	if (!res.error.empty() || !res.ok()) {
		error = res.error.empty() ? QString("HTTP %1").arg(res.status) : QString::fromStdString(res.error);
		QFile::remove(zip);
		return QString();
	}

	// Windows 10 e 11 hanno tar.exe, che sa aprire gli zip.
	QString extractDir = dir + "/ffmpeg-tmp";
	QDir(extractDir).removeRecursively();
	QDir().mkpath(extractDir);
	QProcess tar;
	tar.start(qEnvironmentVariable("SystemRoot", "C:\\Windows") + "\\System32\\tar.exe",
		  {"-xf", QDir::toNativeSeparators(zip), "-C", QDir::toNativeSeparators(extractDir)});
	if (!tar.waitForStarted(15000) || !tar.waitForFinished(10 * 60 * 1000) || tar.exitCode() != 0) {
		error = "estrazione di FFmpeg non riuscita";
		QFile::remove(zip);
		return QString();
	}
	QFile::remove(zip);

	QDirIterator it(extractDir, {"ffmpeg.exe"}, QDir::Files, QDirIterator::Subdirectories);
	if (!it.hasNext()) {
		error = "ffmpeg.exe non trovato nello zip";
		return QString();
	}
	QString found = it.next();
	QFile::remove(exe);
	if (!QFile::rename(found, exe) && !QFile::copy(found, exe)) {
		error = "impossibile salvare ffmpeg.exe";
		return QString();
	}
	QDir(extractDir).removeRecursively();
	return exe;
}

QString toolsDirPath()
{
	return toolsDir();
}

bool downloadAndExtract(const QString &url, const QString &destDir, const Percent &progress, QString &error)
{
	QString zip = toolsDir() + "/download-" + QString::number(QDateTime::currentMSecsSinceEpoch()) + ".zip";
	HttpResponse res = http_download(url.toStdString(), {}, QDir::toNativeSeparators(zip).toStdWString(),
					 [&](long long done, long long total) {
						 if (progress && total > 0)
							 progress((int)(done * 100 / total));
					 });
	if (!res.ok()) {
		error = res.error.empty() ? QString("HTTP %1").arg(res.status) : QString::fromStdString(res.error);
		QFile::remove(zip);
		return false;
	}
	QString tmp = destDir + ".tmp";
	QDir(tmp).removeRecursively();
	QDir().mkpath(tmp);
	QProcess tar;
	tar.start(qEnvironmentVariable("SystemRoot", "C:\\Windows") + "\\System32\\tar.exe",
		  {"-xf", QDir::toNativeSeparators(zip), "-C", QDir::toNativeSeparators(tmp)});
	bool ok = tar.waitForStarted(15000) && tar.waitForFinished(10 * 60 * 1000) && tar.exitCode() == 0;
	QFile::remove(zip);
	if (!ok) {
		error = "estrazione non riuscita";
		QDir(tmp).removeRecursively();
		return false;
	}
	// Se dentro lo zip c'è una sola cartella, si prende il suo contenuto
	QDir t(tmp);
	QStringList entries = t.entryList(QDir::AllEntries | QDir::NoDotAndDotDot);
	QString root = tmp;
	if (entries.size() == 1 && QFileInfo(tmp + "/" + entries[0]).isDir())
		root = tmp + "/" + entries[0];
	QDir(destDir).removeRecursively();
	if (!QDir().rename(root, destDir)) {
		error = "cartella non spostata";
		QDir(tmp).removeRecursively();
		return false;
	}
	QDir(tmp).removeRecursively();
	return true;
}

VideoInfo probe(const QString &ffmpeg, const QString &path)
{
	VideoInfo info;
	QProcess p;
	p.setProcessChannelMode(QProcess::MergedChannels);
	p.start(ffmpeg, {"-hide_banner", "-i", path});
	if (!p.waitForStarted(15000) || !p.waitForFinished(60000))
		return info;
	QString out = QString::fromUtf8(p.readAll());

	static const QRegularExpression durRe("Duration: (\\d+:\\d+:\\d+(?:\\.\\d+)?)");
	auto d = durRe.match(out);
	if (d.hasMatch())
		info.duration = parseTime(d.captured(1));

	static const QRegularExpression videoRe("Stream #[^\\n]*Video: ([^\\n]*)");
	auto vit = videoRe.globalMatch(out);
	while (vit.hasNext()) {
		QString line = vit.next().captured(1);
		if (line.contains("attached pic"))
			continue; // copertina, non video
		info.isVideo = true;
		QString l = line.toLower();
		if (l.contains("yuva") || l.contains("argb") || l.contains("rgba") || l.contains("bgra") ||
		    l.contains("gbrap") || l.contains("pal8") || l.contains("alpha"))
			info.hasAlpha = true;
		static const QRegularExpression sizeRe("(\\d{2,5})x(\\d{2,5})");
		auto sm = sizeRe.match(line);
		if (sm.hasMatch())
			info.height = sm.captured(2).toInt();
		break;
	}
	info.ok = info.isVideo;
	return info;
}

bool compress(const QString &ffmpeg, const QString &input, const QString &output, const VideoInfo &info,
	      const Percent &progress, QString &encoderUsed, QString &error)
{
	QString partial = output + ".part.mp4";
	QStringList base = {"-y", "-hide_banner", "-i", input, "-map", "0:v:0", "-map", "0:a?", "-map_metadata", "-1"};
	if (info.height > 1080)
		base << "-vf" << "scale=-2:1080";

	// Prima la scheda video (veloce), poi il processore (lento ma funziona ovunque).
	const QList<QPair<QString, QStringList>> encoders = {
		{"NVIDIA (hevc_nvenc)",
		 {"-c:v", "hevc_nvenc", "-preset", "p6", "-tune", "hq", "-rc", "vbr", "-cq", "26", "-b:v", "0",
		  "-maxrate", "12M", "-bufsize", "24M"}},
		{"AMD (hevc_amf)",
		 {"-c:v", "hevc_amf", "-quality", "quality", "-rc", "qvbr", "-qvbr_quality_level", "26"}},
		{"Intel (hevc_qsv)", {"-c:v", "hevc_qsv", "-preset", "slow", "-global_quality", "26"}},
		{"processore (libx265)", {"-c:v", "libx265", "-preset", "medium", "-crf", "24"}},
	};
	const QStringList tail = {"-pix_fmt", "yuv420p", "-tag:v",    "hvc1",       "-c:a", "aac",
				  "-b:a",     "192k",    "-movflags", "+faststart", partial};

	QString lastLog;
	for (const auto &enc : encoders) {
		QStringList args = base;
		args << enc.second << tail;
		QString log;
		if (runFfmpeg(ffmpeg, args, info.duration, progress, log)) {
			QFile::remove(output);
			if (!QFile::rename(partial, output)) {
				error = "impossibile salvare il video compresso";
				return false;
			}
			encoderUsed = enc.first;
			obs_log(LOG_INFO, "video compresso con %s: %s", enc.first.toUtf8().constData(),
				QFileInfo(input).fileName().toUtf8().constData());
			return true;
		}
		lastLog = log;
		QFile::remove(partial);
	}
	error = "compressione non riuscita: " + lastLog.right(300);
	return false;
}

} // namespace media
