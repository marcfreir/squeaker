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
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * One live, encrypted link to a peer.
 *
 * Writing happens on the connection's own writer thread, fed by a small queue. That way the
 * thread that reads frames never blocks on a write. Before, two people sending each other big
 * files at the same time could both block writing while neither read, and the link froze.
 */
class PeerConnection(val channel: SecureChannel, val outbound: Boolean) {
    val peer: PublicIdentity get() = channel.peer
    val createdAt = System.currentTimeMillis()

    @Volatile var isOpen = true
        private set
    @Volatile var lastSeen = System.currentTimeMillis()

    /** When the frame being written right now started (0 = idle). A watchdog closes links stuck here. */
    @Volatile var writingSince = 0L
        private set

    /** Traffic on this link, for the console. */
    val bytesIn = AtomicLong()
    val bytesOut = AtomicLong()
    val framesIn = AtomicLong()
    val framesOut = AtomicLong()
    @Volatile var pingSentAt = 0L
    /** Round trip of the last answered ping, in ms (-1 = none yet). */
    @Volatile var rttMs = -1L
    @Volatile var lastPongAt = 0L

    /** Sends a ping; the answer updates [rttMs]. */
    fun ping(): Boolean {
        pingSentAt = System.currentTimeMillis()
        return send(Frame.Ping)
    }

    private val queue = LinkedBlockingQueue<ByteArray>(QUEUE_FRAMES)
    private val writer = thread(name = "squeak-writer-${NetLog.short(peer.id)}", isDaemon = true) { writeLoop() }

