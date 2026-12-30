#include "settings_window.hpp"
#include <QPointer>
#include <functional>
#include <memory>
#include "i18n.hpp"
#include "close_button.hpp"
#include <memory>
#include <QIcon>
#include <QPainterPath>
#include <QPainter>
#include "feed_dock.hpp"
#include "feed.hpp"
#include "auth.hpp"
#include "donations.hpp"
#include "twitch_web.hpp"
#include "http.hpp"

#include <obs-module.h>

#include <QApplication>
#include <QCheckBox>
#include <QContextMenuEvent>
#include <QMenu>
#include <QElapsedTimer>
#include <QSet>
#include <QTimer>
#include <QRegularExpression>
#include <QWheelEvent>

#include <algorithm>
#include <QDateTime>
#include <QDialog>
#include <QDialogButtonBox>
#include <QEventLoop>
#include <QDoubleSpinBox>
#include <QFormLayout>
#include <QGridLayout>
#include <QHBoxLayout>
#include <QInputDialog>
#include <QJsonDocument>
#include <QJsonObject>
#include <QLabel>
#include <QLineEdit>
#include <QLocale>
#include <QMessageBox>
#include <QPushButton>
#include <QScrollArea>
#include <QShowEvent>
#include <QSpinBox>
#include <QTimer>
#include <QToolButton>
#include <QVBoxLayout>

namespace {

QString L(const char *key)
{
	return QString::fromUtf8(obs_module_text(key));
}

struct Kind {
	const char *id;
	const char *label; // chiave di testo
	const char *bg;
	const char *fg;
};

const Kind KINDS[] = {
	{"follow", "Feed.Kind.Follow", "#1e3157", "#7fb0ff"}, {"sub", "Feed.Kind.Sub", "#4f2e14", "#ffa057"},
	{"gift", "Feed.Kind.Gift", "#4f1c22", "#ff7a85"},     {"bits", "Feed.Kind.Bits", "#3b2b5c", "#cbb2ff"},
	{"raid", "Feed.Kind.Raid", "#4a421a", "#ffe066"},     {"tip", "Feed.Kind.Tip", "#1f4f30", "#8ff0b0"},
	{"points", "Feed.Kind.Points", "#123f48", "#5ee0f0"}, {"other", "Feed.Kind.Other", "#2e313c", "#b8bac6"}};


// Icone disegnate (come quelle del feed di StreamElements): linee sottili, angoli tondi
static QIcon drawIcon(const QString &kind)
{
	const int S = 40; // disegnato grande, OBS lo rimpicciolisce pulito
	QPixmap pm(S, S);
	pm.fill(Qt::transparent);
	QPainter p(&pm);
	p.setRenderHint(QPainter::Antialiasing);
	QPen pen(QColor("#e6e7ee"), 3.2, Qt::SolidLine, Qt::RoundCap, Qt::RoundJoin);
	p.setPen(pen);
	if (kind == "pause") {
		p.drawRoundedRect(QRectF(11, 9, 6, 22), 2, 2);
		p.drawRoundedRect(QRectF(23, 9, 6, 22), 2, 2);
	} else if (kind == "refresh") {
		p.drawArc(QRectF(10, 10, 20, 20), 60 * 16, 290 * 16);
		QPainterPath a;
		a.moveTo(31, 9);
		a.lineTo(31, 17);
		a.lineTo(23, 17);
		p.drawPath(a);
	} else if (kind == "play") {
		QPainterPath t;
		t.moveTo(13, 9);
		t.lineTo(30, 20);
		t.lineTo(13, 31);
		t.closeSubpath();
		p.drawPath(t);
	} else { // campanella, barrata se "bell-off"
		QPainterPath b;
		b.moveTo(10, 28);
		b.lineTo(30, 28);
		b.cubicTo(27, 25, 27, 22, 27, 18);
		b.cubicTo(27, 12, 24, 9, 20, 9);
		b.cubicTo(16, 9, 13, 12, 13, 18);
		b.cubicTo(13, 22, 13, 25, 10, 28);
		p.drawPath(b);
		p.drawArc(QRectF(16.5, 28, 7, 6), 180 * 16, 180 * 16);
		if (kind == "bell-off")
			p.drawLine(QPointF(9, 8), QPointF(31, 32));
	}
	p.end();
	return QIcon(pm);
}

const Kind *kindOf(const QString &id)
{
	for (const Kind &k : KINDS)
		if (id == k.id)
			return &k;
	return &KINDS[0];
}

QString ago(qint64 t)
{
	qint64 s = QDateTime::currentSecsSinceEpoch() - t;
	if (s < 60)
		return L("Feed.Now");
	if (s < 3600)
		return QString("%1 min").arg(s / 60);
	if (s < 86400)
		return QString("%1 h").arg(s / 3600);
	return QString("%1 g").arg(s / 86400);
}

const char *COLORS[] = {"#c2410c", "#0e7490", "#6d28d9", "#7c3aed", "#1d4ed8", "#15803d", "#475569", "#be185d"};

} // namespace

