#include "registi.hpp"

#include "auth.hpp"
#include "config.hpp"
#include "http.hpp"
#include "twitch.hpp"

#include <QApplication>
#include <QCheckBox>
#include <QDialog>
#include <QFrame>
#include <QGridLayout>
#include <QHBoxLayout>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QLabel>
#include <QLineEdit>
#include <QMessageBox>
#include <QPointer>
#include <QPushButton>
#include <QScrollArea>
#include <QUrl>
#include <QVBoxLayout>

#include <memory>
#include <thread>

namespace registi {
namespace {

const std::pair<const char *, const char *> PERMS[] = {
	{"scenes", "Scene"},          {"audio", "Audio"},       {"sources", "Fonti"},
	{"chat", "Chat"},             {"stream", "Avvia e termina diretta"},
	{"pause", "Pausa e muto"},    {"intercom", "Interfono"}, {"record", "Registra"},
};

const char *STYLE =
	"QDialog { background: #1E2028; color: #E6E7EE; }"
	"QLabel#hint { color: #8A8D9A; font-size: 12px; }"
	"QFrame#card { background: #16171D; border: 1px solid #2E313C; border-radius: 6px; }"
	"QLineEdit { background: #16171D; border: 1px solid #3A3D4A; border-radius: 6px; padding: 6px 10px; color: #E6E7EE; }"
	"QPushButton { background: #272A34; border: 1px solid #3A3D4A; border-radius: 6px; padding: 6px 14px; color: #E6E7EE; }"
	"QPushButton#main { background: #FFC83D; border: 0; color: #14110A; font-weight: 600; }"
	"QPushButton#remove { background: transparent; border: 1px solid #5A2430; color: #FF8098; padding: 3px 8px; }"
	"QCheckBox { spacing: 6px; padding: 3px 8px; border-radius: 6px; background: #272A34; }"
	"QCheckBox:checked { background: #2A2140; color: #E3D2FF; }";

HttpHeaders headers(const QString &token)
{
	return {{"apikey", PRIMECAST_SUPABASE_KEY},
		{"Authorization", "Bearer " + token.toStdString()},
		{"Content-Type", "application/json"},
		{"Prefer", "resolution=merge-duplicates,return=minimal"}};
}

std::string enc(const QString &s)
{
	return QUrl::toPercentEncoding(s).toStdString();
}

// I registi collegati ricevono subito i permessi nuovi; chi non è più regista viene scollegato
void notifyRoom(const QString &token)
{
	http_request("POST",
		     std::string(PRIMECAST_FILES_URL) + "/v1/regia/perms?owner=" + enc(Auth::instance().userId()),
		     {{"Authorization", "Bearer " + token.toStdString()}}, "{}");
}

class Dialog : public QDialog {
public:
	explicit Dialog(QWidget *parent) : QDialog(parent)
	{
		setWindowTitle(QString::fromUtf8("Registi · Prime Broadcaster"));
		setStyleSheet(STYLE);
		resize(460, 520);
		auto *lay = new QVBoxLayout(this);
		auto *hint = new QLabel(QString::fromUtf8(
			"Chi può comandare il tuo OBS dalla Regia dell'app. Gli stessi registi li vedi anche sul telefono."));
		hint->setObjectName("hint");
		hint->setWordWrap(true);
		lay->addWidget(hint);
		auto *row = new QHBoxLayout();
		name = new QLineEdit();
		name->setPlaceholderText(QString::fromUtf8("Nome Twitch del regista"));
		auto *add = new QPushButton(QString::fromUtf8("+ Aggiungi"));
		add->setObjectName("main");
		row->addWidget(name, 1);
		row->addWidget(add);
		lay->addLayout(row);
		auto *scroll = new QScrollArea();
		scroll->setWidgetResizable(true);
		scroll->setFrameShape(QFrame::NoFrame);
		auto *box = new QWidget();
		list = new QVBoxLayout(box);
		list->setContentsMargins(0, 0, 0, 0);
		list->addStretch(1);
		scroll->setWidget(box);
		lay->addWidget(scroll, 1);
		status = new QLabel();
		status->setObjectName("hint");
		lay->addWidget(status);
		auto *close = new QPushButton(QString::fromUtf8("Chiudi"));
		auto *saveBtn = new QPushButton(QString::fromUtf8("Salva"));
		saveBtn->setObjectName("main");
		saveBtn->setToolTip(QString::fromUtf8("Le modifiche si salvano già da sole a ogni casella"));
		auto *foot = new QHBoxLayout();
		foot->addStretch(1);
		foot->addWidget(close);
		foot->addWidget(saveBtn);
		connect(saveBtn, &QPushButton::clicked, this, &QDialog::accept);
		lay->addLayout(foot);
		connect(close, &QPushButton::clicked, this, &QDialog::accept);
		auto doAdd = [this]() {
			QString login = name->text().trimmed().toLower().remove('@');
			if (login.isEmpty())
				return;
			QJsonObject p;
			p["scenes"] = true;
			p["chat"] = true;
			save(login, p);
			name->clear();
		};
		connect(add, &QPushButton::clicked, this, doAdd);
		connect(name, &QLineEdit::returnPressed, this, doAdd);
		reload();
	}

private:
	QLineEdit *name;
	QVBoxLayout *list;
	QLabel *status;

