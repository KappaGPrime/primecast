@file:OptIn(ExperimentalForeignApi::class)
package java.io

import kotlinx.cinterop.*
import platform.posix.*

open class IOException(m: String? = null, c: Throwable? = null) : Exception(m, c) { constructor(c: Throwable) : this(c.toString(), c) }
open class FileNotFoundException(m: String? = null) : IOException(m)
open class EOFException(m: String? = null) : IOException(m)
open class InterruptedIOException(m: String? = null) : IOException(m)
interface Closeable : AutoCloseable
interface Flushable { fun flush() }
interface Serializable

abstract class InputStream : Closeable {
    abstract fun read(): Int
    open fun read(b: ByteArray): Int = read(b, 0, b.size)
    open fun read(b: ByteArray, o: Int, n: Int): Int { if (n == 0) return 0; var k = 0; while (k < n) { val c = read(); if (c < 0) return if (k == 0) -1 else k; b[o + k++] = c.toByte() }; return k }
    open fun available() = 0
    override fun close() {}
    fun readBytes(): ByteArray { val o = ByteArrayOutputStream(); copyTo(o); return o.toByteArray() }
    fun copyTo(o: OutputStream, pezzo: Int = 65536): Long { val b = ByteArray(pezzo); var t = 0L; while (true) { val n = read(b, 0, b.size); if (n < 0) return t; o.write(b, 0, n); t += n } }
    fun bufferedReader(c: java.nio.charset.Charset = Charsets.UTF_8) = BufferedReader(this)
    fun reader(c: java.nio.charset.Charset = Charsets.UTF_8) = BufferedReader(this)
    fun buffered(n: Int = 8192): InputStream = BufferedInputStream(this, n)
}
class BufferedReader(private val i: InputStream) : Closeable { private val t by lazy { i.readBytes().decodeToString() }; private val righe by lazy { t.lineSequence().iterator() }; fun readText() = t; fun readLine(): String? = if (righe.hasNext()) righe.next() else null; fun readLines() = t.lines(); fun forEachLine(f: (String) -> Unit) = t.lineSequence().forEach(f); override fun close() = i.close() }
abstract class OutputStream : Closeable, Flushable {
    abstract fun write(c: Int)
    open fun write(b: ByteArray) = write(b, 0, b.size)
    open fun write(b: ByteArray, o: Int, n: Int) { for (k in o until o + n) write(b[k].toInt()) }
    override fun flush() {}
    override fun close() {}
}
class ByteArrayInputStream(private val d: ByteArray, private var p: Int = 0, n: Int = d.size) : InputStream() {
    private val f = minOf(d.size, p + n)
    override fun read() = if (p < f) d[p++].toInt() and 255 else -1
    override fun read(b: ByteArray, o: Int, n: Int): Int { if (n == 0) return 0; if (p >= f) return -1; val k = minOf(n, f - p); d.copyInto(b, o, p, p + k); p += k; return k }
    override fun available() = f - p
}
open class ByteArrayOutputStream(n: Int = 64) : OutputStream() {
    private var d = ByteArray(maxOf(16, n)); private var c = 0
    private fun posto(n: Int) { if (c + n > d.size) d = d.copyOf(maxOf(d.size * 2, c + n)) }
    override fun write(c: Int) { posto(1); d[this.c++] = c.toByte() }
    override fun write(b: ByteArray, o: Int, n: Int) { posto(n); b.copyInto(d, c, o, o + n); c += n }
    fun toByteArray() = d.copyOf(c); fun size() = c; fun reset() { c = 0 }
    fun writeTo(o: OutputStream) = o.write(d, 0, c)
    override fun toString() = d.decodeToString(0, c)
}
class BufferedInputStream(private val i: InputStream, n: Int = 8192) : InputStream() {
    private val b = ByteArray(n); private var p = 0; private var f = 0
    private fun riempi(): Boolean { if (p < f) return true; f = maxOf(0, i.read(b, 0, b.size)); p = 0; return f > 0 }
    override fun read() = if (riempi()) b[p++].toInt() and 255 else -1
    override fun read(b: ByteArray, o: Int, n: Int): Int { if (n == 0) return 0; if (p >= f && n >= this.b.size) return i.read(b, o, n); if (!riempi()) return -1; val k = minOf(n, f - p); this.b.copyInto(b, o, p, p + k); p += k; return k }
    override fun available() = f - p + i.available()
    override fun close() = i.close()
}
class BufferedOutputStream(private val o: OutputStream, n: Int = 8192) : OutputStream() {
    private val b = ByteArray(n); private var c = 0
    private fun via() { if (c > 0) { o.write(b, 0, c); c = 0 } }
    override fun write(c: Int) { if (this.c == b.size) via(); b[this.c++] = c.toByte() }
    override fun write(b: ByteArray, o: Int, n: Int) { if (n >= this.b.size) { via(); this.o.write(b, o, n); return }; if (c + n > this.b.size) via(); b.copyInto(this.b, c, o, o + n); c += n }
    override fun flush() { via(); o.flush() }
    override fun close() { try { flush() } finally { o.close() } }
}
class DataInputStream(private val i: InputStream) : InputStream() {
    override fun read() = i.read(); override fun read(b: ByteArray, o: Int, n: Int) = i.read(b, o, n); override fun close() = i.close()
    fun readFully(b: ByteArray, o: Int = 0, n: Int = b.size) { var k = 0; while (k < n) { val r = i.read(b, o + k, n - k); if (r < 0) throw EOFException(); k += r } }
    fun readByte(): Byte { val c = read(); if (c < 0) throw EOFException(); return c.toByte() }
    fun readUnsignedByte() = readByte().toInt() and 255; fun readBoolean() = readByte().toInt() != 0
    fun readShort() = ((readUnsignedByte() shl 8) or readUnsignedByte()).toShort(); fun readUnsignedShort() = readShort().toInt() and 0xFFFF
    fun readInt() = (readUnsignedByte() shl 24) or (readUnsignedByte() shl 16) or (readUnsignedByte() shl 8) or readUnsignedByte()
    fun readLong() = (readInt().toLong() shl 32) or (readInt().toLong() and 0xFFFFFFFFL)
}
class DataOutputStream(private val o: OutputStream) : OutputStream() {
    override fun write(c: Int) = o.write(c); override fun write(b: ByteArray, o: Int, n: Int) = this.o.write(b, o, n); override fun flush() = o.flush(); override fun close() = o.close()
    fun writeByte(v: Int) = write(v); fun writeShort(v: Int) = write(byteArrayOf((v shr 8).toByte(), v.toByte()))
    fun writeInt(v: Int) = write(byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte()))
    fun writeLong(v: Long) { writeInt((v shr 32).toInt()); writeInt(v.toInt()) }
}
open class StringWriter { private val b = StringBuilder(); fun write(s: String) { b.append(s) }; override fun toString() = b.toString() }
class PrintWriter(private val w: StringWriter) { fun print(s: String) = w.write(s); fun println(s: String) = w.write(s + "\n"); fun flush() {} }

