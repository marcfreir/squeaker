package app.squeaker.ui.screens

import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderShared
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PersonRemove
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.squeaker.core.NudgeResult
import app.squeaker.core.model.Presence
import app.squeaker.ui.components.Avatar
import app.squeaker.ui.components.Badge
import app.squeaker.ui.components.Pill
import app.squeaker.ui.components.PresenceDot
import app.squeaker.ui.components.SectionLabel
import app.squeaker.ui.components.SoftIconButton
import app.squeaker.ui.components.SqueakerLogo
import app.squeaker.ui.components.formatTime
import app.squeaker.ui.components.onEnter
import app.squeaker.ui.state.AppController
import app.squeaker.ui.state.ContactUi
import app.squeaker.ui.state.MeUi
import app.squeaker.ui.state.RequestUi
import app.squeaker.ui.theme.SqueakerTheme
import kotlinx.coroutines.delay

@Composable
fun ChatsScreen(
    controller: AppController,
    selectedId: String?,
    onSelect: (String) -> Unit,
    onAddContact: () -> Unit,
    onShowSafety: (String) -> Unit,
    onToast: (String) -> Unit,
) {
    val contacts by controller.contacts.collectAsState()
    val me by controller.me.collectAsState()
    var deleting by remember { mutableStateOf<ContactUi?>(null) }
    Row(Modifier.fillMaxSize()) {
        ContactListPane(me, contacts, selectedId, controller, onSelect, onAddContact, onDelete = { deleting = it }, onToast = onToast)
        val selected = contacts.firstOrNull { it.id == selectedId }
        if (selected != null) {
            ConversationPane(controller, selected, onShowSafety, onToast, onDelete = { deleting = it })
        } else {
            EmptyChat()
        }
    }
    deleting?.let { ct ->
        DeleteContactDialog(ct, onCancel = { deleting = null }) { withHistory ->
            controller.deleteContact(ct.id, withHistory)
            deleting = null
            onToast("${ct.name} was deleted from your contacts")
        }
    }
}

/**
 * Explains, inside the chat, why nothing is happening yet: never connected since start, or connected but
 * not accepted. Messages written meanwhile wait and are delivered automatically.
 */
