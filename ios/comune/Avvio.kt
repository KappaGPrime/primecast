// Accensione dell'app: quello che su Android fa il sistema leggendo il manifesto
package com.kappagprime.primebroadcaster

import android.app.Activity
import android.app.Application
import android.app.Service
import android.content.Intent
import android.view.LayoutInflater
import android.view.Window

object Avvio {
    private lateinit var app: PbApp
    lateinit var attivita: MainActivity
        private set
    fun accendi(link: String? = null) {
        LayoutInflater.nostre["AspectFrame"] = { c, a -> AspectFrame(c, a) }
        LayoutInflater.nostre["BatteryIcon"] = { c, a -> BatteryIcon(c, a) }
        LayoutInflater.nostre["FullLayer"] = { c, a -> FullLayer(c, a) }
        LayoutInflater.nostre["LayoutEditView"] = { c, a -> LayoutEditView(c, a) }
        Service.fabbriche[LiveService::class.java] = { LiveService() }
        Service.fabbriche[StreamService::class.java] = { StreamService() }
        app = PbApp(); Application.unica = app; app.onCreate()
        apri(link)
    }
    private fun apri(link: String?) {
        val a = MainActivity(); attivita = a; Activity.davanti = a
        if (link != null) a.intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(link))
        a.window.setBackgroundDrawable(a.resources.sfondo("@color/pb_bg"))
        a.window.apri(); a.onCreate(null); a.onStart(); a.onResume()
    }
    // telefono girato (o lingua cambiata): Android butta la schermata e la rifà, qui uguale
    fun rifai() {
        val v = attivita; v.isChangingConfigurations = true; v.onPause(); v.onStop()
        for (w in Window.aperte.toList()) if (!w.principale) w.chiudi()
        v.isDestroyed = true; v.onDestroy(); v.window.chiudi(); v.resources.aggiorna()
        val i = v.intent; val a = MainActivity(); a.intent = i; attivita = a; Activity.davanti = a
        a.window.setBackgroundDrawable(a.resources.sfondo("@color/pb_bg")); a.window.apri(); a.onCreate(android.os.Bundle()); a.onStart(); a.onResume()
    }
    fun davanti() { attivita.onStart(); attivita.onResume() }
    fun dietro() { attivita.onPause(); attivita.onStop() }
    fun link(u: String) { val i = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(u)); attivita.intent = i; attivita.onNewIntent(i) }
}
