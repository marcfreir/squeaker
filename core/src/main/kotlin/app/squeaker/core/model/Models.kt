package app.squeaker.core.model

import app.squeaker.core.codec.BinReader
import app.squeaker.core.codec.BinWriter
import app.squeaker.core.codec.encodeBytes
import app.squeaker.core.crypto.Crypto
import app.squeaker.core.crypto.PublicIdentity
import java.io.File
import java.io.RandomAccessFile

/** MSN-style presence states. "Appear offline" lets you watch without being seen. */
enum class Presence(val label: String) {
    ONLINE("Online"),
    BUSY("Busy"),
    AWAY("Away"),
    BE_RIGHT_BACK("Be right back"),
    APPEAR_OFFLINE("Appear offline"),
    OFFLINE("Offline");

    /** What other people see. */
    fun visible(): Presence = if (this == APPEAR_OFFLINE) OFFLINE else this
}

data class Contact(
    val identity: PublicIdentity,
    val displayName: String,
    val endpoints: List<String>,
    val verified: Boolean = false,
    val blocked: Boolean = false,
    val addedAt: Long = System.currentTimeMillis(),
    val nickname: String? = null,
) {
    val id: String get() = identity.id
    val shownName: String get() = nickname ?: displayName

    fun encode(): ByteArray = encodeBytes {
        identity.write(this); string(displayName); strings(endpoints); bool(verified); bool(blocked); long(addedAt); nullableString(nickname)
    }

    companion object {
        fun decode(b: ByteArray): Contact {
            val r = BinReader(b)
            return Contact(PublicIdentity.read(r), r.string(), r.strings(), r.bool(), r.bool(), r.long(), r.nullableString())
        }
    }
}

enum class MessageKind { TEXT, NUDGE, FILE, SYSTEM }
enum class DeliveryState { QUEUED, SENT, DELIVERED, READ, FAILED }

/**
 * One line in a chat. [conversationId] is the contact id for direct chats, or
 * `community/<communityId>/<channel>` for community channels.
 */
data class ChatMessage(
    val id: String,
    val conversationId: String,
    val authorId: String,
    val timestamp: Long,
    val kind: MessageKind,
    val body: String,
    val fileId: String? = null,
    val state: DeliveryState = DeliveryState.QUEUED,
) {
    fun encode(): ByteArray = encodeBytes {
        string(id); string(conversationId); string(authorId); long(timestamp)
        byte(kind.ordinal); string(body); nullableString(fileId); byte(state.ordinal)
    }

    companion object {
        fun decode(b: ByteArray): ChatMessage {
            val r = BinReader(b)
            return ChatMessage(
                r.string(), r.string(), r.string(), r.long(),
                MessageKind.entries[r.byte()], r.string(), r.nullableString(), DeliveryState.entries[r.byte()],
            )
        }

        fun communityConversation(communityId: String, channel: String) = "community/$communityId/$channel"
    }
}

// ---- communities ------------------------------------------------------------------

enum class Role { OWNER, ADMIN, MEMBER }

data class Member(val identity: PublicIdentity, val displayName: String, val role: Role, val endpoints: List<String>) {
    val id get() = identity.id

    fun write(w: BinWriter) { identity.write(w); w.string(displayName).byte(role.ordinal).strings(endpoints) }

    companion object {
        fun read(r: BinReader) = Member(PublicIdentity.read(r), r.string(), Role.entries[r.byte()], r.strings())
    }
}

/**
 * A community's membership and settings, signed by its owner. Every change bumps [version],
 * so members always keep the newest signed copy and ignore forged or stale ones.
 */
data class CommunityDescriptor(
    val id: String,
    val name: String,
    val description: String,
    val owner: PublicIdentity,
    val version: Long,
    val members: List<Member>,
    val channels: List<String>,
    val createdAt: Long,
    val signature: ByteArray = ByteArray(0),
) {
    fun body(): ByteArray = encodeBytes {
        string("squeak-community-v1"); string(id); string(name); string(description); owner.write(this)
        long(version); list(members) { it.write(this) }; strings(channels); long(createdAt)
    }

    fun isValid(): Boolean = owner.verify(body(), signature) && members.any { it.id == owner.id && it.role == Role.OWNER }

    fun member(id: String): Member? = members.firstOrNull { it.id == id }

    fun encode(): ByteArray = encodeBytes { bytes(body()); bytes(signature) }

    companion object {
        fun decode(b: ByteArray): CommunityDescriptor {
            val outer = BinReader(b)
            val body = outer.bytes()
            val sig = outer.bytes()
            val r = BinReader(body)
            require(r.string() == "squeak-community-v1")
            return CommunityDescriptor(
                id = r.string(), name = r.string(), description = r.string(), owner = PublicIdentity.read(r),
                version = r.long(), members = r.list { Member.read(this) }, channels = r.strings(),
                createdAt = r.long(), signature = sig,
            )
        }

        fun newId(): String = Crypto.newId()
    }
}