FeedDock::FeedDock(QWidget *parent) : QWidget(parent)
{
	setObjectName("pbFeed");
	setStyleSheet("#pbFeed { background: #1f2129; }"
		      "#pbFeed QLabel { color: #e6e7ee; }"
		      "#pbCard { background: transparent; border: 0; border-bottom: 1px solid #262833; }"
		      "#pbBig { background: #2b2614; border: 0; border-bottom: 1px solid #262833; border-left: 3px solid #ffc83d; }"
		      "#pbStats { background: transparent; } #pbStat { background: transparent; } #pbSep { background: #3a3d4a; }");
	auto *root = new QVBoxLayout(this);
	root->setContentsMargins(0, 0, 0, 0);
	root->setSpacing(0);
	setMinimumSize(120, 60);

	// Tutto scorre insieme (in alto e gli eventi): il pannello si stringe quanto si vuole
	auto *scroll = new QScrollArea(this);
	scroll->setWidgetResizable(true);
	scroll->setFrameShape(QFrame::NoFrame);
	scroll->setHorizontalScrollBarPolicy(Qt::ScrollBarAlwaysOff);
	scroll->setStyleSheet("QScrollArea { background: #1f2129; }");
	auto *content = new QWidget(scroll);
	content->setStyleSheet("background: #1f2129;");
	auto *cl = new QVBoxLayout(content);
	cl->setContentsMargins(0, 0, 0, 0);
	cl->setSpacing(0);
	scroll->setWidget(content);
	root->addWidget(scroll, 1);
	scroll->viewport()->installEventFilter(this); // Ctrl + rotellina = zoom

	// In alto: LIVE, durata, spettatori
	header = new QWidget(content);
	auto *hl = new QVBoxLayout(header);
	hl->setContentsMargins(12, 12, 12, 10);
	hl->setSpacing(8);
	auto *top = new QHBoxLayout();
	liveDot = new QLabel(QString::fromUtf8("●"), header);
	liveText = new QLabel(header);
	liveText->setStyleSheet("font-weight: bold;");
	viewers = new QLabel(header);
	viewers->setStyleSheet("font-size: 20px; font-weight: bold;");
	auto *vlabel = new QLabel(L("Feed.Viewers"), header);
	vlabel->setStyleSheet("color: #a9abb8; font-size: 12px;");
	top->addWidget(liveDot);
	top->addWidget(liveText);
	top->addStretch(1);
	viewers->hide(); // gli spettatori ora sono nella tabella dei numeri
	vlabel->hide(); // tolta: gli spettatori sono nella riga dei numeri
	// Pausa/riprendi gli avvisi (non partono più a schermo) e muto (partono senza audio)
	{
		const QString st = "QToolButton { border: 1px solid #2e313c; background: #1b1c22; color: #e6e7ee;"
				   " border-radius: 8px; min-width: 52px; max-width: 52px; min-height: 30px; max-height: 30px; }"
				   "QToolButton:hover { background: #323543; }"
				   "QToolButton:checked { background: #4f1c22; border-color: #ff5a6e; }";
		auto *pause = new QToolButton(header);
		pause->setCheckable(true);
		pause->setIcon(drawIcon("pause"));
		pause->setIconSize(QSize(18, 18));
		pause->setToolTip(TR("Metti in pausa gli avvisi (non partono a schermo)"));
		pause->setStyleSheet(st);
		pause->setCursor(Qt::PointingHandCursor);
		connect(pause, &QToolButton::toggled, this, [pause](bool on) {
			pause->setIcon(drawIcon(on ? "play" : "pause"));
			pause->setToolTip(QString::fromUtf8(on ? "Avvisi in pausa: premi per farli ripartire"
							       : "Metti in pausa gli avvisi (non partono a schermo)"));
			Feed::instance().seControl("overlay:togglequeue", on);
		});
		auto *mute = new QToolButton(header);
		mute->setCheckable(true);
		mute->setIcon(drawIcon("bell"));
		mute->setIconSize(QSize(18, 18));
		mute->setToolTip(TR("Togli l'audio agli avvisi"));
		mute->setStyleSheet(st);
		mute->setCursor(Qt::PointingHandCursor);
		connect(mute, &QToolButton::toggled, this, [mute](bool on) {
			mute->setIcon(drawIcon(on ? "bell-off" : "bell"));
			mute->setToolTip(QString::fromUtf8(on ? "Avvisi muti: premi per ridare l'audio"
							      : "Togli l'audio agli avvisi"));
			Feed::instance().seControl("overlay:mute", on);
		});
		auto *refresh = new QToolButton(header);
		refresh->setIcon(drawIcon("refresh"));
		refresh->setIconSize(QSize(18, 18));
		refresh->setToolTip(TR("Aggiorna il feed"));
		refresh->setStyleSheet(st);
		refresh->setCursor(Qt::PointingHandCursor);
		connect(refresh, &QToolButton::clicked, this, []() { Feed::instance().reloadHistory(); });
		// mentre carica, la freccia gira (così si capisce che OBS non è bloccato)
		auto *spin = new QTimer(refresh);
		auto angle = std::make_shared<int>(0);
		connect(spin, &QTimer::timeout, refresh, [refresh, angle]() {
			*angle = (*angle + 30) % 360;
			QPixmap base = drawIcon("refresh").pixmap(40, 40);
			QPixmap rot(40, 40);
			rot.fill(Qt::transparent);
			QPainter p(&rot);
			p.setRenderHint(QPainter::SmoothPixmapTransform);
			p.translate(20, 20);
			p.rotate(*angle);
			p.drawPixmap(-20, -20, base);
			p.end();
			refresh->setIcon(QIcon(rot));
		});
		connect(&Feed::instance(), &Feed::loadingChanged, refresh, [refresh, spin](bool on) {
			refresh->setEnabled(!on);
			if (on)
				spin->start(60);
			else {
				spin->stop();
				refresh->setIcon(drawIcon("refresh"));
			}
		});
		top->addSpacing(8);
		top->addWidget(refresh);
		top->addWidget(pause);
		top->addWidget(mute);
	}
	hl->addLayout(top);

	// Un'unica tabella: spettatori in diretta, poi i numeri della diretta (follow, sub, bit)
	counters = new QWidget(header);
	counters->setObjectName("pbStats");
	counters->setAttribute(Qt::WA_StyledBackground);
	auto *grid = new QHBoxLayout(counters);
	grid->setContentsMargins(4, 4, 4, 4);
	grid->setSpacing(0);
	auto stat = [&](const QString &title, bool sep) {
		if (sep) {
			auto *line = new QWidget(counters);
			line->setObjectName("pbSep");
			line->setAttribute(Qt::WA_StyledBackground);
			line->setFixedWidth(1);
			grid->addWidget(line);
		}
		auto *box = new QWidget(counters);
		box->setObjectName("pbStat");
		auto *v = new QVBoxLayout(box);
		v->setContentsMargins(8, 3, 8, 3);
		v->setSpacing(0);
		auto *t = new QLabel(title, box);
		t->setAlignment(Qt::AlignCenter);
		t->setStyleSheet("color: #8a8d9a; font-size: 11px;");
		auto *n = new QLabel("0", box);
		n->setAlignment(Qt::AlignCenter);
		n->setStyleSheet("font-size: 18px; font-weight: bold;");
		v->addWidget(n);
		v->addWidget(t);
		grid->addWidget(box, 1);
		return n;
	};
	cFollow = stat(L("Feed.Kind.Follow"), false);
	cBits = stat(L("Feed.Kind.Bits"), false);
	cSub = stat(L("Feed.Kind.Sub"), false);
	cPeak = stat(QString::fromUtf8("Spettatori"), false);
	hl->addWidget(counters);

	auto *chipRow = new QWidget(header);
	chips = new QGridLayout(chipRow);
	chips->setContentsMargins(0, 0, 0, 0);
	chips->setSpacing(6);
	hl->addWidget(chipRow);
	cl->addWidget(header);

	auto *line = new QWidget(content);
	line->setFixedHeight(1);
	line->setStyleSheet("background: #2e313c;");
	cl->addWidget(line);

	status = new QLabel(content);
	status->setWordWrap(true);
	status->setStyleSheet("color: #ffc27a; padding: 8px 12px;");
	cl->addWidget(status);

	auto *list = new QWidget(content);
	rows = new QVBoxLayout(list);
	rows->setContentsMargins(0, 0, 0, 0);
	rows->setSpacing(0);
	rows->addStretch(1);
	cl->addWidget(list, 1);

	auto *line2 = new QWidget(this);
	line2->setFixedHeight(1);
	line2->setStyleSheet("background: #2e313c;");
	root->addWidget(line2);
	auto *foot = new QHBoxLayout();
	foot->setContentsMargins(12, 6, 12, 6);
	footer = new QLabel(this);
	footer->setStyleSheet("color: #a9abb8; font-size: 12px;");
	auto *settings = new QPushButton(L("Feed.Settings"), this);
	settings->setCursor(Qt::PointingHandCursor);
	settings->setStyleSheet(
		"QPushButton { color: #FFC83D; background: transparent; border: none; font-weight: bold; }"
		"QPushButton:hover { color: #FFD666; }");
	foot->addWidget(footer, 1);
	foot->addWidget(settings);

	root->addLayout(foot);
	connect(settings, &QPushButton::clicked, this, [this]() { openSettings(); });

	// Gli eventi arrivano a raffiche (centinaia allo storico): si ridisegna una volta sola ogni tanto,
	// e solo se il pannello si vede
	auto *later = new QTimer(this);
	later->setSingleShot(true);
	later->setInterval(250);
	connect(later, &QTimer::timeout, this, [this]() {
		if (isVisible())
			rebuild();
		else
			dirty = true;
	});
	connect(&Feed::instance(), &Feed::changed, this, [later]() {
		if (!later->isActive())
			later->start();
	});
	connect(&Feed::instance(), &Feed::statsChanged, this, [this]() { refreshStats(); });
	clock = new QTimer(this);
	connect(clock, &QTimer::timeout, this, [this]() {
		refreshStats();
		if (++ticks % 20 == 0 && isVisible())
			refreshTimes();
	});
	clock->start(1000);
	rebuild();
	refreshStats();
}