@Composable
private fun ConnectionHint(contact: ContactUi) {
    val c = SqueakerTheme.colors
    val first = contact.name.substringBefore(' ')
    val text = when {
        contact.awaitingAcceptance ->
            "$first's Squeaker is connected, but $first hasn't accepted you yet. They see your request at the top of their contacts. " +
                "Anything you send now is delivered as soon as they accept."
        contact.presence == Presence.OFFLINE && contact.lastSeen == 0L ->
            "Not connected to $first yet. Only one of you needs to add the other: Squeaker connects as soon as one computer can reach " +
                "the other, and $first then gets a request to accept. If nothing happens within a minute, $first's computer may not accept " +
                "connections (firewall, university or office network): ask $first to add your invite code too, or use Tailscale on both. " +
                "Messages you write now wait and are sent when you connect."
        else -> return
    }
    Row(Modifier.fillMaxWidth().background(c.tint).padding(horizontal = 18.dp, vertical = 10.dp), verticalAlignment = Alignment.Top) {
        Icon(Icons.Rounded.Info, null, tint = c.accent.c600, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Text(text, color = c.text, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun DeleteContactDialog(contact: ContactUi, onCancel: () -> Unit, onDelete: (Boolean) -> Unit) {
    var withHistory by remember(contact.id) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Delete ${contact.name}?") },
        text = {
            Column {
                Text(
                    "They're removed from your contacts on this computer. They aren't told. " +
                        "If they still have you and connect again, they'll show up as a contact request, which you can decline.",
                )
                Spacer(Modifier.height(10.dp))
                Row(Modifier.clickable { withHistory = !withHistory }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(withHistory, onCheckedChange = { withHistory = it })
                    Text("Also delete our chat history", style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = { TextButton(onClick = { onDelete(withHistory) }) { Text("Delete contact", color = Color(0xFFDC2626)) } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}

@Composable
private fun ContactListPane(
    me: MeUi,
    contacts: List<ContactUi>,
    selectedId: String?,
    controller: AppController,
    onSelect: (String) -> Unit,
    onAddContact: () -> Unit,
    onDelete: (ContactUi) -> Unit,
    onToast: (String) -> Unit,
) {
    val c = SqueakerTheme.colors
    val requests by controller.requests.collectAsState()
    var query by remember { mutableStateOf("") }
    val filtered = contacts.filter { query.isBlank() || it.name.contains(query, ignoreCase = true) }
    val online = filtered.filter { it.presence != Presence.OFFLINE }
    val offline = filtered.filter { it.presence == Presence.OFFLINE }

    Column(Modifier.width(330.dp).fillMaxHeight().background(c.surface)) {
        MyProfileHeader(me, controller)
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(c.surfaceAlt).padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Search, null, tint = c.textMuted, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Box {
                    if (query.isEmpty()) Text("Search contacts", color = c.textMuted, style = MaterialTheme.typography.bodyMedium)
                    BasicTextField(query, { query = it }, singleLine = true, textStyle = MaterialTheme.typography.bodyMedium.copy(color = c.text), cursorBrush = SolidColor(c.primary))
                }
            }
            Spacer(Modifier.width(8.dp))
            SoftIconButton(Icons.Rounded.PersonAdd, "Add contact", background = c.tint, tint = c.accent.c600, onClick = onAddContact)
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 16.dp)) {
            if (requests.isNotEmpty()) {
                item { GroupHeader("Wants to add you", requests.size) }
                items(requests, key = { "req-" + it.id }) { r ->
                    RequestRow(r, onAccept = {
                        controller.acceptRequest(r.id)
                        onSelect(r.id)
                        onToast("${r.name} added. Connecting…")
                    }, onDecline = { controller.declineRequest(r.id) })
                }
            }
            item { GroupHeader("Online", online.size) }
            items(online, key = { it.id }) { ct -> ContactRowWithMenu(ct, ct.id == selectedId, { onSelect(ct.id) }, { onDelete(ct) }) }
            item { GroupHeader("Offline", offline.size) }
            items(offline, key = { it.id }) { ct -> ContactRowWithMenu(ct, ct.id == selectedId, { onSelect(ct.id) }, { onDelete(ct) }) }
        }
    }
}

@Composable
private fun MyProfileHeader(me: MeUi, controller: AppController) {
    val c = SqueakerTheme.colors
    var menu by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var draft by remember(me.personalMessage) { mutableStateOf(me.personalMessage) }
    Column(Modifier.fillMaxWidth().background(c.heroBrush).padding(start = 18.dp, end = 18.dp, top = 20.dp, bottom = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.clip(RoundedCornerShape(50)).border(2.dp, Color.White.copy(alpha = 0.6f), RoundedCornerShape(50)).padding(2.dp)) {
                Avatar(me.name, 46.dp, me.presence, seed = me.id)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(me.name, color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Box {
                    Row(
                        Modifier.clip(RoundedCornerShape(8.dp)).clickable { menu = true }.padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PresenceDot(me.presence, 8.dp)
                        Spacer(Modifier.width(6.dp))
                        Text("(${me.presence.label})", color = Color.White.copy(alpha = 0.9f), style = MaterialTheme.typography.bodySmall)
                        Icon(Icons.Rounded.ExpandMore, null, tint = Color.White.copy(alpha = 0.9f), modifier = Modifier.size(16.dp))
                    }
                    DropdownMenu(menu, onDismissRequest = { menu = false }) {
                        Presence.entries.filter { it != Presence.OFFLINE }.forEach { p ->
                            DropdownMenuItem(
                                text = { Text(p.label) },
                                leadingIcon = { PresenceDot(p, 10.dp) },
                                onClick = { controller.setPresence(p); menu = false },
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Box(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.16f))
                .clickable { editing = true }.padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            if (editing) {
                BasicTextField(
                    draft, { draft = it.take(140) }, singleLine = true,
                    textStyle = MaterialTheme.typography.bodySmall.copy(color = Color.White),
                    cursorBrush = SolidColor(Color.White),
                    modifier = Modifier.fillMaxWidth().onEnter { controller.setPersonalMessage(draft); editing = false },
                )
            } else {
                Text(
                    me.personalMessage.ifEmpty { "<Type a personal message>" }, color = Color.White.copy(alpha = 0.92f),
                    style = MaterialTheme.typography.bodySmall, fontStyle = FontStyle.Italic, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ContactRowWithMenu(contact: ContactUi, selected: Boolean, onClick: () -> Unit, onDelete: () -> Unit) {
    ContextMenuArea(items = {
        listOf(
            ContextMenuItem("Open chat", onClick),
            ContextMenuItem("Delete contact…", onDelete),
        )
    }) {
        ContactRow(contact, selected, onClick)
    }
}

@Composable
private fun RequestRow(r: RequestUi, onAccept: () -> Unit, onDecline: () -> Unit) {
    val c = SqueakerTheme.colors
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp).clip(RoundedCornerShape(14.dp))
            .background(c.tint).padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(r.name, 40.dp, seed = r.id)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(r.name, color = c.text, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("wants to be your contact", color = c.textMuted, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (r.sameNameAs != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                "You already have a ${r.sameNameAs}. If they reinstalled Squeaker, this is their new profile: accept it and delete the old contact.",
                color = c.accent.c700, style = MaterialTheme.typography.bodySmall,
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GhostButton("Decline", Modifier.weight(1f), onClick = onDecline)
            PrimaryButton("Accept", Modifier.weight(1f), onClick = onAccept)
        }
    }
}

@Composable
private fun GroupHeader(label: String, count: Int) {
    SectionLabel("$label ($count)", Modifier.padding(start = 20.dp, top = 14.dp, bottom = 6.dp))
}

@Composable
private fun ContactRow(contact: ContactUi, selected: Boolean, onClick: () -> Unit) {
    val c = SqueakerTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp).clip(RoundedCornerShape(14.dp))
            .background(if (selected) c.tint else Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(contact.name, 44.dp, contact.presence, seed = contact.id)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    contact.name, color = if (contact.presence == Presence.OFFLINE) c.textMuted else c.text,
                    style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                )
                if (contact.verified) {
                    Spacer(Modifier.width(4.dp))
                    Icon(Icons.Rounded.Verified, "Verified", tint = c.accent.c500, modifier = Modifier.size(14.dp))
                }
                Spacer(Modifier.weight(1f))
                Text(formatTime(contact.lastTime), color = c.textMuted, style = MaterialTheme.typography.labelSmall)
            }
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                val sub = when {
                    contact.typing -> "typing…"
                    contact.personalMessage.isNotBlank() -> contact.personalMessage
                    else -> contact.lastMessage
                }
                Text(
                    sub, color = if (contact.typing) c.accent.c600 else c.textMuted, style = MaterialTheme.typography.bodySmall,
                    fontStyle = if (contact.personalMessage.isNotBlank() && !contact.typing) FontStyle.Italic else FontStyle.Normal,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                Badge(contact.unread)
            }
        }
    }
}

@Composable
private fun ConversationPane(controller: AppController, contact: ContactUi, onShowSafety: (String) -> Unit, onToast: (String) -> Unit, onDelete: (ContactUi) -> Unit) {
    val c = SqueakerTheme.colors
    val messages by controller.messages(contact.id).collectAsState()
    val typingFlow = remember(contact.id) { controller.typing(contact.id) }
    val typing by typingFlow.collectAsState()
    var cooldown by remember(contact.id) { mutableStateOf(false) }

    LaunchedEffect(contact.id, messages.size) { controller.markRead(contact.id) }
    LaunchedEffect(cooldown) { if (cooldown) { delay(10_000); cooldown = false } }

    Column(Modifier.fillMaxSize().background(c.background)) {
        // header
        Row(
            Modifier.fillMaxWidth().background(c.surface).padding(horizontal = 24.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Avatar(contact.name, 46.dp, contact.presence, seed = contact.id)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(contact.name, color = c.text, style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (contact.awaitingAcceptance) "(connected, waiting for them to accept you)" else "(${contact.presence.label})",
                        color = c.textMuted, style = MaterialTheme.typography.bodyMedium,
                    )
                    if (contact.presence == Presence.OFFLINE && contact.lastSeen > 0) {
                        Spacer(Modifier.width(6.dp))
                        Text("· last seen ${app.squeaker.ui.components.formatAgo(contact.lastSeen)}", color = c.textMuted, style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (contact.personalMessage.isNotBlank()) {
                    Text(contact.personalMessage, color = c.textMuted, style = MaterialTheme.typography.bodySmall, fontStyle = FontStyle.Italic, maxLines = 1)
                }
            }
            if (contact.verified) {
                Pill("Verified", Icons.Rounded.Verified, c.tint, c.accent.c700)
            } else {
                Pill("Not verified", Icons.Rounded.Shield, Color(0xFFFEF3C7), Color(0xFF92400E), Modifier.clickable { onShowSafety(contact.id) })
            }
            Spacer(Modifier.width(8.dp))
            if (contact.presence == Presence.OFFLINE) {
                Pill("Reconnect", Icons.Rounded.Refresh, c.tint, c.accent.c700, Modifier.clickable {
                    controller.reconnect()
                    onToast("Looking for ${contact.name.substringBefore(' ')}…")
                })
                Spacer(Modifier.width(8.dp))
            }
            Pill("E2E encrypted", Icons.Rounded.Lock, c.surfaceAlt, c.textMuted)
            Spacer(Modifier.width(8.dp))
            SoftIconButton(Icons.Rounded.FolderShared, "Shared files") { onToast("Files you exchanged with ${contact.name} are under Transfers") }
            Box {
                var more by remember(contact.id) { mutableStateOf(false) }
                SoftIconButton(Icons.Rounded.MoreHoriz, "More") { more = true }
                DropdownMenu(more, onDismissRequest = { more = false }) {
                    DropdownMenuItem(text = { Text("Safety number") }, leadingIcon = { Icon(Icons.Rounded.Shield, null) },
                        onClick = { more = false; onShowSafety(contact.id) })
                    DropdownMenuItem(text = { Text("Reconnect") }, leadingIcon = { Icon(Icons.Rounded.Refresh, null) },
                        onClick = { more = false; controller.reconnect(); onToast("Looking for ${contact.name.substringBefore(' ')}…") })
                    DropdownMenuItem(text = { Text("Delete contact…", color = Color(0xFFDC2626)) }, leadingIcon = { Icon(Icons.Rounded.PersonRemove, null) },
                        onClick = { more = false; onDelete(contact) })
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.border))
        ConnectionHint(contact)
        MessageActionsHost(controller, contact.id, onToast) { onAction ->
            MessageList(
                messages, showAuthors = false, typingName = if (typing) contact.name.substringBefore(' ') else null,
                onAcceptFile = controller::acceptFile, onCancelFile = controller::cancelFile, modifier = Modifier.weight(1f),
                allowDeleteForEveryone = true, onAction = onAction,
            )
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.border))
        Composer(
            allowNudge = true,
            nudgeCooldown = cooldown,
            placeholder = "Message ${contact.name.substringBefore(' ')}…",
            onSend = { controller.sendText(contact.id, it) },
            onNudge = {
                when (controller.sendNudge(contact.id)) {
                    NudgeResult.SENT -> cooldown = true
                    NudgeResult.TOO_SOON -> onToast("You cannot send a Nudge so often. Please wait a moment.")
                    NudgeResult.OFFLINE -> {
                        controller.reconnect()
                        onToast("${contact.name.substringBefore(' ')} isn't connected, so the Nudge can't be delivered. Trying to reconnect… If it keeps failing, ask them for a new invite code.")
                    }
                }
            },
            onAttach = { controller.sendFile(contact.id, it) },
            onTyping = { controller.notifyTyping(contact.id) },
        )
    }
}

@Composable
private fun EmptyChat() {
    val c = SqueakerTheme.colors
    Box(Modifier.fillMaxSize().background(c.background), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SqueakerLogo(Modifier.width(260.dp).padding(bottom = 12.dp), onDark = c.dark)
            Text("Pick a conversation", color = c.text, style = MaterialTheme.typography.titleLarge)
            Text("Your messages never touch a server.", color = c.textMuted, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
