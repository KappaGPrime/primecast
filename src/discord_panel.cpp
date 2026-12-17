#include "discord.hpp"
#include "discord_tracker.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <plugin-support.h>
#include <util/platform.h>
#include <graphics/vec2.h>

#include <QAbstractItemView>
#include <QCheckBox>
#include <QTabWidget>
#include <QToolButton>
#include <QDialog>
#include <QDialogButtonBox>
#include <QFormLayout>
#include <QSpinBox>
#include <QComboBox>
#include <QFile>
#include <QFont>
#include <QGridLayout>
#include <QGroupBox>
#include <QHBoxLayout>
#include <QHideEvent>
#include <QInputDialog>
#include <QJsonArray>
#include <QJsonDocument>
#include <QLabel>
#include <QLineEdit>
#include <QMainWindow>
#include <QMessageBox>
#include <QPointer>
#include <QPushButton>
#include <QScrollArea>
#include <QShowEvent>
#include <QTimer>
#include <QVBoxLayout>

#include <algorithm>
#include <cmath>
#include <cstring>
#include <string>
#include <vector>

namespace discord {

// ---------------------------------------------------------------------------------------------
// Impostazioni del modulo (discord.json)

static QString configFile()
{
	char *p = obs_module_config_path("discord.json");
	QString f = p ? QString::fromUtf8(p) : QString();
	bfree(p);
	return f;
}

QJsonObject loadConfig()
{
	QFile f(configFile());
	if (!f.open(QIODevice::ReadOnly))
		return QJsonObject();
	return QJsonDocument::fromJson(f.readAll()).object();
}

void saveConfig(const QJsonObject &cfg)
{
	char *dir = obs_module_config_path("");
	if (dir) {
		os_mkdirs(dir);
		bfree(dir);
	}
	QFile f(configFile());
	if (f.open(QIODevice::WriteOnly | QIODevice::Truncate))
		f.write(QJsonDocument(cfg).toJson());
}

namespace {

// Le fonti Discord della raccolta di scene, in ordine di nome (con un riferimento: vanno rilasciate)
std::vector<obs_source_t *> ourSources()
{
	std::vector<obs_source_t *> out;
	obs_enum_sources(
		[](void *p, obs_source_t *s) {
			if (std::strcmp(obs_source_get_id(s), SOURCE_ID) == 0)
				if (obs_source_t *r = obs_source_get_ref(s))
					static_cast<std::vector<obs_source_t *> *>(p)->push_back(r);
			return true;
		},
		&out);
	std::sort(out.begin(), out.end(), [](obs_source_t *a, obs_source_t *b) {
		return QString::fromUtf8(obs_source_get_name(a))
			       .localeAwareCompare(QString::fromUtf8(obs_source_get_name(b))) < 0;
	});
	return out;
}

void releaseAll(std::vector<obs_source_t *> &v)
{
	for (obs_source_t *s : v)
		obs_source_release(s);
	v.clear();
}

std::string settingString(obs_source_t *src, const char *key)
{
	obs_data_t *st = obs_source_get_settings(src);
	std::string v = obs_data_get_string(st, key);
	obs_data_release(st);
	return v;
}

int settingInt(obs_source_t *src, const char *key)
{
	obs_data_t *st = obs_source_get_settings(src);
	int v = (int)obs_data_get_int(st, key);
	obs_data_release(st);
	return v;
}

void setKind(obs_source_t *src, int kind)
{
	obs_data_t *st = obs_data_create();
	obs_data_set_int(st, "kind", kind);
	obs_source_update(src, st);
	obs_data_release(st);
}

QString uniqueName(const QString &base)
{
	QString name = base;
	for (int i = 2;; i++) {
		obs_source_t *s = obs_get_source_by_name(name.toUtf8().constData());
		if (!s)
			return name;
		obs_source_release(s);
		name = base + " " + QString::number(i);
	}
}

// Fonti Discord dentro una scena
std::vector<obs_sceneitem_t *> discordItems(obs_scene_t *scene)
{
	std::vector<obs_sceneitem_t *> items;
	obs_scene_enum_items(
		scene,
		[](obs_scene_t *, obs_sceneitem_t *item, void *p) {
			obs_source_t *s = obs_sceneitem_get_source(item);
			if (s && std::strcmp(obs_source_get_id(s), SOURCE_ID) == 0)
				static_cast<std::vector<obs_sceneitem_t *> *>(p)->push_back(item);
			return true;
		},
		&items);
	return items;
}

// Mette un elemento nella casella i di una griglia di «cols» colonne su tutta la tela
void placeInGrid(obs_sceneitem_t *item, int i, int cols, int rows)
{
	obs_video_info ovi;
	if (!obs_get_video_info(&ovi))
		return;
	float cw = (float)ovi.base_width / (float)cols, ch = (float)ovi.base_height / (float)rows;
	struct vec2 pos, bounds;
	pos.x = (float)(i % cols) * cw;
	pos.y = (float)(i / cols) * ch;
	bounds.x = cw;
	bounds.y = ch;
	obs_sceneitem_set_bounds_type(item, OBS_BOUNDS_SCALE_INNER);
	obs_sceneitem_set_bounds(item, &bounds);
	obs_sceneitem_set_bounds_alignment(item, OBS_ALIGN_CENTER);
	obs_sceneitem_set_alignment(item, OBS_ALIGN_LEFT | OBS_ALIGN_TOP);
	obs_sceneitem_set_pos(item, &pos);
}

// Crea un posto nella scena attuale (si mette nella casella libera successiva, 3 per riga)
bool createPlace(const QString &name, const std::string &user, int kind)
{
	obs_source_t *sceneSrc = obs_frontend_get_current_scene();
	if (!sceneSrc)
		return false;
	obs_scene_t *scene = obs_scene_from_source(sceneSrc);
	obs_data_t *st = obs_data_create();
	obs_data_set_string(st, "user", user.c_str());
	obs_data_set_int(st, "kind", kind);
	obs_source_t *src = obs_source_create(SOURCE_ID, uniqueName(name).toUtf8().constData(), st, nullptr);
	obs_data_release(st);
	bool ok = false;
	if (src && scene) {
		int n = (int)discordItems(scene).size();
		obs_sceneitem_t *item = obs_scene_add(scene, src);
		if (item) {
			placeInGrid(item, n, 3, 3);
			ok = true;
		}
	}
	if (src)
		obs_source_release(src);
	obs_source_release(sceneSrc);
	return ok;
}

QString tileLabel(const Tile &t)
{
	QString name = t.display.empty()
			       ? QString::fromStdString(t.username)
			       : QString::fromStdString(t.display) + " (" + QString::fromStdString(t.username) + ")";
	return name;
}

QString statusText(const Snapshot &s)
{
	switch (s.status) {
	case Status::NoDiscord:
		return QString::fromUtf8("Discord non è aperto (o è chiuso nella barra delle applicazioni).");
	case Status::Minimized:
		return QString::fromUtf8(
			"Discord è ridotto a icona: riaprilo, OBS non vede le finestre ridotte a icona.");
	case Status::NoCall:
		return QString::fromUtf8(
			"Discord è aperto, ma non vedo una chiamata. Entra in chiamata e lascia "
			"visibile la finestra con i riquadri (anche dietro ad altre finestre va bene).");
	case Status::InCall: {
		int people = 0, streams = 0;
		for (const Tile &t : s.tiles)
			(t.stream ? streams : people)++;
		QString txt = QString::fromUtf8("In chiamata: %1 riquadri").arg(people);
		if (streams)
			txt += QString::fromUtf8(", %1 condivisioni dello schermo").arg(streams);
		return txt + QString::fromUtf8(" (lettura in %1 ms).").arg(s.readMs);
	}
	default:
		return QString::fromUtf8("Cerco Discord…");
	}
}

// ---------------------------------------------------------------------------------------------

class Panel : public QWidget {
public:
	explicit Panel(QWidget *parent) : QWidget(parent, Qt::Window)
	{
		setWindowTitle(QString::fromUtf8("Discord · Prime Broadcaster"));
		resize(780, 640);
		auto *outer = new QVBoxLayout(this);

		// in alto: stato di Discord, Annulla, Rileggi
		status = new QLabel();
		status->setWordWrap(true);
		QFont bf = status->font();
		bf.setBold(true);
		status->setFont(bf);
		auto *top = new QHBoxLayout();
		top->addWidget(status, 1);
		undoBtn = new QPushButton();
		undoBtn->setToolTip(QString::fromUtf8("Torna indietro di un passo (fino a 10)"));
		connect(undoBtn, &QPushButton::clicked, this, [this] {
			undoPop();
			refresh(true);
		});
		top->addWidget(undoBtn);
		auto *reread = new QPushButton(QString::fromUtf8("⟳ Rileggi Discord"));
		reread->setToolTip(QString::fromUtf8("Rilegge subito chi è in chiamata e dove"));
		connect(reread, &QPushButton::clicked, this, [] { readNow(); });
		top->addWidget(reread);
		outer->addLayout(top);
		shareTip = new QLabel();
		shareTip->setWordWrap(true);
		shareTip->setStyleSheet("color: #FFC83D;");
		shareTip->hide();
		outer->addWidget(shareTip);

		auto *tabs = new QTabWidget();
		outer->addWidget(tabs, 1);
		auto page = [tabs](const QString &title) {
			auto *scroll = new QScrollArea();
			scroll->setWidgetResizable(true);
			scroll->setFrameShape(QFrame::NoFrame);
			auto *body = new QWidget();
			scroll->setWidget(body);
			tabs->addTab(scroll, title);
			return new QVBoxLayout(body);
		};
		auto note = [](const QString &text) {
			auto *l = new QLabel(text);
			l->setWordWrap(true);
			l->setStyleSheet("color: gray;");
			return l;
		};

		// --- Chiamata ---
		QVBoxLayout *cl = page(QString::fromUtf8("Chiamata"));
		cl->addWidget(note(QString::fromUtf8(
			"Chi è in chiamata adesso. «Aggiungi alla scena» crea un posto per quella persona nella scena "
			"attuale. Per ogni condivisione dello schermo scegli come vederla nella griglia automatica: grande, "
			"piccola insieme alle webcam, oppure non mostrarla. Le condivisioni compaiono solo dopo che in "
			"Discord hai premuto «Guarda in diretta».")));
		callLay = new QVBoxLayout();
		cl->addLayout(callLay);
		cl->addStretch(1);

		// --- Posti ---
		QVBoxLayout *pl = page(QString::fromUtf8("Posti"));
		auto *pb = new QHBoxLayout();
		auto *autoGrid = new QPushButton(QString::fromUtf8("Crea griglia automatica…"));
		connect(autoGrid, &QPushButton::clicked, this, [this] { autoGridDialog(); });
		auto *addEmpty = new QPushButton(QString::fromUtf8("Aggiungi un posto"));
		connect(addEmpty, &QPushButton::clicked, this, [this] {
			undoPush(QString::fromUtf8("Aggiungi un posto"));
			if (!createPlace(QString::fromUtf8("Discord · Posto"), std::string(), 0)) {
				undoPop();
				QMessageBox::warning(this, windowTitle(),
						     QString::fromUtf8("Scegli prima una scena in OBS."));
			}
			refresh(true);
		});
		auto *grid = new QPushButton(QString::fromUtf8("Rimetti in griglia (scena attuale)"));
		connect(grid, &QPushButton::clicked, this, [this] { arrange(); });
		pb->addWidget(autoGrid);
		pb->addWidget(addEmpty);
		pb->addWidget(grid);
		pb->addStretch(1);
		pl->addLayout(pb);
		pl->addWidget(note(QString::fromUtf8(
			"«Crea griglia automatica» fa una scena nuova che si sistema da sola. «Aggiungi un posto» mette un "
			"riquadro nella scena attuale. «Rimetti in griglia» allinea i posti della scena attuale (se non ti "
			"piace, «↶ Annulla» in alto).")));
		placesGrid = new QGridLayout();
		placesGrid->setColumnStretch(6, 1); // le colonne restano strette, lo spazio in più va in fondo
		pl->addLayout(placesGrid);
		pl->addWidget(note(QString::fromUtf8(
			"PERSONA: chi va in quel posto («— Posto vuoto —» lascia solo il numero; se scegli una persona che "
			"è già in un altro posto, i due si scambiano). ASSEGNAZIONE: «🔒 Fisso» resta sempre a quella "
			"persona, «↻ Si libera» passa a un altro se non rientra, «Come nelle Opzioni» segue la scheda "
			"Opzioni. ⚙ apre le proprietà del posto (immagini, colori, scritta).")));
		pl->addStretch(1);

		// --- Opzioni ---
		QVBoxLayout *ol = page(QString::fromUtf8("Opzioni"));
		{
			auto *g = new QGroupBox(QString::fromUtf8("Posti automatici"));
			auto *gl = new QVBoxLayout(g);
			auto *ar = new QHBoxLayout();
			autoBox = new QCheckBox(QString::fromUtf8("Se la persona di un posto non rientra entro"));
			autoMin = new QSpinBox();
			autoMin->setRange(0, 120);
			autoMin->setSpecialValueText(QString::fromUtf8("subito"));
			autoMin->setSuffix(QString::fromUtf8(" min"));
			autoBox->setChecked(autoAssignOn());
			autoMin->setValue(autoAssignMinutes());
			auto save = [this] {
				setAutoAssign(autoBox->isChecked(), autoMin->value());
				refresh(true);
			};
			connect(autoBox, &QCheckBox::toggled, this, save);
			connect(autoMin, &QSpinBox::valueChanged, this, save);
			ar->addWidget(autoBox);
			ar->addWidget(autoMin);
			ar->addWidget(new QLabel(QString::fromUtf8("il posto va a chi è in chiamata senza posto")));
			ar->addStretch(1);
			gl->addLayout(ar);
			gl->addWidget(note(QString::fromUtf8(
				"Così non devi cambiare i posti a mano quando la gente entra ed esce. I posti vuoti si "
				"riempiono subito. Vale per i posti con «Come nelle Opzioni»; quelli «🔒 Fisso» non cambiano "
				"mai. Se Discord è chiuso o ridotto a icona il conto si ferma.")));
			ol->addWidget(g);
		}
		{
			auto *g = new QGroupBox(QString::fromUtf8("Condivisioni dello schermo nuove"));
			auto *gl = new QVBoxLayout(g);
			auto *sr = new QHBoxLayout();
			sr->addWidget(new QLabel(QString::fromUtf8("Nella griglia automatica, quando qualcuno condivide:")));
			auto *sd = new QComboBox();
			sd->addItem(QString::fromUtf8("Non mostrarla"));
			sd->addItem(QString::fromUtf8("Lasciala piccola"));
			sd->addItem(QString::fromUtf8("Mettila grande"));
			sd->setCurrentIndex(shareDefault());
			connect(sd, &QComboBox::activated, this, [this](int i) {
				setShareDefault(i);
				refresh(true);
			});
			sr->addWidget(sd);
			sr->addStretch(1);
			gl->addLayout(sr);
			gl->addWidget(note(QString::fromUtf8(
				"Vale per chi condivide per la prima volta: ognuno poi lo cambi dalla scheda Chiamata e "
				"resta così anche le volte dopo. Grande: la condivisione occupa quasi tutto e le webcam "
				"vanno piccole intorno. Piccola: sta nella griglia come una webcam.")));
			ol->addWidget(g);
		}
		{
			auto *g = new QGroupBox(QString::fromUtf8("Configurazioni salvate"));
			auto *gl = new QVBoxLayout(g);
			auto *prl = new QHBoxLayout();
			presets = new QComboBox();
			presets->setMinimumWidth(200);
			auto *load = new QPushButton(QString::fromUtf8("Carica"));
			auto *savep = new QPushButton(QString::fromUtf8("Salva come…"));
			auto *del = new QPushButton(QString::fromUtf8("Elimina"));
			connect(load, &QPushButton::clicked, this, [this] { loadPreset(); });
			connect(savep, &QPushButton::clicked, this, [this] { savePreset(); });
			connect(del, &QPushButton::clicked, this, [this] { deletePreset(); });
			prl->addWidget(presets, 1);
			prl->addWidget(load);
			prl->addWidget(savep);
			prl->addWidget(del);
			gl->addLayout(prl);
			gl->addWidget(note(QString::fromUtf8(
				"Salva chi è in quale posto (es. «Serata Minecraft») e lo rimetti con «Carica». I posti "
				"che mancano si ricreano nella scena attuale.")));
			ol->addWidget(g);
		}
		{
			auto *g = new QGroupBox(QString::fromUtf8("Sicurezza"));
			auto *gl = new QVBoxLayout(g);
			delay = new QCheckBox(QString::fromUtf8("Ritardo di sicurezza (consigliato)"));
			delay->setChecked(safetyDelay());
			connect(delay, &QCheckBox::toggled, this, [](bool on) { setSafetyDelay(on); });
			gl->addWidget(delay);
			gl->addWidget(note(QString::fromUtf8(
				"Il video di Discord va in onda 3 fotogrammi dopo: così quando la griglia di Discord si "
				"sposta il controllo arriva prima e non si vede mai la persona sbagliata.")));
			ol->addWidget(g);
		}
		ol->addWidget(note(QString::fromUtf8(
			"Come funziona: entra in chiamata su Discord e lascia aperta la finestra con i riquadri (anche dietro "
			"ad altre finestre). Ogni posto mostra sempre la stessa persona (riconosciuta dallo username "
			"Discord), anche quando qualcuno entra o esce e la griglia di Discord si sposta. Nessuno deve "
			"installare niente: serve solo il tuo Discord.")));
		ol->addStretch(1);

		refreshUndo();
		reloadPresets();
		timer = new QTimer(this);
		connect(timer, &QTimer::timeout, this, [this] { refresh(false); });
	}

protected:
	void showEvent(QShowEvent *e) override
	{
		QWidget::showEvent(e);
		if (!retained) {
			retained = true;
			tracker::retain();
		}
		timer->start(1000);
		refresh(true);
	}

