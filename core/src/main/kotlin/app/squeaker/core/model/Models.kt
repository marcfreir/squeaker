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

/** INVITED people were added by an admin or the owner but haven't accepted yet: they can't read or post. */
enum class MemberStatus { INVITED, ACTIVE }

/** How serious a strike is. Strikes add up; [Governance.STRIKES_TO_BAN] points means a ban. */
enum class StrikeLevel(val points: Int, val label: String) {
    MINOR(1, "Minor"),
    MAJOR(2, "Major"),
    SEVERE(3, "Severe");

    companion object {
        fun ofPoints(p: Int) = entries.first { it.points == p }
    }
}

data class Strike(val id: String, val by: String, val level: StrikeLevel, val reason: String, val at: Long) {
    fun write(w: BinWriter) { w.string(id).string(by).byte(level.points).string(reason).long(at) }

    companion object {
        fun read(r: BinReader) = Strike(r.string(), r.string(), StrikeLevel.ofPoints(r.byte()), r.string(), r.long())
    }
}

data class Member(
    val identity: PublicIdentity,
    val displayName: String,
    val role: Role,
    val endpoints: List<String>,
    val status: MemberStatus = MemberStatus.ACTIVE,
    /** Who invited them (Squeaker id), for invitations. */
    val invitedBy: String? = null,
    val strikes: List<Strike> = emptyList(),
) {
    val id get() = identity.id
    val strikePoints: Int get() = strikes.sumOf { it.level.points }
    val isActive get() = status == MemberStatus.ACTIVE

    fun write(w: BinWriter) {
        identity.write(w)
        w.string(displayName).byte(role.ordinal).strings(endpoints).byte(status.ordinal).nullableString(invitedBy)
        w.list(strikes) { it.write(this) }
    }

    companion object {
        fun read(r: BinReader) = Member(
            PublicIdentity.read(r), r.string(), Role.entries[r.byte()], r.strings(),
            MemberStatus.entries[r.byte()], r.nullableString(), r.list { Strike.read(this) },
        )
    }
}

/** Someone banned from a community: removed, and refused if anyone invites them again (until the owner unbans). */
data class Ban(val identity: PublicIdentity, val displayName: String, val by: String, val reason: String, val at: Long) {
    val id get() = identity.id

    fun write(w: BinWriter) { identity.write(w); w.string(displayName).string(by).string(reason).long(at) }

    companion object {
        fun read(r: BinReader) = Ban(PublicIdentity.read(r), r.string(), r.string(), r.string(), r.long())
    }
}

/**
 * One version of a community: settings, members (with roles, invitations and strikes) and bans.
 *
 * Every change makes a new version, numbered one higher and signed by the member who made it.
 * Members keep the whole chain of versions and check each step with [Governance.check]: a version
 * only counts if its signer was allowed to make that change under the previous version. So nobody
 * (not even someone relaying the update) can promote themselves or remove the owner.
 */
data class CommunityDescriptor(
    val id: String,
    val name: String,
    val description: String,
    val version: Long,
    val members: List<Member>,
    val banned: List<Ban>,
    val channels: List<String>,
    val createdAt: Long,
    /** Who made (and signed) this version. */
    val signer: PublicIdentity,
    val signature: ByteArray = ByteArray(0),
) {
    fun body(): ByteArray = encodeBytes {
        string("squeak-community-v2"); string(id); string(name); string(description); long(version)
        list(members) { it.write(this) }; list(banned) { it.write(this) }; strings(channels); long(createdAt)
        signer.write(this)
    }

    /** Only the signature. Whether the signer was ALLOWED to make this version is [Governance.check]. */
    fun isSignatureValid(): Boolean = signer.verify(body(), signature)

    val owner: PublicIdentity get() = members.first { it.role == Role.OWNER }.identity
    val ownerOrNull: Member? get() = members.firstOrNull { it.role == Role.OWNER }

    fun member(id: String): Member? = members.firstOrNull { it.id == id }

    /** Accepted members only: they get sender keys, posts and files. */
    fun active(id: String): Member? = members.firstOrNull { it.id == id && it.isActive }
    val activeMembers: List<Member> get() = members.filter { it.isActive }

    fun isBanned(id: String) = banned.any { it.id == id }

    fun sign(me: app.squeaker.core.crypto.Identity): CommunityDescriptor {
        val unsigned = copy(signer = me.public, signature = ByteArray(0))
        return unsigned.copy(signature = me.sign(unsigned.body()))
    }

    fun encode(): ByteArray = encodeBytes { bytes(body()); bytes(signature) }

    /** Short fingerprint, used to break ties between two different versions with the same number. */
    val hash: String by lazy { Crypto.hex(Crypto.sha256(encode())) }

    override fun equals(other: Any?) = other is CommunityDescriptor && encode().contentEquals(other.encode())
    override fun hashCode() = hash.hashCode()

    companion object {
        /** @throws IllegalArgumentException for unknown or older formats (beta 1 communities can't be read). */
        fun decode(b: ByteArray): CommunityDescriptor {
            val outer = BinReader(b)
            val body = outer.bytes()
            val sig = outer.bytes()
            val r = BinReader(body)
            require(r.string() == "squeak-community-v2") { "Unsupported community format" }
            return CommunityDescriptor(
                id = r.string(), name = r.string(), description = r.string(), version = r.long(),
                members = r.list { Member.read(this) }, banned = r.list { Ban.read(this) }, channels = r.strings(),
                createdAt = r.long(), signer = PublicIdentity.read(r), signature = sig,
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
