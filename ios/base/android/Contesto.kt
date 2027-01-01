package android.content.res

import android.graphics.*
import android.graphics.drawable.*
import android.util.DisplayMetrics
import android.util.TypedValue
import pb.ponte.Nodo
import pb.ponte.Xml
import pb.ponte.sistema

class ColorStateList(val stati: Array<IntArray>, val colori: IntArray) {
    val defaultColor: Int get() { for (i in stati.indices.reversed()) if (stati[i].isEmpty()) return colori[i]; return colori.firstOrNull() ?: 0 }
    val isStateful get() = stati.size > 1 || stati.any { it.isNotEmpty() }
    fun getColorForState(s: IntArray?, d: Int): Int { for (i in stati.indices) if (vale(stati[i], s ?: IntArray(0))) return colori[i]; return d }
    fun withAlpha(a: Int) = ColorStateList(stati, IntArray(colori.size) { (colori[it] and 0xFFFFFF) or (a shl 24) })
    companion object {
        fun valueOf(c: Int) = ColorStateList(arrayOf(IntArray(0)), intArrayOf(c))
        fun vale(regola: IntArray, s: IntArray): Boolean { for (x in regola) if (if (x > 0) x !in s else -x in s) return false; return true }
    }
}

class Configuration {
    companion object { const val ORIENTATION_PORTRAIT = 1; const val ORIENTATION_LANDSCAPE = 2; const val UI_MODE_NIGHT_MASK = 0x30; const val UI_MODE_NIGHT_YES = 0x20 }
    var orientation = 1
    var locale: java.util.Locale = java.util.Locale.getDefault()
    val screenWidthDp get() = (sistema.larghezza / sistema.density).toInt()
    val screenHeightDp get() = (sistema.altezza / sistema.density).toInt()
    val fontScale = 1f
    val uiMode = UI_MODE_NIGHT_YES
}

class AssetManager { fun open(n: String): java.io.InputStream = java.io.ByteArrayInputStream(sistema.risorsa("assets/$n") ?: throw java.io.FileNotFoundException(n)); fun list(d: String): Array<String> = sistema.elenco("assets/$d").toTypedArray() }

class TypedArray(val v: Map<String, String>) { fun recycle() {} }

class Resources internal constructor() {
    companion object { val comune: Resources get() = android.content.Context.risorse }
    fun testoXml(v: String): String = if (v.startsWith("@string/")) testi[v.substring(8)] ?: "" else v.replace("\\n", "\n").replace("\\'", "'")
    fun fileFont(n: String) = percorsi.first { it.startsWith("res/font/$n.") }
    private val liberi = HashMap<String, Int>()
    fun idLibero(n: String) = liberi.getOrPut(n) { 0x01f00000 + liberi.size }
    class Theme { fun resolveAttribute(a: Int, o: TypedValue, r: Boolean): Boolean { o.resourceId = a; return true } }
    class NotFoundException(m: String) : RuntimeException(m)
    val displayMetrics = DisplayMetrics()
    val configuration = Configuration()
    val assets = AssetManager()
    private val perId = HashMap<Int, Pair<String, String>>()
    private val perNome = HashMap<String, Int>()
    private val colori = HashMap<String, String>()
    private val testi = HashMap<String, String>()
    val stili = HashMap<String, Pair<String, Map<String, String>>>() // nome -> genitore, voci
    private val percorsi = HashSet<String>()

    init {
        sistema.risorsa("tabella.txt")!!.decodeToString().lines().forEach { l -> val p = l.split('\t'); if (p.size == 3) { perId[p[0].toInt()] = p[1] to p[2]; perNome[p[1] + "/" + p[2]] = p[0].toInt() } }
        for (f in sistema.elenco("res/values")) {
            val x = Xml.leggi(sistema.risorsa("res/values/$f")!!.decodeToString())
            for (n in x.figli) when (n.nome) {
                "color" -> colori[n["name"]!!] = n.testo.trim()
                "string" -> testi[n["name"]!!] = n.testo.trim()
                "style" -> stili[n["name"]!!] = (n["parent"] ?: "") to n.figli.associate { it["name"]!! to it.testo.trim() }
            }
        }
        for (d in listOf("drawable", "drawable-nodpi", "layout", "layout-land", "menu", "color", "font")) for (f in sistema.elenco("res/$d")) percorsi.add("res/$d/$f")
        aggiorna()
    }

