package app.squeaker.core.console

import app.squeaker.core.MessengerService
import app.squeaker.core.NudgeResult
import app.squeaker.core.model.Contact
import app.squeaker.core.model.TransferStatus
import app.squeaker.core.net.NetLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * The commands behind the in-app console. [run] answers right away with lines to print; slower
 * results (ping, probe, connect) arrive later on [NetLog.feed], like everything else the console shows.
 * Nothing here can read message contents.
 */
class Console(private val svc: MessengerService) {

    data class Command(val name: String, val usage: String, val help: String)

    val commands = listOf(
        Command("help", "help", "This list"),
        Command("status", "status", "Who you are, your port and addresses, and what's connected"),
        Command("peers", "peers", "Your contacts: connected or not, last seen, app version, addresses"),
        Command("ping", "ping <name>", "Round-trip time to a connected contact"),
        Command("connect", "connect <name>", "Dial a contact now, at every address Squeaker knows"),
        Command("reconnect", "reconnect", "Try everyone who isn't connected"),
        Command("probe", "probe <address>[:port]", "Test whether a computer accepts connections (run it from the other computer too)"),
        Command("addrs", "addrs", "Your network interfaces, and which ones go in your invite code"),
        Command("traffic", "traffic", "Bytes and frames sent and received on each open connection"),
        Command("trace", "trace on|off", "Show every frame sent and received (type and size only)"),
        Command("transfers", "transfers", "File transfers and their progress"),
        Command("requests", "requests", "People waiting for you to accept them"),
        Command("accept", "accept <name>", "Accept a contact request"),
        Command("decline", "decline <name>", "Decline a contact request"),
        Command("nudge", "nudge <name>", "Send a Nudge"),
        Command("invite", "invite [new]", "Show your invite code (\"new\" makes a fresh one)"),
        Command("report", "report", "The full connection report (same as in Settings)"),
        Command("log", "log [lines]", "The latest connection events (default 30)"),
        Command("clear", "clear", "Clear the console"),
    )

    init {
        watchTransfers()
    }