void FeedDock::showEvent(QShowEvent *event)
{
	QWidget::showEvent(event);
	if (dirty) {
		dirty = false;
		rebuild();
	}
	// La prima volta: vuoi vedere anche le donazioni? Si chiede solo dopo aver controllato l'account, e solo se
	// non c'è già un servizio collegato (di solito la domanda è già arrivata subito dopo l'accesso)
	if (Feed::instance().settings().seAsked)
		return;
	auto *t = new QTimer(this);
	connect(t, &QTimer::timeout, this, [this, t]() {
		if (!Feed::instance().seSynced || !Auth::instance().loggedIn())
			return;
		t->deleteLater();
		if (!Feed::instance().settings().seAsked)
			donations::askAfterLogin(this);
	});
	t->start(1000);
}

void FeedDock::refreshStats()
{
	Feed &f = Feed::instance();
	FeedSettings s = f.settings();
	header->setVisible(s.showHeader);
	counters->setVisible(s.showCounters);
	if (f.live) {
		qint64 secs = QDateTime::currentSecsSinceEpoch() - f.liveSince;
		liveDot->setStyleSheet("color: #e5484d;");
		liveText->setText(QString("LIVE  %1:%2:%3")
					  .arg(secs / 3600)
					  .arg((secs / 60) % 60, 2, 10, QChar('0'))
					  .arg(secs % 60, 2, 10, QChar('0')));
		liveText->setStyleSheet("color: #ff8a8d; font-weight: bold;");
	} else {
		liveDot->setStyleSheet("color: #5c5f6b;");
		liveText->setText(L("Feed.Offline"));
		liveText->setStyleSheet("color: #a9abb8; font-weight: bold;");
	}
	viewers->setText(QString::number(f.viewers));
	cFollow->setText("+" + QString::number(f.sessionFollows));
	cSub->setText("+" + QString::number(f.sessionSubs));
	cBits->setText(QLocale(QLocale::Italian).toString(f.sessionBits));
	cPeak->setText(QString::number(f.viewers));
}

