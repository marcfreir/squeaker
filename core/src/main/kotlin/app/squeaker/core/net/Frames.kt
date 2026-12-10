package app.squeaker.core.net

import app.squeaker.core.codec.BinReader
import app.squeaker.core.codec.BinWriter
import app.squeaker.core.codec.CodecException
import app.squeaker.core.model.DeliveryState
import app.squeaker.core.model.FileManifest
import app.squeaker.core.model.Presence

/** Everything two peers can say to each other once the secure channel is up. */
sealed class Frame {
    /**
     * Who we are and where to reach us. [client] ("Squeaker 1.0.0-beta.2") and [features] were added in
     * 1.0.0-beta.2 at the end of the frame, where older apps simply don't read them.
     */
    data class Profile(
        val displayName: String,
        val presence: Presence,
        val personalMessage: String,
        val endpoints: List<String>,
        val client: String = "",
        val features: List<String> = emptyList(),
    ) : Frame()
    data class Text(val id: String, val timestamp: Long, val body: String) : Frame()
    data class Ack(val messageId: String, val state: DeliveryState) : Frame()
    data class Typing(val active: Boolean) : Frame()

    /** MSN Messenger's Nudge: shakes the other person's chat window and plays a buzz. */
    data class Nudge(val id: String, val timestamp: Long) : Frame()

    data class FileOffer(val messageId: String, val timestamp: Long, val manifest: FileManifest) : Frame()
    data class FileDecline(val fileId: String) : Frame()
    data class ChunkRequest(val fileId: String, val index: Int) : Frame()
    class ChunkData(val fileId: String, val index: Int, val data: ByteArray) : Frame()
    data class ChunkUnavailable(val fileId: String, val index: Int) : Frame()

    /** "I have (some of) this file" — lets downloaders pull pieces from several peers at once. */
    data class Have(val fileId: String, val complete: Boolean) : Frame()
    data class WhoHas(val fileId: String) : Frame()

    data class CommunityUpdate(val descriptor: ByteArray) : Frame()
    /** "Send me this community's versions from [fromVersion] on" (we missed some, or we're new). */
    data class CommunityChainRequest(val communityId: String, val fromVersion: Long) : Frame()
    /** Consecutive community versions, oldest first. */
    class CommunityChain(val communityId: String, val versions: List<ByteArray>) : Frame()
    data class SenderKey(val communityId: String, val chain: ByteArray) : Frame()
    data class GroupPost(val envelope: ByteArray) : Frame()

    /** Gossip sync: "here are the post ids I know", so the other side sends what we are missing. */
    data class SyncRequest(val communityId: String, val knownIds: List<String>) : Frame()

    /** "Delete for everyone": the author asks the other side to remove these messages. */
    data class DeleteMessages(val messageIds: List<String>) : Frame()

    /** Profile picture: "my picture is now [hash]" ("" = none). Peers that don't have it ask with [AvatarRequest]. */
    data class AvatarInfo(val hash: String) : Frame()
    data class AvatarRequest(val hash: String) : Frame()
    class AvatarData(val image: ByteArray) : Frame()

    /** "I'm connected, but you're not my contact yet: I still have to accept you." */
    data object RequestPending : Frame()

    /** A frame from a newer version that we don't understand: ignored instead of dropping the link. */
    data class Unknown(val tag: Int) : Frame()

    data object Ping : Frame()
    data object Pong : Frame()

    fun encode(): ByteArray {
        val w = BinWriter()
        when (this) {
            is Profile -> w.byte(1).string(displayName).byte(presence.ordinal).string(personalMessage).strings(endpoints).string(client).strings(features)
            is Text -> w.byte(2).string(id).long(timestamp).string(body)
            is Ack -> w.byte(3).string(messageId).byte(state.ordinal)
            is Typing -> w.byte(4).bool(active)
            is Nudge -> w.byte(5).string(id).long(timestamp)
            is FileOffer -> w.byte(6).string(messageId).long(timestamp).bytes(manifest.encode())
            is FileDecline -> w.byte(7).string(fileId)
            is ChunkRequest -> w.byte(8).string(fileId).int(index)
            is ChunkData -> w.byte(9).string(fileId).int(index).bytes(data)
            is ChunkUnavailable -> w.byte(10).string(fileId).int(index)
            is Have -> w.byte(11).string(fileId).bool(complete)
            is WhoHas -> w.byte(12).string(fileId)
            is CommunityUpdate -> w.byte(13).bytes(descriptor)
            is SenderKey -> w.byte(14).string(communityId).bytes(chain)
            is GroupPost -> w.byte(15).bytes(envelope)
            is SyncRequest -> w.byte(16).string(communityId).strings(knownIds)
            is DeleteMessages -> w.byte(19).strings(messageIds)
            is CommunityChainRequest -> w.byte(20).string(communityId).long(fromVersion)
            is CommunityChain -> w.byte(21).string(communityId).list(versions) { bytes(it) }
            is AvatarInfo -> w.byte(22).string(hash)
            is AvatarRequest -> w.byte(23).string(hash)
            is AvatarData -> w.byte(24).bytes(image)
            RequestPending -> w.byte(25)
            is Unknown -> error("Unknown frames can't be sent")
            Ping -> w.byte(17)
            Pong -> w.byte(18)
        }
        return w.toByteArray()
    }

    companion object {
        fun decode(b: ByteArray): Frame {
            val r = BinReader(b)
            return when (val tag = r.byte()) {
                1 -> {
                    val base = Profile(r.string(), Presence.entries[r.byte()], r.string(), r.strings())
                    if (r.remaining > 0) base.copy(client = r.string(), features = r.strings().take(64)) else base
                }
                2 -> Text(r.string(), r.long(), r.string())
                3 -> Ack(r.string(), DeliveryState.entries[r.byte()])
                4 -> Typing(r.bool())
                5 -> Nudge(r.string(), r.long())
                6 -> FileOffer(r.string(), r.long(), FileManifest.decode(r.bytes()))
                7 -> FileDecline(r.string())
                8 -> ChunkRequest(r.string(), r.int())
                9 -> ChunkData(r.string(), r.int(), r.bytes())
                10 -> ChunkUnavailable(r.string(), r.int())
                11 -> Have(r.string(), r.bool())
                12 -> WhoHas(r.string())
                13 -> CommunityUpdate(r.bytes())
                14 -> SenderKey(r.string(), r.bytes())
                15 -> GroupPost(r.bytes())
                16 -> SyncRequest(r.string(), r.strings())
                17 -> Ping
                18 -> Pong
                19 -> DeleteMessages(r.strings().take(500))
                20 -> CommunityChainRequest(r.string(), r.long())
                21 -> CommunityChain(r.string(), r.list { bytes() }.take(10_000))
                22 -> AvatarInfo(r.string())
                23 -> AvatarRequest(r.string())
                24 -> AvatarData(r.bytes())
                25 -> RequestPending
                else -> Unknown(tag)
            }
        }
    }
}
