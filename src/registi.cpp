#include "i18n.hpp"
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
	{"scenes", "Scene"},
	{"audio", "Audio"},
	{"sources", "Fonti"},
	{"chat", "Chat"},
	{"chatmod", "Bannare in chat"},
	{"stream", "Diretta"},
	{"pause", "Pausa e muto"},
	{"intercom", "Interfono"},
	{"record", "Registra"},
	{"preview", "Anteprima"},
};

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

int total = -1; // quanti registi ci sono (-1 = non ancora letto)

class Dialog : public QWidget {
public:
	Dialog()
	{
		auto *lay = new QVBoxLayout(this);
		lay->setContentsMargins(0, 0, 0, 0);
		auto *row = new QHBoxLayout();
		name = new QLineEdit();
		name->setPlaceholderText(TR("Nome del regista su %1").arg(Auth::platformLabel(Auth::instance().platform())));
		auto *add = new QPushButton(TR("+ Aggiungi"));
		add->setObjectName("main");
		row->addWidget(name, 1);
		row->addWidget(add);
		lay->addLayout(row);
		list = new QVBoxLayout();
		list->setSpacing(8);
		list->addStretch(1);
		lay->addLayout(list);
		status = new QLabel();
		status->setObjectName("hint");
		lay->addWidget(status);
		auto doAdd = [this]() {
			QString login = name->text().trimmed().toLower().remove('@');
			if (login.isEmpty())
				return;
			QJsonObject p;
			p["scenes"] = true;
			p["chat"] = true;
			p["preview"] = true;
			save(login, p);
			name->clear();
		};
		connect(add, &QPushButton::clicked, this, doAdd);
		connect(name, &QLineEdit::returnPressed, this, doAdd);
	}

protected:
	// aprendo la pagina l'elenco si rilegge (possono averlo cambiato dal telefono)
	void showEvent(QShowEvent *e) override
	{
		QWidget::showEvent(e);
		reload();
	}

private:
	QLineEdit *name;
	QVBoxLayout *list;
	QLabel *status;

	void reload()
	{
		status->setText(TR("Carico…"));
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
		if (ok)
			total = (int)rows.size();
		status->setText(!ok ? TR("Non riesco a leggere i registi (accesso scaduto o rete).")
				    : rows.isEmpty() ? TR("Nessun regista per ora.")
						     : QString());
		for (const QJsonValue &v : rows) {
			QString login = v.toObject().value("member_login").toString();
			QJsonObject perms = v.toObject().value("perms").toObject();
			auto *card = new QFrame();
			card->setObjectName("card");
			auto *cl = new QVBoxLayout(card);
			auto *top = new QHBoxLayout();
			auto *n = new QLabel("<b>" + login.toHtmlEscaped() + "</b>");
			auto *rm = new QPushButton(TR("Rimuovi"));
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
				auto *cb = new QCheckBox(TR(p.second));
				cb->setObjectName("perm");
				cb->setChecked(shared->value(p.first).toBool());
				checks->addWidget(cb, i / 5, i % 5);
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
							  TR("Togliere %1 dai registi?").arg(login)) ==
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
				self->status->setText(ok ? QString::fromUtf8("Salvato.") : TR("Salvataggio non riuscito."));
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
					self->status->setText(TR("Non riesco a rimuoverlo."));
			});
		}).detach();
	}
};

} // namespace

QWidget *page()
{
	return new Dialog();
}

int count()
{
	return total;
}

void refreshCount(std::function<void()> done)
{
	if (!Auth::instance().loggedIn()) {
		total = -1;
		return;
	}
	std::thread([done]() {
		QString err;
		QString token = Auth::instance().accessToken(err);
		if (token.isEmpty())
			return;
		HttpResponse r = http_request("GET",
					      std::string(PRIMECAST_SUPABASE_URL) +
						      "/rest/v1/regia_access?select=member_login&owner_id=eq." +
						      enc(Auth::instance().userId()),
					      headers(token));
		if (!r.ok())
			return;
		int n = (int)QJsonDocument::fromJson(QByteArray::fromStdString(r.body)).array().size();
		QMetaObject::invokeMethod(qApp, [n, done]() {
			total = n;
			done();
		});
	}).detach();
}

} // namespace registi
