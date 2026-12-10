package app.squeaker.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.squeaker.core.model.TransferStatus
import app.squeaker.ui.components.Avatar
import app.squeaker.ui.components.LocalAvatars
import app.squeaker.ui.components.Badge
import app.squeaker.ui.nudge.Nudge
import app.squeaker.ui.screens.ChatsScreen
import app.squeaker.ui.screens.CommunitiesScreen
import app.squeaker.ui.screens.GhostButton
import app.squeaker.ui.screens.HomeScreen
import app.squeaker.ui.screens.Logo
import app.squeaker.ui.screens.PrimaryButton
import app.squeaker.ui.screens.SettingsScreen
import app.squeaker.ui.screens.TransfersScreen
import app.squeaker.ui.state.AppController
import app.squeaker.ui.state.UiEvent
import app.squeaker.ui.theme.Accent
import app.squeaker.ui.theme.SqueakerTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class Tab { HOME, CHATS, COMMUNITIES, TRANSFERS, CONSOLE, SETTINGS }

sealed interface Overlay {
    data object AddContact : Overlay
    data class Safety(val contactId: String) : Overlay
    data object NewCommunity : Overlay
    data class Invite(val communityId: String) : Overlay
    data class Request(val peerId: String, val name: String) : Overlay
    data class CommunityInvitation(val communityId: String, val name: String, val invitedBy: String) : Overlay
    data object Passphrase : Overlay
}

