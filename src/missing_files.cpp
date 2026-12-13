#include "missing_files.hpp"

#include <obs.h>

#include <QAbstractItemModel>
#include <QApplication>
#include <QDialog>
#include <QDir>
#include <QDirIterator>
#include <QFileInfo>
#include <QHBoxLayout>
#include <QInputDialog>
#include <QLabel>
#include <QMessageBox>
#include <QPointer>
#include <QPushButton>
#include <QStandardPaths>
#include <QTableView>
#include <QToolButton>
#include <QTimer>
#include <QBoxLayout>

#include <atomic>
#include <map>
#include <set>
#include <thread>

namespace missingfiles {
namespace {

enum Col { Source = 0, OriginalPath = 1, NewPath = 2, State = 3 };

// Cerca su tutti i dischi i file con questi nomi (senza entrare nelle cartelle di sistema)
std::map<QString, QStringList> searchDisks(const std::set<QString> &names, std::atomic<int> *seen)
{
	std::map<QString, QStringList> found;
	static const QStringList skip = {"windows", "$recycle.bin", "system volume information", "programdata",
					 "$windows.~bt", "$windows.~ws", "recovery", "msocache"};
	// Prima le cartelle dell'utente (più veloce), poi tutti i dischi
	QStringList roots = {QDir::homePath()};
	for (const QFileInfo &d : QDir::drives())
		roots << d.absoluteFilePath();
	std::set<QString> doneDirs;
	for (const QString &root : roots) {
		QDirIterator it(root, QDir::Files | QDir::NoDotAndDotDot | QDir::Hidden, QDirIterator::Subdirectories);
		while (it.hasNext()) {
			QString path = it.next();
			QFileInfo fi = it.fileInfo();
			QString dir = fi.absolutePath();
			bool bad = false;
			for (const QString &part : dir.toLower().split('/'))
				if (skip.contains(part) || part == "node_modules" || part == ".git") {
					bad = true;
					break;
				}
			if (bad)
				continue;
			(*seen)++;
			QString key = fi.fileName().toLower();
			if (names.count(key)) {
				QString p = QDir::fromNativeSeparators(fi.absoluteFilePath());
				if (!found[key].contains(p, Qt::CaseInsensitive))
					found[key] << p;
			}
		}
	}
	return found;
}

class Helper : public QObject {
public:
	bool eventFilter(QObject *o, QEvent *e) override
	{
		if (e->type() == QEvent::Show && o->isWidgetType() &&
		    QString(o->metaObject()->className()) == "OBSMissingFiles" && !o->property("pbDone").toBool()) {
			o->setProperty("pbDone", true);
			setup(static_cast<QDialog *>(o));
		}
		return false;
	}

