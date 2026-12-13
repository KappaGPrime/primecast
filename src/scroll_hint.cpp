#include "scroll_hint.hpp"

#include <QEvent>
#include <QLabel>
#include <QScrollArea>
#include <QScrollBar>
#include <QTimer>

namespace scrollhint {

namespace {
class Hint : public QLabel {
public:
	explicit Hint(QScrollArea *a) : QLabel(a->viewport()), area(a)
	{
		setText(QString::fromUtf8("▼"));
		setAlignment(Qt::AlignCenter);
		setFixedSize(30, 30);
		setAttribute(Qt::WA_TransparentForMouseEvents);
		setStyleSheet("QLabel { background: #ffc83d; color: #14110a; border-radius: 15px; font-size: 13px; }");
		a->viewport()->installEventFilter(this);
		connect(a->verticalScrollBar(), &QScrollBar::valueChanged, this, [this]() { update(); });
		connect(a->verticalScrollBar(), &QScrollBar::rangeChanged, this, [this]() { update(); });
		auto *blink = new QTimer(this);
		connect(blink, &QTimer::timeout, this, [this]() {
			if (shouldShow())
				setVisible(!isVisible());
		});
		blink->start(600);
		update();
	}

private:
	QScrollArea *area;

	bool shouldShow() const
	{
		QScrollBar *b = area->verticalScrollBar();
		return b->maximum() > 0 && b->value() < b->maximum() - 4;
	}

	void update()
	{
		move(area->viewport()->width() - width() - 10, area->viewport()->height() - height() - 10);
		raise();
		if (!shouldShow())
			hide();
		else
			show();
	}

	bool eventFilter(QObject *o, QEvent *e) override
	{
		if (e->type() == QEvent::Resize)
			update();
		return QLabel::eventFilter(o, e);
	}
};
} // namespace

void attach(QScrollArea *area)
{
	if (area)
		new Hint(area);
}

} // namespace scrollhint