    fun aggiorna() {
        displayMetrics.density = sistema.density; displayMetrics.scaledDensity = sistema.density; displayMetrics.densityDpi = (sistema.density * 160).toInt()
        displayMetrics.widthPixels = sistema.larghezza; displayMetrics.heightPixels = sistema.altezza
        configuration.orientation = if (sistema.larghezza > sistema.altezza) 2 else 1
    }

    fun id(ref: String): Int { // «@+id/nome», «@drawable/x»
        val s = ref.removePrefix("@+").removePrefix("@")
        return perNome[s] ?: perNome[s.replace('.', '_')] ?: 0
    }
    fun nome(id: Int): String = perId[id]?.let { it.first + "/" + it.second } ?: "?$id"
    fun getResourceEntryName(id: Int) = perId[id]?.second ?: throw NotFoundException("$id")
    fun getIdentifier(n: String, t: String?, p: String?) = perNome["$t/$n"] ?: 0

    fun nodo(id: Int): Nodo {
        val (t, n) = perId[id] ?: throw NotFoundException("Resource ID #$id")
        val land = configuration.orientation == 2
        val f = if (t == "layout" && land && "res/layout-land/$n.xml" in percorsi) "res/layout-land/$n.xml" else "res/$t/$n.xml"
        return albero(f)
    }
    private val alberi = HashMap<String, Nodo>()
    private fun albero(f: String) = alberi.getOrPut(f) { Xml.leggi((sistema.risorsa(f) ?: throw NotFoundException(f)).decodeToString()) }

    // Stile con le voci dei genitori (i nomi col punto ereditano da soli, come su Android)
    fun stile(nome: String): Map<String, String> {
        val (g, v) = stili[nome] ?: return materiale(nome)
        val padre = if (g.isNotEmpty()) g.removePrefix("@style/") else ""
        val base: Map<String, String> = if (padre.isNotEmpty()) stile(padre) else emptyMap()
        return base + v
    }
    private fun materiale(n: String): Map<String, String> = com.google.android.material.Stili.base(n)
    fun nomeStile(id: Int): String = perId[id]?.takeIf { it.first == "style" }?.second ?: ""

    fun colore(v: String): Int = when {
        v.startsWith("#") -> Color.parseColor(v)
        v.startsWith("@android:color/transparent") || v == "@null" -> 0
        v.startsWith("@android:color/white") -> Color.WHITE
        v.startsWith("@android:color/black") -> Color.BLACK
        v.startsWith("@color/") -> { val n = v.substring(7); val c = colori[n]; if (c != null) colore(c) else coloreStati(v).defaultColor }
        v.startsWith("?") -> com.google.android.material.Stili.coloreTema(v.substringAfterLast('/').substringAfterLast(':').removePrefix("?"))
        else -> 0
    }
    fun coloreStati(v: String): ColorStateList {
        if (v.startsWith("@color/") && colori[v.substring(7)] == null) {
            val x = albero("res/color/" + v.substring(7) + ".xml")
            val s = ArrayList<IntArray>(); val c = ArrayList<Int>()
            for (i in x.figli) { s.add(stati(i)); c.add(colore(i["android:color"]!!).let { q -> i["android:alpha"]?.toFloat()?.let { a -> (q and 0xFFFFFF) or (((q ushr 24) * a).toInt() shl 24) } ?: q }) }
            return ColorStateList(s.toTypedArray(), c.toIntArray())
        }
        return ColorStateList.valueOf(colore(v))
    }
    private fun stati(n: Nodo): IntArray = n.attr.filter { it.key.startsWith("android:state_") }.map { (k, v) -> android.R.attr.perNome(k.substring(8)).let { if (v == "true") it else -it } }.toIntArray()

