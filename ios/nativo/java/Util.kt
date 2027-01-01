@file:OptIn(ExperimentalForeignApi::class)
package java.util

import kotlinx.cinterop.*
import platform.Foundation.*

class Locale(val language: String, val country: String = "") {
    val decimali: String get() = if (language in virgola) "," else "."
    val gruppi: String get() = when (language) { "fr" -> "\u202F"; "pl", "ru", "uk", "cs", "sv", "nb", "fi" -> "\u00A0"; in virgola -> "."; else -> "," }
    fun toLanguageTag() = if (country.isEmpty()) language else "$language-$country"
    val displayLanguage: String get() = getDisplayLanguage(getDefault())
    fun getDisplayLanguage(l: Locale): String = NSLocale(l.toLanguageTag()).localizedStringForLanguageCode(language) ?: language
    val displayCountry: String get() = NSLocale(getDefault().toLanguageTag()).localizedStringForCountryCode(country) ?: country
    val displayName: String get() = getDisplayName(getDefault())
    fun getDisplayName(l: Locale): String = NSLocale(l.toLanguageTag()).localizedStringForLocaleIdentifier(toLanguageTag())
    val isO3Language: String get() = language
    override fun toString() = if (country.isEmpty()) language else "${language}_$country"
    override fun equals(other: Any?) = other is Locale && other.language == language && other.country == country
    override fun hashCode() = toString().hashCode()
    companion object {
        private val virgola = setOf("it", "es", "de", "pt", "fr", "nl", "pl", "ru", "tr", "uk", "cs", "sv", "nb", "da", "fi", "el", "ro")
        val ITALY = Locale("it", "IT"); val ITALIAN = Locale("it"); val US = Locale("en", "US"); val UK = Locale("en", "GB"); val ENGLISH = Locale("en"); val ROOT = Locale(""); val GERMANY = Locale("de", "DE"); val FRANCE = Locale("fr", "FR")
        private var def: Locale? = null
        fun getDefault(): Locale = def ?: forLanguageTag((NSLocale.preferredLanguages.firstOrNull() as? String) ?: "it-IT").also { def = it }
        fun setDefault(l: Locale) { def = l }
        fun forLanguageTag(t: String): Locale { val p = t.replace('_', '-').split('-'); return Locale(p[0].lowercase(), p.drop(1).firstOrNull { it.length == 2 || it.length == 3 }?.uppercase() ?: "") }
    }
}
class Date(val time: Long = System.currentTimeMillis()) : Comparable<Date> { override fun compareTo(other: Date) = time.compareTo(other.time); override fun equals(other: Any?) = other is Date && other.time == time; override fun hashCode() = time.hashCode() }
class TimeZone(val id: String) { companion object { fun getTimeZone(i: String) = TimeZone(i); fun getDefault() = TimeZone(NSTimeZone.localTimeZone.name) } }
class Currency(val currencyCode: String) { companion object { fun getInstance(c: String): Currency { if (c.length != 3 || !c.all { it in 'A'..'Z' }) throw IllegalArgumentException(c); return Currency(c) } } }
@OptIn(kotlin.uuid.ExperimentalUuidApi::class) class UUID private constructor(private val s: String) { override fun toString() = s; companion object { fun randomUUID() = UUID(kotlin.uuid.Uuid.random().toString()) } }
object Arrays { fun fill(a: ByteArray, v: Byte) = a.fill(v); fun fill(a: ByteArray, da: Int, al: Int, v: Byte) = a.fill(v, da, al); fun fill(a: IntArray, v: Int) = a.fill(v); fun fill(a: ShortArray, v: Short) = a.fill(v); fun fill(a: FloatArray, v: Float) = a.fill(v); fun equals(a: ByteArray?, b: ByteArray?) = a contentEquals b; fun hashCode(a: ByteArray?) = a.contentHashCode() }
object Base64 { class E { @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class) fun encodeToString(b: ByteArray) = kotlin.io.encoding.Base64.encode(b) }; class D { @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class) fun decode(s: String) = kotlin.io.encoding.Base64.decode(s) }; fun getEncoder() = E(); fun getDecoder() = D() }
object Collections {
    fun <T> synchronizedList(l: MutableList<T>): MutableList<T> = l
    fun <T> emptyList() = kotlin.collections.emptyList<T>()
}
// Mappa che tiene solo le voci usate di recente
open class MappaRecente<K, V>(n: Int = 16, f: Float = 0.75f, a: Boolean = true) : AbstractMutableMap<K, V>() { private val h = LinkedHashMap<K, V>()
    open fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?) = false
    override fun get(key: K): V? { if (key !in h) return null; val v = h.remove(key) as V; h[key] = v; return v }
    override fun containsKey(key: K) = key in h; override fun remove(key: K): V? = h.remove(key); override fun clear() = h.clear(); override val size get() = h.size
    override fun put(key: K, value: V): V? { val v = h.put(key, value); if (removeEldestEntry(h.entries.firstOrNull())) h.keys.firstOrNull()?.let { h.remove(it) }; return v }
    override val entries get() = h.entries }
