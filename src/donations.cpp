#include "donations.hpp"

#include "auth.hpp"
#include "config.hpp"
#include "feed.hpp"
#include "http.hpp"
#include "i18n.hpp"
#include "linked.hpp"
#include "settings_window.hpp"
#include "twitch_web.hpp"

#include <obs-module.h>

#include <QCoreApplication>
#include <QDialog>
#include <QEventLoop>
#include <QHBoxLayout>
#include <QInputDialog>
#include <QJsonDocument>
#include <QJsonObject>
#include <QLabel>
#include <QLineEdit>
#include <QMessageBox>
#include <QPixmap>
#include <QPainter>
#include <QPointer>
#include <QPushButton>
#include <QTimer>
#include <QVBoxLayout>

#include <memory>
#include <thread>

namespace donations {
namespace {

QString L(const char *key)
{
	return QString::fromUtf8(obs_module_text(key));
}

// Dopo «Scollega» si esce davvero da StreamElements (e da Twitch nella finestra di OBS), così «Collega» fa
// scegliere l'account invece di riprendere da solo quello di prima.
bool seFresh = false;

// Si entra in StreamElements come si vuole (Twitch, Google, ...) nella finestra di OBS; poi il plugin prende da
// solo il codice di accesso dell'account e lo prova. Niente da copiare.
void connectStreamElements(QWidget *parent)
{
	if (seFresh)
		twitchweb::clearCookies({"https://streamelements.com", "https://www.streamelements.com",
					 "https://api.streamelements.com", "https://www.twitch.tv", "https://twitch.tv",
					 "https://id.twitch.tv", "https://passport.twitch.tv", "https://accounts.google.com",
					 "https://www.youtube.com"});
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
	QPointer<QWidget> alive(parent);
	QString got;
	QString gotName;
	QEventLoop loop;
	QString script = QString::fromUtf8(SCRIPT);
	if (seFresh)
		script = QString::fromUtf8(LOGOUT) + script;
	QDialog *web = twitchweb::openWithScript(
		"https://streamelements.com/dashboard", "StreamElements", script,
		[&got, &gotName](const QString &title) {
			if (!title.startsWith("PBTOKEN:"))
				return false;
			for (const QString &cand : title.mid(8).split('|', Qt::SkipEmptyParts)) {
				HttpResponse r = http_request("GET", "https://api.streamelements.com/kappa/v2/channels/me",
							      {{"Authorization", "Bearer " + cand.toStdString()}});
				if (r.ok()) {
					got = cand;
					QJsonObject me = QJsonDocument::fromJson(QByteArray::fromStdString(r.body)).object();
					gotName = me.value("displayName").toString();
					if (gotName.isEmpty())
						gotName = me.value("username").toString();
					return true;
				}
			}
			return false;
		},
		[&loop](bool) { loop.quit(); });
	if (web) {
		web->setWindowModality(Qt::ApplicationModal);
		web->show();
		loop.exec();
	}
	if (!alive)
		return; // la finestra è stata chiusa intanto
	if (got.isEmpty()) {
		// Riserva: incollare il codice a mano
		if (QMessageBox::question(parent, "StreamElements", L("Feed.SeAutoFailed")) != QMessageBox::Yes)
			return;
		twitchweb::open("https://streamelements.com/dashboard/account/channels", "StreamElements", QString());
		bool ok = false;
		QString t = QInputDialog::getText(parent, "StreamElements", L("Feed.SePaste"), QLineEdit::Password, QString(), &ok)
				    .trimmed();
		twitchweb::close();
		if (!alive)
			return;
		if (ok && t.count('.') == 2)
			got = t;
		else if (ok)
			QMessageBox::warning(parent, "StreamElements", L("Feed.SeBadToken"));
	}
	if (got.isEmpty())
		return;
	if (!gotName.isEmpty()) {
		// Si mostra l'account trovato: se non è quello giusto si ricomincia scegliendone un altro
		QMessageBox box(parent);
		box.setWindowTitle("StreamElements");
		box.setText(L("Feed.SeConfirm").arg(gotName.toHtmlEscaped()));
		QPushButton *yes = box.addButton(L("Feed.SeUseThis"), QMessageBox::AcceptRole);
		box.addButton(L("Feed.SeOther"), QMessageBox::RejectRole);
		box.exec();
		if (!alive)
			return;
		if (box.clickedButton() != yes) {
			seFresh = true;
			QTimer::singleShot(0, parent, [parent]() { connectStreamElements(parent); });
			return;
		}
	}
	seFresh = false;
	FeedSettings s = Feed::instance().settings();
	s.seToken = got;
	s.seName = gotName;
	s.noTips.clear();
	Feed::instance().setSettings(s);
	Feed::instance().reloadHistory();
}

// --- Streamlabs ---------------------------------------------------------------------------------------

// Il «Socket API Token» è un codice con dentro i suoi dati: si riconosce senza chiedere a nessuno
bool looksLikeSocketToken(const QString &t)
{
	QStringList p = t.split('.');
	if (p.size() != 3)
		return false;
	QJsonObject o = QJsonDocument::fromJson(QByteArray::fromBase64(p[1].toLatin1(), QByteArray::Base64UrlEncoding)).object();
	return o.contains("token") && (o.contains("read_only") || o.contains("prevent_master") || o.contains("twitch_id"));
}

void saveStreamlabs(const QJsonObject &link)
{
	FeedSettings s = Feed::instance().settings();
	if (!s.noTips.isEmpty()) {
		s.noTips.clear();
		Feed::instance().setSettings(s, false);
	}
	Feed::instance().linkStreamlabs(link);
}

// Riserva: il codice si copia dal sito. Se la pagina è aperta nella finestra di OBS lo prende da solo.
void pasteStreamlabs(QWidget *parent)
{
	static const char *SCRIPT = R"JS((function(){try{
if(location.hostname.indexOf('streamlabs.com')<0)return;
var re=/eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}/g, found={};
function scan(s){if(typeof s!=='string')return;var m=s.match(re);if(m)m.forEach(function(x){found[x]=1;});}
if(location.hash.indexOf('api-settings')<0)return;
scan(document.body?document.body.innerText:'');[].forEach.call(document.querySelectorAll('input,textarea'),function(i){scan(i.value);});
var k=Object.keys(found);if(k.length)document.title='PBTOKEN:'+k.join('|');
}catch(e){}})();)JS";
	QDialog d(parent);
	settingswin::dress(&d);
	d.setWindowTitle("Streamlabs");
	d.setMinimumWidth(460);
	auto *v = new QVBoxLayout(&d);
	v->setContentsMargins(20, 18, 20, 16);
	v->setSpacing(10);
	auto *steps = new QLabel(TR("1. Premi «Apri Streamlabs» ed entra.\n2. Vai su «API Tokens».\n"
				    "3. Se la finestra non si chiude da sola, copia «Your Socket API Token» e incollalo qui sotto."));
	steps->setWordWrap(true);
	v->addWidget(steps);
	auto *edit = new QLineEdit();
	edit->setEchoMode(QLineEdit::Password);
	edit->setPlaceholderText("Socket API Token");
	v->addWidget(edit);
	auto *h = new QHBoxLayout();
	auto *openBtn = new QPushButton(TR("Apri Streamlabs"));
	auto *cancel = new QPushButton(TR("Annulla"));
	auto *ok = new QPushButton(TR("Collega"));
	settingswin::setMain(ok, true);
	settingswin::setMain(openBtn, false);
	cancel->setObjectName("cardButton");
	openBtn->setObjectName("cardButton");
	h->addWidget(openBtn);
	h->addStretch(1);
	h->addWidget(cancel);
	h->addWidget(ok);
	v->addLayout(h);
	QObject::connect(cancel, &QPushButton::clicked, &d, &QDialog::reject);
	QPointer<QDialog> self(&d);
	QObject::connect(openBtn, &QPushButton::clicked, &d, [self, edit]() {
		QDialog *web = twitchweb::openWithScript(
			"https://streamlabs.com/dashboard#/settings/api-settings", QString::fromUtf8("Streamlabs · API Tokens"),
			QString::fromUtf8(SCRIPT),
			[self, edit](const QString &title) {
				if (!self || !title.startsWith("PBTOKEN:"))
					return false;
				for (const QString &cand : title.mid(8).split('|', Qt::SkipEmptyParts))
					if (looksLikeSocketToken(cand)) {
						edit->setText(cand);
						QTimer::singleShot(0, self, &QDialog::accept);
						return true;
					}
				return false;
			},
			{});
		if (web) {
			web->setWindowModality(Qt::ApplicationModal);
			web->show();
		}
	});
	QObject::connect(ok, &QPushButton::clicked, &d, [&d, edit]() {
		QString t = edit->text().trimmed();
		if (t.size() < 30) {
			QMessageBox::warning(&d, "Streamlabs", TR("Il codice non sembra giusto: copialo tutto."));
			return;
		}
		if (!looksLikeSocketToken(t) &&
		    QMessageBox::question(&d, "Streamlabs",
					  TR("Questo non sembra il «Your Socket API Token» (nella stessa pagina c'è anche l'«API Access "
					     "Token», che non va bene). Lo uso lo stesso?")) != QMessageBox::Yes)
			return;
		d.accept();
	});
	int res = d.exec();
	twitchweb::close();
	if (res == QDialog::Accepted)
		saveStreamlabs(QJsonObject{{"socket", edit->text().trimmed()}, {"name", ""}});
}