	void hideEvent(QHideEvent *e) override
	{
		QWidget::hideEvent(e);
		timer->stop();
		if (retained) {
			retained = false;
			tracker::release();
		}
	}

private:
	struct Row {
		std::string name;
		QComboBox *user = nullptr;
		QComboBox *kind = nullptr;
		QLabel *state = nullptr;
	};

	QLabel *status = nullptr;
	QLabel *shareTip = nullptr;
	QPushButton *undoBtn = nullptr;

	void refreshUndo()
	{
		QString w = undoLabel();
		undoBtn->setEnabled(!w.isEmpty());
		undoBtn->setText(w.isEmpty() ? QString::fromUtf8("↶ Annulla")
					     : QString::fromUtf8("↶ Annulla: %1").arg(w.left(40)));
	}
	QCheckBox *autoBox = nullptr;
	QSpinBox *autoMin = nullptr;
	QVBoxLayout *callLay = nullptr;
	QGridLayout *placesGrid = nullptr;
	QComboBox *presets = nullptr;
	QCheckBox *delay = nullptr;
	QTimer *timer = nullptr;
	bool retained = false;
	std::vector<Row> rows;
	QStringList callSig, placeSig;
	std::vector<Tile> callTiles;

	static constexpr const char *EMPTY = "__vuoto__";
	static constexpr const char *REMOVE = "__togli__";

