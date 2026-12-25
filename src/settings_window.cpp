#include "i18n.hpp"
#include "settings_window.hpp"
#include "scroll_hint.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>

#include <QButtonGroup>
#include <QDialog>
#include <QFrame>
#include <QHBoxLayout>
#include <QLabel>
#include <QPainter>
#include <QPixmap>
#include <QPointer>
#include <QPushButton>
#include <QScrollArea>
#include <QStackedWidget>
#include <QStyle>
#include <QVBoxLayout>

#include <vector>

namespace settingswin {
namespace {

const char *STYLE =
	"QDialog#pbSettings { background: #1E2028; }"
	"#pbSettings QLabel { color: #E6E7EE; background: transparent; }"
	"#pbSettings QLabel#hint { color: #A9ABB8; font-size: 12px; }"
	"#pbSettings QLabel#title { font-size: 17px; font-weight: 700; }"
	"#pbSettings QLabel#group { color: #8A8D9A; font-size: 10px; font-weight: 600; padding: 8px 10px 2px 10px; }"
	"#pbSettings QLabel#rowTitle { font-weight: 600; }"
	"#pbSettings QLabel#cardTitle { font-size: 13px; font-weight: 600; }"
	"#pbSettings QLabel#cardTitle:disabled { color: #A9ABB8; }"
	"#pbSettings QLabel#cardHint { color: #9A9DAA; font-size: 12px; }"
	"#pbSettings QLabel#section { color: #A9ABB8; font-size: 12px; font-weight: 600; }"
	"#pbSettings QPushButton#cardButton, #pbSettings QPushButton#cardMain { font-size: 12px; padding: 0 14px; min-height: 26px; max-height: 26px; }"
	"#pbSettings QPushButton#tkButton, #pbSettings QPushButton#tkMain { font-size: 12px; padding: 0 14px; min-height: 30px; max-height: 30px; }"
	"#pbSettings QPushButton#tkMain { background: #FFC83D; border: 1px solid #FFC83D; color: #14110A; font-weight: 600; }"
	"#pbSettings QPushButton#tkMain:hover { background: #FFD666; border-color: #FFD666; }"
	"#pbSettings QPushButton#tkMain:disabled { background: #3A3D4A; border-color: #3A3D4A; color: #A9ABB8; }"
	"#pbSettings QPushButton#cardMain { background: #FFC83D; border: 1px solid #FFC83D; color: #14110A; font-weight: 600; }"
	"#pbSettings QPushButton#cardMain:hover { background: #FFD666; border-color: #FFD666; }"
	"#pbSettings QPushButton#cardMain:disabled { background: #3A3D4A; border-color: #3A3D4A; color: #A9ABB8; }"
	"#pbSettings QWidget#nav { background: #191B22; border-right: 1px solid #2E313C; }"
	"#pbSettings QWidget#foot { background: #1E2028; border-top: 1px solid #2E313C; }"
	"#pbSettings QPushButton#navItem { text-align: left; padding: 0 10px; border: 0; border-radius: 6px; background: transparent;"
	" color: #C9CBD6; font-weight: 400; }"
	"#pbSettings QPushButton#navItem:hover { background: #23252E; }"
	"#pbSettings QPushButton#navItem:checked { background: rgba(255,200,61,36); color: #FFC83D; font-weight: 600; }"
	"#pbSettings QScrollArea, #pbSettings QWidget#page { background: #1E2028; border: 0; }"
	"#pbSettings QFrame#card { background: #16171D; border: 1px solid #2E313C; border-radius: 6px; }"
	"#pbSettings QGroupBox { background: #16171D; border: 1px solid #2E313C; border-radius: 6px; margin-top: 22px; padding: 10px; }"
	"#pbSettings QGroupBox::title { subcontrol-origin: margin; subcontrol-position: top left; left: 2px; color: #A9ABB8; }"
	"#pbSettings QLineEdit, #pbSettings QSpinBox, #pbSettings QDoubleSpinBox, #pbSettings QComboBox, #pbSettings QListWidget {"
	" background: #16171D; border: 1px solid #3A3D4A; border-radius: 6px; padding: 5px 10px; color: #E6E7EE; }"
	"#pbSettings QPushButton { background: #272A34; border: 1px solid #3A3D4A; border-radius: 6px; padding: 6px 14px; color: #E6E7EE; }"
	"#pbSettings QPushButton:hover { background: #2E313C; }"
	"#pbSettings QPushButton:disabled { color: #6B6E7B; }"
	"#pbSettings QPushButton#main { background: #FFC83D; border: 0; color: #14110A; font-weight: 600; }"
	"#pbSettings QPushButton#main:hover { background: #FFD666; }"
	"#pbSettings QPushButton#remove { background: transparent; border: 1px solid #5A2430; color: #FF8098; padding: 3px 8px; font-size: 11px; }"
	"#pbSettings QCheckBox { color: #E6E7EE; spacing: 7px; }"
	"#pbSettings QCheckBox::indicator { width: 14px; height: 14px; border: 1px solid #6B6E7B; border-radius: 4px; background: transparent; }"
	"#pbSettings QCheckBox::indicator:checked { background: #FFC83D; border: 1px solid #FFC83D; image: none; }"
	"#pbSettings QCheckBox#perm::indicator { width: 10px; height: 10px; border-radius: 3px; }"
	"#pbSettings QCheckBox#perm { spacing: 6px; padding: 4px 8px; border-radius: 6px; background: #272A34; color: #A9ABB8; font-size: 12px; }"
	"#pbSettings QCheckBox#perm:checked { background: rgba(255,200,61,36); color: #FFD666; }";

struct Entry {
	Page page;
	QPointer<QPushButton> button;
	QPointer<QWidget> frame;   // pagina intera (titolo + contenuto)
	QPointer<QWidget> content; // quello che ha dato make()
};
std::vector<Entry> entries;
QPointer<QDialog> dialog;
QStackedWidget *stack = nullptr;
int current = 0;

QPixmap tinted(const QPixmap &src, const QColor &c)
{
	QPixmap out(src.size());
	out.fill(Qt::transparent);
	QPainter p(&out);
	p.drawPixmap(0, 0, src);
	p.setCompositionMode(QPainter::CompositionMode_SourceIn);
	p.fillRect(out.rect(), c);
	return out;
}

QIcon icon(const char *name)
{
	char *path = obs_module_file((QString("icons/") + name + ".png").toUtf8().constData());
	QPixmap src(QString::fromUtf8(path ? path : ""));
	bfree(path);
	if (src.isNull())
		return QIcon();
	QIcon i;
	i.addPixmap(tinted(src, QColor("#C9CBD6")), QIcon::Normal, QIcon::Off);
	i.addPixmap(tinted(src, QColor("#FFC83D")), QIcon::Normal, QIcon::On);
	return i;
}

void show(int i)
{
	if (i < 0 || i >= (int)entries.size())
		return;
	current = i;
	Entry &e = entries[i];
	if (e.frame && !e.page.keep) {
		stack->removeWidget(e.frame);
		e.frame->deleteLater();
		e.frame = nullptr;
	}
	if (!e.frame) {
		auto *frame = new QWidget();
		frame->setObjectName("page");
		auto *v = new QVBoxLayout(frame);
		v->setContentsMargins(20, 16, 6, 0);
		v->setSpacing(4);
		auto *t = new QLabel(e.page.title);
		t->setObjectName("title");
		v->addWidget(t);
		if (!e.page.hint.isEmpty())
			v->addWidget(text(e.page.hint));
		v->addSpacing(8);
		auto *scroll = new QScrollArea();
		scroll->setWidgetResizable(true);
		scroll->setFrameShape(QFrame::NoFrame);
		scroll->setHorizontalScrollBarPolicy(Qt::ScrollBarAlwaysOff);
		auto *inner = new QWidget();
		inner->setObjectName("page");
		auto *il = new QVBoxLayout(inner);
		il->setContentsMargins(0, 0, 14, 16);
		QWidget *w = e.page.make();
		il->addWidget(w);
		w->show();
		il->addStretch(1);
		scroll->setWidget(inner);
		scrollhint::attach(scroll); // freccia che lampeggia se sotto c'è altro
		v->addWidget(scroll, 1);
		stack->addWidget(frame);
		e.frame = frame;
		e.content = w;
	}
	stack->setCurrentWidget(e.frame);
	if (e.button)
		e.button->setChecked(true);
}

void build()
{
	auto *main = static_cast<QWidget *>(obs_frontend_get_main_window());
	dialog = new QDialog(main);
	dialog->setObjectName("pbSettings");
	dialog->setWindowTitle(TR("Impostazioni") + QString::fromUtf8(" · Prime Broadcaster"));
	dialog->setStyleSheet(STYLE);
	dialog->resize(860, 600);
	auto *root = new QVBoxLayout(dialog);
	root->setContentsMargins(0, 0, 0, 0);
	root->setSpacing(0);
	auto *body = new QHBoxLayout();
	body->setSpacing(0);
	auto *nav = new QWidget();
	nav->setObjectName("nav");
	nav->setAttribute(Qt::WA_StyledBackground);
	nav->setFixedWidth(212);
	auto *nl = new QVBoxLayout(nav);
	nl->setContentsMargins(8, 6, 8, 8);
	nl->setSpacing(1);
	stack = new QStackedWidget();
	auto *group = new QButtonGroup(dialog);
	QString last = "?";
	for (size_t i = 0; i < entries.size(); i++) {
		Entry &e = entries[i];
		if (e.page.group != last) {
			last = e.page.group;
			if (last.isEmpty()) {
				nl->addSpacing(12);
			} else {
				auto *g = new QLabel(last.toUpper());
				g->setObjectName("group");
				nl->addWidget(g);
			}
		}
		auto *b = new QPushButton(icon(e.page.icon), "  " + e.page.title);
		b->setObjectName("navItem");
		b->setCheckable(true);
		b->setIconSize(QSize(16, 16));
		b->setFixedHeight(30);
		b->setCursor(Qt::PointingHandCursor);
		group->addButton(b);
		nl->addWidget(b);
		e.button = b;
		QObject::connect(b, &QPushButton::clicked, dialog, [i]() { show((int)i); });
	}
	nl->addStretch(1);
	body->addWidget(nav);
	body->addWidget(stack, 1);
	root->addLayout(body, 1);
	auto *foot = new QWidget();
	foot->setObjectName("foot");
	foot->setAttribute(Qt::WA_StyledBackground);
	auto *fl = new QHBoxLayout(foot);
	fl->setContentsMargins(14, 9, 14, 9);
	fl->addWidget(text(TR("Ogni modifica si salva da sola")), 1);
	auto *close = new QPushButton(TR("Chiudi"));
	QObject::connect(close, &QPushButton::clicked, dialog, &QDialog::close);
	fl->addWidget(close);
	root->addWidget(foot);
}

} // namespace

void addPage(const Page &page)
{
	entries.push_back(Entry{page, nullptr, nullptr, nullptr});
}

void open(const char *id)
{
	if (entries.empty())
		return;
	if (!dialog)
		build();
	int i = current;
	if (id)
		for (size_t k = 0; k < entries.size(); k++)
			if (QString(entries[k].page.id) == id)
				i = (int)k;
	show(i);
	dialog->show();
	dialog->raise();
	dialog->activateWindow();
}

void shutdown()
{
	delete dialog.data();
	stack = nullptr;
	entries.clear();
}

QLabel *text(const QString &t)
{
	auto *l = new QLabel(t);
	l->setObjectName("hint");
	l->setWordWrap(true);
	return l;
}

QWidget *row(const QString &title, const QString &hint, QWidget *control, QLabel **hintLabel)
{
	auto *f = new QFrame();
	f->setObjectName("card");
	auto *h = new QHBoxLayout(f);
	h->setContentsMargins(12, 10, 12, 10);
	h->setSpacing(12);
	auto *v = new QVBoxLayout();
	v->setSpacing(2);
	auto *t = new QLabel(title);
	t->setObjectName("rowTitle");
	t->setWordWrap(true);
	v->addWidget(t);
	if (!hint.isEmpty() || hintLabel) {
		auto *l = text(hint);
		v->addWidget(l);
		if (hintLabel)
			*hintLabel = l;
	}
	h->addLayout(v, 1);
	if (control)
		h->addWidget(control, 0, Qt::AlignVCenter);
	return f;
}

QLabel *section(const QString &t)
{
	auto *l = new QLabel(t);
	l->setObjectName("section");
	l->setContentsMargins(0, 4, 0, 0);
	return l;
}

Card card(const QString &title, const QString &hint, bool withDot, bool withButton)
{
	Card c;
	c.frame = new QFrame();
	c.frame->setObjectName("card");
	auto *h = new QHBoxLayout(c.frame);
	h->setContentsMargins(12, 10, 12, 10);
	h->setSpacing(12);
	if (withDot) {
		c.dot = new QWidget();
		c.dot->setFixedSize(8, 8);
		c.dot->setAttribute(Qt::WA_StyledBackground);
		h->addWidget(c.dot, 0, Qt::AlignVCenter);
	}
	c.column = new QVBoxLayout();
	c.column->setSpacing(2);
	c.title = new QLabel(title);
	c.title->setObjectName("cardTitle");
	c.title->setTextFormat(Qt::PlainText);
	c.hint = new QLabel(hint);
	c.hint->setObjectName("cardHint");
	c.hint->setWordWrap(true);
	c.hint->setTextFormat(Qt::PlainText);
	c.column->addWidget(c.title);
	c.column->addWidget(c.hint);
	h->addLayout(c.column, 1);
	if (withButton) {
		c.button = new QPushButton();
		c.button->setObjectName("cardButton");
		c.button->setCursor(Qt::PointingHandCursor);
		h->addWidget(c.button, 0, Qt::AlignVCenter);
	}
	return c;
}

void setDot(QWidget *dot, const char *color)
{
	dot->setStyleSheet(QString("background: %1; border-radius: 4px;").arg(color));
}

void setMain(QPushButton *b, bool yellow)
{
	const char *name = yellow ? "cardMain" : "cardButton";
	if (b->objectName() == name)
		return;
	b->setObjectName(name);
	b->style()->unpolish(b);
	b->style()->polish(b);
}

void dress(QDialog *d)
{
	d->setObjectName("pbSettings");
	d->setStyleSheet(STYLE);
}

QWidget *column(std::initializer_list<QWidget *> widgets)
{
	auto *w = new QWidget();
	w->setObjectName("page");
	auto *v = new QVBoxLayout(w);
	v->setContentsMargins(0, 0, 0, 0);
	v->setSpacing(8);
	for (QWidget *x : widgets) {
		v->addWidget(x);
		x->show();
	}
	return w;
}

} // namespace settingswin