// Si mostra l'account trovato, come per StreamElements: si collega solo dopo il «sì»
bool confirmStreamlabs(QWidget *parent, const QString &name)
{
	if (name.isEmpty())
		return true;
	QMessageBox box(parent);
	box.setWindowTitle("Streamlabs");
	box.setText(TR("Ho trovato l'account Streamlabs di <b>%1</b>. È quello giusto?").arg(name.toHtmlEscaped()));
	QPushButton *yes = box.addButton(L("Feed.SeUseThis"), QMessageBox::AcceptRole);
	box.addButton(L("Feed.SeOther"), QMessageBox::RejectRole);
	box.setDefaultButton(yes);
	QTimer::singleShot(0, &box, [&box]() { // si arriva dal browser: OBS torna davanti
		box.raise();
		box.activateWindow();
	});
	box.exec();
	return box.clickedButton() == yes;
}

void anotherStreamlabs(QWidget *parent);

void gotStreamlabs(QWidget *parent, const QJsonObject &link)
{
	QPointer<QWidget> alive(parent);
	bool yes = confirmStreamlabs(parent, link.value("name").toString());
	if (yes)
		saveStreamlabs(link);
	else if (alive)
		anotherStreamlabs(parent);
}

// Un altro account: finestra di OBS senza nessuno già dentro, così il browser del PC non si tocca
void anotherStreamlabs(QWidget *parent)
{
	twitchweb::clearCookies({"https://streamlabs.com", "https://www.streamlabs.com", "https://id.streamlabs.com",
				 "https://www.twitch.tv", "https://twitch.tv", "https://id.twitch.tv",
				 "https://passport.twitch.tv", "https://accounts.google.com", "https://www.youtube.com"});
	QPointer<QWidget> alive(parent);
	linked::linkStreamlabs(true, [alive](bool ok, const QString &error, const QJsonObject &link) {
		if (!alive)
			return;
		if (ok) {
			gotStreamlabs(alive, link);
			return;
		}
		QMessageBox::information(alive, "Streamlabs",
					 (error.isEmpty() ? QString() : TR("Streamlabs non si è collegato: %1").arg(error) + "\n\n") +
						 TR("Nessun account è stato cambiato. Se nella finestra non riesci a entrare (con Google può "
						    "succedere), esci da Streamlabs nel browser del PC e premi di nuovo «Collega»."));
	});
}

