package app.squeaker.core.net

import app.squeaker.core.crypto.Crypto
import app.squeaker.core.db.Store
import app.squeaker.core.model.FileManifest
import app.squeaker.core.model.FileRecord
import app.squeaker.core.model.TransferDirection
import app.squeaker.core.model.TransferStatus
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

data class TransferProgress(
    val fileId: String,
    val name: String,
    val size: Long,
    val chunksDone: Int,
    val chunksTotal: Int,
    val status: TransferStatus,
    val direction: TransferDirection,
    val bytesPerSecond: Long,
    val sources: Int,
) {
    val fraction: Float get() = if (chunksTotal == 0) 1f else chunksDone.toFloat() / chunksTotal
}

/**
 * Peer-to-peer file transfer in the spirit of ICQ / Kazaa:
 *
 * - Files are split into 256 KiB chunks, each with its own SHA-256 (see [FileManifest]).
 * - A download asks several peers ("sources") for different chunks at the same time, a few
 *   requests in flight per peer, so speed adds up across peers.
 * - Every chunk is checked against its hash before being written; the full file is checked
 *   against its id at the end. Bad data from a peer is thrown away and asked for elsewhere.
 * - Progress is a bitmap kept in the encrypted database, so downloads resume after a restart.
 * - Peers that hold only part of a file already serve the chunks they have (swarming).
 *
 * All traffic goes through the peers' end-to-end encrypted [SecureChannel]s.
 */