private fun errore(f: String): Nothing = throw (if (errno == ENOENT) FileNotFoundException("$f: non trovato") else IOException("$f: ${strerror(errno)?.toKString()}"))
class FileInputStream(f: File) : InputStream() {
    private var h: CPointer<FILE>? = fopen(f.path, "rb") ?: errore(f.path)
    override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 255 }
    override fun read(b: ByteArray, o: Int, n: Int): Int { if (n == 0) return 0; val r = b.usePinned { fread(it.addressOf(o), 1u, n.convert(), h ?: throw IOException("chiuso")).toInt() }; return if (r == 0) -1 else r }
    override fun close() { h?.let { fclose(it) }; h = null }
}
class FileOutputStream(f: File, aggiungi: Boolean = false) : OutputStream() {
    private var h: CPointer<FILE>? = fopen(f.path, if (aggiungi) "ab" else "wb") ?: errore(f.path)
    override fun write(c: Int) = write(byteArrayOf(c.toByte()), 0, 1)
    override fun write(b: ByteArray, o: Int, n: Int) { if (n == 0) return; val r = b.usePinned { fwrite(it.addressOf(o), 1u, n.convert(), h ?: throw IOException("chiuso")).toInt() }; if (r < n) throw IOException(strerror(errno)?.toKString()) }
    override fun flush() { h?.let { fflush(it) } }
    override fun close() { h?.let { fclose(it) }; h = null }
}
class File(p: String) : Comparable<File> {
    constructor(d: File?, n: String) : this(if (d == null) n else d.path.trimEnd('/') + "/" + n)
    constructor(d: String, n: String) : this(d.trimEnd('/') + "/" + n)
    val path: String = if (p.length > 1) p.trimEnd('/') else p
    val name: String get() = path.substringAfterLast('/'); val absolutePath: String get() = path; val extension get() = name.substringAfterLast('.', ""); val nameWithoutExtension get() = name.substringBeforeLast('.')
    val parentFile: File? get() = path.substringBeforeLast('/', "").let { if (it.isEmpty()) null else File(it) }
    private fun <T> st(f: (stat) -> T, no: T): T = memScoped { val s = alloc<stat>(); if (stat(path, s.ptr) == 0) f(s) else no }
    fun exists() = st({ true }, false)
    val isFile: Boolean get() = st({ it.st_mode.toInt() and S_IFMT.toInt() == S_IFREG.toInt() }, false)
    val isDirectory: Boolean get() = st({ it.st_mode.toInt() and S_IFMT.toInt() == S_IFDIR.toInt() }, false)
    fun length(): Long = st({ it.st_size.toLong() }, 0L)
    fun lastModified(): Long = st({ it.st_mtimespec.tv_sec * 1000L + it.st_mtimespec.tv_nsec / 1_000_000 }, 0L)
    fun delete() = remove(path) == 0
    fun deleteRecursively(): Boolean { listFiles()?.forEach { it.deleteRecursively() }; return delete() }
    fun mkdir() = platform.posix.mkdir(path, 0x1EDu.convert()) == 0
    fun mkdirs(): Boolean { if (exists()) return false; parentFile?.mkdirs(); return mkdir() }
    fun renameTo(f: File) = rename(path, f.path) == 0
    fun list(): Array<String>? { val d = opendir(path) ?: return null; val o = ArrayList<String>(); while (true) { val e = readdir(d) ?: break; val n = e.pointed.d_name.toKString(); if (n != "." && n != "..") o.add(n) }; closedir(d); return o.toTypedArray() }
    fun listFiles(): Array<File>? = list()?.map { File(this, it) }?.toTypedArray()
    fun listFiles(f: (File) -> Boolean): Array<File>? = listFiles()?.filter(f)?.toTypedArray()
    fun inputStream() = FileInputStream(this); fun outputStream() = FileOutputStream(this)
    fun readBytes(): ByteArray = inputStream().let { i -> try { val n = length().toInt(); val b = ByteArray(n); var k = 0; while (k < n) { val r = i.read(b, k, n - k); if (r < 0) break; k += r }; if (k == n) b else b.copyOf(k) } finally { i.close() } }
    fun writeBytes(b: ByteArray) { val o = outputStream(); try { o.write(b) } finally { o.close() } }
    fun appendBytes(b: ByteArray) { val o = FileOutputStream(this, true); try { o.write(b) } finally { o.close() } }
    fun readText(c: java.nio.charset.Charset = Charsets.UTF_8) = readBytes().decodeToString(); fun writeText(s: String, c: java.nio.charset.Charset = Charsets.UTF_8) = writeBytes(s.encodeToByteArray()); fun appendText(s: String) = appendBytes(s.encodeToByteArray())
    fun readLines() = readText().lines()
    fun copyTo(f: File, overwrite: Boolean = false): File { f.writeBytes(readBytes()); return f }
    override fun compareTo(other: File) = path.compareTo(other.path); override fun equals(other: Any?) = other is File && other.path == path; override fun hashCode() = path.hashCode(); override fun toString() = path
}