void connectStreamlabs(QWidget *parent)
{
	// L'accesso nel browser c'è solo quando il nostro server ha le chiavi di Streamlabs
	QPointer<QWidget> alive(parent);
	std::thread([alive]() {
		HttpResponse r = http_request("GET", std::string(PRIMECAST_FILES_URL) + "/v1/login/streamlabs/ready", {});
		bool ready = r.ok() && QJsonDocument::fromJson(QByteArray::fromStdString(r.body)).object().value("ready").toBool();
		QMetaObject::invokeMethod(qApp, [alive, ready]() {
			if (!alive)
				return;
			if (!ready) {
				pasteStreamlabs(alive);
				return;
			}
			QMessageBox wait(alive);
			wait.setWindowTitle("Streamlabs");
			wait.setText(TR("Si è aperta la pagina di Streamlabs nel browser: entra, conferma e torna qui."));
			QPushButton *other = wait.addButton(TR("Usa un altro account"), QMessageBox::ActionRole);
			QPushButton *paste = wait.addButton(TR("Non funziona: incollo il codice"), QMessageBox::ActionRole);
			wait.addButton(TR("Annulla"), QMessageBox::RejectRole);
			QPointer<QMessageBox> w(&wait);
			auto found = std::make_shared<QJsonObject>();
			linked::linkStreamlabs(false, [w, found](bool ok, const QString &error, const QJsonObject &link) {
				if (!w)
					return;
				if (ok) {
					*found = link;
					w->done(0);
				} else {
					w->setText(TR("Streamlabs non si è collegato: %1").arg(error.isEmpty() ? TR("collegamento non riuscito") : error));
				}
			});
			wait.exec();
			if (!alive)
				return;
			if (!found->isEmpty()) {
				gotStreamlabs(alive, *found);
				return;
			}
			linked::cancelLink();
			if (wait.clickedButton() == other)
				anotherStreamlabs(alive);
			else if (wait.clickedButton() == paste)
				pasteStreamlabs(alive);
		});
	}).detach();
}