// Una riga del feed
QWidget *FeedDock::makeCard(const FeedEvent &e)
{
	const Kind *k = kindOf(e.type);
	auto *card = new QWidget();
	card->setObjectName(e.big ? "pbBig" : "pbCard");
	card->setAttribute(Qt::WA_StyledBackground);
	auto *h = new QHBoxLayout(card);
	h->setContentsMargins(12, 10, 12, 10);
	h->setSpacing(10);

	auto *av = new QLabel(card);
	av->setObjectName("pbAvatar");
	av->setScaledContents(true);
	av->setFixedSize(30, 30);
	QPixmap pm = Feed::instance().avatar(e);
	if (!pm.isNull()) {
		pm.setDevicePixelRatio(2.0);
		av->setPixmap(pm);
	} else {
		uint hash = qHash(e.login.isEmpty() ? e.name : e.login);
		av->setText(e.name.left(1).toUpper());
		av->setAlignment(Qt::AlignCenter);
		av->setStyleSheet(
			QString("background: %1; color: white; border-radius: 8px; font-weight: bold;")
				.arg(COLORS[hash % 8]));
	}
	h->addWidget(av, 0, Qt::AlignTop);

	auto *mid = new QVBoxLayout();
	mid->setSpacing(2);
	auto *nameRow = new QHBoxLayout();
	nameRow->setSpacing(6);
	auto *name = new QLabel(e.name, card);
	name->setStyleSheet("font-weight: bold; font-size: 13px;");
	auto *tag = new QLabel(L(k->label), card);
	tag->setStyleSheet(QString("font-family: 'Segoe UI', Arial; font-size: 11px; font-weight: 600; padding: 1px 8px; border-radius: 9px;"
				   " background: %1; color: %2;")
				   .arg(k->bg, k->fg));
	nameRow->addWidget(name);
	nameRow->addWidget(tag);
	nameRow->addStretch(1);
	auto *time = new QLabel(ago(e.time), card);
	time->setObjectName("pbTime");
	time->setStyleSheet("color: #8a8d9a; font-size: 11px;");
	nameRow->addWidget(time);
	mid->addLayout(nameRow);
	auto *what = new QLabel(e.what, card);
	what->setStyleSheet("color: #c9cad4; font-size: 12px;");
	mid->addWidget(what);
	if (!e.msg.isEmpty()) {
		auto *msg = new QLabel(QString::fromUtf8("“%1”").arg(e.msg), card);
		msg->setWordWrap(true);
		msg->setStyleSheet("color: #a9abb8; font-size: 12px; font-style: italic;");
		mid->addWidget(msg);
	}
	h->addLayout(mid, 1);

	auto *right = new QVBoxLayout();
	right->setSpacing(0);
	right->addStretch(1);
	if (!e.id.startsWith("sl-")) { // gli avvisi di Streamlabs non si possono ripetere da qui
		auto *replay = new QToolButton(card);
		replay->setText(QString::fromUtf8("⟳"));
		replay->setToolTip(L("Feed.Replay"));
		replay->setCursor(Qt::PointingHandCursor);
		const QString base = "QToolButton { border: 1px solid #3a3d4a; background: #272a34; color: #e6e7ee;"
				     " border-radius: 6px; min-width: 28px; min-height: 28px; font-size: 16px; font-weight: bold; }"
				     "QToolButton:hover { background: #323543; }";
		const Kind *k = kindOf(e.type);
		const QString hit = QString("QToolButton { border: 1px solid %1; background: %2; color: %1;"
					    " border-radius: 6px; min-width: 28px; min-height: 28px; font-size: 16px; font-weight: bold; }")
					    .arg(k ? k->fg : "#cbb2ff", k ? k->bg : "#3b2b5c");
		replay->setStyleSheet(base);
		FeedEvent copy = e;
		connect(replay, &QToolButton::clicked, this, [copy, replay, base, hit]() {
			replay->setStyleSheet(hit);
			QTimer::singleShot(700, replay, [replay, base]() { replay->setStyleSheet(base); });
			Feed::instance().replay(copy);
		});
		right->addWidget(replay, 0, Qt::AlignRight);
	}
	right->addStretch(1);
	h->addLayout(right);
	return card;
}