    fun getColor(id: Int, t: Theme? = null): Int = perId[id]?.let { colore("@color/" + it.second) } ?: android.R.color.valore(id)
    fun getColorStateList(id: Int, t: Theme? = null): ColorStateList = perId[id]?.let { coloreStati("@color/" + it.second) } ?: ColorStateList.valueOf(android.R.color.valore(id))
    fun getString(id: Int, vararg a: Any?): String = testi[perId[id]?.second ?: ""] ?: ""
    fun getText(id: Int): CharSequence = getString(id)
    fun getDimension(id: Int) = 0f
    fun getDimensionPixelSize(id: Int) = 0
    fun openRawResource(id: Int): java.io.InputStream { val (t, n) = perId[id]!!; val f = percorsi.first { it.substringBeforeLast('/').substringAfter("res/").startsWith(t) && it.substringAfterLast('/').substringBefore('.') == n }; return java.io.ByteArrayInputStream(sistema.risorsa(f)!!) }

    // misure: «12dp», «14sp», «-1»
    fun misura(v: String): Float {
        val m = displayMetrics
        return when { v.endsWith("dp") -> v.dropLast(2).toFloat() * m.density; v.endsWith("dip") -> v.dropLast(3).toFloat() * m.density; v.endsWith("sp") -> v.dropLast(2).toFloat() * m.scaledDensity; v.endsWith("px") -> v.dropLast(2).toFloat()
            else -> v.toFloatOrNull() ?: 0f }
    }
    fun pixel(v: String): Int { val f = misura(v); val r = (if (f >= 0) f + 0.5f else f - 0.5f).toInt(); return if (r != 0) r else if (f == 0f) 0 else if (f > 0) 1 else -1 }

