package org.json

// Come org.json di Android: stesse conversioni, stessi valori di riserva
open class JSONException(m: String, c: Throwable? = null) : Exception(m, c)

internal object J {
    fun vero(v: Any?): Boolean? = when (v) { is Boolean -> v; is String -> if (v.equals("true", true)) true else if (v.equals("false", true)) false else null; else -> null }
    fun doppio(v: Any?): Double? = when (v) { is Double -> v; is Number -> v.toDouble(); is String -> v.trim().toDoubleOrNull(); else -> null }
    fun intero(v: Any?): Int? = when (v) { is Int -> v; is Number -> v.toInt(); is String -> v.trim().toDoubleOrNull()?.toInt(); else -> null }
    fun lungo(v: Any?): Long? = when (v) { is Long -> v; is Number -> v.toLong(); is String -> v.trim().toLongOrNull() ?: v.trim().toDoubleOrNull()?.toLong(); else -> null }
    fun testo(v: Any?): String? = when (v) { null -> null; is String -> v; else -> v.toString() }
    fun avvolgi(v: Any?): Any? = when (v) { null -> JSONObject.NULL; is Map<*, *> -> JSONObject(v); is Collection<*> -> JSONArray(v); is Array<*> -> JSONArray(v.toList()); is IntArray -> JSONArray(v.toList()); is LongArray -> JSONArray(v.toList()); else -> v }
    fun virgolette(s: String, o: StringBuilder) { o.append('"'); for (c in s) when (c) { '"' -> o.append("\\\""); '\\' -> o.append("\\\\"); '/' -> o.append("\\/"); '\t' -> o.append("\\t"); '\b' -> o.append("\\b"); '\n' -> o.append("\\n"); '\r' -> o.append("\\r"); '\u000C' -> o.append("\\f"); else -> if (c.code <= 0x1F) o.append("\\u" + c.code.toString(16).padStart(4, '0')) else o.append(c) }; o.append('"') }
    fun numero(n: Number): String { if (n is Double || n is Float) { val d = n.toDouble(); if (d.isNaN() || d.isInfinite()) throw JSONException("Forbidden numeric value: $n"); if (d == 0.0 && 1 / d < 0) return "-0"; val l = d.toLong(); if (d == l.toDouble() && kotlin.math.abs(d) < 1e18) return l.toString(); return if (n is Float) n.toString() else d.toString() }; return n.toString() }
    fun scrivi(v: Any?, o: StringBuilder, rientro: Int, liv: Int) {
        fun capo(l: Int) { if (rientro > 0) { o.append('\n'); repeat(rientro * l) { o.append(' ') } } }
        when (v) { null, JSONObject.NULL -> o.append("null")
            is JSONObject -> { if (v.m.isEmpty()) { o.append("{}"); return }; o.append('{'); var p = true; for ((k, x) in v.m) { if (!p) o.append(','); p = false; capo(liv + 1); virgolette(k, o); o.append(if (rientro > 0) ": " else ":"); scrivi(x, o, rientro, liv + 1) }; capo(liv); o.append('}') }
            is JSONArray -> { if (v.l.isEmpty()) { o.append("[]"); return }; o.append('['); var p = true; for (x in v.l) { if (!p) o.append(','); p = false; capo(liv + 1); scrivi(x, o, rientro, liv + 1) }; capo(liv); o.append(']') }
            is Boolean -> o.append(v.toString()); is Number -> o.append(numero(v)); else -> virgolette(v.toString(), o) } }
}

