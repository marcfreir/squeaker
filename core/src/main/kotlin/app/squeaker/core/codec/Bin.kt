package app.squeaker.core.codec

import java.io.ByteArrayOutputStream

/**
 * Tiny, dependency-free binary codec used by the database, the wire protocol
 * and the crypto envelopes. Fixed-width big-endian integers, length-prefixed
 * byte arrays and UTF-8 strings. Every model owns its own encode/decode, so the
 * on-disk format is fully under our control and easy to audit.
 */
class BinWriter(initialCapacity: Int = 128) {
    private val out = ByteArrayOutputStream(initialCapacity)

    fun byte(v: Int): BinWriter { out.write(v and 0xFF); return this }
    fun bool(v: Boolean): BinWriter = byte(if (v) 1 else 0)

    fun int(v: Int): BinWriter {
        out.write((v ushr 24) and 0xFF)
        out.write((v ushr 16) and 0xFF)
        out.write((v ushr 8) and 0xFF)
        out.write(v and 0xFF)
        return this
    }

    fun long(v: Long): BinWriter {
        int((v ushr 32).toInt())
        int(v.toInt())
        return this
    }

    fun raw(b: ByteArray): BinWriter { out.write(b); return this }
    fun bytes(b: ByteArray): BinWriter { int(b.size); out.write(b); return this }
    fun string(s: String): BinWriter = bytes(s.toByteArray(Charsets.UTF_8))
    fun nullableString(s: String?): BinWriter = if (s == null) bool(false) else bool(true).string(s)
    fun nullableBytes(b: ByteArray?): BinWriter = if (b == null) bool(false) else bool(true).bytes(b)

    fun <T> list(items: List<T>, each: BinWriter.(T) -> Unit): BinWriter {
        int(items.size)
        items.forEach { this.each(it) }
        return this
    }

    fun strings(items: List<String>): BinWriter = list(items) { string(it) }

    fun toByteArray(): ByteArray = out.toByteArray()
}

class CodecException(message: String) : RuntimeException(message)

class BinReader(private val buf: ByteArray, private var pos: Int = 0, private val end: Int = buf.size) {
    val remaining: Int get() = end - pos

    private fun need(n: Int) {
        if (n < 0 || n > remaining) throw CodecException("Truncated input: need $n, have $remaining")
    }

    fun byte(): Int { need(1); return buf[pos++].toInt() and 0xFF }
    fun bool(): Boolean = byte() != 0

    fun int(): Int {
        need(4)
        val v = ((buf[pos].toInt() and 0xFF) shl 24) or
            ((buf[pos + 1].toInt() and 0xFF) shl 16) or
            ((buf[pos + 2].toInt() and 0xFF) shl 8) or
            (buf[pos + 3].toInt() and 0xFF)
        pos += 4
        return v
    }

    fun long(): Long {
        val hi = int().toLong()
        val lo = int().toLong() and 0xFFFFFFFFL
        return (hi shl 32) or lo
    }

    fun raw(n: Int): ByteArray { need(n); val r = buf.copyOfRange(pos, pos + n); pos += n; return r }
    fun bytes(): ByteArray = raw(int())
    fun string(): String = String(bytes(), Charsets.UTF_8)
    fun nullableString(): String? = if (bool()) string() else null
    fun nullableBytes(): ByteArray? = if (bool()) bytes() else null

    fun <T> list(each: BinReader.() -> T): List<T> {
        val n = int()
        if (n < 0 || n > 10_000_000) throw CodecException("Bad list size $n")
        return List(n) { this.each() }
    }

    fun strings(): List<String> = list { string() }
}

inline fun encodeBytes(block: BinWriter.() -> Unit): ByteArray = BinWriter().apply(block).toByteArray()