// Si toccano solo le righe cambiate: rifarle tutte (120, con 8 pezzi l'una) bloccava OBS per più di mezzo secondo a
// ogni evento. Quelle nuove si creano poche alla volta, così l'interfaccia risponde anche con lo storico intero.
void FeedDock::rebuild()
{
	Feed &f = Feed::instance();
	FeedSettings s = f.settings();
	const bool zoomed = s.zoom != lastZoom;

	const QString chipKey = "|" + s.hidden.join('|');
	if (chipKey != lastChips) {
		lastChips = chipKey;
		// Filtri a pillola
		while (QLayoutItem *it = chips->takeAt(0)) {
			delete it->widget();
			delete it;
		}
		int chipIndex = 0;
		for (const Kind &k : KINDS) {
			bool off = s.hidden.contains(k.id);
			auto *b = new QPushButton(L(k.label));
			b->setSizePolicy(QSizePolicy::Expanding, QSizePolicy::Fixed);
			b->setMinimumWidth(0);
			b->setFixedHeight(28);
			b->setCursor(Qt::PointingHandCursor);
			b->setStyleSheet(
				QString("QPushButton { font-family: 'Segoe UI', Arial; font-size: 11px; font-weight: 600; padding: 0 2px;"
					" border-radius: 6px; border: 1px solid %1; background: %2; color: %3; }")
					.arg(off ? "#3a3d4a" : k.fg, off ? "transparent" : k.bg, off ? "#8b8d99" : k.fg));
			QString id = k.id;
			connect(b, &QPushButton::clicked, this, [id]() { Feed::instance().toggleType(id); });
			chips->addWidget(b, chipIndex / 4, chipIndex % 4); // filtri tutti uguali, quattro per riga
			++chipIndex;
		}
		if (!zoomed)
			for (int i = 0; i < chips->count(); i++)
				zoomWidget(chips->itemAt(i)->widget(), s.zoom);
	}

	status->setText(f.status());
	status->setVisible(!f.status().isEmpty());

	// Eventi
	struct Want {
		const FeedEvent *e;
		QString key, sig;
	};
	const std::vector<FeedEvent> v = f.visible();
	std::vector<Want> want;
	QSet<QString> keys;
	for (const FeedEvent &e : v) {
		if (want.size() >= 120)
			break;
		QString key = e.id;
		for (int n = 2; keys.contains(key); n++)
			key = e.id + "#" + QString::number(n);
		keys.insert(key);
		want.push_back({&e, key,
				QStringList{e.type, e.login, e.name, e.what, e.msg, e.seId, e.big ? "1" : "0", QString::number(e.time),
					    QString::number(f.avatar(e).cacheKey())}
					.join(QChar(0x1f))});
	}
	for (auto it = cards.begin(); it != cards.end();) {
		if (keys.contains(it.key())) {
			++it;
			continue;
		}
		delete it->card; // esce dal layout da sola
		it = cards.erase(it);
	}
	QElapsedTimer spent;
	spent.start();
	bool more = false;
	int at = 0;
	for (const Want &w : want) {
		auto it = cards.find(w.key);
		if (it != cards.end() && it->sig != w.sig) {
			delete it->card;
			cards.erase(it);
			it = cards.end();
		}
		if (it == cards.end()) {
			if (spent.elapsed() > 30) { // il resto al prossimo giro
				more = true;
				continue;
			}
			Row row{makeCard(*w.e), w.sig, w.e->time};
			if (!zoomed)
				zoomTree(row.card, s.zoom);
			it = cards.insert(w.key, row);
		}
		if (rows->itemAt(at)->widget() != it->card) {
			rows->removeWidget(it->card);
			rows->insertWidget(at, it->card);
		}
		at++;
	}
	footer->setText(L("Feed.Footer").arg(v.size()));
	if (zoomed) {
		lastZoom = s.zoom;
		applyZoom();
	}
	refreshTimes();
	if (more)
		QTimer::singleShot(10, this, [this]() { rebuild(); });
}

