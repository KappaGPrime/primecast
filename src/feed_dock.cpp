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
#include "twitch_web.hpp"
#include "http.hpp"

#include <obs-module.h>

#include <QApplication>
#include <QCheckBox>
#include <QContextMenuEvent>
#include <QMenu>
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
	connect(clock, &QTimer::timeout, this, [this]() { refreshStats(); });
	clock->start(1000);
	rebuild();
	refreshStats();
	applyZoom();
}

void FeedDock::showEvent(QShowEvent *event)
{
	QWidget::showEvent(event);
	if (dirty) {
		dirty = false;
		rebuild();
	}
	// La prima volta: donazioni in euro di StreamElements? (si può rifiutare)
	// si chiede solo dopo aver caricato le impostazioni e controllato l'account,
	// e solo se StreamElements non è collegato da nessuna parte
	if (Feed::instance().settings().seAsked)
		return;
	auto *t = new QTimer(this);
	connect(t, &QTimer::timeout, this, [this, t]() {
		if (!Feed::instance().seSynced)
			return;
		t->deleteLater();
		askStreamElements();
	});
	t->start(1000);
}

void FeedDock::askStreamElements()
{
	FeedSettings s = Feed::instance().settings();
	if (s.seAsked || !s.seToken.isEmpty())
		return;
	s.seAsked = true;
	Feed::instance().setSettings(s);
	QMessageBox box(this);
	box.setWindowTitle(L("Feed.Title"));
	box.setText(L("Feed.SeAsk"));
	QPushButton *yes = box.addButton(L("Feed.SeConnect"), QMessageBox::AcceptRole);
	box.addButton(L("Feed.SeNo"), QMessageBox::RejectRole);
	box.exec();
	if (box.clickedButton() == yes)
		openSettings();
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

void FeedDock::rebuild()
{
	Feed &f = Feed::instance();
	FeedSettings s = f.settings();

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

	status->setText(f.status());
	status->setVisible(!f.status().isEmpty());

	// Eventi
	while (rows->count() > 1) {
		QLayoutItem *it = rows->takeAt(0);
		delete it->widget();
		delete it;
	}
	std::vector<FeedEvent> v = f.visible();
	int shown = 0;
	for (const FeedEvent &e : v) {
		if (++shown > 120)
			break;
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
		QPixmap pm = f.avatar(e);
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
		{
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
		rows->insertWidget(rows->count() - 1, card);
	}
	footer->setText(L("Feed.Footer").arg(v.size()));
	applyZoom();
}

// Zoom come nei pannelli browser di OBS: tasto destro o Ctrl + rotellina. Ingrandisce testi e foto.
void FeedDock::applyZoom()
{
	double z = Feed::instance().settings().zoom;
	static const QRegularExpression re("font-size:\\s*(\\d+)px");
	for (QWidget *w : findChildren<QWidget *>()) {
		QVariant base = w->property("pbCss");
		if (!base.isValid()) {
			w->setProperty("pbCss", w->styleSheet());
			base = w->styleSheet();
		}
		QString css = base.toString();
		if (!css.contains("font-size"))
			continue;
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
	QFont f = QApplication::font();
	if (f.pointSizeF() > 0) {
		f.setPointSizeF(f.pointSizeF() * z);
		setFont(f);
	}
	for (QLabel *av : findChildren<QLabel *>("pbAvatar"))
		av->setFixedSize(qRound(36 * z), qRound(36 * z));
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

	// StreamElements: donazioni in euro e avvisi da rimandare
	auto *seRow = new QHBoxLayout();
	auto *seState = new QLabel(s.seToken.isEmpty() ? L("Feed.SeOff") : L("Feed.SeOn"), dlg);
	auto *seButton = new QPushButton(s.seToken.isEmpty() ? L("Feed.SeConnect") : L("Feed.SeDisconnect"), dlg);
	seRow->addWidget(seState, 1);
	seRow->addWidget(seButton);
	form->addRow("StreamElements", seRow);
	struct Se {
		QString token;
		bool fresh = false;
	};
	auto se = std::make_shared<Se>();
	se->token = s.seToken;
	auto apply = std::make_shared<std::function<void()>>(); // salva tutto (scritto in fondo)
	// Dopo «Scollega» si esce davvero da StreamElements (e da Twitch nella finestra di OBS), così
	// «Collega» fa scegliere l'account invece di riprendere da solo quello di prima.
	se->fresh = se->token.isEmpty();
	connect(seButton, &QPushButton::clicked, dlg, [dlg, se, seState, seButton, apply]() {
		if (!se->token.isEmpty()) {
			se->token.clear();
			se->fresh = true;
			(*apply)();
			seState->setText(L("Feed.SeOff"));
			seButton->setText(L("Feed.SeConnect"));
			return;
		}
		if (se->fresh)
			twitchweb::clearCookies({"https://streamelements.com", "https://www.streamelements.com",
						 "https://api.streamelements.com", "https://www.twitch.tv",
						 "https://twitch.tv", "https://id.twitch.tv",
						 "https://passport.twitch.tv", "https://accounts.google.com",
						 "https://www.youtube.com"});
		// Si entra in StreamElements come si vuole (Twitch, Google, ...) nella finestra di OBS; poi il
		// plugin prende da solo il codice di accesso dell'account e lo prova. Niente da copiare.
		// Uscita da StreamElements nella pagina (il codice di accesso sta nella memoria del sito)
		static const char *LOGOUT = R"JS((function(){try{
if(location.hostname.indexOf('streamelements.com')>=0&&!sessionStorage.getItem('pbOut')){
 sessionStorage.setItem('pbOut','1');try{localStorage.clear();}catch(e){}
 document.cookie.split(';').forEach(function(c){var n=c.split('=')[0].trim();
  document.cookie=n+'=;expires=Thu, 01 Jan 1970 00:00:00 GMT;path=/';
  document.cookie=n+'=;expires=Thu, 01 Jan 1970 00:00:00 GMT;path=/;domain=.streamelements.com';});
 location.replace('https://streamelements.com/dashboard');window.__pbStop=1;}
}catch(e){}})();)JS";
		static const char *SCRIPT = R"JS((function(){try{if(window.__pbStop)return;
var re=/eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}/g, found={};
function scan(s){if(typeof s!=='string')return;var m=s.match(re);if(m)m.forEach(function(x){found[x]=1;});}
[localStorage,sessionStorage].forEach(function(st){try{for(var i=0;i<st.length;i++)scan(st.getItem(st.key(i)));}catch(e){}});
scan(document.cookie);
if(location.hostname.indexOf('streamelements.com')>=0&&location.pathname.indexOf('/dashboard')===0){
 if(location.pathname.indexOf('/account/channels')<0){var n=+(sessionStorage.getItem('pbTries')||0)+1;sessionStorage.setItem('pbTries',n);
  if(n>3&&!Object.keys(found).length)location.href='https://streamelements.com/dashboard/account/channels';}
 else{if(!window.__pbShown){var b=[].slice.call(document.querySelectorAll('button,a,span,div')).filter(function(x){return /show secrets|mostra/i.test(x.textContent)&&x.children.length<3;})[0];if(b){window.__pbShown=1;b.click();}}
  scan(document.body?document.body.innerText:'');[].forEach.call(document.querySelectorAll('input,textarea'),function(i){scan(i.value);});}}
var k=Object.keys(found);if(k.length)document.title='PBTOKEN:'+k.join('|');
}catch(e){}})();)JS";
		QString got;
		QString gotName;
		QEventLoop loop;
		QString script = QString::fromUtf8(SCRIPT);
		if (se->fresh)
			script = QString::fromUtf8(LOGOUT) + script;
		QDialog *web = twitchweb::openWithScript(
			"https://streamelements.com/dashboard", "StreamElements", script,
			[&got, &gotName](const QString &title) {
				if (!title.startsWith("PBTOKEN:"))
					return false;
				for (const QString &cand : title.mid(8).split('|', Qt::SkipEmptyParts)) {
					HttpResponse r = http_request(
						"GET", "https://api.streamelements.com/kappa/v2/channels/me",
						{{"Authorization", "Bearer " + cand.toStdString()}});
					if (r.ok()) {
						got = cand;
						QJsonObject me =
							QJsonDocument::fromJson(QByteArray::fromStdString(r.body))
								.object();
						gotName = me.value("displayName").toString();
						if (gotName.isEmpty())
							gotName = me.value("username").toString();
						return true;
					}
				}
				return false;
			},
			[&loop](bool) { loop.quit(); });
		QPointer<QWidget> alive(dlg);
		if (web) {
			web->setWindowModality(Qt::ApplicationModal);
			web->show();
			loop.exec();
		}
		if (!alive)
			return; // la finestra è stata chiusa intanto
		if (got.isEmpty()) {
			// Riserva: incollare il codice a mano
			if (QMessageBox::question(dlg, "StreamElements", L("Feed.SeAutoFailed")) != QMessageBox::Yes)
				return;
			twitchweb::open("https://streamelements.com/dashboard/account/channels", "StreamElements",
					QString());
			bool ok = false;
			QString t = QInputDialog::getText(dlg, "StreamElements", L("Feed.SePaste"),
							  QLineEdit::Password, QString(), &ok)
					    .trimmed();
			twitchweb::close();
			if (ok && t.count('.') == 2)
				got = t;
			else if (ok)
				QMessageBox::warning(dlg, "StreamElements", L("Feed.SeBadToken"));
		}
		if (!got.isEmpty() && !gotName.isEmpty()) {
			// Si mostra l'account trovato: se non è quello giusto si ricomincia scegliendone un altro
			QMessageBox box(dlg);
			box.setWindowTitle("StreamElements");
			box.setText(L("Feed.SeConfirm").arg(gotName));
			QPushButton *yes = box.addButton(L("Feed.SeUseThis"), QMessageBox::AcceptRole);
			box.addButton(L("Feed.SeOther"), QMessageBox::RejectRole);
			box.exec();
			if (box.clickedButton() != yes) {
				se->fresh = true;
				QTimer::singleShot(0, seButton, &QPushButton::click);
				return;
			}
		}
		if (!got.isEmpty()) {
			se->fresh = false;
			se->token = got;
			(*apply)();
			seState->setText(L("Feed.SeOn"));
			seButton->setText(L("Feed.SeDisconnect"));
		}
	});

	*apply = [types, minBits, minRaid, minTip, highlight, bots, group, head, count, phone, se]() {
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
		n.seToken = se->token;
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