class JSONObject() {
    internal val m = LinkedHashMap<String, Any>()
    constructor(s: String) : this() { val v = JSONTokener(s).nextValue(); if (v is JSONObject) m.putAll(v.m) else throw JSONException("Value $v of type ${v::class.simpleName} cannot be converted to JSONObject") }
    constructor(x: Map<*, *>) : this() { for ((k, v) in x) m[k as String] = J.avvolgi(v)!! }
    companion object { val NULL: Any = object { override fun equals(other: Any?) = other === this || other == null; override fun hashCode() = 0; override fun toString() = "null" }
        fun quote(s: String?): String = StringBuilder().also { J.virgolette(s ?: "", it) }.toString(); fun wrap(o: Any?) = J.avvolgi(o); fun numberToString(n: Number) = J.numero(n) }
    fun length() = m.size
    private fun metti(k: String, v: Any?): JSONObject { if (v == null) m.remove(k) else { if (v is Double && (v.isNaN() || v.isInfinite())) throw JSONException("Forbidden numeric value: $v"); m[k] = v }; return this }
    fun put(k: String, v: Boolean) = metti(k, v); fun put(k: String, v: Int) = metti(k, v); fun put(k: String, v: Long) = metti(k, v); fun put(k: String, v: Double) = metti(k, v); fun put(k: String, v: Any?) = metti(k, v)
    fun putOpt(k: String?, v: Any?) = if (k == null || v == null) this else metti(k, v)
    fun accumulate(k: String, v: Any?): JSONObject { val c = m[k]; if (c == null) return metti(k, v); if (c is JSONArray) c.put(v) else m[k] = JSONArray().put(c).put(v); return this }
    fun remove(k: String): Any? = m.remove(k)
    fun isNull(k: String): Boolean { val v = m[k]; return v == null || v === NULL }
    fun has(k: String) = m.containsKey(k)
    fun opt(k: String?): Any? = m[k]
    operator fun get(k: String): Any = m[k] ?: throw JSONException("No value for $k")
    private fun no(k: String, t: String): Nothing { val v = m[k] ?: throw JSONException("No value for $k"); throw JSONException("Value $v at $k of type ${v::class.simpleName} cannot be converted to $t") }
    fun getBoolean(k: String) = J.vero(m[k]) ?: no(k, "boolean"); fun optBoolean(k: String, d: Boolean = false) = J.vero(m[k]) ?: d
    fun getDouble(k: String) = J.doppio(m[k]) ?: no(k, "double"); fun optDouble(k: String, d: Double = Double.NaN) = J.doppio(m[k]) ?: d
    fun getInt(k: String) = J.intero(m[k]) ?: no(k, "int"); fun optInt(k: String, d: Int = 0) = J.intero(m[k]) ?: d
    fun getLong(k: String) = J.lungo(m[k]) ?: no(k, "long"); fun optLong(k: String, d: Long = 0L) = J.lungo(m[k]) ?: d
    fun getString(k: String) = J.testo(m[k]) ?: no(k, "String"); fun optString(k: String, d: String = ""): String = J.testo(m[k]) ?: d
    fun getJSONArray(k: String) = m[k] as? JSONArray ?: no(k, "JSONArray"); fun optJSONArray(k: String) = m[k] as? JSONArray
    fun getJSONObject(k: String) = m[k] as? JSONObject ?: no(k, "JSONObject"); fun optJSONObject(k: String) = m[k] as? JSONObject
    fun keys(): Iterator<String> = m.keys.toList().iterator()
    fun keySet(): Set<String> = m.keys
    fun names(): JSONArray? = if (m.isEmpty()) null else JSONArray(m.keys.toList())
    override fun toString(): String = try { StringBuilder().also { J.scrivi(this, it, 0, 0) }.toString() } catch (_: JSONException) { "" }
    fun toString(i: Int): String = StringBuilder().also { J.scrivi(this, it, i, 0) }.toString()
}

class JSONArray() {
    internal val l = ArrayList<Any>()
    constructor(s: String) : this() { val v = JSONTokener(s).nextValue(); if (v is JSONArray) l.addAll(v.l) else throw JSONException("Value $v of type ${v::class.simpleName} cannot be converted to JSONArray") }
    constructor(c: Collection<*>) : this() { for (x in c) l.add(J.avvolgi(x)!!) }
    constructor(a: Any) : this() { when (a) { is Array<*> -> for (x in a) l.add(J.avvolgi(x)!!); is IntArray -> for (x in a) l.add(x); is LongArray -> for (x in a) l.add(x); is FloatArray -> for (x in a) l.add(x.toDouble()); is DoubleArray -> for (x in a) l.add(x); else -> throw JSONException("Not a primitive array") } }
    fun length() = l.size
    private fun metti(v: Any?): JSONArray { l.add(v ?: JSONObject.NULL); return this }
    fun put(v: Boolean) = metti(v); fun put(v: Int) = metti(v); fun put(v: Long) = metti(v); fun put(v: Double) = metti(v); fun put(v: Any?) = metti(v)
    fun put(i: Int, v: Any?): JSONArray { while (l.size <= i) l.add(JSONObject.NULL); l[i] = v ?: JSONObject.NULL; return this }
    fun isNull(i: Int): Boolean { val v = opt(i); return v == null || v === JSONObject.NULL }
    operator fun get(i: Int): Any = l.getOrNull(i) ?: throw JSONException("Index $i out of range [0..${l.size})")
    fun opt(i: Int): Any? = l.getOrNull(i)
    fun remove(i: Int): Any? = if (i in l.indices) l.removeAt(i) else null
    private fun no(i: Int, t: String): Nothing = throw JSONException("Value ${get(i)} at $i cannot be converted to $t")
    fun getBoolean(i: Int) = J.vero(get(i)) ?: no(i, "boolean"); fun optBoolean(i: Int, d: Boolean = false) = J.vero(opt(i)) ?: d
    fun getDouble(i: Int) = J.doppio(get(i)) ?: no(i, "double"); fun optDouble(i: Int, d: Double = Double.NaN) = J.doppio(opt(i)) ?: d
    fun getInt(i: Int) = J.intero(get(i)) ?: no(i, "int"); fun optInt(i: Int, d: Int = 0) = J.intero(opt(i)) ?: d
    fun getLong(i: Int) = J.lungo(get(i)) ?: no(i, "long"); fun optLong(i: Int, d: Long = 0L) = J.lungo(opt(i)) ?: d
    fun getString(i: Int) = J.testo(get(i)) ?: no(i, "String"); fun optString(i: Int, d: String = "") = J.testo(opt(i)) ?: d
    fun getJSONArray(i: Int) = get(i) as? JSONArray ?: no(i, "JSONArray"); fun optJSONArray(i: Int) = opt(i) as? JSONArray
    fun getJSONObject(i: Int) = get(i) as? JSONObject ?: no(i, "JSONObject"); fun optJSONObject(i: Int) = opt(i) as? JSONObject
    fun join(s: String) = l.joinToString(s) { StringBuilder().also { o -> J.scrivi(it, o, 0, 0) }.toString() }
    override fun toString(): String = try { StringBuilder().also { J.scrivi(this, it, 0, 0) }.toString() } catch (_: JSONException) { "" }
    fun toString(i: Int): String = StringBuilder().also { J.scrivi(this, it, i, 0) }.toString()
    override fun equals(other: Any?) = other is JSONArray && other.l == l
    override fun hashCode() = l.hashCode()
}