	static void clearLayout(QLayout *l)
	{
		while (QLayoutItem *it = l->takeAt(0)) {
			if (QWidget *w = it->widget())
				w->deleteLater();
			if (QLayout *sub = it->layout())
				clearLayout(sub);
			delete it;
		}
	}

	void fillUserBox(QComboBox *box, const std::string &current)
	{
		box->blockSignals(true);
		box->clear();
		box->addItem(QString::fromUtf8("— Posto vuoto —"), QString::fromUtf8(EMPTY));
		box->addItem(QString::fromUtf8("✖ Togli questo posto"), QString::fromUtf8(REMOVE));
		box->insertSeparator(2);
		std::vector<std::string> seen;
		for (const Tile &t : callTiles) {
			if (std::find(seen.begin(), seen.end(), t.username) != seen.end())
				continue;
			seen.push_back(t.username);
			box->addItem(tileLabel(t), QString::fromStdString(t.username));
		}
		int idx = current.empty() ? 0 : box->findData(QString::fromStdString(current));
		if (idx >= 0)
			box->setCurrentIndex(idx);
		else
			box->setEditText(QString::fromStdString(current));
		box->blockSignals(false);
	}

	void refresh(bool force)
	{
		refreshUndo();
		auto snap = tracker::latest();
		status->setText(statusText(*snap));
		{
			// condivisione piccola in Discord = sgranata in OBS (OBS prende solo i pixel che Discord mostra)
			// solo per quelle messe «Grande»: OBS può prendere solo i pixel che Discord mostra
			QString who;
			if (snap->status == Status::InCall)
				for (const Tile *t : sharesBySize(*snap))
					if (shareMode(t->username) == 2 && t->w < 1000)
						who = QString::fromStdString(t->display.empty() ? t->username : t->display);
			if (!who.isEmpty())
				shareTip->setText(QString::fromUtf8(
							  "La condivisione di %1 in Discord è piccola, quindi messa grande si vede "
							  "sgranata. Per averla nitida cliccaci sopra in Discord (così Discord la "
							  "mostra in grande), oppure mettila «Piccola».")
							  .arg(who));
			shareTip->setVisible(!who.isEmpty());
		}
		std::vector<obs_source_t *> srcs = ourSources();

		// chi è in chiamata
		QStringList sig;
		for (const Tile &t : snap->tiles)
			sig << QString::fromStdString(t.key() + "|" + t.display);
		std::vector<std::string> placed; // persona+tipo già in un posto
		for (obs_source_t *s : srcs)
			placed.push_back((settingInt(s, "kind") == 1 ? "s:" : "c:") +
					 tracker::normalizeUser(settingString(s, "user")));
		for (const std::string &p : placed)
			sig << QString::fromStdString("posto " + p);
		for (const Tile &t : snap->tiles)
			if (t.stream)
				sig << QString::fromStdString("modo " + t.username + std::to_string(shareMode(t.username)));
		bool callChanged = force || sig != callSig;
		if (callChanged) {
			callSig = sig;
			callTiles = snap->tiles;
			clearLayout(callLay);
			if (snap->tiles.empty())
				callLay->addWidget(new QLabel(QString::fromUtf8("Nessuno (o Discord non visibile).")));
			for (const Tile &t : snap->tiles) {
				auto *row = new QHBoxLayout();
				QString label = tileLabel(t);
				if (t.stream)
					label += QString::fromUtf8(" · condivide lo schermo");
				// il tasto subito dopo il nome (si sposta solo se il nome è lungo) e mai schiacciato
				row->addWidget(new QLabel(label), 0);
				row->addSpacing(12);
				bool already = std::find(placed.begin(), placed.end(), t.key()) != placed.end();
				auto *add = new QPushButton(already ? QString::fromUtf8("Già in un posto")
								    : QString::fromUtf8("Aggiungi alla scena"));
				add->setEnabled(!already);
				std::string user = t.username;
				int kind = t.stream ? 1 : 0;
				QString name = QString::fromUtf8("Discord · ") +
					       (t.display.empty() ? QString::fromStdString(t.username)
								  : QString::fromStdString(t.display)) +
					       (t.stream ? QString::fromUtf8(" (schermo)") : QString());
				connect(add, &QPushButton::clicked, this, [this, name, user, kind] {
					undoPush(QString::fromUtf8("Aggiungi alla scena"));
					if (!createPlace(name, user, kind) && undoPop())
						QMessageBox::warning(
							this, windowTitle(),
							QString::fromUtf8("Scegli prima una scena in OBS."));
					refresh(true);
				});
				add->setSizePolicy(QSizePolicy::Fixed, QSizePolicy::Fixed);
				row->addWidget(add);
				if (t.stream) {
					// come mostrarla nella griglia automatica
					auto *sm = new QComboBox();
					sm->addItem(QString::fromUtf8("Griglia: non mostrare"));
					sm->addItem(QString::fromUtf8("Griglia: piccola"));
					sm->addItem(QString::fromUtf8("Griglia: grande"));
					sm->setCurrentIndex(shareMode(t.username));
					sm->setSizePolicy(QSizePolicy::Fixed, QSizePolicy::Fixed);
					std::string su = t.username;
					connect(sm, &QComboBox::activated, this, [su](int i) { setShareMode(su, i); });
					row->addWidget(sm);
				}
				row->addStretch(1);
				callLay->addLayout(row);
			}
		}

		// posti
		QStringList psig;
		for (obs_source_t *s : srcs)
			psig << QString::fromUtf8(obs_source_get_name(s));
		if (force || psig != placeSig) {
			placeSig = psig;
			clearLayout(placesGrid);
			rows.clear();
			if (srcs.empty())
				placesGrid->addWidget(
					new QLabel(QString::fromUtf8(
						"Nessun posto. Premi «Crea griglia automatica…», oppure «Aggiungi alla scena» nella "
						"scheda Chiamata.")),
					0, 0, 1, 6);
			int r = 0;
			if (!srcs.empty()) {
				// intestazione delle colonne
				const char *heads[] = {"POSTO", "PERSONA", "COSA MOSTRA", "ASSEGNAZIONE", "STATO"};
				for (int c = 0; c < 5; c++) {
					auto *h = new QLabel(QString::fromUtf8(heads[c]));
					QFont hf = h->font();
					hf.setBold(true);
					hf.setPointSizeF(hf.pointSizeF() * 0.9);
					h->setFont(hf);
					h->setStyleSheet("color: #9aa0a6;");
					placesGrid->addWidget(h, 0, c);
				}
				r = 1;
			}
			for (obs_source_t *s : srcs) {
				Row row;
				row.name = obs_source_get_name(s);
				QString shortName = QString::fromStdString(row.name);
				if (shortName.startsWith(QString::fromUtf8("Discord · ")))
					shortName = shortName.mid(10);
				auto *name = new QLabel(shortName);
				name->setToolTip(QString::fromStdString(row.name));
				bool autoShare = isAutoGridSource(s);
				row.user = new QComboBox();
				row.user->setEditable(true);
				row.user->setInsertPolicy(QComboBox::NoInsert);
				row.user->setMinimumWidth(150);
				row.user->lineEdit()->setPlaceholderText(QString::fromUtf8("username Discord"));
				row.kind = new QComboBox();
				row.kind->addItem(QString::fromUtf8("Webcam"));
				row.kind->addItem(QString::fromUtf8("Schermo"));
				row.kind->setCurrentIndex(settingInt(s, "kind") == 1 ? 1 : 0);
				row.state = new QLabel();
				auto *mode = new QComboBox();
				QString after = autoAssignMinutes() > 0
							? QString::fromUtf8(" dopo %1 min").arg(autoAssignMinutes())
							: QString::fromUtf8(" subito");
				mode->addItem(autoAssignOn() ? QString::fromUtf8("Come nelle Opzioni (si libera)")
							     : QString::fromUtf8("Come nelle Opzioni (fisso)"));
				mode->addItem(QString::fromUtf8("↻ Si libera") + after);
				mode->addItem(QString::fromUtf8("🔒 Fisso"));
				mode->setToolTip(QString::fromUtf8(
					"🔒 Fisso: resta sempre a questa persona. ↻ Si libera: se non rientra in tempo il posto va "
					"a chi è in chiamata senza posto. Come nelle Opzioni: segue «Posti automatici»."));
				mode->setCurrentIndex(std::clamp(settingInt(s, "assign_mode"), 0, 2));
				auto *props = new QToolButton();
				props->setText(QString::fromUtf8("⚙"));
				props->setToolTip(QString::fromUtf8("Proprietà del posto (immagini, colori, scritta)"));
				std::string srcName = row.name;
				QComboBox *ub = row.user;
				int rowNo = r; // la riga 0 è l'intestazione
				connect(row.user, &QComboBox::activated, this, [this, srcName, ub, rowNo](int i) {
					QString d = ub->itemData(i).toString();
					if (d == QString::fromUtf8(REMOVE)) {
						removePlace(srcName);
						return;
					}
					if (d == QString::fromUtf8(EMPTY)) {
						emptyPlace(srcName, rowNo);
						return;
					}
					undoPush(QString::fromUtf8("Persona in «%1»").arg(QString::fromStdString(srcName)));
					applyUser(srcName, d.toStdString());
					refresh(true);
				});
				connect(row.user->lineEdit(), &QLineEdit::editingFinished, this, [srcName, ub] {
					int i = ub->findText(ub->currentText());
					QString d = i >= 0 ? ub->itemData(i).toString() : ub->currentText();
					if (d == QString::fromUtf8(EMPTY) || d == QString::fromUtf8(REMOVE))
						return; // le scelte speciali passano da «activated»
					obs_source_t *cur = obs_get_source_by_name(srcName.c_str());
					bool same = !cur || tracker::normalizeUser(settingString(cur, "user")) ==
								    tracker::normalizeUser(d.toStdString());
					if (cur)
						obs_source_release(cur);
					if (same)
						return;
					undoPush(QString::fromUtf8("Persona in «%1»").arg(QString::fromStdString(srcName)));
					applyUser(srcName, d.toStdString());
				});
				connect(row.kind, &QComboBox::activated, this, [this, srcName](int i) {
					undoPush(QString::fromUtf8("Cosa mostra «%1»").arg(QString::fromStdString(srcName)));
					refreshUndo();
					if (obs_source_t *src = obs_get_source_by_name(srcName.c_str())) {
						setKind(src, i);
						obs_source_release(src);
					}
				});
				connect(mode, &QComboBox::activated, this, [this, srcName](int i) {
					undoPush(QString::fromUtf8("Assegnazione «%1»").arg(QString::fromStdString(srcName)));
					refreshUndo();
					if (obs_source_t *src = obs_get_source_by_name(srcName.c_str())) {
						obs_data_t *st = obs_data_create();
						obs_data_set_int(st, "assign_mode", i);
						obs_source_update(src, st);
						obs_data_release(st);
						obs_source_release(src);
					}
				});
				connect(props, &QToolButton::clicked, this, [srcName] {
					if (obs_source_t *src = obs_get_source_by_name(srcName.c_str())) {
						obs_frontend_open_source_properties(src);
						obs_source_release(src);
					}
				});
				placesGrid->addWidget(name, r, 0);
				if (autoShare) {
					// condivisione automatica: quella che guardi in Discord, la più grande per prima
					row.user->hide();
					row.kind->setEnabled(false);
					auto *info = new QLabel(QString::fromUtf8("Automatica (la scegli nella scheda Chiamata)"));
					info->setStyleSheet("color: gray;");
					placesGrid->addWidget(info, r, 1);
				} else {
					placesGrid->addWidget(row.user, r, 1);
				}
				placesGrid->addWidget(row.kind, r, 2);
				if (!autoShare)
					placesGrid->addWidget(mode, r, 3);
				else
					mode->deleteLater();
				placesGrid->addWidget(row.state, r, 4);
				placesGrid->addWidget(props, r, 5);
				if (!autoShare)
					fillUserBox(row.user, tracker::normalizeUser(settingString(s, "user")));
				rows.push_back(row);
				r++;
			}
		} else if (callChanged) {
			// nuovo elenco di chi è in chiamata nelle tendine (non mentre le stai usando)
			for (size_t i = 0; i < rows.size() && i < srcs.size(); i++)
				if (rows[i].user->isVisibleTo(this) && !rows[i].user->hasFocus() &&
				    !rows[i].user->view()->isVisible())
					fillUserBox(rows[i].user,
						    tracker::normalizeUser(settingString(srcs[i], "user")));
		}
		for (size_t i = 0; i < rows.size() && i < srcs.size(); i++)
		{
			QString t = stateText(sourceState(srcs[i]));
			int left = freeInSeconds(srcs[i]);
			if (left >= 0)
				t += QString::fromUtf8(" · libero tra %1:%2").arg(left / 60).arg(left % 60, 2, 10, QChar('0'));
			rows[i].state->setText(t);
		}
		releaseAll(srcs);
	}