	static void setup(QDialog *dlg)
	{
		auto *view = dlg->findChild<QTableView *>();
		auto *browse = dlg->findChild<QPushButton *>("browseButton");
		if (!view || !view->model())
			return;
		QAbstractItemModel *model = view->model();

		// --- X rossa accanto allo stato di ogni riga ---
		auto refreshStates = [view, model]() {
			for (int r = 0; r < model->rowCount(); ++r) {
				QWidget *w = view->indexWidget(model->index(r, State));
				if (auto *l = w ? w->findChild<QLabel *>("pbState") : nullptr)
					l->setText(model->data(model->index(r, State)).toString());
			}
		};
		for (int r = 0; r < model->rowCount(); ++r) {
			auto *w = new QWidget();
			auto *h = new QHBoxLayout(w);
			h->setContentsMargins(4, 0, 2, 0);
			h->setSpacing(6);
			auto *l = new QLabel(model->data(model->index(r, State)).toString());
			l->setObjectName("pbState");
			l->setStyleSheet("font-weight: bold;");
			auto *x = new QToolButton();
			x->setText(QString::fromUtf8("✕"));
			x->setToolTip(QString::fromUtf8("Elimina questa fonte da OBS"));
			x->setCursor(Qt::PointingHandCursor);
			x->setStyleSheet("QToolButton { color: #ff5a6e; font-weight: bold; border: 0; background: transparent; padding: 0 4px; }"
					 "QToolButton:hover { color: white; background: #c8233c; border-radius: 4px; }");
			h->addWidget(l);
			h->addStretch(1);
			h->addWidget(x);
			view->setIndexWidget(model->index(r, State), w);
			QObject::connect(x, &QToolButton::clicked, dlg, [dlg, view, model, r]() {
				QString name = model->data(model->index(r, Source)).toString();
				if (QMessageBox::question(dlg, QString::fromUtf8("Elimina fonte"),
							  QString::fromUtf8("Eliminare la fonte «%1» da tutte le scene?\n"
									    "Non si può annullare.")
								  .arg(name)) != QMessageBox::Yes)
					return;
				// La fonte si elimina solo DOPO che OBS ha chiuso la finestra: se la togliamo subito, premendo
				// Applica OBS lavora ancora su quella fonte e si chiude (crash). La riga torna «mancante» così
				// OBS la salta.
				model->setData(model->index(r, NewPath), QString(), Qt::EditRole);
				view->setRowHidden(r, true);
				QStringList pending = dlg->property("pbDelete").toStringList();
				pending << name;
				dlg->setProperty("pbDelete", pending);
			});
		}
		view->setColumnWidth(State, 120);
		QObject::connect(dlg, &QDialog::finished, qApp, [dlg]() {
			const QStringList names = dlg->property("pbDelete").toStringList();
			// un attimo dopo la chiusura, quando OBS ha finito con i suoi file mancanti
			QTimer::singleShot(500, qApp, [names]() {
				for (const QString &n : names)
					if (obs_source_t *s = obs_get_source_by_name(n.toUtf8().constData())) {
						obs_source_remove(s);
						obs_source_release(s);
					}
			});
		});
		QObject::connect(model, &QAbstractItemModel::dataChanged, dlg, refreshStates);

		// --- Tasto «Cerca nel PC» ---
		auto *search = new QPushButton(QString::fromUtf8("Cerca nel PC"));
		search->setToolTip(QString::fromUtf8("Cerca i file mancanti per nome su tutti i dischi del computer"));
		search->setStyleSheet("QPushButton { background: #FFC83D; color: #14110A; font-weight: 600; border: 0;"
				      " border-radius: 6px; padding: 6px 14px; }");
		if (browse && browse->parentWidget() && browse->parentWidget()->layout()) {
			auto *bl = qobject_cast<QBoxLayout *>(browse->parentWidget()->layout());
			if (bl)
				bl->insertWidget(bl->indexOf(browse), search);
			else
				browse->parentWidget()->layout()->addWidget(search);
		} else if (dlg->layout()) {
			dlg->layout()->addWidget(search);
		}
		QObject::connect(search, &QPushButton::clicked, dlg, [dlg, view, model, search]() {
			std::set<QString> names;
			std::map<int, QString> rowName;
			for (int r = 0; r < model->rowCount(); ++r) {
				if (view->isRowHidden(r))
					continue;
				QString n = QFileInfo(model->data(model->index(r, OriginalPath)).toString()).fileName().toLower();
				if (n.isEmpty())
					continue;
				names.insert(n);
				rowName[r] = n;
			}
			if (names.empty())
				return;
			search->setEnabled(false);
			auto *seen = new std::atomic<int>(0);
			QPointer<QDialog> guard(dlg);
			auto *timer = new QTimer(search);
			QObject::connect(timer, &QTimer::timeout, search, [search, seen]() {
				search->setText(QString::fromUtf8("Cerco… %1 file visti").arg(seen->load()));
			});
			timer->start(300);
			std::thread([guard, view, model, search, names, rowName, seen, timer]() {
				auto found = searchDisks(names, seen);
				QMetaObject::invokeMethod(qApp, [guard, view, model, search, rowName, found, seen, timer]() {
					delete seen;
					if (!guard)
						return;
					timer->stop();
					search->setEnabled(true);
					int ok = 0;
					for (const auto &[row, name] : rowName) {
						if (view->isRowHidden(row))
							continue;
						auto it = found.find(name);
						if (it == found.end() || it->second.isEmpty())
							continue;
						QString path = it->second.first();
						if (it->second.size() > 1) {
							bool chosen = false;
							path = QInputDialog::getItem(
								guard, QString::fromUtf8("Più file con lo stesso nome"),
								QString::fromUtf8("«%1» è in più posti. Quale usare?").arg(name),
								it->second, 0, false, &chosen);
							if (!chosen)
								continue;
						}
						model->setData(model->index(row, NewPath), path, Qt::EditRole);
						++ok;
					}
					search->setText(QString::fromUtf8("Cerca nel PC"));
					QMessageBox::information(
						guard, QString::fromUtf8("Ricerca finita"),
						ok ? QString::fromUtf8("Trovati %1 file su %2. Controlla la colonna «Nuovo file» e "
								       "premi Applica.")
							     .arg(ok)
							     .arg(rowName.size())
						   : QString::fromUtf8("Nessuno dei file mancanti è sul computer."));
					(void)view;
				});
			}).detach();
		});
	}
};

} // namespace

void install()
{
	static Helper *h = nullptr;
	if (!h) {
		h = new Helper();
		qApp->installEventFilter(h);
	}
}

} // namespace missingfiles