/** The signed-in app: navigation rail, screens, dialogs, toasts and Nudge effects. */
@Composable
fun AppShell(
    controller: AppController,
    window: java.awt.Window?,
    initialTab: Tab = Tab.HOME,
    initialChat: String? = null,
    initialCommunity: String? = null,
    initialChannel: String = "general",
    initialOverlay: Overlay? = null,
    initialNudgeBanner: String? = null,
) {
    val settings by controller.settings.collectAsState()
    val avatars by controller.avatars.collectAsState()
    val accent = runCatching { Accent.valueOf(settings.accent) }.getOrDefault(Accent.SQUEAKER)

    SqueakerTheme(accent, settings.darkMode) { CompositionLocalProvider(LocalAvatars provides avatars) {
        val c = SqueakerTheme.colors
        val scope = rememberCoroutineScope()
        var tab by remember { mutableStateOf(initialTab) }
        var chat by remember { mutableStateOf(initialChat ?: controller.contacts.value.firstOrNull()?.id) }
        var community by remember { mutableStateOf(initialCommunity) }
        var channel by remember { mutableStateOf(initialChannel) }
        var overlay by remember { mutableStateOf(initialOverlay) }
        var toast by remember { mutableStateOf<String?>(null) }
        var nudgeBanner by remember { mutableStateOf(initialNudgeBanner) }
        var shakeOffset by remember { mutableStateOf(IntOffset.Zero) }

        suspend fun shakeContent() {
            for ((dx, dy) in Nudge.contentOffsets) { shakeOffset = IntOffset(dx, dy); delay(28) }
            shakeOffset = IntOffset.Zero
        }

        LaunchedEffect(Unit) {
            controller.events.collect { e ->
                when (e) {
                    is UiEvent.Nudge -> {
                        if (e.incoming) {
                            tab = Tab.CHATS
                            chat = e.conversationId
                            nudgeBanner = "${e.fromName} just sent you a Nudge!"
                        }
                        val st = controller.settings.value
                        if (st.nudgeSound && e.incoming) Nudge.buzz(st.nudgeSoundFile)
                        window?.let { w -> scope.launch { Nudge.shakeWindow(w) } }
                        scope.launch { shakeContent() }
                    }
                    is UiEvent.Toast -> toast = e.text
                    is UiEvent.ContactRequest -> overlay = Overlay.Request(e.peerId, e.name)
                    is UiEvent.CommunityInvite -> {
                        if (overlay == null) overlay = Overlay.CommunityInvitation(e.communityId, e.name, e.invitedBy)
                        else toast = "${e.invitedBy} invited you to ${e.name}. Open Groups to answer."
                    }
                }
            }
        }
        LaunchedEffect(toast) { if (toast != null) { delay(3500); toast = null } }
        LaunchedEffect(nudgeBanner) { if (nudgeBanner != null && initialNudgeBanner == null) { delay(3000); nudgeBanner = null } }

        Box(Modifier.fillMaxSize().background(c.background)) {
            Row(Modifier.fillMaxSize().offset { shakeOffset }) {
                NavRail(controller, tab) { tab = it }
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    when (tab) {
                        Tab.HOME -> HomeScreen(
                            controller,
                            onOpenChats = { tab = Tab.CHATS },
                            onOpenCommunities = { tab = Tab.COMMUNITIES },
                            onOpenTransfers = { tab = Tab.TRANSFERS },
                            onAddContact = { overlay = Overlay.AddContact },
                            onToast = { toast = it },
                        )
                        Tab.CONSOLE -> app.squeaker.ui.screens.ConsoleScreen(controller)
                        Tab.CHATS -> ChatsScreen(
                            controller, chat, onSelect = { chat = it }, onAddContact = { overlay = Overlay.AddContact },
                            onShowSafety = { overlay = Overlay.Safety(it) }, onToast = { toast = it },
                        )
                        Tab.COMMUNITIES -> CommunitiesScreen(
                            controller, community, channel,
                            onSelect = { id, ch -> community = id; channel = ch },
                            onCreate = { overlay = Overlay.NewCommunity },
                            onInvite = { overlay = Overlay.Invite(it) },
                            onToast = { toast = it },
                        )
                        Tab.TRANSFERS -> TransfersScreen(controller)
                        Tab.SETTINGS -> SettingsScreen(controller, onChangePassphrase = { overlay = Overlay.Passphrase }, onToast = { toast = it })
                    }
                }
            }

            AnimatedVisibility(
                nudgeBanner != null, Modifier.align(Alignment.TopCenter).padding(top = 18.dp),
                enter = slideInVertically() + fadeIn(), exit = slideOutVertically() + fadeOut(),
            ) {
                Row(
                    Modifier.clip(RoundedCornerShape(16.dp)).background(c.heroBrush).padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Vibration, null, tint = Color.White, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(nudgeBanner ?: "", color = Color.White, style = MaterialTheme.typography.titleMedium)
                }
            }

            AnimatedVisibility(toast != null, Modifier.align(Alignment.BottomCenter).padding(bottom = 120.dp), enter = fadeIn(), exit = fadeOut()) {
                Text(
                    toast ?: "", color = Color.White, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(Color(0xE61E1433)).padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }

            overlay?.let { o ->
                Modal(onDismiss = { overlay = null }) {
                    when (o) {
                        Overlay.AddContact -> AddContactDialog(controller, onDone = { overlay = null; toast = it })
                        is Overlay.Safety -> SafetyDialog(controller, o.contactId) { overlay = null }
                        Overlay.NewCommunity -> NewCommunityDialog { name, desc ->
                            val id = controller.createCommunity(name, desc)
                            community = id; channel = "general"; tab = Tab.COMMUNITIES; overlay = null
                        }
                        is Overlay.Invite -> InviteDialog(controller, o.communityId) { overlay = null }
                        is Overlay.CommunityInvitation -> CommunityInvitationDialog(
                            o.name, o.invitedBy,
                            onJoin = {
                                val err = controller.acceptInvitation(o.communityId)
                                overlay = null
                                toast = err ?: "Welcome to ${o.name}!"
                                if (err == null) { community = o.communityId; channel = "general"; tab = Tab.COMMUNITIES }
                            },
                            onDecline = { toast = controller.declineInvitation(o.communityId) ?: "Invitation declined"; overlay = null },
                            onLater = { community = o.communityId; tab = Tab.COMMUNITIES; overlay = null },
                        )
                        is Overlay.Request -> RequestDialog(o.name, onAccept = { controller.acceptRequest(o.peerId); overlay = null; chat = o.peerId; tab = Tab.CHATS },
                            onDecline = { controller.declineRequest(o.peerId); overlay = null },
                            onLater = { overlay = null })
                        Overlay.Passphrase -> PassphraseDialog { p -> controller.changePassphrase(p); overlay = null; toast = "Passphrase changed. Database re-encrypted." }
                    }
                }
            }
        }
    } }
}