	static void setUser(obs_source_t *src, const std::string &user)
	{
		obs_data_t *st = obs_data_create();
		obs_data_set_string(st, "user", user.c_str());
		obs_source_update(src, st);
		obs_data_release(st);
	}

	// Mette la persona nel posto; se era già in un altro posto dello stesso tipo, i due si scambiano
	static void applyUser(const std::string &srcName, const std::string &text)
	{
		std::string user = tracker::normalizeUser(text);
		obs_source_t *src = obs_get_source_by_name(srcName.c_str());
		if (!src)
			return;
		std::string old = tracker::normalizeUser(settingString(src, "user"));
		if (old != user) {
			if (!user.empty()) {
				int kind = settingInt(src, "kind");
				std::vector<obs_source_t *> all = ourSources();
				for (obs_source_t *o : all)
					if (o != src && !isAutoGridSource(o) && settingInt(o, "kind") == kind &&
					    tracker::normalizeUser(settingString(o, "user")) == user)
						setUser(o, old);
				releaseAll(all);
			}
			setUser(src, user);
		}
		obs_source_release(src);
		gridKick();
	}

	void emptyPlace(const std::string &srcName, int rowNo)
	{
		undoPush(QString::fromUtf8("Posto vuoto"));
		obs_source_t *src = obs_get_source_by_name(srcName.c_str());
		if (!src)
			return;
		obs_data_t *st = obs_data_create();
		obs_data_set_string(st, "user", "");
		if (settingInt(src, "slot") <= 0)
			obs_data_set_int(st, "slot", rowNo); // resta il numero del posto
		obs_source_update(src, st);
		obs_data_release(st);
		obs_source_release(src);
		refresh(true);
	}

