package java.text
import java.util.*
import platform.Foundation.*
open class SimpleDateFormat(private val f: String, private val l: Locale = Locale.getDefault()) { var timeZone: TimeZone? = null; var isLenient = true
    private val x by lazy { NSDateFormatter().apply { locale = NSLocale(if (l.language.isEmpty()) "en_US_POSIX" else l.toString()); dateFormat = f; this@SimpleDateFormat.timeZone?.let { z -> NSTimeZone.timeZoneWithName(z.id)?.let { timeZone = it } } } }
    fun format(d: Date): String = x.stringFromDate(NSDate.dateWithTimeIntervalSince1970(d.time / 1000.0)); fun format(ms: Long) = format(Date(ms))
    fun parse(s: String): Date? = x.dateFromString(s)?.let { Date((it.timeIntervalSince1970 * 1000).toLong()) } ?: throw ParseException(s) }
class ParseException(m: String) : Exception(m)
class NumberFormat(private val n: NSNumberFormatter) { var currency: Currency? = null; set(v) { field = v; v?.let { n.currencyCode = it.currencyCode } }
    var maximumFractionDigits: Int get() = n.maximumFractionDigits.toInt(); set(v) { n.maximumFractionDigits = v.toULong() }; var minimumFractionDigits: Int get() = n.minimumFractionDigits.toInt(); set(v) { n.minimumFractionDigits = v.toULong() }
    fun format(x: Double): String = n.stringFromNumber(NSNumber(double = x)) ?: x.toString(); fun format(x: Long): String = n.stringFromNumber(NSNumber(longLong = x)) ?: x.toString()
    companion object { private fun di(l: Locale, s: NSNumberFormatterStyle) = NumberFormat(NSNumberFormatter().apply { locale = NSLocale(l.toString()); numberStyle = s }); fun getCurrencyInstance(l: Locale) = di(l, NSNumberFormatterCurrencyStyle); fun getInstance(l: Locale = Locale.getDefault()) = di(l, NSNumberFormatterDecimalStyle); fun getIntegerInstance(l: Locale = Locale.getDefault()) = di(l, NSNumberFormatterDecimalStyle).apply { maximumFractionDigits = 0 } } }