    private val immagini = HashMap<Int, Bitmap?>()
    fun immagine(id: Int): Bitmap? = immagini.getOrPut(id) {
        val n = perId[id]?.second ?: return null
        val f = percorsi.firstOrNull { it.startsWith("res/drawable-nodpi/$n.") } ?: return null
        sistema.grafica.decode(sistema.risorsa(f)!!)
    }
    private val sfondi = HashMap<Int, Drawable>()
    fun getDrawable(id: Int, t: Theme? = null): Drawable? {
        if (id == 0) return null
        sfondi[id]?.let { return it.copia() }
        val (ty, n) = perId[id] ?: return if (id == android.R.attr.selectableItemBackground || id == android.R.attr.selectableItemBackgroundBorderless) onda(id) else null
        if (ty == "color") return ColorDrawable(getColor(id))
        if ("res/drawable/$n.xml" !in percorsi) return BitmapDrawable(this, immagine(id))
        val d = disegna(albero("res/drawable/$n.xml"))
        sfondi[id] = d
        return d.copia()
    }
    private fun onda(id: Int): Drawable = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, if (id == android.R.attr.selectableItemBackground) ColorDrawable(Color.WHITE) else GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) })
    fun sfondo(v: String): Drawable? = when {
        v == "@null" -> null
        v.startsWith("#") || v.startsWith("@color/") || v.startsWith("@android:color/") -> ColorDrawable(colore(v))
        v.startsWith("@drawable/") -> getDrawable(id(v))
        v.contains("selectableItemBackgroundBorderless") -> onda(android.R.attr.selectableItemBackgroundBorderless)
        v.contains("selectableItemBackground") -> onda(android.R.attr.selectableItemBackground)
        v.startsWith("?") -> ColorDrawable(colore(v))
        else -> null
    }

    private fun disegna(x: Nodo): Drawable = when (x.nome) {
        "shape" -> GradientDrawable().apply {
            shape = when (x["android:shape"]) { "oval" -> GradientDrawable.OVAL; "line" -> GradientDrawable.LINE; "ring" -> GradientDrawable.RING; else -> GradientDrawable.RECTANGLE }
            for (f in x.figli) when (f.nome) {
                "solid" -> setColor(coloreStati(f["android:color"]!!))
                "corners" -> { f["android:radius"]?.let { cornerRadius = misura(it) }
                    if (f.attr.keys.any { it.endsWith("Radius") }) { fun q(k: String) = f["android:$k"]?.let { misura(it) } ?: cornerRadius
                        val a = q("topLeftRadius"); val b = q("topRightRadius"); val c = q("bottomRightRadius"); val d = q("bottomLeftRadius"); cornerRadii = floatArrayOf(a, a, b, b, c, c, d, d) } }
                "stroke" -> setStroke(pixel(f["android:width"] ?: "0"), coloreStati(f["android:color"]!!), f["android:dashWidth"]?.let { misura(it) } ?: 0f, f["android:dashGap"]?.let { misura(it) } ?: 0f)
                "size" -> setSize(f["android:width"]?.let { pixel(it) } ?: -1, f["android:height"]?.let { pixel(it) } ?: -1)
                "padding" -> margini = Rect(pixel(f["android:left"] ?: "0"), pixel(f["android:top"] ?: "0"), pixel(f["android:right"] ?: "0"), pixel(f["android:bottom"] ?: "0"))
                "gradient" -> {
                    val c = listOfNotNull(f["android:startColor"], f["android:centerColor"], f["android:endColor"]).map { colore(it) }.toIntArray()
                    if (f["android:type"] == "radial") gradientType = GradientDrawable.RADIAL_GRADIENT
                    f["android:gradientRadius"]?.let { g -> if (g.contains('%')) { raggioParte = true; gradientRadius = g.substringBefore('%').toFloat() / 100 } else gradientRadius = misura(g) }
                    fun parte(v: String?) = v?.let { if (it.contains('%')) it.substringBefore('%').toFloat() / 100 else it.toFloat() } ?: 0.5f
                    gcx = parte(f["android:centerX"]); gcy = parte(f["android:centerY"])
                    if (c.size == 3) posizioni = floatArrayOf(0f, if (f["android:type"] == "radial") 0.5f else if (f["android:centerX"] != null && gcx != 0.5f) gcx else gcy, 1f)
                    orientation = when (((f["android:angle"]?.toFloat()?.toInt() ?: 0) % 360)) { 45 -> GradientDrawable.Orientation.BL_TR; 90 -> GradientDrawable.Orientation.BOTTOM_TOP; 135 -> GradientDrawable.Orientation.BR_TL; 180 -> GradientDrawable.Orientation.RIGHT_LEFT
                        225 -> GradientDrawable.Orientation.TR_BL; 270 -> GradientDrawable.Orientation.TOP_BOTTOM; 315 -> GradientDrawable.Orientation.TL_BR; else -> GradientDrawable.Orientation.LEFT_RIGHT }
                    colors = c
                }
            }
        }
        "selector" -> StateListDrawable().apply { for (i in x.figli) addState(stati(i), i["android:drawable"]?.let { sfondo(it) } ?: i["android:color"]?.let { ColorDrawable(colore(it)) } ?: disegna(i.figli.first())) }
        "layer-list" -> {
            val v = x.figli.map { i -> i["android:drawable"]?.let { sfondo(it)!! } ?: disegna(i.figli.first()) }
            LayerDrawable(v.toTypedArray()).apply { for ((k, i) in x.figli.withIndex()) { fun q(a: String) = i["android:$a"]?.let { pixel(it) } ?: 0
                setLayerInset(k, q("left"), q("top"), q("right"), q("bottom")) } }
        }
        "ripple" -> RippleDrawable(coloreStati(x["android:color"] ?: "#33FFFFFF"), x.figli.firstOrNull { it["android:id"]?.contains("mask") != true }?.let { i -> i["android:drawable"]?.let { sfondo(it) } ?: disegna(i.figli.first()) }, null)
        "inset" -> InsetDrawable(x["android:drawable"]?.let { sfondo(it)!! } ?: disegna(x.figli.first()), x["android:inset"]?.let { pixel(it) } ?: 0)
        "vector" -> VectorDrawable().apply {
            w = pixel(x["android:width"]!!); h = pixel(x["android:height"]!!); vw = x["android:viewportWidth"]!!.toFloat(); vh = x["android:viewportHeight"]!!.toFloat()
            x["android:tint"]?.let { tintaBase(colore(it)) }
            fun giro(n: Nodo) { for (p in n.figli) if (p.nome == "group") giro(p) else if (p.nome == "path") {
                fun col(k: String, a: String) = p["android:$k"]?.let { colore(it) }?.let { c -> p["android:$a"]?.toFloat()?.let { q -> (c and 0xFFFFFF) or (((c ushr 24) * q).toInt() shl 24) } ?: c } ?: 0
                val path = Tracciato.leggi(p["android:pathData"]!!)
                if (p["android:fillType"] == "evenOdd") path.fillType = Path.FillType.EVEN_ODD
                val g = p.figli.firstOrNull { it.nome == "aapt:attr" }?.figli?.firstOrNull { it.nome == "gradient" }
                val sh = g?.let { q -> val cs = (if (q.figli.isNotEmpty()) q.figli.map { colore(it["android:color"]!!) } else listOfNotNull(q["android:startColor"], q["android:centerColor"], q["android:endColor"]).map { colore(it) }).toIntArray()
                    fun f(k: String) = q["android:$k"]?.toFloat() ?: 0f
                    if (q["android:type"] == "radial") RadialGradient(f("centerX"), f("centerY"), f("gradientRadius"), cs, null, Shader.TileMode.CLAMP) else LinearGradient(f("startX"), f("startY"), f("endX"), f("endY"), cs, null, Shader.TileMode.CLAMP) }
                pezzi.add(VectorDrawable.Pezzo(path, col("fillColor", "fillAlpha"), col("strokeColor", "strokeAlpha"), p["android:strokeWidth"]?.toFloat() ?: 0f,
                    when (p["android:strokeLineCap"]) { "round" -> Paint.Cap.ROUND; "square" -> Paint.Cap.SQUARE; else -> Paint.Cap.BUTT }, when (p["android:strokeLineJoin"]) { "round" -> Paint.Join.ROUND; "bevel" -> Paint.Join.BEVEL; else -> Paint.Join.MITER }, sh))
            } }
            giro(x)
        }
        else -> ColorDrawable(0)
    }
}