    /** Runs one command line. */
    fun run(line: String): List<String> {
        val parts = line.trim().split(Regex("\\s+"), limit = 2)
        val cmd = parts[0].lowercase()
        val arg = parts.getOrNull(1)?.trim().orEmpty()
        return try {
            when (cmd) {
                "", "clear" -> emptyList()
                "help", "?" -> commands.map { "  ${it.usage.padEnd(24)} ${it.help}" }
                "status" -> status()
                "peers", "contacts" -> peers()
                "ping" -> ping(arg)
                "connect", "dial" -> connect(arg)
                "reconnect" -> { svc.reconnectNow(); listOf("Trying everyone who isn't connected…") }
                "probe" -> probe(arg)
                "addrs", "ip" -> svc.node.describeInterfaces().map { "  $it" } + "  port ${svc.node.port}"
                "traffic" -> traffic()
                "trace" -> trace(arg)
                "transfers" -> transfers()
                "requests" -> svc.contactRequests.value.ifEmpty { null }?.map { "  ${it.displayName} (${NetLog.short(it.id)})" }
                    ?: listOf("No contact requests.")
                "accept" -> request(arg, accept = true)
                "decline" -> request(arg, accept = false)
                "nudge" -> nudge(arg)
                "invite" -> invite(arg)
                "report" -> svc.connectionReport().lines()
                "log" -> NetLog.recent(null, arg.toIntOrNull()?.coerceIn(1, 400) ?: 30)
                else -> listOf("Unknown command \"$cmd\". Type help.")
            }
        } catch (e: Exception) {
            listOf("error: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** Commands starting with [prefix], for Tab completion. */
    fun complete(prefix: String): List<String> = commands.map { it.name }.filter { it.startsWith(prefix.lowercase()) }

    private fun status(): List<String> {
        val me = svc.me.value
        val contacts = svc.contacts.value
        val connected = svc.node.connectedPeers()
        return listOf(
            "  ${me.displayName} (${NetLog.short(svc.myId)})  ${svc.clientName}",
            "  presence: ${me.presence.name.lowercase()}",
            "  listening on port ${svc.node.port}: ${if (svc.node.isListening) "yes" else "NO (another app may be using it)"}",
            "  addresses in your invite code: ${svc.myEndpoints().joinToString().ifEmpty { "none (no network?)" }}",
            "  contacts connected: ${contacts.count { it.id in connected }} of ${contacts.size}",
            "  other connections (community members, requests): ${(connected - contacts.map { it.id }.toSet()).size}",
            "  contact requests: ${svc.contactRequests.value.size}",
            "  frame trace: ${if (NetLog.trace) "on" else "off"}",
        )
    }

    private fun peers(): List<String> {
        val contacts = svc.contacts.value
        if (contacts.isEmpty()) return listOf("No contacts yet. Add someone with their invite code.")
        val now = System.currentTimeMillis()
        return contacts.flatMap { c ->
            val st = svc.status.value[c.id]
            val conn = svc.node.connection(c.id)
            val state = when {
                conn != null && st?.awaitingAcceptance == true -> "CONNECTED, waiting for them to accept you"
                conn != null -> "CONNECTED (${if (conn.outbound) "we dialed" else "they dialed"}, ${(now - conn.createdAt) / 1000}s)"
                st?.lastSeen?.let { it > 0 } == true -> "offline, last seen ${(now - st.lastSeen) / 1000}s ago"
                else -> "offline, not seen since Squeaker started"
            }
            listOf(
                "  ${c.shownName} (${NetLog.short(c.id)})  $state",
                "      app: ${st?.client?.ifEmpty { "older build" } ?: "?"}   addresses: ${svc.knownEndpoints(c.id).joinToString().ifEmpty { "none" }}",
            )
        }
    }

    private fun ping(arg: String): List<String> {
        val c = contact(arg) ?: return notFound(arg)
        val conn = svc.node.connection(c.id) ?: return listOf("${c.shownName} isn't connected. Try: connect ${c.shownName.substringBefore(' ')}")
        val before = conn.lastPongAt
        conn.ping()
        svc.scope.launch(Dispatchers.IO) {
            repeat(50) {
                delay(100)
                if (conn.lastPongAt != before) {
                    NetLog.show("pong from ${c.shownName}: ${conn.rttMs} ms")
                    return@launch
                }
            }
            NetLog.show("no pong from ${c.shownName} after 5 s (the link may be dead; Squeaker closes it if it stays silent)")
        }
        return listOf("ping ${c.shownName}…")
    }

    private fun connect(arg: String): List<String> {
        val c = contact(arg) ?: return notFound(arg)
        if (svc.node.isConnected(c.id)) return listOf("Already connected to ${c.shownName}.")
        val endpoints = svc.knownEndpoints(c.id)
        if (!svc.dial(c.id)) return listOf("No address known for ${c.shownName}. Ask them for a new invite code.")
        return listOf("Dialing ${c.shownName} at ${endpoints.joinToString()}… (results appear below)")
    }

    private fun probe(arg: String): List<String> {
        if (arg.isBlank()) return listOf("usage: probe <address>[:port]   e.g. probe 192.168.0.12  or  probe 100.101.102.103:47800")
        val host = if (arg.count { it == ':' } == 1) arg.substringBefore(':') else arg
        val port = if (arg.count { it == ':' } == 1) arg.substringAfter(':').toIntOrNull() ?: return listOf("Bad port") else MessengerService.DEFAULT_PORT
        svc.scope.launch(Dispatchers.IO) { NetLog.show("probe $host:$port → ${svc.node.probe(host, port)}") }
        return listOf("probing $host:$port…")
    }

    private fun traffic(): List<String> {
        val conns = svc.node.connections()
        if (conns.isEmpty()) return listOf("No open connections.")
        return listOf("  ${"peer".padEnd(26)} ${"in".padStart(10)} ${"out".padStart(10)}  frames in/out   rtt") + conns.map { c ->
            "  ${NetLog.who(c.peer.id).take(26).padEnd(26)} ${kb(c.bytesIn.get()).padStart(10)} ${kb(c.bytesOut.get()).padStart(10)}  " +
                "${c.framesIn.get()}/${c.framesOut.get()}".padEnd(14) + " " + (if (c.rttMs >= 0) "${c.rttMs} ms" else "-")
        }
    }

    private fun trace(arg: String): List<String> {
        NetLog.trace = when (arg.lowercase()) {
            "on" -> true
            "off" -> false
            else -> !NetLog.trace
        }
        return listOf("Frame trace ${if (NetLog.trace) "on: every frame sent (→) and received (←) is shown, type and size only" else "off"}")
    }

    private fun transfers(): List<String> {
        val t = svc.transfers.value.values
        if (t.isEmpty()) return listOf("No transfers.")
        return t.map {
            "  ${it.direction.name.lowercase().padEnd(8)} ${it.name.take(32).padEnd(32)} ${"%3d".format((it.fraction * 100).toInt())}%  " +
                "${it.status.name.lowercase()}  ${kb(it.bytesPerSecond)}/s  sources: ${it.sources}"
        }
    }

    private fun request(arg: String, accept: Boolean): List<String> {
        val reqs = svc.contactRequests.value
        val r = reqs.firstOrNull { it.displayName.startsWith(arg, ignoreCase = true) || it.id.startsWith(arg) }
            ?: return listOf(if (reqs.isEmpty()) "No contact requests." else "No request matches \"$arg\". Type requests.")
        if (accept) svc.acceptRequest(r.id) else svc.declineRequest(r.id)
        return listOf(if (accept) "Accepted ${r.displayName}." else "Declined ${r.displayName}.")
    }

    private fun nudge(arg: String): List<String> {
        val c = contact(arg) ?: return notFound(arg)
        return listOf(
            when (svc.sendNudge(c.id)) {
                NudgeResult.SENT -> "Nudge sent to ${c.shownName}."
                NudgeResult.TOO_SOON -> "Too soon: wait a few seconds between Nudges."
                NudgeResult.OFFLINE -> "${c.shownName} isn't connected."
            },
        )
    }

    private fun invite(arg: String): List<String> {
        val card = svc.currentInvite(forceNew = arg.equals("new", ignoreCase = true))
        val left = (card.expiresAt - System.currentTimeMillis()) / 60_000
        return listOf(card.toText(), "  valid for ${left / 60} h ${left % 60} min, addresses: ${card.endpoints.joinToString()}")
    }

    /** Logs when transfers start, finish or fail. */
    private fun watchTransfers() {
        val seen = HashMap<String, TransferStatus>()
        svc.scope.launch {
            svc.transfers.collect { all ->
                for (t in all.values) {
                    if (seen[t.fileId] != t.status) {
                        seen[t.fileId] = t.status
                        NetLog.show("transfer ${t.direction.name.lowercase()}: ${t.name}  ${t.status.name.lowercase()}  (${kb(t.size)})")
                    }
                }
            }
        }
    }

    private fun contact(arg: String): Contact? {
        if (arg.isBlank()) return null
        val all = svc.contacts.value
        return all.firstOrNull { it.shownName.equals(arg, ignoreCase = true) }
            ?: all.firstOrNull { it.shownName.startsWith(arg, ignoreCase = true) }
            ?: all.firstOrNull { it.id.startsWith(arg) }
    }

    private fun notFound(arg: String) =
        listOf(if (arg.isBlank()) "Which contact? e.g. ping jimmy" else "No contact matches \"$arg\". Type peers to see them.")

    private fun kb(bytes: Long): String = when {
        bytes >= 1024 * 1024 -> "%.1f MB".format(bytes / 1048576.0)
        bytes >= 1024 -> "%.1f KB".format(bytes / 1024.0)
        else -> "$bytes B"
    }
}