	void removePlace(const std::string &srcName)
	{
		if (QMessageBox::question(this, windowTitle(),
					  QString::fromUtf8("Togliere «%1» da tutte le scene?")
						  .arg(QString::fromStdString(srcName))) == QMessageBox::Yes) {
			undoPush(QString::fromUtf8("Togli «%1»").arg(QString::fromStdString(srcName)));
			if (obs_source_t *src = obs_get_source_by_name(srcName.c_str())) {
				obs_source_remove(src);
				obs_source_release(src);
			}
			gridKick();
		}
		refresh(true);
	}

	void autoGridDialog()
	{
		auto snap = tracker::latest();
		std::vector<const Tile *> people;
		for (const Tile &t : snap->tiles)
			if (!t.stream)
				people.push_back(&t);

		QDialog dlg(this);
		dlg.setWindowTitle(QString::fromUtf8("Griglia automatica di Discord"));
		auto *v = new QVBoxLayout(&dlg);
		auto *intro = new QLabel(QString::fromUtf8(
			"Creo una scena nuova «Discord · Griglia» con i posti numerati. Ogni posto resta legato alla persona "
			"che scegli (la cambi quando vuoi dalla tendina nel pannello). Le condivisioni dello schermo si "
			"aggiungono da sole: quella che guardi in Discord va grande e le webcam si mettono piccole intorno."));
		intro->setWordWrap(true);
		v->addWidget(intro);
		auto *top = new QHBoxLayout();
		top->addWidget(new QLabel(QString::fromUtf8("Quanti posti?")));
		auto *count = new QSpinBox();
		count->setRange(1, 25);
		count->setValue(people.empty() ? 4 : (int)people.size());
		top->addWidget(count);
		top->addStretch(1);
		v->addLayout(top);
		auto *scroll = new QScrollArea();
		scroll->setWidgetResizable(true);
		scroll->setFrameShape(QFrame::NoFrame);
		auto *formHost = new QWidget();
		auto *form = new QFormLayout(formHost);
		scroll->setWidget(formHost);
		v->addWidget(scroll, 1);
		std::vector<QComboBox *> boxes;
		auto rebuild = [&]() {
			int n = count->value();
			while ((int)boxes.size() > n) {
				form->removeRow((int)boxes.size() - 1);
				boxes.pop_back();
			}
			while ((int)boxes.size() < n) {
				int i = (int)boxes.size();
				auto *b = new QComboBox();
				b->setEditable(true);
				b->setInsertPolicy(QComboBox::NoInsert);
				b->setMinimumWidth(240);
				b->addItem(QString::fromUtf8("— Posto vuoto —"), QString());
				for (const Tile *t : people)
					b->addItem(tileLabel(*t), QString::fromStdString(t->username));
				b->setCurrentIndex(i < (int)people.size() ? i + 1 : 0);
				form->addRow(QString::fromUtf8("Posto %1").arg(i + 1), b);
				boxes.push_back(b);
			}
		};
		rebuild();
		connect(count, &QSpinBox::valueChanged, &dlg, [&](int) { rebuild(); });
		auto *ar = new QHBoxLayout();
		auto *autoChk = new QCheckBox(QString::fromUtf8("Posti automatici: se la persona non rientra entro"));
		auto *autoSpin = new QSpinBox();
		autoSpin->setRange(0, 120);
		autoSpin->setSpecialValueText(QString::fromUtf8("subito"));
		autoSpin->setSuffix(QString::fromUtf8(" min"));
		autoChk->setChecked(autoAssignOn());
		autoSpin->setValue(autoAssignMinutes());
		ar->addWidget(autoChk);
		ar->addWidget(autoSpin);
		ar->addWidget(new QLabel(QString::fromUtf8("il posto va a un altro")));
		ar->addStretch(1);
		v->addLayout(ar);
		auto *bb = new QDialogButtonBox(QDialogButtonBox::Ok | QDialogButtonBox::Cancel);
		bb->button(QDialogButtonBox::Ok)->setText(QString::fromUtf8("Crea la griglia"));
		bb->button(QDialogButtonBox::Cancel)->setText(QString::fromUtf8("Annulla"));
		connect(bb, &QDialogButtonBox::accepted, &dlg, &QDialog::accept);
		connect(bb, &QDialogButtonBox::rejected, &dlg, &QDialog::reject);
		v->addWidget(bb);
		dlg.resize(460, 520);
		if (dlg.exec() != QDialog::Accepted)
			return;

		setAutoAssign(autoChk->isChecked(), autoSpin->value());
		autoBox->setChecked(autoChk->isChecked());
		autoMin->setValue(autoSpin->value());
		std::vector<std::string> users;
		for (QComboBox *b : boxes) {
			int i = b->findText(b->currentText());
			QString d = i >= 0 ? b->itemData(i).toString() : b->currentText();
			users.push_back(tracker::normalizeUser(d.toStdString()));
		}
		QString sceneName;
		undoPush(QString::fromUtf8("Crea griglia automatica"));
		if (!createAutoGrid(users, sceneName)) {
			undoPop();
			QMessageBox::warning(this, windowTitle(), QString::fromUtf8("Non sono riuscito a creare la scena."));
			return;
		}
		QMessageBox::information(
			this, windowTitle(),
			QString::fromUtf8("Ho creato la scena «%1» con %2 posti. Passaci sopra quando vuoi, oppure "
					  "aggiungila dentro un'altra scena (fonte «Scena»).")
				.arg(sceneName)
				.arg((int)users.size()));
		refresh(true);
	}