	void reload()
	{
		status->setText(QString::fromUtf8("Carico…"));
		QPointer<Dialog> self(this);
		std::thread([self]() {
			QString err;
			QString token = Auth::instance().accessToken(err);
			QString uid = Auth::instance().userId();
			HttpResponse r;
			if (!token.isEmpty())
				r = http_request("GET",
						 std::string(PRIMECAST_SUPABASE_URL) +
							 "/rest/v1/regia_access?select=member_login,perms&owner_id=eq." +
							 enc(uid) + "&order=member_login",
						 headers(token));
			QJsonArray rows = QJsonDocument::fromJson(QByteArray::fromStdString(r.body)).array();
			bool ok = r.ok();
			QMetaObject::invokeMethod(qApp, [self, rows, ok]() {
				if (!self)
					return;
				self->fill(rows, ok);
			});
		}).detach();
	}

	void fill(const QJsonArray &rows, bool ok)
	{
		while (list->count() > 1) {
			QLayoutItem *it = list->takeAt(0);
			if (it->widget())
				it->widget()->deleteLater();
			delete it;
		}
		status->setText(!ok ? QString::fromUtf8("Non riesco a leggere i registi (accesso scaduto o rete).")
				    : rows.isEmpty() ? QString::fromUtf8("Nessun regista per ora.")
						     : QString());
		for (const QJsonValue &v : rows) {
			QString login = v.toObject().value("member_login").toString();
			QJsonObject perms = v.toObject().value("perms").toObject();
			auto *card = new QFrame();
			card->setObjectName("card");
			auto *cl = new QVBoxLayout(card);
			auto *top = new QHBoxLayout();
			auto *n = new QLabel("<b>" + login.toHtmlEscaped() + "</b>");
			auto *rm = new QPushButton(QString::fromUtf8("Rimuovi"));
			rm->setObjectName("remove");
			top->addWidget(n, 1);
			top->addWidget(rm);
			cl->addLayout(top);
			// permessi nuovi mai impostati: valgono come «Diretta» (lo stesso fa il server)
			for (const char *k : {"pause", "intercom"})
				if (!perms.contains(k))
					perms[k] = perms.value("stream").toBool();
			// un solo elenco condiviso: spuntare due caselle di fila non deve perdere la prima
			auto shared = std::make_shared<QJsonObject>(perms);
			auto *checks = new QGridLayout();
			checks->setHorizontalSpacing(5);
			checks->setVerticalSpacing(5);
			int i = 0;
			for (const auto &p : PERMS) {
				auto *cb = new QCheckBox(QString::fromUtf8(p.second));
				cb->setChecked(shared->value(p.first).toBool());
				checks->addWidget(cb, i / 4, i % 4);
				i++;
				QString key = QString::fromUtf8(p.first);
				connect(cb, &QCheckBox::toggled, this, [this, login, shared, key](bool on) {
					(*shared)[key] = on;
					save(login, *shared, false);
				});
			}
			cl->addLayout(checks);
			connect(rm, &QPushButton::clicked, this, [this, login]() {
				if (QMessageBox::question(this, QString::fromUtf8("Rimuovi regista"),
							  QString::fromUtf8("Togliere %1 dai registi?").arg(login)) ==
				    QMessageBox::Yes)
					remove(login);
			});
			list->insertWidget(list->count() - 1, card);
		}
	}

	void save(const QString &login, const QJsonObject &perms, bool refresh = true)
	{
		QPointer<Dialog> self(this);
		std::thread([self, login, perms, refresh]() {
			QString err;
			QString token = Auth::instance().accessToken(err);
			QJsonObject row;
			row["owner_id"] = Auth::instance().userId();
			row["member_login"] = login;
			row["owner_name"] = Auth::instance().displayName();
			row["owner_login"] = Twitch::instance().login();
			row["perms"] = perms;
			bool ok = !token.isEmpty() &&
				  http_request("POST",
					       std::string(PRIMECAST_SUPABASE_URL) +
						       "/rest/v1/regia_access?on_conflict=owner_id,member_login",
					       headers(token),
					       QJsonDocument(QJsonArray{row}).toJson(QJsonDocument::Compact).toStdString())
					  .ok();
			if (ok)
				notifyRoom(token);
			QMetaObject::invokeMethod(qApp, [self, ok, refresh]() {
				if (!self)
					return;
				self->status->setText(ok ? QString::fromUtf8("Salvato.") : QString::fromUtf8("Salvataggio non riuscito."));
				if (ok && refresh)
					self->reload();
			});
		}).detach();
	}

	void remove(const QString &login)
	{
		QPointer<Dialog> self(this);
		std::thread([self, login]() {
			QString err;
			QString token = Auth::instance().accessToken(err);
			bool ok = !token.isEmpty() &&
				  http_request("DELETE",
					       std::string(PRIMECAST_SUPABASE_URL) +
						       "/rest/v1/regia_access?owner_id=eq." +
						       enc(Auth::instance().userId()) + "&member_login=eq." + enc(login),
					       headers(token))
					  .ok();
			if (ok)
				notifyRoom(token);
			QMetaObject::invokeMethod(qApp, [self, ok]() {
				if (self && ok)
					self->reload();
				else if (self)
					self->status->setText(QString::fromUtf8("Non riesco a rimuoverlo."));
			});
		}).detach();
	}
};

} // namespace

void open(QWidget *parent)
{
	Dialog d(parent);
	d.exec();
}

} // namespace registi
