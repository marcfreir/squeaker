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
import androidx.compose.material.icons.rounded.Add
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.squeaker.core.model.Role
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
        } else {
            val channel = if (selectedChannel in community.channels) selectedChannel else community.channels.first()
            ChannelPane(controller, community, channel, Modifier.weight(1f), onToast)
            CommunitySidebar(controller, community, onInvite)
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
                            com.description.ifEmpty { "${com.members.size} members" }, color = c.textMuted,
                            style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Badge(com.unread)
                }
                if (selected) {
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
                Text("${community.name} · ${community.members.size} members", color = c.textMuted, style = MaterialTheme.typography.bodySmall)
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
private fun CommunitySidebar(controller: AppController, community: CommunityUi, onInvite: (String) -> Unit) {
    val c = SqueakerTheme.colors
    val files by controller.communityFiles(community.id).collectAsState()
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
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("Members — ${community.members.count { it.presence != Presence.OFFLINE }} online", Modifier.weight(1f))
            if (community.isOwner) SoftIconButton(Icons.Rounded.PersonAdd, "Invite", tint = c.accent.c600) { onInvite(community.id) }
        }
        Spacer(Modifier.height(6.dp))
        community.members.forEach { m ->
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Avatar(m.name, 32.dp, m.presence, seed = m.id)
                Spacer(Modifier.width(10.dp))
                Text(m.name, color = c.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f), maxLines = 1)
                when (m.role) {
                    Role.OWNER -> Pill("Owner", null, c.tint, c.accent.c700)
                    Role.ADMIN -> Pill("Admin", null, c.surfaceAlt, c.textMuted)
                    Role.MEMBER -> Unit
                }
            }
        }
        if (community.members.isEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Groups, null, tint = c.textMuted)
                Spacer(Modifier.width(8.dp))
                Text("Members appear as they connect", color = c.textMuted, style = MaterialTheme.typography.bodySmall)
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