@Composable
private fun NavRail(controller: AppController, tab: Tab, onTab: (Tab) -> Unit) {
    val c = SqueakerTheme.colors
    val contacts by controller.contacts.collectAsState()
    val communities by controller.communities.collectAsState()
    val transfers by controller.transfers.collectAsState()
    val me by controller.me.collectAsState()
    val settings by controller.settings.collectAsState()
    Column(
        Modifier.width(78.dp).fillMaxHeight().background(c.railBrush).padding(vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.clip(RoundedCornerShape(14.dp))
                .background(if (tab == Tab.HOME) Color.White.copy(alpha = 0.18f) else Color.Transparent)
                .clickable { onTab(Tab.HOME) }.padding(4.dp),
        ) { Logo(42) }
        Spacer(Modifier.height(24.dp))
        RailItem(Icons.Rounded.Forum, "Chats", tab == Tab.CHATS, contacts.sumOf { it.unread }) { onTab(Tab.CHATS) }
        RailItem(Icons.Rounded.Groups, "Groups", tab == Tab.COMMUNITIES, communities.sumOf { it.unread } + communities.count { it.invited }) { onTab(Tab.COMMUNITIES) }
        RailItem(Icons.Rounded.SwapVert, "Files", tab == Tab.TRANSFERS, transfers.count { it.status == TransferStatus.ACTIVE }) { onTab(Tab.TRANSFERS) }
        Spacer(Modifier.weight(1f))
        if (settings.showConsole) RailItem(Icons.Rounded.Terminal, "Console", tab == Tab.CONSOLE, 0) { onTab(Tab.CONSOLE) }
        RailItem(Icons.Rounded.Settings, "Settings", tab == Tab.SETTINGS, 0) { onTab(Tab.SETTINGS) }
        Spacer(Modifier.height(10.dp))
        Avatar(me.name, 40.dp, me.presence, seed = me.id)
    }
}

@Composable
private fun RailItem(icon: ImageVector, label: String, selected: Boolean, badge: Int, onClick: () -> Unit) {
    Box(Modifier.padding(vertical = 5.dp)) {
        Column(
            Modifier.width(62.dp).clip(RoundedCornerShape(16.dp))
                .background(if (selected) Color.White.copy(alpha = 0.18f) else Color.Transparent)
                .clickable(onClick = onClick).padding(vertical = 9.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(icon, label, tint = if (selected) Color.White else Color.White.copy(alpha = 0.68f), modifier = Modifier.size(23.dp))
            Spacer(Modifier.height(3.dp))
            Text(label, color = if (selected) Color.White else Color.White.copy(alpha = 0.68f), style = MaterialTheme.typography.labelSmall)
        }
        if (badge > 0) Box(Modifier.align(Alignment.TopEnd).offset(x = 2.dp, y = (-2).dp)) { Badge(badge) }
    }
}

// ---- dialogs ---------------------------------------------------------------------------------

@Composable
private fun Modal(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val c = SqueakerTheme.colors
    Box(Modifier.fillMaxSize().background(Color(0x99120A24)).clickable(onClick = onDismiss), contentAlignment = Alignment.Center) {
        Box(
            Modifier.width(500.dp).clip(RoundedCornerShape(24.dp)).background(c.surface).border(1.dp, c.border, RoundedCornerShape(24.dp))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}.padding(26.dp),
        ) {
            Column {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Icon(Icons.Rounded.Close, "Close", tint = c.textMuted, modifier = Modifier.size(20.dp).clickable(onClick = onDismiss))
                }
                content()
            }
        }
    }
}

@Composable
private fun DialogTitle(title: String, subtitle: String) {
    val c = SqueakerTheme.colors
    Text(title, color = c.text, style = MaterialTheme.typography.titleLarge)
    Spacer(Modifier.height(4.dp))
    Text(subtitle, color = c.textMuted, style = MaterialTheme.typography.bodySmall)
    Spacer(Modifier.height(18.dp))
}