bool seLinked()
{
	return !Feed::instance().settings().seToken.isEmpty();
}

bool slLinked()
{
	return !Feed::instance().settings().slToken.isEmpty();
}

// Una scheda (StreamElements o Streamlabs) che si tiene aggiornata da sola
QWidget *serviceCard(bool se, bool dot, const QString &idle)
{
	settingswin::Card c = settingswin::card(se ? "StreamElements" : "Streamlabs", QString(), dot, true);
	auto refresh = [c, se, idle]() {
		Feed &f = Feed::instance();
		FeedSettings s = f.settings();
		bool on = se ? seLinked() : slLinked();
		bool expired = on && (se ? f.seExpired : f.slExpired);
		QString name = se ? s.seName : s.slName;
		c.hint->setText(expired        ? TR("Accesso scaduto: rientra per rivedere le donazioni")
				: !on          ? idle
				: name.isEmpty() ? TR("Collegato")
						 : TR("Collegato come %1").arg(name));
		if (c.dot)
			settingswin::setDot(c.dot, expired ? "#FF5A6E" : on ? "#3CDC8C" : "#5C5F6B");
		c.button->setText(expired ? TR("Rientra") : on ? TR("Scollega") : TR("Collega"));
		settingswin::setMain(c.button, expired || !on);
	};
	refresh();
	QObject::connect(&Feed::instance(), &Feed::changed, c.frame, refresh);
	QWidget *frame = c.frame;
	QObject::connect(c.button, &QPushButton::clicked, frame, [se, frame]() {
		Feed &f = Feed::instance();
		bool on = se ? seLinked() : slLinked();
		if (on && !(se ? f.seExpired : f.slExpired)) {
			const char *name = se ? "StreamElements" : "Streamlabs";
			if (QMessageBox::question(frame, name, TR("Scollegare %1?").arg(name)) != QMessageBox::Yes)
				return;
			if (se) {
				FeedSettings s = f.settings();
				s.seToken.clear();
				s.seName.clear();
				seFresh = true;
				f.setSettings(s);
			} else {
				f.linkStreamlabs(QJsonObject());
			}
			return;
		}
		if (se)
			connectStreamElements(frame);
		else
			connectStreamlabs(frame);
	});
	return frame;
}

QPixmap userIcon(const QColor &color)
{
	char *path = obs_module_file("icons/user.png");
	QPixmap src(QString::fromUtf8(path ? path : ""));
	bfree(path);
	if (src.isNull())
		return src;
	QPixmap out(src.size());
	out.fill(Qt::transparent);
	QPainter p(&out);
	p.drawPixmap(0, 0, src);
	p.setCompositionMode(QPainter::CompositionMode_SourceIn);
	p.fillRect(out.rect(), color);
	p.end();
	return out.scaled(16, 16, Qt::KeepAspectRatio, Qt::SmoothTransformation);
}

QPointer<QDialog> asking;

} // namespace

State state()
{
	Feed &f = Feed::instance();
	if ((seLinked() && f.seExpired) || (slLinked() && f.slExpired))
		return State::Expired;
	return seLinked() || slLinked() ? State::Linked : State::None;
}

QString summary()
{
	if (seLinked() && slLinked())
		return TR("2 servizi");
	return seLinked() ? "StreamElements" : slLinked() ? "Streamlabs" : QString();
}

bool notWanted()
{
	QString who = Feed::instance().settings().noTips;
	return !who.isEmpty() && who == Auth::instance().userId();
}

QWidget *cards()
{
	return settingswin::column({settingswin::section(TR("Donazioni")), serviceCard(true, true, TR("Non collegato")),
				    serviceCard(false, true, TR("Non collegato"))});
}

void reconnect(QWidget *parent)
{
	Feed &f = Feed::instance();
	if (seLinked() && f.seExpired)
		connectStreamElements(parent);
	else if (slLinked() && f.slExpired)
		connectStreamlabs(parent);
	else
		ask(parent);
}