object Tracciato {
    fun leggi(d: String): Path {
        val p = Path(); var i = 0; var c = ' '; var x = 0f; var y = 0f; var cx = 0f; var cy = 0f; var qx = 0f; var qy = 0f; var sx = 0f; var sy = 0f
        fun salta() { while (i < d.length && (d[i].isWhitespace() || d[i] == ',')) i++ }
        fun num(): Float { salta(); val s = i; if (d[i] == '-' || d[i] == '+') i++; var punto = false
            while (i < d.length) { val k = d[i]; if (k.isDigit()) i++ else if (k == '.' && !punto) { punto = true; i++ } else if ((k == 'e' || k == 'E')) { i++; if (d[i] == '-' || d[i] == '+') i++ } else break }
            return d.substring(s, i).toFloat() }
        fun segno(): Boolean { salta(); return d[i++] == '1' }
        while (true) {
            salta(); if (i >= d.length) break
            if (d[i].isLetter()) { c = d[i]; i++ }
            val r = c.isLowerCase(); val ox = if (r) x else 0f; val oy = if (r) y else 0f; var tipo = 0
            when (c.uppercaseChar()) {
                'M' -> { x = ox + num(); y = oy + num(); p.moveTo(x, y); sx = x; sy = y; c = if (r) 'l' else 'L' }
                'L' -> { x = ox + num(); y = oy + num(); p.lineTo(x, y) }
                'H' -> { x = ox + num(); p.lineTo(x, y) }
                'V' -> { y = oy + num(); p.lineTo(x, y) }
                'C' -> { val a = ox + num(); val b = oy + num(); cx = ox + num(); cy = oy + num(); x = ox + num(); y = oy + num(); p.cubicTo(a, b, cx, cy, x, y); tipo = 1 }
                'S' -> { val a = 2 * x - cx; val b = 2 * y - cy; cx = ox + num(); cy = oy + num(); x = ox + num(); y = oy + num(); p.cubicTo(a, b, cx, cy, x, y); tipo = 1 }
                'Q' -> { qx = ox + num(); qy = oy + num(); x = ox + num(); y = oy + num(); p.quadTo(qx, qy, x, y); tipo = 2 }
                'T' -> { qx = 2 * x - qx; qy = 2 * y - qy; x = ox + num(); y = oy + num(); p.quadTo(qx, qy, x, y); tipo = 2 }
                'A' -> { val rx = num(); val ry = num(); val rot = num(); val g = segno(); val v = segno(); x = ox + num(); y = oy + num(); p.arcoSvg(rx, ry, rot, g, v, x, y) }
                'Z' -> { p.close(); x = sx; y = sy }
                else -> return p
            }
            if (tipo != 1) { cx = x; cy = y }; if (tipo != 2) { qx = x; qy = y }
        }
        return p
    }
}