class FileSwarm(
    private val store: Store,
    private val downloadsDir: File,
    private val send: (peerId: String, frame: Frame) -> Boolean,
    private val isConnected: (peerId: String) -> Boolean,
    /** May this peer fetch this file from us? (direct chat partner or member of the community it was shared in) */
    private val mayFetch: (record: FileRecord, peerId: String) -> Boolean,
    private val onProgress: (TransferProgress) -> Unit,
) {
    private class Download(
        var record: FileRecord,
        val raf: RandomAccessFile,
        val partFile: File,
        val sources: MutableSet<String>,
    ) {
        val inflight = HashMap<Int, Pair<String, Long>>()
        val failedBy = HashMap<Int, MutableSet<String>>()
        var sinceSave = 0
        var windowStart = System.currentTimeMillis()
        var windowBytes = 0L
        var rate = 0L
    }

    private val downloads = HashMap<String, Download>()
    private val pendingSources = HashMap<String, MutableSet<String>>()
    private val lock = Any()

    /** Makes a local file available, e.g. to a contact or a community. */
    fun share(file: File, sharedWith: Set<String>): FileRecord {
        val manifest = FileManifest.build(file)
        val existing = store.file(manifest.fileId)
        val record = FileRecord(
            manifest = manifest,
            localPath = file.absolutePath,
            status = TransferStatus.SEEDING,
            direction = TransferDirection.UPLOAD,
            have = FileRecord.full(manifest.chunkCount),
            sharedWith = sharedWith + (existing?.sharedWith ?: emptySet()),
        )
        store.saveFile(record)
        report(record, null)
        return record
    }

    /** Someone offered us a file; remember it until the user accepts. */
    fun registerOffer(manifest: FileManifest, fromPeer: String, scope: String) {
        synchronized(lock) {
            val existing = store.file(manifest.fileId)
            if (existing == null) {
                val rec = FileRecord(
                    manifest, null, TransferStatus.OFFERED, TransferDirection.DOWNLOAD,
                    ByteArray(FileRecord.bitmapSize(manifest.chunkCount)), setOf(scope),
                )
                store.saveFile(rec)
                report(rec, null)
            }
            pendingSources.getOrPut(manifest.fileId) { HashSet() }.add(fromPeer)
        }
    }

    fun addSource(fileId: String, peerId: String) {
        synchronized(lock) {
            val d = downloads[fileId]
            if (d != null) d.sources.add(peerId) else pendingSources.getOrPut(fileId) { HashSet() }.add(peerId)
        }
    }

    fun knownSources(fileId: String): Set<String> = synchronized(lock) {
        (downloads[fileId]?.sources ?: pendingSources[fileId] ?: emptySet<String>()).toSet()
    }

    /** Starts or resumes downloading. */
    fun start(fileId: String) = synchronized(lock) {
        if (downloads.containsKey(fileId)) return@synchronized
        val rec = store.file(fileId) ?: return@synchronized
        if (rec.status == TransferStatus.COMPLETED || rec.status == TransferStatus.SEEDING) return@synchronized
        downloadsDir.mkdirs()
        val part = File(downloadsDir, ".${rec.fileId.take(16)}.part")
        val raf = RandomAccessFile(part, "rw")
        raf.setLength(rec.manifest.size)
        val sources = HashSet(pendingSources.remove(fileId) ?: emptySet())
        val updated = rec.copy(status = TransferStatus.ACTIVE, localPath = part.absolutePath)
        store.saveFile(updated)
        downloads[fileId] = Download(updated, raf, part, sources)
        // Ask everyone we are connected to: a community member might also have it.
        pumpLocked()
    }

    fun pause(fileId: String) = synchronized(lock) {
        val d = downloads.remove(fileId) ?: return@synchronized
        d.raf.close()
        val rec = d.record.copy(status = TransferStatus.PAUSED)
        store.saveFile(rec)
        pendingSources.getOrPut(fileId) { HashSet() }.addAll(d.sources)
        report(rec, d)
    }

    fun cancel(fileId: String) = synchronized(lock) {
        val d = downloads.remove(fileId)
        d?.raf?.close()
        d?.partFile?.delete()
        val rec = store.file(fileId) ?: return@synchronized
        val updated = rec.copy(status = TransferStatus.CANCELLED)
        store.saveFile(updated)
        report(updated, null)
    }

    fun onPeerDisconnected(peerId: String) = synchronized(lock) {
        for (d in downloads.values) d.inflight.entries.removeIf { it.value.first == peerId }
    }

    // ---- serving --------------------------------------------------------------------

    fun onChunkRequest(peerId: String, req: Frame.ChunkRequest) {
        val rec = store.file(req.fileId)
        if (rec == null || !mayFetch(rec, peerId) || req.index !in 0 until rec.manifest.chunkCount || !rec.hasChunk(req.index)) {
            send(peerId, Frame.ChunkUnavailable(req.fileId, req.index))
            return
        }
        val path = synchronized(lock) { downloads[req.fileId]?.partFile?.absolutePath } ?: rec.localPath
        if (path == null) { send(peerId, Frame.ChunkUnavailable(req.fileId, req.index)); return }
        val data = try {
            RandomAccessFile(path, "r").use { raf ->
                val len = rec.manifest.chunkLength(req.index)
                val buf = ByteArray(len)
                raf.seek(req.index.toLong() * rec.manifest.chunkSize)
                raf.readFully(buf)
                buf
            }
        } catch (e: Exception) {
            send(peerId, Frame.ChunkUnavailable(req.fileId, req.index)); return
        }
        send(peerId, Frame.ChunkData(req.fileId, req.index, data))
    }

    fun onWhoHas(peerId: String, fileId: String) {
        val rec = store.file(fileId) ?: return
        if (rec.chunksDone() > 0 && mayFetch(rec, peerId)) {
            send(peerId, Frame.Have(fileId, rec.chunksDone() == rec.manifest.chunkCount))
        }
    }

    // ---- downloading ----------------------------------------------------------------

    fun onChunkData(peerId: String, data: Frame.ChunkData) = synchronized(lock) {
        val d = downloads[data.fileId] ?: return@synchronized
        val m = d.record.manifest
        val i = data.index
        if (i !in 0 until m.chunkCount) return@synchronized
        d.inflight.remove(i)
        if (d.record.hasChunk(i)) return@synchronized
        if (data.data.size != m.chunkLength(i) || !Crypto.constantTimeEquals(Crypto.sha256(data.data), m.chunkHashes[i])) {
            // Corrupt or malicious chunk: never ask this peer for this chunk again.
            d.failedBy.getOrPut(i) { HashSet() }.add(peerId)
            pumpLocked()
            return@synchronized
        }
        d.raf.seek(i.toLong() * m.chunkSize)
        d.raf.write(data.data)
        val have = d.record.have.copyOf()
        have[i / 8] = (have[i / 8].toInt() or (1 shl (i % 8))).toByte()
        d.record = d.record.copy(have = have)
        d.windowBytes += data.data.size
        if (++d.sinceSave >= 16) { store.saveFile(d.record); d.sinceSave = 0 }

        if (d.record.chunksDone() == m.chunkCount) finish(d) else pumpLocked()
    }

    fun onChunkUnavailable(peerId: String, msg: Frame.ChunkUnavailable) = synchronized(lock) {
        val d = downloads[msg.fileId] ?: return@synchronized
        d.inflight.remove(msg.index)
        d.failedBy.getOrPut(msg.index) { HashSet() }.add(peerId)
        pumpLocked()
    }

    /** Call regularly (e.g. every 500 ms): hands out chunk requests and retries slow ones. */
    fun pump() = synchronized(lock) { pumpLocked() }

    private fun pumpLocked() {
        val now = System.currentTimeMillis()
        for (d in downloads.values.toList()) {
            d.inflight.entries.removeIf { now - it.value.second > REQUEST_TIMEOUT_MS }
            val live = d.sources.filter { isConnected(it) }
            if (live.isEmpty()) {
                updateStatus(d, TransferStatus.WAITING_FOR_PEERS)
                continue
            }
            updateStatus(d, TransferStatus.ACTIVE)
            val m = d.record.manifest
            val perPeer = live.associateWith { p -> d.inflight.values.count { it.first == p } }.toMutableMap()
            for (i in 0 until m.chunkCount) {
                if (d.record.hasChunk(i) || d.inflight.containsKey(i)) continue
                val failed = d.failedBy[i] ?: emptySet()
                val peer = live.filter { it !in failed && (perPeer[it] ?: 0) < WINDOW_PER_PEER }.minByOrNull { perPeer[it] ?: 0 }
                    ?: if (live.all { it in failed }) { d.failedBy.remove(i); null } else null
                if (peer == null) {
                    if (perPeer.values.all { it >= WINDOW_PER_PEER }) break else continue
                }
                if (send(peer, Frame.ChunkRequest(m.fileId, i))) {
                    d.inflight[i] = peer to now
                    perPeer[peer] = (perPeer[peer] ?: 0) + 1
                }
            }
            val elapsed = now - d.windowStart
            if (elapsed >= 1000) {
                d.rate = d.windowBytes * 1000 / elapsed
                d.windowBytes = 0
                d.windowStart = now
                report(d.record, d)
            }
        }
    }

    private fun updateStatus(d: Download, status: TransferStatus) {
        if (d.record.status != status) {
            d.record = d.record.copy(status = status)
            store.saveFile(d.record)
            report(d.record, d)
        }
    }

    private fun finish(d: Download) {
        val m = d.record.manifest
        d.raf.close()
        downloads.remove(m.fileId)
        val ok = hashFile(d.partFile) == m.fileId
        if (!ok) {
            d.partFile.delete()
            val failed = d.record.copy(status = TransferStatus.FAILED, have = ByteArray(d.record.have.size))
            store.saveFile(failed)
            report(failed, null)
            return
        }
        val target = uniqueTarget(File(downloadsDir, sanitize(m.name)))
        if (!d.partFile.renameTo(target)) d.partFile.copyTo(target, overwrite = false).also { d.partFile.delete() }
        // Completed downloads are shared back into the same scope (contact/community), like Kazaa.
        val done = d.record.copy(status = TransferStatus.COMPLETED, localPath = target.absolutePath)
        store.saveFile(done)
        report(done, null)
        d.sources.forEach { send(it, Frame.Have(m.fileId, true)) }
    }

    private fun report(rec: FileRecord, d: Download?) {
        onProgress(
            TransferProgress(
                rec.fileId, rec.manifest.name, rec.manifest.size, rec.chunksDone(), rec.manifest.chunkCount,
                rec.status, rec.direction, d?.rate ?: 0, d?.sources?.count { isConnected(it) } ?: 0,
            ),
        )
    }

    private fun hashFile(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().buffered().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return Crypto.hex(md.digest())
    }

    private fun sanitize(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").trim().trimStart('.').ifEmpty { "file" }

    private fun uniqueTarget(f: File): File {
        if (!f.exists()) return f
        val base = f.nameWithoutExtension
        val ext = f.extension.let { if (it.isEmpty()) "" else ".$it" }
        var n = 1
        while (true) {
            val c = File(f.parentFile, "$base ($n)$ext")
            if (!c.exists()) return c
            n++
        }
    }

    private companion object {
        const val WINDOW_PER_PEER = 6
        const val REQUEST_TIMEOUT_MS = 15_000L
    }
}
