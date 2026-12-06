package app.squeaker.protocol

/**
 * The Squeak wire encoding: a deliberately tiny, deterministic binary format.
 *
 *  - integers: fixed width, big-endian (u8, u16, u32, i64)
 *  - bytes:    u32 length + raw bytes
 *  - string:   bytes, UTF-8
 *  - list:     u32 count + items
 *
 * "Deterministic" matters: an event's id is the hash of its encoding, so the same
 * event must always encode to exactly the same bytes, on every platform.
 * Pure common Kotlin (no java.io), so it runs on JVM, Android, iOS and the web.
 */
class SqueakWriter(initialCapacity: Int = 256) {
    private var buf = ByteArray(initialCapacity)
    var size = 0
        private set

    private fun ensure(extra: Int) {
        if (size + extra <= buf.size) return
        var cap = buf.size * 2
        while (cap < size + extra) cap *= 2
        buf = buf.copyOf(cap)
    }

    fun u8(v: Int): SqueakWriter { require(v in 0..0xFF); ensure(1); buf[size++] = v.toByte(); return this }

    fun u16(v: Int): SqueakWriter {
        require(v in 0..0xFFFF)
        ensure(2); buf[size++] = (v ushr 8).toByte(); buf[size++] = v.toByte(); return this
    }

    fun u32(v: Long): SqueakWriter {
        require(v in 0..0xFFFF_FFFFL)
        ensure(4)
        for (shift in intArrayOf(24, 16, 8, 0)) buf[size++] = (v ushr shift).toByte()
        return this
    }

    fun i64(v: Long): SqueakWriter {
        ensure(8)
        for (i in 7 downTo 0) buf[size++] = (v ushr (8 * i)).toByte()
        return this
    }

    fun bool(v: Boolean) = u8(if (v) 1 else 0)

    fun raw(b: ByteArray): SqueakWriter { ensure(b.size); b.copyInto(buf, size); size += b.size; return this }

    fun bytes(b: ByteArray): SqueakWriter { u32(b.size.toLong()); return raw(b) }

    fun string(s: String): SqueakWriter = bytes(s.encodeToByteArray())

    fun <T> list(items: List<T>, each: SqueakWriter.(T) -> Unit): SqueakWriter {
        u32(items.size.toLong())
        items.forEach { this.each(it) }
        return this
    }

    fun strings(items: List<String>) = list(items) { string(it) }

    fun toByteArray(): ByteArray = buf.copyOf(size)
}

class SqueakFormatException(message: String) : IllegalArgumentException(message)

class SqueakReader(private val buf: ByteArray, private var pos: Int = 0) {
    val remaining: Int get() = buf.size - pos

    private fun need(n: Int) {
        if (n < 0 || n > remaining) throw SqueakFormatException("Truncated: need $n bytes, have $remaining")
    }

    fun u8(): Int { need(1); return buf[pos++].toInt() and 0xFF }

    fun u16(): Int { need(2); return (u8() shl 8) or u8() }

    fun u32(): Long {
        need(4)
        var v = 0L
        repeat(4) { v = (v shl 8) or u8().toLong() }
        return v
    }

    fun i64(): Long {
        need(8)
        var v = 0L
        repeat(8) { v = (v shl 8) or u8().toLong() }
        return v
    }

    fun bool(): Boolean = when (u8()) {
        0 -> false
        1 -> true
        else -> throw SqueakFormatException("Bad boolean")
    }

    fun raw(n: Int): ByteArray { need(n); val r = buf.copyOfRange(pos, pos + n); pos += n; return r }

    fun bytes(max: Int = MAX_BLOB): ByteArray {
        val n = u32()
        if (n > max || n > remaining) throw SqueakFormatException("Blob too large ($n)")
        return raw(n.toInt())
    }

    fun string(max: Int = MAX_BLOB): String {
        val b = bytes(max)
        return try {
            b.decodeToString(throwOnInvalidSequence = true)
        } catch (e: Exception) {
            throw SqueakFormatException("Invalid UTF-8")
        }
    }

    fun <T> list(maxItems: Int = 10_000, each: SqueakReader.() -> T): List<T> {
        val n = u32()
        if (n > maxItems) throw SqueakFormatException("Too many items ($n)")
        return List(n.toInt()) { this.each() }
    }

    fun strings(maxItems: Int = 10_000) = list(maxItems) { string() }

    /** For top-level messages: refuse trailing garbage so every message has exactly one encoding. */
    fun end() { if (remaining != 0) throw SqueakFormatException("$remaining trailing bytes") }

    companion object {
        const val MAX_BLOB = 1 shl 20
    }
}

inline fun squeakBytes(block: SqueakWriter.() -> Unit): ByteArray = SqueakWriter().apply(block).toByteArray()

// ---- text encodings ----------------------------------------------------------------------------

object Base32 {
    private const val ALPHABET = "abcdefghijklmnopqrstuvwxyz234567"

    fun encode(data: ByteArray): String {
        val sb = StringBuilder((data.size * 8 + 4) / 5)
        var buffer = 0
        var bits = 0
        for (b in data) {
            buffer = (buffer shl 8) or (b.toInt() and 0xFF)
            bits += 8
            while (bits >= 5) {
                sb.append(ALPHABET[(buffer ushr (bits - 5)) and 31])
                bits -= 5
            }
            buffer = buffer and ((1 shl bits) - 1)
        }
        if (bits > 0) sb.append(ALPHABET[(buffer shl (5 - bits)) and 31])
        return sb.toString()
    }

    fun decode(text: String): ByteArray {
        val out = ArrayList<Byte>(text.length * 5 / 8)
        var buffer = 0
        var bits = 0
        for (ch in text.lowercase()) {
            val v = ALPHABET.indexOf(ch)
            if (v < 0) throw SqueakFormatException("Invalid base32 character '$ch'")
            buffer = (buffer shl 5) or v
            bits += 5
            if (bits >= 8) {
                out.add((buffer ushr (bits - 8)).toByte())
                bits -= 8
                buffer = buffer and ((1 shl bits) - 1)
            }
        }
        return out.toByteArray()
    }
}

fun ByteArray.toHex(): String = joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

fun ByteArray.contentEqualsConstantTime(other: ByteArray): Boolean {
    if (size != other.size) return false
    var diff = 0
    for (i in indices) diff = diff or (this[i].toInt() xor other[i].toInt())
    return diff == 0
}