// «3 min fa»: va avanti anche se non arriva niente
void FeedDock::refreshTimes()
{
	for (const Row &row : cards)
		if (auto *t = row.card->findChild<QLabel *>("pbTime")) {
			const QString now = ago(row.time);
			if (t->text() != now)
				t->setText(now);
		}
}

// Zoom come nei pannelli browser di OBS: tasto destro o Ctrl + rotellina. Ingrandisce testi e foto.
void FeedDock::zoomWidget(QWidget *w, double z)
{
	static const QRegularExpression re("font-size:\\s*(\\d+)px");
	QVariant base = w->property("pbCss");
	if (!base.isValid()) {
		w->setProperty("pbCss", w->styleSheet());
		base = w->styleSheet();
	}
	const QString css = base.toString();
	if (css.contains("font-size")) {
		QString out;
		int last = 0;
		auto it = re.globalMatch(css);
		while (it.hasNext()) {
			auto m = it.next();
			out += css.mid(last, m.capturedStart() - last);
			out += QString("font-size: %1px").arg(qRound(m.captured(1).toInt() * z));
			last = m.capturedEnd();
		}
		out += css.mid(last);
		if (w->styleSheet() != out)
			w->setStyleSheet(out);
	}
	if (w->objectName() == "pbAvatar")
		w->setFixedSize(qRound(36 * z), qRound(36 * z));
}