void ask(QWidget *parent)
{
	if (asking) {
		asking->raise();
		asking->activateWindow();
		return;
	}
	FeedSettings s = Feed::instance().settings();
	s.seAsked = true;
	Feed::instance().setSettings(s);

	auto *d = new QDialog(parent);
	asking = d;
	d->setAttribute(Qt::WA_DeleteOnClose);
	settingswin::dress(d);
	d->setWindowTitle("Prime Broadcaster");
	d->setFixedWidth(520);
	auto *root = new QVBoxLayout(d);
	root->setContentsMargins(0, 0, 0, 0);
	root->setSpacing(0);
	auto *body = new QVBoxLayout();
	body->setContentsMargins(20, 18, 20, 16);
	body->setSpacing(10);

	const QString platform = Auth::instance().platform();
	auto *who = new QHBoxLayout();
	who->setSpacing(9);
	auto *icon = new QLabel();
	icon->setPixmap(userIcon(QColor("#3CDC8C")));
	who->addWidget(icon);
	auto *in = new QLabel(TR("Sei dentro come %1, con %2").arg(Auth::instance().displayName(), Auth::platformLabel(platform)));
	in->setTextFormat(Qt::PlainText);
	in->setStyleSheet("color: #3CDC8C; font-size: 13px;");
	who->addWidget(in, 1);
	body->addLayout(who);
	auto *title = new QLabel(TR("Vuoi vedere anche le donazioni?"));
	title->setStyleSheet("font-size: 19px; font-weight: 700;");
	body->addWidget(title);
	auto *text = new QLabel((platform == "twitch" ? TR("Follow, sub, bit e raid arrivano già da Twitch.") + " " : QString()) +
				TR("Per le donazioni scegli il servizio con cui le ricevi: si collega una volta sola e vale su tutti i tuoi PC."));
	text->setWordWrap(true);
	text->setStyleSheet("color: #C9CBD6; font-size: 13px;");
	body->addWidget(text);
	body->addSpacing(2);
	body->addWidget(serviceCard(true, false, TR("Donazioni, e i tasti per ripetere, mettere in pausa e silenziare gli avvisi")));
	body->addWidget(serviceCard(false, false, TR("Donazioni")));
	settingswin::Card bots = settingswin::card(
		TR("Nightbot, Fossabot e altri bot della chat"),
		TR("Continuano a funzionare. Non ricevono donazioni, quindi non c’è niente da collegare."), false, false);
	bots.title->setStyleSheet("color: #A9ABB8;");
	body->addWidget(bots.frame);
	root->addLayout(body);

	auto *foot = new QWidget();
	foot->setObjectName("foot");
	foot->setAttribute(Qt::WA_StyledBackground);
	auto *h = new QHBoxLayout(foot);
	h->setContentsMargins(20, 11, 20, 11);
	h->setSpacing(8);
	auto *where = new QLabel(TR("Lo ritrovi nel pannello Stato"));
	where->setObjectName("cardHint");
	h->addWidget(where, 1);
	auto *never = new QPushButton(TR("Non ricevo donazioni"));
	never->setObjectName("cardButton");
	auto *later = new QPushButton();
	h->addWidget(never);
	h->addWidget(later);
	root->addWidget(foot);
	auto refresh = [d, never, later]() {
		bool any = state() != State::None;
		never->setVisible(!any);
		later->setText(any ? TR("Fatto") : TR("Più tardi"));
		settingswin::setMain(later, any);
		QTimer::singleShot(0, d, [d]() { d->adjustSize(); }); // le schede cambiano altezza
	};
	later->setObjectName("cardButton");
	refresh();
	QObject::connect(&Feed::instance(), &Feed::changed, d, refresh);
	QObject::connect(later, &QPushButton::clicked, d, &QDialog::close);
	QObject::connect(never, &QPushButton::clicked, d, [d]() {
		FeedSettings n = Feed::instance().settings();
		n.noTips = Auth::instance().userId();
		Feed::instance().setSettings(n);
		d->close();
	});
	d->show();
	d->raise();
	d->activateWindow();
}

void askAfterLogin(QWidget *parent)
{
	QPointer<QWidget> alive(parent);
	Feed::instance().syncDonations([alive](bool ok) {
		// si chiede solo se si sa per certo che nell'account non c'è già un servizio collegato
		if (ok && alive && state() == State::None && !notWanted())
			ask(alive);
	});
}

} // namespace donations