/** A post inside a community channel, before group encryption. */
data class CommunityPost(
    val id: String,
    val channel: String,
    val timestamp: Long,
    val kind: MessageKind,
    val body: String,
    val file: FileManifest? = null,
) {
    fun encode(): ByteArray = encodeBytes {
        string(id); string(channel); long(timestamp); byte(kind.ordinal); string(body); nullableBytes(file?.encode())
    }

    companion object {
        fun decode(b: ByteArray): CommunityPost {
            val r = BinReader(b)
            return CommunityPost(r.string(), r.string(), r.long(), MessageKind.entries[r.byte()], r.string(), r.nullableBytes()?.let { FileManifest.decode(it) })
        }
    }
}

// ---- files --------------------------------------------------------------------------

/**
 * Describes a file so it can be fetched piece by piece from any peer that has it,
 * like Kazaa or BitTorrent. [fileId] is the SHA-256 of the whole file and every
 * chunk has its own hash, so a bad peer cannot slip in corrupted data.
 */
class FileManifest(
    val fileId: String,
    val name: String,
    val size: Long,
    val chunkSize: Int,
    val chunkHashes: List<ByteArray>,
    val mime: String,
) {
    val chunkCount: Int get() = chunkHashes.size

    fun chunkLength(index: Int): Int =
        if (index == chunkCount - 1) (size - index.toLong() * chunkSize).toInt() else chunkSize

    fun encode(): ByteArray = encodeBytes {
        string(fileId); string(name); long(size); int(chunkSize); list(chunkHashes) { bytes(it) }; string(mime)
    }

    companion object {
        const val DEFAULT_CHUNK = 256 * 1024

        fun decode(b: ByteArray): FileManifest {
            val r = BinReader(b)
            return FileManifest(r.string(), r.string(), r.long(), r.int(), r.list { bytes() }, r.string())
        }

        fun build(file: File, chunkSize: Int = DEFAULT_CHUNK): FileManifest {
            val whole = java.security.MessageDigest.getInstance("SHA-256")
            val hashes = ArrayList<ByteArray>()
            RandomAccessFile(file, "r").use { raf ->
                val buf = ByteArray(chunkSize)
                while (true) {
                    var read = 0
                    while (read < chunkSize) {
                        val n = raf.read(buf, read, chunkSize - read)
                        if (n < 0) break
                        read += n
                    }
                    if (read == 0) break
                    whole.update(buf, 0, read)
                    hashes += Crypto.sha256(buf.copyOf(read))
                    if (read < chunkSize) break
                }
            }
            val mime = java.nio.file.Files.probeContentType(file.toPath()) ?: "application/octet-stream"
            return FileManifest(Crypto.hex(whole.digest()), file.name, file.length(), chunkSize, hashes, mime)
        }
    }
}

enum class TransferDirection { UPLOAD, DOWNLOAD }
enum class TransferStatus { OFFERED, WAITING_FOR_PEERS, ACTIVE, PAUSED, COMPLETED, FAILED, CANCELLED, SEEDING }

/** Persistent state of a local or remote file. [have] is a bitmap of verified chunks (resume support). */
data class FileRecord(
    val manifest: FileManifest,
    val localPath: String?,
    val status: TransferStatus,
    val direction: TransferDirection,
    val have: ByteArray,
    /** Contact ids and community ids allowed to fetch this file from us. */
    val sharedWith: Set<String>,
    val addedAt: Long = System.currentTimeMillis(),
) {
    val fileId get() = manifest.fileId

    fun hasChunk(i: Int) = (have[i / 8].toInt() shr (i % 8)) and 1 == 1
    fun chunksDone(): Int = (0 until manifest.chunkCount).count { hasChunk(it) }

    fun encode(): ByteArray = encodeBytes {
        bytes(manifest.encode()); nullableString(localPath); byte(status.ordinal); byte(direction.ordinal)
        bytes(have); strings(sharedWith.toList()); long(addedAt)
    }

    companion object {
        fun bitmapSize(chunks: Int) = (chunks + 7) / 8
        fun full(chunks: Int): ByteArray {
            val b = ByteArray(bitmapSize(chunks))
            for (i in 0 until chunks) b[i / 8] = (b[i / 8].toInt() or (1 shl (i % 8))).toByte()
            return b
        }

        fun decode(b: ByteArray): FileRecord {
            val r = BinReader(b)
            return FileRecord(
                FileManifest.decode(r.bytes()), r.nullableString(), TransferStatus.entries[r.byte()],
                TransferDirection.entries[r.byte()], r.bytes(), r.strings().toSet(), r.long(),
            )
        }
    }
}