void FeedDock::zoomTree(QWidget *w, double z)
{
	zoomWidget(w, z);
	for (QWidget *c : w->findChildren<QWidget *>())
		zoomWidget(c, z);
}

void FeedDock::applyZoom()
{
	const double z = Feed::instance().settings().zoom;
	for (QWidget *w : findChildren<QWidget *>())
		zoomWidget(w, z);
	QFont f = QApplication::font();
	if (f.pointSizeF() > 0) {
		f.setPointSizeF(f.pointSizeF() * z);
		setFont(f);
	}
}

void FeedDock::setZoom(double z)
{
	FeedSettings s = Feed::instance().settings();
	s.zoom = std::clamp(z, 0.6, 2.5);
	Feed::instance().setSettings(s); // ricostruisce e riapplica
}

void FeedDock::contextMenuEvent(QContextMenuEvent *event)
{
	QMenu menu(this);
	double z = Feed::instance().settings().zoom;
	menu.addAction(L("Feed.ZoomIn"), this, [this, z]() { setZoom(z + 0.1); });
	menu.addAction(L("Feed.ZoomOut"), this, [this, z]() { setZoom(z - 0.1); });
	menu.addAction(L("Feed.ZoomReset"), this, [this]() { setZoom(1.0); });
	menu.addSeparator();
	menu.addAction(L("Feed.Reload"), this, []() { emit Feed::instance().changed(); });
	menu.addAction(L("Feed.Settings"), this, [this]() { openSettings(); });
	menu.exec(event->globalPos());
}