	void arrange()
	{
		obs_source_t *sceneSrc = obs_frontend_get_current_scene();
		if (!sceneSrc)
			return;
		obs_scene_t *scene = obs_scene_from_source(sceneSrc);
		std::vector<obs_sceneitem_t *> items = discordItems(scene);
		std::sort(items.begin(), items.end(), [](obs_sceneitem_t *a, obs_sceneitem_t *b) {
			return QString::fromUtf8(obs_source_get_name(obs_sceneitem_get_source(a)))
				       .localeAwareCompare(
					       QString::fromUtf8(obs_source_get_name(obs_sceneitem_get_source(b)))) < 0;
		});
		int n = (int)items.size();
		if (n == 0) {
			QMessageBox::information(this, windowTitle(),
						 QString::fromUtf8("Nella scena attuale non ci sono posti Discord."));
		} else {
			undoPush(QString::fromUtf8("Rimetti in griglia"));
			refreshUndo();
			int cols = (int)std::ceil(std::sqrt((double)n));
			int rowsN = (n + cols - 1) / cols;
			for (int i = 0; i < n; i++)
				placeInGrid(items[(size_t)i], i, cols, rowsN);
		}
		obs_source_release(sceneSrc);
	}

	void reloadPresets()
	{
		QString cur = presets->currentText();
		presets->clear();
		QJsonObject all = loadConfig().value("presets").toObject();
		presets->addItems(all.keys());
		int i = presets->findText(cur);
		if (i >= 0)
			presets->setCurrentIndex(i);
	}

