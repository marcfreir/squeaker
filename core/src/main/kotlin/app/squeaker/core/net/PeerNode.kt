package app.squeaker.core.net

import app.squeaker.core.crypto.Identity
import app.squeaker.core.crypto.PublicIdentity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

class PeerConnection(val channel: SecureChannel, val outbound: Boolean) {
    val peer: PublicIdentity get() = channel.peer
    @Volatile var isOpen = true
        private set
    @Volatile var lastSeen = System.currentTimeMillis()

    fun send(frame: Frame): Boolean {
        if (!isOpen) return false
        return try {
            channel.send(frame.encode())
            true
        } catch (e: IOException) {
            close()
            false
        }
    }

    fun close() {
        isOpen = false
        channel.close()
    }
}

interface PeerListener {
    fun onConnected(conn: PeerConnection)
    fun onFrame(conn: PeerConnection, frame: Frame)
    fun onDisconnected(conn: PeerConnection)
}

/**
 * The peer-to-peer node: listens for incoming connections and dials out to contacts.
 * There is no server anywhere: each Squeaker instance is both client and server.
 */
class PeerNode(
    private val identity: Identity,
    val port: Int,
    private val scope: CoroutineScope,
    private val listener: PeerListener,
) {
    private val connections = ConcurrentHashMap<String, PeerConnection>()
    private var server: ServerSocket? = null

    fun start() {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(port))
        server = ss
        scope.launch(Dispatchers.IO) {
            while (isActive && !ss.isClosed) {
                val socket = try { ss.accept() } catch (e: IOException) { break }
                launch(Dispatchers.IO) { handleIncoming(socket) }
            }
        }
        scope.launch(Dispatchers.IO) { keepAlive() }
    }

    fun stop() {
        runCatching { server?.close() }
        connections.values.forEach { it.close() }
        connections.clear()
    }

    fun connection(peerId: String): PeerConnection? = connections[peerId]?.takeIf { it.isOpen }
    fun connectedPeers(): Set<String> = connections.filterValues { it.isOpen }.keys.toSet()
    fun isConnected(peerId: String) = connection(peerId) != null

    fun send(peerId: String, frame: Frame): Boolean = connection(peerId)?.send(frame) ?: false

    /** Tries each endpoint ("host:port") until one answers as [expected]. */
    suspend fun connect(expected: PublicIdentity, endpoints: List<String>): PeerConnection? = withContext(Dispatchers.IO) {
        connection(expected.id)?.let { return@withContext it }
        for (ep in endpoints) {
            val host = ep.substringBeforeLast(':')
            val port = ep.substringAfterLast(':').toIntOrNull() ?: continue
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(host, port), 4000)
                socket.tcpNoDelay = true
                val channel = SecureChannel.initiate(socket, identity, expected)
                val conn = PeerConnection(channel, outbound = true)
                if (register(conn)) {
                    scope.launch(Dispatchers.IO) { readLoop(conn) }
                    return@withContext conn
                }
                return@withContext connection(expected.id)
            } catch (e: Exception) {
                runCatching { socket.close() }
            }
        }
        null
    }

    private fun handleIncoming(socket: Socket) {
        try {
            socket.tcpNoDelay = true
            val channel = SecureChannel.accept(socket, identity)
            val conn = PeerConnection(channel, outbound = false)
            if (register(conn)) readLoop(conn)
        } catch (e: Exception) {
            runCatching { socket.close() }
        }
    }

    /**
     * When both sides dial each other at the same moment there are two links. Both sides keep the one
     * started by the peer with the smaller id, so they always agree.
     */
    private fun register(conn: PeerConnection): Boolean {
        val peerId = conn.peer.id
        if (peerId == identity.id) { conn.close(); return false }
        synchronized(connections) {
            val existing = connections[peerId]
            if (existing != null && existing.isOpen) {
                val preferredIsMine = identity.id < peerId
                val newIsPreferred = conn.outbound == preferredIsMine
                if (newIsPreferred && existing.outbound != conn.outbound) {
                    existing.close()
                } else {
                    conn.close()
                    return false
                }
            }
            connections[peerId] = conn
        }
        listener.onConnected(conn)
        return true
    }

    private fun readLoop(conn: PeerConnection) {
        try {
            while (conn.isOpen) {
                val frame = Frame.decode(conn.channel.receive())
                conn.lastSeen = System.currentTimeMillis()
                when (frame) {
                    Frame.Ping -> conn.send(Frame.Pong)
                    Frame.Pong -> Unit
                    else -> listener.onFrame(conn, frame)
                }
            }
        } catch (e: Exception) {
            // connection closed or a bad frame: drop the link
        } finally {
            conn.close()
            val removed = connections.remove(conn.peer.id, conn)
            if (removed) listener.onDisconnected(conn)
        }
    }

    private suspend fun keepAlive() {
        while (scope.isActive) {
            delay(20_000)
            val now = System.currentTimeMillis()
            for (c in connections.values) {
                if (now - c.lastSeen > 60_000) c.close() else c.send(Frame.Ping)
            }
        }
    }

    /** Addresses other people can use to reach us on the local network. */
    fun localEndpoints(): List<String> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.isVirtual }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .map { "${it.hostAddress}:$port" }
    }.getOrDefault(emptyList())
}