    /** Queues a frame. Returns false if the link is closed or hopelessly backed up. */
    fun send(frame: Frame): Boolean {
        if (!isOpen) return false
        val bytes = frame.encode()
        bytesOut.addAndGet(bytes.size.toLong())
        framesOut.incrementAndGet()
        if (NetLog.trace) NetLog.show("→ ${NetLog.who(peer.id)}  ${frame.javaClass.simpleName}  ${bytes.size} B")
        val queued = try {
            queue.offer(bytes, QUEUE_WAIT_MS, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            false
        }
        if (!queued) close("send queue full for ${QUEUE_WAIT_MS / 1000}s")
        return queued && isOpen
    }

    private fun writeLoop() {
        try {
            while (isOpen) {
                val bytes = queue.poll(1, TimeUnit.SECONDS) ?: continue
                writingSince = System.currentTimeMillis()
                channel.send(bytes)
                writingSince = 0
            }
        } catch (e: InterruptedException) {
            // closing
        } catch (e: IOException) {
            close("write failed: ${e.message}")
        }
    }

    fun close(reason: String = "closed") {
        if (!isOpen) return
        isOpen = false
        NetLog.log("link ${NetLog.short(peer.id)} closed (${if (outbound) "out" else "in"}): $reason")
        channel.close()
        writer.interrupt()
        queue.clear()
    }

    private companion object {
        const val QUEUE_FRAMES = 64
        const val QUEUE_WAIT_MS = 10_000L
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
    private val dialing = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var server: ServerSocket? = null
    @Volatile private var stopped = false

    /** Binds the listening port (throws if it's taken, so the app can say so), then keeps it alive. */
    fun start() {
        val first = openServer()
        server = first
        scope.launch(Dispatchers.IO) { acceptLoop(first) }
        scope.launch(Dispatchers.IO) { keepAlive() }
    }

    private fun openServer(): ServerSocket = ServerSocket().apply {
        reuseAddress = true
        bind(InetSocketAddress(port))
    }

    /** Accepts connections. If the listening socket ever dies, it is reopened instead of giving up. */
    private suspend fun acceptLoop(first: ServerSocket) {
        var ss: ServerSocket? = first
        while (scope.isActive && !stopped) {
            val current = ss ?: try {
                openServer().also { server = it; NetLog.log("listening socket reopened on port $port") }
            } catch (e: IOException) {
                NetLog.log("can't reopen port $port: ${e.message}")
                delay(5_000)
                continue
            }
            while (scope.isActive && !current.isClosed) {
                val socket = try {
                    current.accept()
                } catch (e: IOException) {
                    if (!stopped) NetLog.log("accept failed: ${e.message}")
                    break
                }
                scope.launch(Dispatchers.IO) { handleIncoming(socket) }
            }
            runCatching { current.close() }
            ss = null
            if (!stopped) delay(1_000)
        }
    }

    val isListening: Boolean get() = server?.isClosed == false

    /** All open links, for the console. */
    fun connections(): List<PeerConnection> = connections.values.filter { it.isOpen }

    /**
     * Network interfaces and what we do with each, for the console: "eth0  192.168.0.12  used",
     * "docker0  172.17.0.1  skipped (exists only inside this computer)".
     */
    fun describeInterfaces(): List<String> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().sortedBy { it.name }.flatMap { ni ->
            val why = when {
                !ni.isUp -> "skipped (down)"
                ni.isLoopback -> "skipped (this computer only)"
                ni.isVirtual || LOCAL_ONLY.any { ni.name.startsWith(it) } -> "skipped (exists only inside this computer)"
                else -> "used"
            }
            ni.inetAddresses.toList().filter { it is java.net.Inet4Address }.map { "${ni.name.padEnd(12)} ${it.hostAddress.padEnd(16)} $why" }
        }
    }.getOrDefault(listOf("Couldn't read the network interfaces"))

    /**
     * Can we open a TCP connection to [host]:[port]? Tells "Squeaker isn't reachable there" (timeout:
     * usually a firewall or a network that blocks computer-to-computer traffic) from "nothing listens"
     * (refused: app closed, or another port).
     */
    fun probe(host: String, port: Int, timeoutMs: Int = 4000): String {
        val t0 = System.currentTimeMillis()
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress(host, port), timeoutMs)
                "open: connected to $host:$port in ${System.currentTimeMillis() - t0} ms"
            }
        } catch (e: java.net.ConnectException) {
            "refused: $host answered, but nothing is listening on port $port (is Squeaker running there? same port?)"
        } catch (e: java.net.SocketTimeoutException) {
            "timed out after ${timeoutMs / 1000}s: no answer from $host:$port (wrong address, computer off, or a firewall/network blocking it)"
        } catch (e: java.net.UnknownHostException) {
            "unknown host: $host"
        } catch (e: Exception) {
            "failed: ${e.javaClass.simpleName} ${e.message ?: ""}"
        }
    }

    fun stop() {
        stopped = true
        runCatching { server?.close() }
        connections.values.forEach { it.close("app closing") }
        connections.clear()
    }

    fun connection(peerId: String): PeerConnection? = connections[peerId]?.takeIf { it.isOpen }
    fun connectedPeers(): Set<String> = connections.filterValues { it.isOpen }.keys.toSet()
    fun isConnected(peerId: String) = connection(peerId) != null

    fun send(peerId: String, frame: Frame): Boolean = connection(peerId)?.send(frame) ?: false

    /** Tries each endpoint ("host:port") until one answers as [expected]. One attempt per peer at a time. */
    suspend fun connect(expected: PublicIdentity, endpoints: List<String>): PeerConnection? = withContext(Dispatchers.IO) {
        connection(expected.id)?.let { return@withContext it }
        if (!dialing.add(expected.id)) return@withContext null
        try {
            val mine = ownAddresses().map { "$it:$port" }.toSet()
            for (ep in endpoints) {
                val host = ep.substringBeforeLast(':')
                val port = ep.substringAfterLast(':').toIntOrNull() ?: continue
                // One of our own addresses (e.g. both computers have Docker's 172.17.0.1): we'd only reach ourselves.
                if (ep in mine || host.startsWith("127.")) continue
                val socket = Socket()
                try {
                    socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                    prepare(socket)
                    val channel = SecureChannel.initiate(socket, identity, expected)
                    val conn = PeerConnection(channel, outbound = true)
                    NetLog.log("dialed ${NetLog.short(expected.id)} at $ep")
                    if (register(conn)) {
                        scope.launch(Dispatchers.IO) { readLoop(conn) }
                        return@withContext conn
                    }
                    return@withContext connection(expected.id)
                } catch (e: Exception) {
                    runCatching { socket.close() }
                    NetLog.log("dial ${NetLog.short(expected.id)} at $ep failed: ${e.javaClass.simpleName} ${e.message ?: ""}")
                }
            }
            null
        } finally {
            dialing.remove(expected.id)
        }
    }

    private fun prepare(socket: Socket) {
        socket.tcpNoDelay = true
        socket.keepAlive = true // the OS also notices dead links, as a second line of defense
    }

    private fun handleIncoming(socket: Socket) {
        try {
            prepare(socket)
            val channel = SecureChannel.accept(socket, identity)
            val conn = PeerConnection(channel, outbound = false)
            NetLog.log("accepted ${NetLog.short(conn.peer.id)} from ${socket.inetAddress.hostAddress}")
            if (register(conn)) readLoop(conn)
        } catch (e: Exception) {
            runCatching { socket.close() }
            NetLog.log("incoming from ${socket.inetAddress?.hostAddress} failed: ${e.javaClass.simpleName} ${e.message ?: ""}")
        }
    }

    /**
     * Keeps one link per peer.
     *
     * - If both sides dialed each other at the same moment (two fresh links in opposite directions),
     *   both keep the one started by the peer with the smaller id, so they always agree.
     * - Otherwise the NEW link wins. An older link is most likely dead: the other app restarted, or the
     *   computer slept or changed network without either side noticing yet. Keeping the old one used to
     *   lock people out: both appeared offline and messages stayed queued.
     */
    private fun register(conn: PeerConnection): Boolean {
        val peerId = conn.peer.id
        if (peerId == identity.id) { conn.close("that's me"); return false }
        synchronized(connections) {
            val existing = connections[peerId]
            if (existing != null && existing.isOpen) {
                val simultaneous = existing.outbound != conn.outbound &&
                    conn.createdAt - existing.createdAt < SIMULTANEOUS_WINDOW_MS
                if (simultaneous) {
                    val preferredIsMine = identity.id < peerId
                    if (conn.outbound == preferredIsMine) {
                        existing.close("simultaneous dial, keeping the other link")
                    } else {
                        conn.close("simultaneous dial, keeping the other link")
                        return false
                    }
                } else {
                    existing.close("replaced by a newer link")
                }
            }
            connections[peerId] = conn
        }
        listener.onConnected(conn)
        return true
    }

    private fun readLoop(conn: PeerConnection) {
        var reason = "closed"
        try {
            while (conn.isOpen) {
                val raw = conn.channel.receive()
                val frame = Frame.decode(raw)
                conn.lastSeen = System.currentTimeMillis()
                conn.bytesIn.addAndGet(raw.size.toLong())
                conn.framesIn.incrementAndGet()
                if (NetLog.trace) NetLog.show("← ${NetLog.who(conn.peer.id)}  ${frame.javaClass.simpleName}  ${raw.size} B")
                when (frame) {
                    Frame.Ping -> conn.send(Frame.Pong)
                    Frame.Pong -> {
                        conn.lastPongAt = conn.lastSeen
                        if (conn.pingSentAt > 0) conn.rttMs = conn.lastSeen - conn.pingSentAt
                    }
                    else -> listener.onFrame(conn, frame)
                }
            }
        } catch (e: Exception) {
            reason = "read: ${e.javaClass.simpleName} ${e.message ?: ""}"
        } finally {
            conn.close(reason)
            val removed = connections.remove(conn.peer.id, conn)
            if (removed) listener.onDisconnected(conn)
        }
    }

    /**
     * Pings every link and closes the ones that went quiet or got stuck writing. Pings are queued,
     * never written from here, so one dead link can't freeze this check for everyone else.
     */
    private suspend fun keepAlive() {
        while (scope.isActive) {
            delay(PING_INTERVAL_MS)
            val now = System.currentTimeMillis()
            for (c in connections.values) {
                when {
                    now - c.lastSeen > DEAD_AFTER_MS -> c.close("no reply for ${(now - c.lastSeen) / 1000}s")
                    c.writingSince != 0L && now - c.writingSince > STUCK_WRITE_MS -> c.close("write stuck")
                    else -> scope.launch(Dispatchers.IO) { c.ping() }
                }
            }
        }
    }

    /** Every address of this computer, bridges included. */
    private fun ownAddresses(): List<String> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }.mapNotNull { it.hostAddress }
    }.getOrDefault(emptyList())

    /**
     * Our addresses that other computers might reach: real network cards and VPNs (Tailscale, WireGuard),
     * not the bridges that Docker, virtual machines and containers create, which exist only inside this computer.
     */
    fun localEndpoints(): List<String> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.isVirtual && LOCAL_ONLY.none { p -> it.name.startsWith(p) } }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .map { "${it.hostAddress}:$port" }
            .sorted()
    }.getOrDefault(emptyList())

    companion object {
        const val PING_INTERVAL_MS = 15_000L
        const val DEAD_AFTER_MS = 50_000L
        const val STUCK_WRITE_MS = 20_000L
        const val CONNECT_TIMEOUT_MS = 4_000
        const val SIMULTANEOUS_WINDOW_MS = 10_000L
        private val LOCAL_ONLY = listOf("docker", "br-", "veth", "virbr", "vboxnet", "vmnet", "lxc", "lxd", "podman", "cni", "flannel", "kube")
    }
}