class JSONTokener(s: String) {
    private val t = s.removePrefix("\uFEFF"); private var i = 0
    private fun errore(m: String): Nothing = throw JSONException("$m at character $i of ${t.take(200)}")
    private fun salta(): Char { while (i < t.length && (t[i] == ' ' || t[i] == '\n' || t[i] == '\r' || t[i] == '\t')) i++; if (i >= t.length) errore("End of input"); return t[i] }
    fun nextValue(): Any {
        return when (val c = salta()) {
            '{' -> { i++; val o = JSONObject(); if (salta() == '}') { i++; return o }; while (true) { val k = nextValue(); if (k === JSONObject.NULL) errore("Names cannot be null"); val d = salta(); if (d != ':' && d != '=') errore("Expected ':' after $k"); i++; o.m[k.toString()] = nextValue(); when (salta()) { '}' -> { i++; return o }; ',', ';' -> { i++; if (salta() == '}') { i++; return o } }; else -> errore("Unterminated object") } } ; @Suppress("UNREACHABLE_CODE") o }
            '[' -> { i++; val a = JSONArray(); if (salta() == ']') { i++; return a }; while (true) { if (salta() == ',') { a.l.add(JSONObject.NULL); i++; continue }; a.l.add(nextValue()); when (salta()) { ']' -> { i++; return a }; ',', ';' -> { i++; if (salta() == ']') { i++; return a } }; else -> errore("Unterminated array") } }; @Suppress("UNREACHABLE_CODE") a }
            '"', '\'' -> { i++; testo(c) }
            else -> { val s = i; while (i < t.length && t[i] !in "{}[]/\\:,=;# \t\r\n\u000C") i++; val w = t.substring(s, i); if (w.isEmpty()) errore("Expected literal value"); letterale(w) }
        }
    }
    private fun letterale(w: String): Any { if (w.equals("null", true)) return JSONObject.NULL; if (w.equals("true", true)) return true; if (w.equals("false", true)) return false
        if (w.indexOf('.') == -1) { val l = w.toLongOrNull(); if (l != null) return if (l in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) l.toInt() else l }
        return w.toDoubleOrNull() ?: w }
    private fun testo(q: Char): String { var s = i; var o: StringBuilder? = null
        while (i < t.length) { val c = t[i++]; if (c == q) return if (o == null) t.substring(s, i - 1) else o.append(t, s, i - 1).toString()
            if (c == '\\') { if (i >= t.length) errore("Unterminated escape sequence"); if (o == null) o = StringBuilder(); o.append(t, s, i - 1)
                when (val e = t[i++]) { 'u' -> { if (i + 4 > t.length) errore("Unterminated escape sequence"); o.append(t.substring(i, i + 4).toIntOrNull(16)?.toChar() ?: errore("Invalid escape sequence")); i += 4 }; 't' -> o.append('\t'); 'b' -> o.append('\b'); 'n' -> o.append('\n'); 'r' -> o.append('\r'); 'f' -> o.append('\u000C'); else -> o.append(e) }; s = i } }
        errore("Unterminated string") }
    fun more() = i < t.length
}