@Composable
private fun Field(value: String, onChange: (String) -> Unit, hint: String, mono: Boolean = false, secret: Boolean = false, minHeight: Int = 0) {
    val c = SqueakerTheme.colors
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surfaceAlt).border(1.dp, c.border, RoundedCornerShape(12.dp))
            .padding(14.dp).then(if (minHeight > 0) Modifier.heightIn(min = minHeight.dp) else Modifier),
    ) {
        if (value.isEmpty()) Text(hint, color = c.textMuted, style = MaterialTheme.typography.bodyMedium)
        BasicTextField(
            value, onChange, textStyle = MaterialTheme.typography.bodyMedium.copy(color = c.text, fontFamily = if (mono) FontFamily.Monospace else null),
            cursorBrush = SolidColor(c.primary), modifier = Modifier.fillMaxWidth(),
            visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        )
    }
}

@Composable
private fun AddContactDialog(controller: AppController, onDone: (String) -> Unit) {
    val c = SqueakerTheme.colors
    var code by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    DialogTitle("Add a contact", "There's no directory or server. Swap invite codes with your friend (in person, by QR, or any channel you trust). Codes work for 24 hours.")
    Text("Your invite code", color = c.text, style = MaterialTheme.typography.labelMedium)
    Spacer(Modifier.height(6.dp))
    app.squeaker.ui.components.InviteCodeBox(controller, onToast = { note = it })
    note?.let { Spacer(Modifier.height(4.dp)); Text(it, color = c.accent.c600, style = MaterialTheme.typography.labelSmall) }
    Spacer(Modifier.height(16.dp))
    Text("Their invite code", color = c.text, style = MaterialTheme.typography.labelMedium)
    Spacer(Modifier.height(6.dp))
    Field(code, { code = it; error = null }, "squeak:…", mono = true, minHeight = 60)
    error?.let { Spacer(Modifier.height(8.dp)); Text(it, color = Color(0xFFDC2626), style = MaterialTheme.typography.bodySmall) }
    Spacer(Modifier.height(18.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        GhostButton("Copy my code", Modifier.weight(1f)) {
            app.squeaker.ui.components.DesktopActions.copy(controller.myInvite().code)
            note = "Copied"
        }
        PrimaryButton("Add contact", Modifier.weight(1f)) {
            controller.addContact(code).fold({ onDone("$it added. Connecting…") }, { error = it.message ?: "Invalid code" })
        }
    }
}

@Composable
private fun SafetyDialog(controller: AppController, contactId: String, onClose: () -> Unit) {
    val c = SqueakerTheme.colors
    val number = remember(contactId) { controller.safetyNumber(contactId) }
    val name = controller.contacts.value.firstOrNull { it.id == contactId }?.name ?: "this contact"
    DialogTitle("Verify safety number", "Compare these numbers with $name in person or on a call. If they match, nobody is intercepting your chat.")
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surfaceAlt).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        number.split(' ').chunked(4).forEach { row ->
            Text(row.joinToString("   "), color = c.text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            Spacer(Modifier.height(6.dp))
        }
    }
    Spacer(Modifier.height(18.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        GhostButton("Not now", Modifier.weight(1f), onClick = onClose)
        PrimaryButton("They match: verified", Modifier.weight(1f)) { controller.setVerified(contactId, true); onClose() }
    }
}

@Composable
private fun NewCommunityDialog(onCreate: (String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var desc by remember { mutableStateOf("") }
    DialogTitle("New community", "A space with channels and a shared file library. Posts are end-to-end encrypted with sender keys and relayed by members, so nobody needs to be online at the same time.")
    Field(name, { name = it.take(48) }, "Name (e.g. Garage Band)")
    Spacer(Modifier.height(10.dp))
    Field(desc, { desc = it.take(140) }, "What's it about? (optional)")
    Spacer(Modifier.height(18.dp))
    PrimaryButton("Create community", Modifier.fillMaxWidth()) { if (name.isNotBlank()) onCreate(name, desc) }
}

@Composable
private fun InviteDialog(controller: AppController, communityId: String, onClose: () -> Unit) {
    val c = SqueakerTheme.colors
    val contacts by controller.contacts.collectAsState()
    val community = controller.communities.value.firstOrNull { it.id == communityId }
    val candidates = contacts.filter { ct -> community?.members?.none { it.id == ct.id } ?: true }
    var error by remember { mutableStateOf<String?>(null) }
    DialogTitle(
        "Invite to ${community?.name ?: "community"}",
        "They get an invitation to accept or decline the next time you're both online. Nothing in the community is shared with them until they accept.",
    )
    candidates.forEach { ct ->
        val banned = community?.banned?.any { it.id == ct.id } == true
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Avatar(ct.name, 34.dp, ct.presence, seed = ct.id)
            Spacer(Modifier.width(10.dp))
            Text(ct.name, color = if (banned) c.textMuted else c.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            if (banned) Text("Banned", color = Color(0xFFDC2626), style = MaterialTheme.typography.labelMedium)
            else GhostButton("Invite") { error = controller.invite(communityId, ct.id) }
        }
    }
    error?.let { Spacer(Modifier.height(6.dp)); Text(it, color = Color(0xFFDC2626), style = MaterialTheme.typography.bodySmall) }
    if (candidates.isEmpty()) Text("All your contacts are already members.", color = c.textMuted, style = MaterialTheme.typography.bodySmall)
    Spacer(Modifier.height(14.dp))
    PrimaryButton("Done", Modifier.fillMaxWidth(), onClick = onClose)
}

@Composable
private fun CommunityInvitationDialog(name: String, invitedBy: String, onJoin: () -> Unit, onDecline: () -> Unit, onLater: () -> Unit) {
    val c = SqueakerTheme.colors
    DialogTitle("$invitedBy invited you to $name", "Join to read and post in its channels. If you decline, nothing is shared with the community.")
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        GhostButton("Decline", Modifier.weight(1f), onClick = onDecline)
        PrimaryButton("Join", Modifier.weight(1f), onClick = onJoin)
    }
    Spacer(Modifier.height(10.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        Text("Take a look first", color = c.accent.c600, style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onLater).padding(6.dp))
    }
}

@Composable
private fun RequestDialog(name: String, onAccept: () -> Unit, onDecline: () -> Unit, onLater: () -> Unit) {
    val c = SqueakerTheme.colors
    DialogTitle("$name wants to add you", "Accept only if you know who this is. You can verify their safety number afterwards.")
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        GhostButton("Decline", Modifier.weight(1f), onClick = onDecline)
        PrimaryButton("Accept", Modifier.weight(1f), onClick = onAccept)
    }
    Spacer(Modifier.height(10.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        Text("Decide later (it stays at the top of your contacts)", color = c.accent.c600, style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onLater).padding(6.dp))
    }
}

@Composable
private fun PassphraseDialog(onChange: (CharArray) -> Unit) {
    val c = SqueakerTheme.colors
    var p1 by remember { mutableStateOf("") }
    var p2 by remember { mutableStateOf("") }
    DialogTitle("Change passphrase", "Your whole database is re-encrypted with a key from the new passphrase. The old one stops working.")
    Field(p1, { p1 = it }, "New passphrase (8+ characters)", secret = true)
    Spacer(Modifier.height(10.dp))
    Field(p2, { p2 = it }, "Repeat new passphrase", secret = true)
    if (p2.isNotEmpty() && p1 != p2) Text("Passphrases don't match", color = Color(0xFFDC2626), style = MaterialTheme.typography.bodySmall)
    Spacer(Modifier.height(18.dp))
    PrimaryButton("Re-encrypt database", Modifier.fillMaxWidth()) { if (p1.length >= 8 && p1 == p2) onChange(p1.toCharArray()) }
    Spacer(Modifier.height(6.dp))
    Text("Tip: use 4+ random words.", color = c.textMuted, style = MaterialTheme.typography.labelSmall)
}
