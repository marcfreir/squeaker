package app.squeaker.core.db

import app.squeaker.core.codec.BinReader
import app.squeaker.core.codec.BinWriter
import app.squeaker.core.crypto.Crypto
import app.squeaker.protocol.Sodium
import kotlinx.coroutines.runBlocking
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.TreeMap
import java.util.concurrent.locks.ReentrantReadWriteLock
import javax.crypto.AEADBadTagException
import kotlin.concurrent.read
import kotlin.concurrent.write

class WrongPassphraseException : Exception("Wrong passphrase")
class CorruptDatabaseException(message: String) : IOException(message)

/**
 * SqueakDB — Squeaker's own embedded database. No SQLite, no third-party engine.
 *
 * Design: an encrypted, append-only, log-structured key/value store with collections.
 *
 * File layout (`squeaker.sdb`):
 * ```
 *  [ header: 256 bytes ]
 *     magic "SQUEAKDB" | format version | KDF id + parameters | salt (16) | key check (sealed)
 *  [ record ]*
 *     length:int | seq:long | AES-256-GCM( batch of PUT/DELETE operations )
 * ```
 *
 * - **Encrypted at rest**: every record is sealed with a key derived from the user's passphrase
 *   (Argon2id, then HKDF). Without the passphrase the file is random-looking bytes.
 *   The passphrase is never stored.
 * - **Tamper-evident**: each record is authenticated (GCM tag) and bound to its sequence number
 *   and file offset, so records cannot be edited, moved or swapped unnoticed.
 * - **Crash-safe**: writes are appended then fsync'd. A torn record at the end (power loss) is
 *   detected on open and truncated, so the database stays at the last complete write.
 * - **Atomic batches**: all operations in one [batch] live in a single record: all or nothing.
 * - **Fast reads**: an in-memory sorted index (collection -> key -> file offset) is rebuilt on open,
 *   so lookups and ordered prefix scans (e.g. the messages of one chat, by time) need no full scan.
 * - **Compaction**: [compact] rewrites only live records into a new file and swaps it in atomically.
 *   Changing the passphrase re-encrypts everything the same way.
 */
