package app.squeaker.core.net

import app.squeaker.core.crypto.ContactCard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.SocketTimeoutException

/**
 * Optional (off by default) discovery of other Squeaker users on the same Wi-Fi / LAN, by
 * multicasting your signed contact card. Nobody outside the local network sees it,
 * and cards are verified before use, so they cannot be forged.
 */
class LanDiscovery(
    private val scope: CoroutineScope,
    private val myCard: () -> ContactCard,
    private val onPeer: (ContactCard, String) -> Unit,
) {
    private var job: Job? = null

    fun start() {
        if (job != null) return
        job = scope.launch(Dispatchers.IO) {
            val group = InetAddress.getByName(GROUP)
            MulticastSocket(PORT).use { socket ->
                socket.soTimeout = 1000
                runCatching { socket.joinGroup(InetSocketAddress(group, PORT), null) }
                var lastBeacon = 0L
                val buf = ByteArray(8192)
                while (isActive) {
                    val now = System.currentTimeMillis()
                    if (now - lastBeacon > BEACON_MS) {
                        val data = myCard().toBytes()
                        runCatching { socket.send(DatagramPacket(data, data.size, group, PORT)) }
                        lastBeacon = now
                    }
                    try {
                        val packet = DatagramPacket(buf, buf.size)
                        socket.receive(packet)
                        val card = runCatching { ContactCard.fromBytes(packet.data.copyOf(packet.length)) }.getOrNull()
                        if (card != null) onPeer(card, packet.address.hostAddress)
                    } catch (e: SocketTimeoutException) {
                        // just loop
                    }
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    private companion object {
        const val GROUP = "239.255.42.99"
        const val PORT = 47801
        const val BEACON_MS = 5000L
    }
}