	void savePreset()
	{
		bool ok = false;
		QString name =
			QInputDialog::getText(this, windowTitle(),
					      QString::fromUtf8("Nome della configurazione (es. Serata Minecraft):"),
					      QLineEdit::Normal, presets->currentText(), &ok)
				.trimmed();
		if (!ok || name.isEmpty())
			return;
		QJsonArray list;
		std::vector<obs_source_t *> srcs = ourSources();
		for (obs_source_t *s : srcs) {
			QJsonObject o;
			o["source"] = QString::fromUtf8(obs_source_get_name(s));
			o["user"] = QString::fromStdString(tracker::normalizeUser(settingString(s, "user")));
			o["kind"] = settingInt(s, "kind");
			list.append(o);
		}
		releaseAll(srcs);
		QJsonObject cfg = loadConfig();
		QJsonObject all = cfg.value("presets").toObject();
		all[name] = list;
		cfg["presets"] = all;
		saveConfig(cfg);
		reloadPresets();
		presets->setCurrentIndex(presets->findText(name));
	}

	void loadPreset()
	{
		QString name = presets->currentText();
		QJsonArray list = loadConfig().value("presets").toObject().value(name).toArray();
		if (name.isEmpty() || list.isEmpty())
			return;
		undoPush(QString::fromUtf8("Carica «%1»").arg(name));
		int created = 0;
		for (const QJsonValue &v : list) {
			QJsonObject o = v.toObject();
			std::string src = o.value("source").toString().toStdString();
			std::string user = o.value("user").toString().toStdString();
			int kind = o.value("kind").toInt();
			obs_source_t *s = obs_get_source_by_name(src.c_str());
			if (s && std::strcmp(obs_source_get_id(s), SOURCE_ID) == 0) {
				obs_data_t *st = obs_data_create();
				obs_data_set_string(st, "user", user.c_str());
				obs_data_set_int(st, "kind", kind);
				obs_source_update(s, st);
				obs_data_release(st);
			} else if (!s) {
				if (createPlace(QString::fromStdString(src), user, kind))
					created++;
			}
			if (s)
				obs_source_release(s);
		}
		if (created)
			QMessageBox::information(
				this, windowTitle(),
				QString::fromUtf8("Ho aggiunto %1 posti mancanti nella scena attuale.").arg(created));
		refresh(true);
	}

	void deletePreset()
	{
		QString name = presets->currentText();
		if (name.isEmpty())
			return;
		if (QMessageBox::question(this, windowTitle(),
					  QString::fromUtf8("Eliminare la configurazione «%1»?").arg(name)) !=
		    QMessageBox::Yes)
			return;
		QJsonObject cfg = loadConfig();
		QJsonObject all = cfg.value("presets").toObject();
		all.remove(name);
		cfg["presets"] = all;
		saveConfig(cfg);
		reloadPresets();
	}
};

QPointer<Panel> panel;

} // namespace

void openPanel(QWidget *parent)
{
	if (!parent)
		parent = static_cast<QWidget *>(obs_frontend_get_main_window());
	if (!panel)
		panel = new Panel(parent);
	panel->show();
	panel->raise();
	panel->activateWindow();
}

} // namespace discord
