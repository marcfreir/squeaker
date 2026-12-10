package app.squeaker.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.MarkEmailUnread
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PersonRemove
import androidx.compose.material.icons.rounded.RemoveModerator
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.WorkspacePremium
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.RadioButton
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.squeaker.core.model.Governance
import app.squeaker.core.model.MemberStatus
import app.squeaker.core.model.Role
import app.squeaker.core.model.StrikeLevel
import app.squeaker.core.model.TransferStatus
import app.squeaker.ui.components.Avatar
import app.squeaker.ui.components.Badge
import app.squeaker.ui.components.Pill
import app.squeaker.ui.components.SectionLabel
import app.squeaker.ui.components.SoftIconButton
import app.squeaker.ui.components.formatBytes
import app.squeaker.ui.components.initials
import app.squeaker.ui.state.AppController
import app.squeaker.ui.state.CommunityUi
import app.squeaker.ui.state.FileUi
import app.squeaker.ui.state.MemberUi
import app.squeaker.ui.theme.SqueakerTheme
import app.squeaker.core.model.Presence

@Composable
fun CommunitiesScreen(
    controller: AppController,
    selectedCommunity: String?,
    selectedChannel: String,
    onSelect: (communityId: String, channel: String) -> Unit,
    onCreate: () -> Unit,
    onInvite: (String) -> Unit,
    onToast: (String) -> Unit = {},
) {
    val communities by controller.communities.collectAsState()
    val community = communities.firstOrNull { it.id == selectedCommunity } ?: communities.firstOrNull()
    Row(Modifier.fillMaxSize()) {
        CommunityList(communities, community?.id, selectedChannel, onSelect, onCreate)
        if (community == null) {
            Box(Modifier.fillMaxSize().background(SqueakerTheme.colors.background), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("No communities yet", style = MaterialTheme.typography.titleLarge, color = SqueakerTheme.colors.text)
                    Spacer(Modifier.height(12.dp))
                    PrimaryButton("Create a community", icon = Icons.Rounded.Add, onClick = onCreate)
                }
            }
        } else if (community.invited) {
            InvitationPane(controller, community, Modifier.weight(1f), onToast)
        } else {
            val channel = if (selectedChannel in community.channels) selectedChannel else community.channels.first()
            ChannelPane(controller, community, channel, Modifier.weight(1f), onToast)
            CommunitySidebar(controller, community, onInvite, onToast)
        }
    }
}

