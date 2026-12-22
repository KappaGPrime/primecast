#pragma once

#include <QCheckBox>
#include <QPainter>

// Interruttore giallo delle nostre finestre: è una casella di Qt disegnata come nell'app
class PbToggle : public QCheckBox {
public:
	explicit PbToggle(QWidget *parent = nullptr) : QCheckBox(parent)
	{
		setCursor(Qt::PointingHandCursor);
		setFixedSize(38, 22);
	}
	QSize sizeHint() const override { return QSize(38, 22); }

protected:
	bool hitButton(const QPoint &p) const override { return rect().contains(p); }
	void paintEvent(QPaintEvent *) override
	{
		QPainter p(this);
		p.setRenderHint(QPainter::Antialiasing);
		p.setPen(Qt::NoPen);
		p.setOpacity(isEnabled() ? 1.0 : 0.45);
		p.setBrush(isChecked() ? QColor("#FFC83D") : QColor("#3A3D4A"));
		p.drawRoundedRect(QRectF(rect()), height() / 2.0, height() / 2.0);
		p.setBrush(Qt::white);
		p.drawEllipse(QRectF(isChecked() ? width() - 19.0 : 3.0, 3.0, 16.0, 16.0));
	}
};