bool FeedDock::eventFilter(QObject *obj, QEvent *event)
{
	if (event->type() == QEvent::Wheel) {
		auto *we = static_cast<QWheelEvent *>(event);
		if (we->modifiers() & Qt::ControlModifier) {
			setZoom(Feed::instance().settings().zoom + (we->angleDelta().y() > 0 ? 0.1 : -0.1));
			return true;
		}
	}
	return QWidget::eventFilter(obj, event);
}

QWidget *FeedDock::settingsPage()
{
	FeedSettings s = Feed::instance().settings();
	auto *dlg = new QWidget();
	dlg->setObjectName("page");
	auto *form = new QFormLayout(dlg);
	form->setContentsMargins(0, 0, 0, 0);
	form->setVerticalSpacing(9);
	QList<QPair<QString, QCheckBox *>> types;
	for (const Kind &k : KINDS) {
		auto *c = new QCheckBox(L(k.label), dlg);
		c->setChecked(!s.hidden.contains(k.id));
		types << qMakePair(QString(k.id), c);
		form->addRow(types.size() == 1 ? L("Feed.Show") : QString(), c);
	}
	auto *minBits = new QSpinBox(dlg);
	minBits->setRange(1, 1000000);
	minBits->setValue(s.minBits);
	form->addRow(L("Feed.MinBits"), minBits);
	auto *minRaid = new QSpinBox(dlg);
	minRaid->setRange(1, 100000);
	minRaid->setValue(s.minRaid);
	form->addRow(L("Feed.MinRaid"), minRaid);
	auto *minTip = new QDoubleSpinBox(dlg);
	minTip->setRange(0, 100000);
	minTip->setValue(s.minTip);
	form->addRow(L("Feed.MinTip"), minTip);
	auto *highlight = new QDoubleSpinBox(dlg);
	highlight->setRange(0.5, 100000);
	highlight->setValue(s.highlight);
	form->addRow(L("Feed.Highlight"), highlight);
	auto *bots = new QCheckBox(L("Feed.HideBots"), dlg);
	bots->setChecked(s.hideBots);
	form->addRow(QString(), bots);
	auto *group = new QCheckBox(L("Feed.GroupGifts"), dlg);
	group->setChecked(s.groupGifts);
	form->addRow(QString(), group);
	auto *head = new QCheckBox(L("Feed.ShowHeader"), dlg);
	head->setChecked(s.showHeader);
	form->addRow(L("Feed.Top"), head);
	auto *count = new QCheckBox(L("Feed.ShowCounters"), dlg);
	count->setChecked(s.showCounters);
	form->addRow(QString(), count);
	auto *phone = new QCheckBox(L("Feed.OnPhone"), dlg);
	phone->setChecked(s.onPhone);
	form->addRow(QString(), phone);

	auto apply = std::make_shared<std::function<void()>>(); // salva tutto
	*apply = [types, minBits, minRaid, minTip, highlight, bots, group, head, count, phone]() {
		FeedSettings n = Feed::instance().settings();
		n.hidden.clear();
		for (const auto &p : types)
			if (!p.second->isChecked())
				n.hidden << p.first;
		n.minBits = minBits->value();
		n.minRaid = minRaid->value();
		n.minTip = minTip->value();
		n.highlight = highlight->value();
		n.hideBots = bots->isChecked();
		n.groupGifts = group->isChecked();
		n.showHeader = head->isChecked();
		n.showCounters = count->isChecked();
		n.onPhone = phone->isChecked();
		Feed::instance().setSettings(n);
	};
	auto now = [apply]() { (*apply)(); };
	for (const auto &p : types)
		connect(p.second, &QCheckBox::toggled, dlg, now);
	for (QCheckBox *c : {bots, group, head, count, phone})
		connect(c, &QCheckBox::toggled, dlg, now);
	for (QSpinBox *b : {minBits, minRaid})
		connect(b, &QSpinBox::editingFinished, dlg, now);
	for (QDoubleSpinBox *b : {minTip, highlight})
		connect(b, &QDoubleSpinBox::editingFinished, dlg, now);
	return dlg;
}

void FeedDock::openSettings()
{
	settingswin::open("attivita");
}