class SqueakDB private constructor(
    private val file: File,
    private var channel: FileChannel,
    private var header: Header,
    private var recordKey: ByteArray,
    private val options: Options,
) : Closeable {

    /** How the passphrase becomes the database key. */
    sealed class Kdf {
        /**
         * Argon2id (libsodium `crypto_pwhash`), the current recommendation for passwords: it needs lots of
         * memory per guess, which makes guessing on GPUs or custom chips slow and expensive.
         * Defaults = libsodium's "moderate" level: 3 passes over 256 MiB (well under a second on a laptop).
         */
        data class Argon2id(val opsLimit: Long = 3, val memLimitBytes: Int = 256 * 1024 * 1024) : Kdf()

        /** The original scheme. Still readable; databases are upgraded to Argon2id when unlocked. */
        data class Pbkdf2(val iterations: Int = 310_000) : Kdf()
    }

    data class Options(
        val kdf: Kdf = Kdf.Argon2id(),
        /** Re-encrypt older (PBKDF2) databases with [kdf] the first time they are unlocked. */
        val upgradeKdf: Boolean = true,
        val syncOnWrite: Boolean = true,
        val cacheEntries: Int = 512,
        val autoCompactMinBytes: Long = 8L * 1024 * 1024,
    )

    data class Stats(
        val fileBytes: Long,
        val liveKeys: Int,
        val records: Long,
        val deadRecords: Long,
        val collections: Map<String, Int>,
    )

    private class Header(val version: Int, val kdf: Kdf, val salt: ByteArray, val keyCheck: ByteArray) {
        fun toBytes(): ByteArray {
            val w = BinWriter().raw(MAGIC).int(version)
            when (kdf) {
                is Kdf.Pbkdf2 -> w.int(KDF_PBKDF2).long(kdf.iterations.toLong()).int(0)
                is Kdf.Argon2id -> w.int(KDF_ARGON2ID).long(kdf.opsLimit).int(kdf.memLimitBytes)
            }
            val body = w.bytes(salt).bytes(keyCheck).toByteArray()
            check(body.size <= HEADER_SIZE)
            return body + ByteArray(HEADER_SIZE - body.size)
        }

        companion object {
            fun parse(b: ByteArray): Header {
                val r = BinReader(b)
                if (!r.raw(MAGIC.size).contentEquals(MAGIC)) throw CorruptDatabaseException("Not a SqueakDB file")
                return when (val version = r.int()) {
                    // Version 1: PBKDF2 only.
                    1 -> Header(1, Kdf.Pbkdf2(r.int()), r.bytes(), r.bytes())
                    // Version 2: KDF id + parameters.
                    2 -> {
                        val kdf = when (val id = r.int()) {
                            KDF_PBKDF2 -> Kdf.Pbkdf2(r.long().toInt()).also { r.int() }
                            KDF_ARGON2ID -> Kdf.Argon2id(r.long(), r.int())
                            else -> throw CorruptDatabaseException("Unknown key derivation $id")
                        }
                        Header(2, kdf, r.bytes(), r.bytes())
                    }
                    else -> throw CorruptDatabaseException("Unsupported format version $version")
                }
            }
        }
    }

    sealed class Op {
        data class Put(val collection: String, val key: String, val value: ByteArray) : Op()
        data class Delete(val collection: String, val key: String) : Op()
    }

    class Batch internal constructor() {
        internal val ops = ArrayList<Op>()
        fun put(collection: String, key: String, value: ByteArray) { ops += Op.Put(collection, key, value) }
        fun delete(collection: String, key: String) { ops += Op.Delete(collection, key) }
    }

    private val lock = ReentrantReadWriteLock()
    private val index = HashMap<String, TreeMap<String, Long>>()
    private var endOffset = HEADER_SIZE.toLong()
    private var seq = 0L
    private var records = 0L
    private var deadRecords = 0L
    private var closed = false

    private val cache = object : LinkedHashMap<Long, List<Op>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, List<Op>>?) = size > options.cacheEntries
    }

    // ---- public API ---------------------------------------------------------------

    fun get(collection: String, key: String): ByteArray? = lock.read {
        ensureOpen()
        val offset = index[collection]?.get(key) ?: return null
        val ops = readRecordCached(offset)
        ops.lastOrNull { it is Op.Put && it.collection == collection && it.key == key }?.let { (it as Op.Put).value }
    }

    fun contains(collection: String, key: String): Boolean = lock.read { index[collection]?.containsKey(key) == true }

    fun put(collection: String, key: String, value: ByteArray) = batch { put(collection, key, value) }

    fun delete(collection: String, key: String) = batch { delete(collection, key) }

    /** Applies every operation atomically, as one encrypted record. */
    fun batch(block: Batch.() -> Unit) {
        val b = Batch().apply(block)
        if (b.ops.isEmpty()) return
        lock.write {
            ensureOpen()
            val offset = appendRecord(b.ops)
            applyToIndex(b.ops, offset)
        }
        maybeAutoCompact()
    }

    /** Keys in [collection] that start with [prefix], in sorted order. */
    fun keys(collection: String, prefix: String = ""): List<String> = lock.read {
        val map = index[collection] ?: return emptyList()
        if (prefix.isEmpty()) map.keys.toList() else map.subMap(prefix, true, prefix + '￿', false).keys.toList()
    }

    /** Ordered prefix scan. [limit] counts from the end when [fromEnd] is true (e.g. "latest 50 messages"). */
    fun scan(collection: String, prefix: String = "", limit: Int = Int.MAX_VALUE, fromEnd: Boolean = false): List<Pair<String, ByteArray>> {
        val selected = keys(collection, prefix).let { if (fromEnd) it.takeLast(limit) else it.take(limit) }
        return selected.mapNotNull { k -> get(collection, k)?.let { k to it } }
    }

    fun count(collection: String): Int = lock.read { index[collection]?.size ?: 0 }

    fun collections(): Set<String> = lock.read { index.filterValues { it.isNotEmpty() }.keys.toSet() }

    fun stats(): Stats = lock.read {
        Stats(
            fileBytes = endOffset,
            liveKeys = index.values.sumOf { it.size },
            records = records,
            deadRecords = deadRecords,
            collections = index.mapValues { it.value.size }.filterValues { it > 0 },
        )
    }

    /** Rewrites the file with only live data. Pass [newPassphrase] to re-encrypt under a new passphrase. */
    fun compact(newPassphrase: CharArray? = null) = lock.write {
        ensureOpen()
        val newHeader: Header
        val newKey: ByteArray
        if (newPassphrase != null) {
            val (h, k) = newHeader(newPassphrase, options.kdf)
            newHeader = h; newKey = k
        } else {
            newHeader = header; newKey = recordKey
        }

        val tmp = File(file.parentFile, file.name + ".compact")
        tmp.delete()
        FileChannel.open(tmp.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { out ->
            writeFully(out, ByteBuffer.wrap(newHeader.toBytes()), 0)
            var pos = HEADER_SIZE.toLong()
            var newSeq = 0L
            val batch = ArrayList<Op>()
            var batchBytes = 0
            fun flush() {
                if (batch.isEmpty()) return
                newSeq++
                val rec = encodeRecord(newKey, newSeq, pos, batch)
                writeFully(out, ByteBuffer.wrap(rec), pos)
                pos += rec.size
                batch.clear(); batchBytes = 0
            }
            for ((collection, map) in index) {
                for (key in map.keys) {
                    val value = getUnlocked(collection, key) ?: continue
                    batch += Op.Put(collection, key, value)
                    batchBytes += value.size + key.length + collection.length
                    if (batchBytes > 256 * 1024 || batch.size >= 256) flush()
                }
            }
            flush()
            out.force(true)
        }

        channel.close()
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        if (newKey !== recordKey) recordKey.fill(0)
        header = newHeader
        recordKey = newKey
        channel = openChannel(file)
        replay()
    }

    fun changePassphrase(newPassphrase: CharArray) = compact(newPassphrase)

    /** Copies the encrypted database file (still locked by the passphrase) for backup. */
    fun backupTo(target: File) {
        lock.read {
            channel.force(true)
            Files.copy(file.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    override fun close() = lock.write {
        if (closed) return@write
        closed = true
        channel.force(true)
        channel.close()
        recordKey.fill(0)
        cache.clear()
        index.clear()
    }

    // ---- internals ------------------------------------------------------------------

    private fun ensureOpen() { if (closed) throw IllegalStateException("Database is closed") }

    private fun getUnlocked(collection: String, key: String): ByteArray? {
        val offset = index[collection]?.get(key) ?: return null
        val ops = readRecordCached(offset)
        return ops.lastOrNull { it is Op.Put && it.collection == collection && it.key == key }?.let { (it as Op.Put).value }
    }

    private fun appendRecord(ops: List<Op>): Long {
        val offset = endOffset
        val rec = encodeRecord(recordKey, seq + 1, offset, ops)
        writeFully(channel, ByteBuffer.wrap(rec), offset)
        if (options.syncOnWrite) channel.force(false)
        seq++
        records++
        endOffset += rec.size
        synchronized(cache) { cache[offset] = ops }
        return offset
    }

    private fun applyToIndex(ops: List<Op>, offset: Long) {
        for (op in ops) when (op) {
            is Op.Put -> {
                val prev = index.getOrPut(op.collection) { TreeMap() }.put(op.key, offset)
                if (prev != null) deadRecords++
            }
            is Op.Delete -> if (index[op.collection]?.remove(op.key) != null) deadRecords++
        }
    }

    private fun readRecordCached(offset: Long): List<Op> {
        synchronized(cache) { cache[offset]?.let { return it } }
        val ops = readRecordAt(offset) ?: throw CorruptDatabaseException("Unreadable record at $offset")
        synchronized(cache) { cache[offset] = ops }
        return ops
    }

    /** Returns null when the record is incomplete or fails authentication. */
    private fun readRecordAt(offset: Long): List<Op>? {
        val size = channel.size()
        if (offset + 12 > size) return null
        val head = ByteBuffer.allocate(12)
        readFully(channel, head, offset)
        head.flip()
        val len = head.int
        val recSeq = head.long
        if (len <= 0 || len > MAX_RECORD || offset + 12 + len > size) return null
        val body = ByteBuffer.allocate(len)
        readFully(channel, body, offset + 12)
        return try {
            val plain = Crypto.open(recordKey, body.array(), aad(recSeq, offset))
            seqSeen = maxOf(seqSeen, recSeq)
            decodeOps(plain)
        } catch (e: AEADBadTagException) {
            null
        } catch (e: java.security.GeneralSecurityException) {
            null
        }
    }

    private var seqSeen = 0L

    private fun replay() {
        index.clear()
        synchronized(cache) { cache.clear() }
        records = 0; deadRecords = 0; seqSeen = 0
        var pos = HEADER_SIZE.toLong()
        val size = channel.size()
        while (pos < size) {
            val ops = readRecordAt(pos)
            if (ops == null) {
                if (isTail(pos)) {
                    // Torn write from a crash: drop the incomplete tail.
                    channel.truncate(pos)
                    channel.force(true)
                    break
                }
                throw CorruptDatabaseException("Record at offset $pos failed authentication")
            }
            val len = recordLength(pos)
            applyToIndex(ops, pos)
            records++
            pos += 12 + len
        }
        endOffset = pos
        seq = seqSeen
    }

    /** A bad record is a recoverable torn tail only if nothing valid follows it. */
    private fun isTail(pos: Long): Boolean {
        val size = channel.size()
        if (pos + 12 > size) return true
        val len = recordLength(pos)
        return len <= 0 || len > MAX_RECORD || pos + 12 + len >= size
    }

    private fun recordLength(pos: Long): Int {
        val b = ByteBuffer.allocate(4)
        readFully(channel, b, pos)
        b.flip()
        return b.int
    }

    private fun maybeAutoCompact() {
        val shouldCompact = lock.read {
            endOffset > options.autoCompactMinBytes && records > 0 && deadRecords * 2 > records
        }
        if (shouldCompact) compact()
    }

    companion object {
        private val MAGIC = "SQUEAKDB".toByteArray(Charsets.US_ASCII)
        private const val FORMAT_VERSION = 2
        private const val KDF_PBKDF2 = 1
        private const val KDF_ARGON2ID = 2
        private const val HEADER_SIZE = 256
        private const val MAX_RECORD = 64 * 1024 * 1024
        private const val OP_PUT = 1
        private const val OP_DELETE = 2
        private val KEY_CHECK = "squeak-key-check-v1".toByteArray()

        const val FILE_NAME = "squeaker.sdb"

        fun exists(dir: File) = File(dir, FILE_NAME).isFile

        /**
         * Opens the database in [dir], creating it if needed.
         * @throws WrongPassphraseException if the passphrase does not unlock an existing database.
         */
        fun open(dir: File, passphrase: CharArray, options: Options = Options()): SqueakDB {
            if (!Sodium.isReady) runBlocking { Sodium.init() } // Argon2id comes from libsodium
            dir.mkdirs()
            val file = File(dir, FILE_NAME)
            val isNew = !file.exists() || file.length() == 0L
            val channel = openChannel(file)
            try {
                val header: Header
                val key: ByteArray
                if (isNew) {
                    val (h, k) = newHeader(passphrase, options.kdf)
                    writeFully(channel, ByteBuffer.wrap(h.toBytes()), 0)
                    channel.force(true)
                    header = h; key = k
                } else {
                    val hb = ByteBuffer.allocate(HEADER_SIZE)
                    readFully(channel, hb, 0)
                    header = Header.parse(hb.array())
                    val master = deriveMaster(passphrase, header.salt, header.kdf)
                    key = Crypto.hkdf(master, header.salt, "squeak-db-records")
                    val checkKey = Crypto.hkdf(master, header.salt, "squeak-db-check")
                    master.fill(0)
                    try {
                        val check = Crypto.open(checkKey, header.keyCheck, MAGIC)
                        if (!Crypto.constantTimeEquals(check, KEY_CHECK)) throw WrongPassphraseException()
                    } catch (e: java.security.GeneralSecurityException) {
                        key.fill(0)
                        throw WrongPassphraseException()
                    }
                }
                val db = SqueakDB(file, channel, header, key, options).also { it.replay() }
                // Older databases: re-encrypt everything under the current key derivation (same passphrase).
                if (!isNew && options.upgradeKdf && header.kdf::class != options.kdf::class) db.compact(passphrase)
                return db
            } catch (t: Throwable) {
                channel.close()
                throw t
            }
        }

        private fun openChannel(file: File): FileChannel = FileChannel.open(
            file.toPath(), StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE,
        )

        private fun deriveMaster(passphrase: CharArray, salt: ByteArray, kdf: Kdf): ByteArray = when (kdf) {
            is Kdf.Pbkdf2 -> Crypto.pbkdf2(passphrase, salt, kdf.iterations)
            is Kdf.Argon2id -> Sodium.argon2id(passphrase, salt, kdf.opsLimit, kdf.memLimitBytes)
        }

        private fun newHeader(passphrase: CharArray, kdf: Kdf): Pair<Header, ByteArray> {
            val salt = Crypto.randomBytes(16)
            val master = deriveMaster(passphrase, salt, kdf)
            val recordKey = Crypto.hkdf(master, salt, "squeak-db-records")
            val checkKey = Crypto.hkdf(master, salt, "squeak-db-check")
            master.fill(0)
            val check = Crypto.seal(checkKey, KEY_CHECK, MAGIC)
            return Header(FORMAT_VERSION, kdf, salt, check) to recordKey
        }

        private fun aad(seq: Long, offset: Long): ByteArray = BinWriter().raw(MAGIC).long(seq).long(offset).toByteArray()

        private fun encodeRecord(key: ByteArray, seq: Long, offset: Long, ops: List<Op>): ByteArray {
            val w = BinWriter()
            w.int(ops.size)
            for (op in ops) when (op) {
                is Op.Put -> w.byte(OP_PUT).string(op.collection).string(op.key).bytes(op.value)
                is Op.Delete -> w.byte(OP_DELETE).string(op.collection).string(op.key)
            }
            val sealed = Crypto.seal(key, w.toByteArray(), aad(seq, offset))
            require(sealed.size <= MAX_RECORD) { "Record too large (${sealed.size} bytes)" }
            return BinWriter(sealed.size + 12).int(sealed.size).long(seq).raw(sealed).toByteArray()
        }

        private fun decodeOps(plain: ByteArray): List<Op> {
            val r = BinReader(plain)
            val n = r.int()
            return List(n) {
                when (val t = r.byte()) {
                    OP_PUT -> Op.Put(r.string(), r.string(), r.bytes())
                    OP_DELETE -> Op.Delete(r.string(), r.string())
                    else -> throw CorruptDatabaseException("Unknown op $t")
                }
            }
        }

        private fun writeFully(ch: FileChannel, buf: ByteBuffer, position: Long) {
            var pos = position
            while (buf.hasRemaining()) pos += ch.write(buf, pos)
        }

        private fun readFully(ch: FileChannel, buf: ByteBuffer, position: Long) {
            var pos = position
            while (buf.hasRemaining()) {
                val n = ch.read(buf, pos)
                if (n < 0) throw CorruptDatabaseException("Unexpected end of file")
                pos += n
            }
        }
    }
}
