package com.kappagprime.primebroadcaster

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.LayoutInflaterCompat
import org.json.JSONObject
import java.util.Locale

// Lingue dell'app. L'italiano è la lingua di base (le scritte nel codice sono in italiano); con il telefono
// in un'altra lingua si usa il dizionario assets/i18n/<lingua>.json (per ora inglese per tutte le altre).
// Una frase che manca nel dizionario resta in italiano: niente si rompe e niente resta vuoto.
// Le frasi con parti variabili sono nel dizionario con {} al posto delle parti («Collegato a {}»).
object L {
    @Volatile private var map: Map<String, String> = emptyMap()
    @Volatile private var patterns: List<Pair<Regex, String>> = emptyList()
    private val cache = object : LinkedHashMap<String, String>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 2000
    }

    // Lingua in uso: "it" o "en"
    var lang = "it"
        private set

    fun init(context: Context) {
        lang = if (Locale.getDefault().language == "it") "it" else "en"
        if (lang == "it") return
        try {
            val text = context.assets.open("i18n/$lang.json").bufferedReader().use { it.readText() }
            val o = JSONObject(text)
            val m = HashMap<String, String>(o.length() * 2)
            val p = ArrayList<Pair<Regex, String>>()
            for (k in o.keys()) {
                val v = o.optString(k)
                m[k] = v
                if (k.contains("{}")) {
                    val rx = "^" + k.split("{}").joinToString("(.*?)") { Regex.escape(it) } + "$"
                    p += Regex(rx, RegexOption.DOT_MATCHES_ALL) to v
                }
            }
            // prima le frasi con più testo fisso (più precise)
            p.sortByDescending { it.second.length }
            map = m
            patterns = p
        } catch (_: Exception) {
            lang = "it"
        }
    }

    fun t(s: String): String {
        if (lang == "it" || s.isEmpty()) return s
        map[s]?.let { return it }
        synchronized(cache) { cache[s] }?.let { return it }
        var out = s
        for ((rx, tr) in patterns) {
            val m = rx.matchEntire(s) ?: continue
            val sb = StringBuilder()
            var g = 1
            var i = 0
            while (true) {
                val j = tr.indexOf("{}", i)
                if (j < 0) {
                    sb.append(tr, i, tr.length)
                    break
                }
                sb.append(tr, i, j)
                // le parti variabili possono essere a loro volta frasi del dizionario
                sb.append(m.groupValues.getOrNull(g++)?.let { part -> map[part] ?: part } ?: "")
                i = j + 2
            }
            out = sb.toString()
            break
        }
        synchronized(cache) { cache[s] = out }
        return out
    }

    // Scritte delle schermate (dai file XML): si traducono appena la vista è creata
    fun translateView(v: View) {
        if (lang == "it") return
        if (v is TextView) {
            val text = v.text
            if (text != null && text.isNotEmpty() && text !is android.text.Spanned) {
                val tr = t(text.toString())
                if (tr != text.toString()) v.text = tr
            }
            v.hint?.let { h -> val tr = t(h.toString()); if (tr != h.toString()) v.hint = tr }
        }
        v.contentDescription?.let { d -> val tr = t(d.toString()); if (tr != d.toString()) v.contentDescription = tr }
    }

    // Da chiamare nell'onCreate dell'attività, prima di super.onCreate
    fun install(activity: AppCompatActivity) {
        if (lang == "it") return
        val inflater = activity.layoutInflater
        LayoutInflaterCompat.setFactory2(inflater, object : LayoutInflater.Factory2 {
            override fun onCreateView(parent: View?, name: String, context: Context, attrs: AttributeSet): View? {
                val v = activity.delegate.createView(parent, name, context, attrs) ?: create(name, context, attrs)
                v?.let { translateView(it) }
                return v
            }

            override fun onCreateView(name: String, context: Context, attrs: AttributeSet): View? =
                onCreateView(null, name, context, attrs)
        })
    }

    private fun create(name: String, context: Context, attrs: AttributeSet): View? {
        if (name == "fragment" || name == "include" || name == "merge" || name == "requestFocus" || name == "tag") return null
        val inf = LayoutInflater.from(context)
        val names = if (name.contains('.')) listOf(name) else listOf("android.widget.$name", "android.view.$name", "android.webkit.$name")
        for (n in names) {
            try {
                return inf.createView(context, n, null, attrs)
            } catch (_: ClassNotFoundException) {
            } catch (_: Exception) {
                return null
            }
        }
        return null
    }
}