@Composable
private fun CommunityList(
    communities: List<CommunityUi>,
    selectedId: String?,
    selectedChannel: String,
    onSelect: (String, String) -> Unit,
    onCreate: () -> Unit,
) {
    val c = SqueakerTheme.colors
    Column(Modifier.width(280.dp).fillMaxHeight().background(c.surface).padding(vertical = 18.dp)) {
        Row(Modifier.padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Communities", color = c.text, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            SoftIconButton(Icons.Rounded.Add, "New community", background = c.tint, tint = c.accent.c600, onClick = onCreate)
        }
        Spacer(Modifier.height(14.dp))
        Column(Modifier.verticalScroll(rememberScrollState())) {
            for (com in communities) {
                val selected = com.id == selectedId
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 10.dp).clip(RoundedCornerShape(14.dp))
                        .background(if (selected) c.tint else Color.Transparent)
                        .clickable { onSelect(com.id, com.channels.first()) }.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(c.heroBrush), contentAlignment = Alignment.Center) {
                        Text(initials(com.name), color = Color.White, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(com.name, color = c.text, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                        Text(
                            if (com.invited) "Invitation from ${com.invitedBy.ifEmpty { "a member" }}" else com.description.ifEmpty { "${com.activeMembers.size} members" },
                            color = if (com.invited) c.accent.c600 else c.textMuted,
                            style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (com.invited) Pill("New", Icons.Rounded.MarkEmailUnread, c.tint, c.accent.c700) else Badge(com.unread)
                }
                if (selected && !com.invited) {
                    Column(Modifier.padding(start = 30.dp, end = 10.dp, top = 4.dp, bottom = 8.dp)) {
                        for (ch in com.channels) {
                            val active = ch == selectedChannel || (selectedChannel !in com.channels && ch == com.channels.first())
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                                    .background(if (active) c.surfaceAlt else Color.Transparent)
                                    .clickable { onSelect(com.id, ch) }.padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Rounded.Tag, null, tint = if (active) c.accent.c600 else c.textMuted, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(ch, color = if (active) c.text else c.textMuted, style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChannelPane(controller: AppController, community: CommunityUi, channel: String, modifier: Modifier, onToast: (String) -> Unit) {
    val c = SqueakerTheme.colors
    val conv = "community/${community.id}/$channel"
    val messages by controller.messages(conv).collectAsState()
    Column(modifier.fillMaxHeight().background(c.background)) {
        Row(Modifier.fillMaxWidth().background(c.surface).padding(horizontal = 24.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Tag, null, tint = c.accent.c600, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(6.dp))
            Column(Modifier.weight(1f)) {
                Text(channel, color = c.text, style = MaterialTheme.typography.titleLarge)
                Text("${community.name} · ${community.activeMembers.size} members", color = c.textMuted, style = MaterialTheme.typography.bodySmall)
            }
            Pill("Sender-key encrypted", Icons.Rounded.Lock, c.surfaceAlt, c.textMuted)
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.border))
        // Community posts can only be deleted for yourself for now (other members keep their copies).
        MessageActionsHost(controller, conv, onToast) { onAction ->
            MessageList(
                messages, showAuthors = true, typingName = null, onAcceptFile = controller::acceptFile,
                onCancelFile = controller::cancelFile, modifier = Modifier.weight(1f), onAction = onAction,
            )
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.border))
        Composer(
            allowNudge = false, nudgeCooldown = false, placeholder = "Message #$channel",
            onSend = { controller.postToCommunity(community.id, channel, it) },
            onNudge = {}, onAttach = { controller.shareToCommunity(community.id, channel, it) }, onTyping = {},
        )
    }
}

@Composable
private fun CommunitySidebar(controller: AppController, community: CommunityUi, onInvite: (String) -> Unit, onToast: (String) -> Unit) {
    val c = SqueakerTheme.colors
    val files by controller.communityFiles(community.id).collectAsState()
    var pending by remember(community.id) { mutableStateOf<PendingAction?>(null) }
    Column(Modifier.width(300.dp).fillMaxHeight().background(c.surface).verticalScroll(rememberScrollState()).padding(18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("Shared files", Modifier.weight(1f))
            Text("${files.size}", color = c.textMuted, style = MaterialTheme.typography.labelSmall)
        }
        Spacer(Modifier.height(10.dp))
        files.forEach { f -> SharedFileRow(f, controller) ; Spacer(Modifier.height(8.dp)) }
        GhostButton("Share a file", Modifier.fillMaxWidth(), icon = Icons.Rounded.UploadFile) {
            pickFile()?.let { controller.shareToCommunity(community.id, "files", it) }
        }
        Spacer(Modifier.height(22.dp))
        val active = community.members.filter { it.status == MemberStatus.ACTIVE }
        val invited = community.members.filter { it.status == MemberStatus.INVITED }
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("Members — ${active.count { it.presence != Presence.OFFLINE }} online", Modifier.weight(1f))
            if (community.canInvite) SoftIconButton(Icons.Rounded.PersonAdd, "Invite", tint = c.accent.c600) { onInvite(community.id) }
        }
        Spacer(Modifier.height(6.dp))
        active.forEach { m -> MemberRow(m) { pending = it } }
        if (invited.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            SectionLabel("Invited — waiting for an answer")
            Spacer(Modifier.height(6.dp))
            invited.forEach { m -> MemberRow(m) { pending = it } }
        }
        if (community.members.isEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Groups, null, tint = c.textMuted)
                Spacer(Modifier.width(8.dp))
                Text("Members appear as they connect", color = c.textMuted, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (community.banned.isNotEmpty() && community.myRole != Role.MEMBER) {
            Spacer(Modifier.height(18.dp))
            SectionLabel("Banned — ${community.banned.size}")
            Spacer(Modifier.height(6.dp))
            community.banned.forEach { b ->
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Block, null, tint = Danger, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(b.name, color = c.text, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                        Text(
                            "by ${b.byName}" + (if (b.reason.isNotBlank()) " · ${b.reason}" else ""), color = c.textMuted,
                            style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (community.canUnban) {
                        Text("Unban", color = c.accent.c600, style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { pending = PendingAction.Unban(b.id, b.name) }.padding(6.dp))
                    }
                }
            }
        }
        Spacer(Modifier.height(22.dp))
        GhostButton("Leave community", Modifier.fillMaxWidth(), icon = Icons.AutoMirrored.Rounded.Logout) {
            if (community.isOwner) {
                onToast("You're the owner. Make someone else the owner first (member menu → Make owner), then you can leave.")
            } else {
                pending = PendingAction.Leave
            }
        }
    }
    pending?.let { p -> GovernanceDialog(controller, community, p, onDone = { msg -> pending = null; msg?.let(onToast) }) }
}

private val Danger = Color(0xFFDC2626)

/** A community change waiting for confirmation (or more details, like a strike's reason). */
private sealed interface PendingAction {
    data class OnMember(val member: MemberUi, val action: Governance.Action) : PendingAction
    data class Unban(val id: String, val name: String) : PendingAction
    data object Leave : PendingAction
}

@Composable
private fun MemberRow(m: MemberUi, onAction: (PendingAction) -> Unit) {
    val c = SqueakerTheme.colors
    var menu by remember(m.id) { mutableStateOf(false) }
    Box {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                .then(if (m.actions.isNotEmpty()) Modifier.clickable { menu = true } else Modifier)
                .padding(vertical = 6.dp, horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Avatar(m.name, 32.dp, if (m.status == MemberStatus.ACTIVE) m.presence else null, seed = m.id)
            Spacer(Modifier.width(10.dp))
            Text(m.name, color = if (m.status == MemberStatus.ACTIVE) c.text else c.textMuted, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (m.strikePoints > 0) {
                Pill("${m.strikePoints}/${Governance.STRIKES_TO_BAN}", Icons.Rounded.WarningAmber, Color(0xFFFEF3C7), Color(0xFF92400E))
                Spacer(Modifier.width(4.dp))
            }
            when {
                m.status == MemberStatus.INVITED -> Pill("Invited", null, c.surfaceAlt, c.textMuted)
                m.role == Role.OWNER -> Pill("Owner", null, c.tint, c.accent.c700)
                m.role == Role.ADMIN -> Pill("Admin", null, c.surfaceAlt, c.textMuted)
                else -> Unit
            }
            if (m.actions.isNotEmpty()) Icon(Icons.Rounded.MoreVert, "Actions", tint = c.textMuted, modifier = Modifier.size(18.dp))
        }
        DropdownMenu(menu, onDismissRequest = { menu = false }) {
            if (m.strikes.isNotEmpty()) {
                m.strikes.forEach { s ->
                    Text(
                        "${s.level.label} · ${s.byName}" + (if (s.reason.isNotBlank()) ": ${s.reason}" else ""),
                        color = c.textMuted, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp).width(240.dp),
                    )
                }
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
            }
            for (a in m.actions) {
                val (label, icon) = actionLabel(a, m)
                DropdownMenuItem(
                    text = { Text(label, color = if (a == Governance.Action.BAN || a == Governance.Action.REMOVE) Danger else Color.Unspecified) },
                    leadingIcon = { Icon(icon, null, modifier = Modifier.size(18.dp)) },
                    onClick = { menu = false; onAction(PendingAction.OnMember(m, a)) },
                )
            }
        }
    }
}

private fun actionLabel(a: Governance.Action, m: MemberUi): Pair<String, ImageVector> = when (a) {
    Governance.Action.MAKE_ADMIN -> "Make admin" to Icons.Rounded.AdminPanelSettings
    Governance.Action.REMOVE_ADMIN -> "Remove as admin" to Icons.Rounded.RemoveModerator
    Governance.Action.TRANSFER_OWNERSHIP -> "Make owner" to Icons.Rounded.WorkspacePremium
    Governance.Action.STRIKE -> "Give a strike…" to Icons.Rounded.WarningAmber
    Governance.Action.CLEAR_STRIKES -> "Clear strikes" to Icons.Rounded.Restore
    Governance.Action.REMOVE -> (if (m.status == MemberStatus.INVITED) "Cancel invitation" else "Remove from community") to Icons.Rounded.PersonRemove
    Governance.Action.BAN -> "Ban…" to Icons.Rounded.Block
}

@Composable
private fun GovernanceDialog(controller: AppController, community: CommunityUi, p: PendingAction, onDone: (String?) -> Unit) {
    val c = SqueakerTheme.colors
    var reason by remember(p) { mutableStateOf("") }
    var level by remember(p) { mutableStateOf(StrikeLevel.MINOR) }
    var alsoRemove by remember(p) { mutableStateOf(false) }
    var error by remember(p) { mutableStateOf<String?>(null) }

    fun perform(ok: String, block: () -> String?) {
        val e = block()
        if (e == null) onDone(ok) else error = e
    }

    val title: String
    val confirm: String
    val body: @Composable () -> Unit
    val action: () -> Unit
    when (p) {
        PendingAction.Leave -> {
            title = "Leave ${community.name}?"; confirm = "Leave"
            body = { Text("You'll stop receiving posts and files from this community. Your copies of past messages stay on this device. Someone has to invite you again to come back.") }
            action = { perform("You left ${community.name}") { controller.leaveCommunity(community.id) } }
        }
        is PendingAction.Unban -> {
            title = "Unban ${p.name}?"; confirm = "Unban"
            body = { Text("They won't be added back, but admins and you can invite them again.") }
            action = { perform("${p.name} was unbanned") { controller.unban(community.id, p.id) } }
        }
        is PendingAction.OnMember -> {
            val m = p.member
            val first = m.name.substringBefore(' ')
            when (p.action) {
                Governance.Action.MAKE_ADMIN -> {
                    title = "Make $first an admin?"; confirm = "Make admin"
                    body = { Text("Admins can invite people, edit the community, and strike, remove or ban members. They can't touch other admins or you.") }
                    action = { perform("$first is now an admin") { controller.setAdmin(community.id, m.id, true) } }
                }
                Governance.Action.REMOVE_ADMIN -> {
                    title = "Remove $first as admin?"; confirm = "Remove admin"
                    body = { Text("$first stays in the community as a regular member.") }
                    action = { perform("$first is no longer an admin") { controller.setAdmin(community.id, m.id, false) } }
                }
                Governance.Action.TRANSFER_OWNERSHIP -> {
                    title = "Make $first the owner?"; confirm = "Transfer ownership"
                    body = { Text("$first gets full control of ${community.name}, including over you. You'll stay on as an admin. Only the new owner can undo this.") }
                    action = { perform("$first is now the owner") { controller.transferOwnership(community.id, m.id) } }
                }
                Governance.Action.CLEAR_STRIKES -> {
                    title = "Clear $first's strikes?"; confirm = "Clear strikes"
                    body = { Text("Their ${m.strikePoints} strike point(s) go back to zero.") }
                    action = { perform("$first's strikes were cleared") { controller.clearStrikes(community.id, m.id) } }
                }
                Governance.Action.REMOVE -> {
                    val inv = m.status == MemberStatus.INVITED
                    title = if (inv) "Cancel $first's invitation?" else "Remove $first?"; confirm = if (inv) "Cancel invitation" else "Remove"
                    body = { Text(if (inv) "The invitation is withdrawn." else "$first leaves the community and can't read new posts. They can be invited back later (strikes are cleared). To keep them out, use Ban instead.") }
                    action = { perform(if (inv) "Invitation cancelled" else "$first was removed") { controller.removeMember(community.id, m.id) } }
                }
                Governance.Action.BAN -> {
                    title = "Ban $first?"; confirm = "Ban"
                    body = {
                        Column {
                            Text("$first is removed and can't be invited again unless the owner unbans them.")
                            Spacer(Modifier.height(12.dp))
                            ReasonField(reason) { reason = it }
                        }
                    }
                    action = { perform("$first was banned") { controller.ban(community.id, m.id, reason) } }
                }
                Governance.Action.STRIKE -> {
                    val after = m.strikePoints + level.points
                    val bans = after >= Governance.STRIKES_TO_BAN
                    title = "Give $first a strike"; confirm = when {
                        bans -> "Strike and ban"
                        alsoRemove -> "Strike and remove"
                        else -> "Give strike"
                    }
                    body = {
                        Column {
                            Text("Strikes add up. At ${Governance.STRIKES_TO_BAN} points, the person is banned automatically. $first has ${m.strikePoints} now.",
                                style = MaterialTheme.typography.bodySmall)
                            Spacer(Modifier.height(12.dp))
                            StrikeLevel.entries.forEach { l ->
                                Row(
                                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(if (l == level) c.tint else Color.Transparent)
                                        .clickable { level = l }.padding(horizontal = 6.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RadioButton(l == level, onClick = { level = l })
                                    Column {
                                        Text("${l.label} (+${l.points})", fontWeight = FontWeight.SemiBold)
                                        Text(strikeHint(l), style = MaterialTheme.typography.bodySmall, color = c.textMuted)
                                    }
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            ReasonField(reason) { reason = it }
                            if (!bans) {
                                Row(Modifier.clickable { alsoRemove = !alsoRemove }, verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(alsoRemove, onCheckedChange = { alsoRemove = it })
                                    Text("Also remove $first from the community now", style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                when {
                                    bans -> "Result: $after/${Governance.STRIKES_TO_BAN} points — $first will be banned."
                                    alsoRemove -> "Result: $first is removed (they could be invited back)."
                                    else -> "Result: $after/${Governance.STRIKES_TO_BAN} points — $first gets a warning and stays."
                                },
                                color = if (bans || alsoRemove) Danger else c.textMuted, style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                    action = { perform(if (bans) "$first was banned ($after strike points)" else "Strike given to $first ($after/${Governance.STRIKES_TO_BAN})") {
                        controller.strike(community.id, m.id, level, reason, alsoRemove)
                    } }
                }
            }
        }
    }
    AlertDialog(
        onDismissRequest = { onDone(null) },
        title = { Text(title) },
        text = {
            Column {
                body()
                error?.let { Spacer(Modifier.height(8.dp)); Text(it, color = Danger, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(onClick = action) { Text(confirm) } },
        dismissButton = { TextButton(onClick = { onDone(null) }) { Text("Cancel") } },
    )
}

private fun strikeHint(l: StrikeLevel) = when (l) {
    StrikeLevel.MINOR -> "A warning, e.g. spam, off-topic posting, rudeness"
    StrikeLevel.MAJOR -> "Serious, e.g. harassment or repeated rule breaking"
    StrikeLevel.SEVERE -> "Out at once, e.g. threats, scams, illegal content"
}

@Composable
private fun ReasonField(value: String, onChange: (String) -> Unit) {
    val c = SqueakerTheme.colors
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(c.surfaceAlt).border(1.dp, c.border, RoundedCornerShape(10.dp)).padding(10.dp)) {
        if (value.isEmpty()) Text("Reason (everyone in the community can see it)", color = c.textMuted, style = MaterialTheme.typography.bodySmall)
        BasicTextField(
            value, { onChange(it.take(Governance.MAX_REASON)) }, singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = c.text), cursorBrush = SolidColor(c.primary), modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun InvitationPane(controller: AppController, community: CommunityUi, modifier: Modifier, onToast: (String) -> Unit) {
    val c = SqueakerTheme.colors
    var error by remember(community.id) { mutableStateOf<String?>(null) }
    Box(modifier.fillMaxHeight().background(c.background), contentAlignment = Alignment.Center) {
        Column(
            Modifier.width(460.dp).clip(RoundedCornerShape(24.dp)).background(c.surface).border(1.dp, c.border, RoundedCornerShape(24.dp)).padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.size(72.dp).clip(RoundedCornerShape(20.dp)).background(c.heroBrush), contentAlignment = Alignment.Center) {
                Text(initials(community.name), color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.headlineSmall)
            }
            Spacer(Modifier.height(16.dp))
            Text("${community.invitedBy.ifEmpty { "Someone" }} invited you to", color = c.textMuted, style = MaterialTheme.typography.bodyMedium)
            Text(community.name, color = c.text, style = MaterialTheme.typography.headlineSmall)
            if (community.description.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(community.description, color = c.textMuted, style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.height(10.dp))
            val owner = community.members.firstOrNull { it.role == Role.OWNER }?.name
            Text(
                "${community.activeMembers.size} members" + (owner?.let { " · owner: $it" } ?: ""),
                color = c.textMuted, style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(16.dp))
            Text(
                "If you join, members can see your name and connect to you directly. If you decline, nothing is shared.",
                color = c.textMuted, style = MaterialTheme.typography.bodySmall,
            )
            error?.let { Spacer(Modifier.height(8.dp)); Text(it, color = Danger, style = MaterialTheme.typography.bodySmall) }
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GhostButton("Decline", Modifier.weight(1f)) {
                    error = controller.declineInvitation(community.id)
                    if (error == null) onToast("Invitation declined")
                }
                PrimaryButton("Join ${community.name}", Modifier.weight(1f), icon = Icons.Rounded.Check) {
                    error = controller.acceptInvitation(community.id)
                    if (error == null) onToast("Welcome to ${community.name}!")
                }
            }
        }
    }
}

@Composable
private fun SharedFileRow(f: FileUi, controller: AppController) {
    val c = SqueakerTheme.colors
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).border(1.dp, c.border, RoundedCornerShape(14.dp)).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(c.tint), contentAlignment = Alignment.Center) {
                Icon(fileIcon(f.name), null, tint = c.accent.c600, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(f.name, color = c.text, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${formatBytes(f.size)} · ${f.sharedBy.ifEmpty { "member" }}", color = c.textMuted,
                    style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (f.status == TransferStatus.OFFERED) {
                SoftIconButton(Icons.Rounded.CloudDownload, "Download", tint = c.accent.c600, background = c.tint) { controller.acceptFile(f.fileId) }
            }
        }
        if (f.status == TransferStatus.ACTIVE) {
            Spacer(Modifier.height(8.dp))
            ProgressBar(f.progress, Modifier.fillMaxWidth(), height = 5)
            Spacer(Modifier.height(4.dp))
            Text(statusLabel(f), color = c.textMuted, style = MaterialTheme.typography.labelSmall)
        } else if (f.status == TransferStatus.OFFERED) {
            Spacer(Modifier.height(6.dp))
            Text("Available from ${f.sources} peers", color = c.accent.c600, style = MaterialTheme.typography.labelSmall)
        }
    }
}

