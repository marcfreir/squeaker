package app.squeaker.ui.screens

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.EmojiEmotions
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import app.squeaker.core.model.DeliveryState
import app.squeaker.core.model.MessageKind
import app.squeaker.core.model.TransferStatus
import app.squeaker.ui.components.Avatar
import app.squeaker.ui.components.DesktopActions
import app.squeaker.ui.components.formatBytes
import app.squeaker.ui.components.formatClock
import app.squeaker.ui.components.formatSpeed
import app.squeaker.ui.state.AppController
import app.squeaker.ui.state.Emoticons
import app.squeaker.ui.state.FileUi
import app.squeaker.ui.state.MessageUi
import app.squeaker.ui.theme.SqueakerTheme
import java.awt.FileDialog
import java.io.File

/** Scrollable list of messages, grouped by author, with Nudge lines and file cards. */
@Composable
fun MessageList(
    messages: List<MessageUi>,
    showAuthors: Boolean,
    typingName: String?,
    onAcceptFile: (String) -> Unit,
    onCancelFile: (String) -> Unit,
    modifier: Modifier = Modifier,
    allowDeleteForEveryone: Boolean = false,
    onAction: (MessageUi, MessageAction) -> Unit = { _, _ -> },
) {
    // Chat-style list built from the bottom up (reverseLayout): item 0 is the newest, so the list
    // opens at the latest message without any scrolling. We only scroll when something new arrives
    // after the first frame, and only if the reader is already near the bottom.
    val state = rememberLazyListState()
    val tail = (messages.lastOrNull()?.id ?: "") + "|" + (typingName != null)
    var seenTail by remember { mutableStateOf(tail) }
    LaunchedEffect(tail) {
        if (tail != seenTail) {
            seenTail = tail
            if (state.firstVisibleItemIndex <= 3) state.animateScrollToItem(0)
        }
    }
    val newestFirst = messages.asReversed()
    LazyColumn(
        modifier,
        state = state,
        reverseLayout = true,
        contentPadding = PaddingValues(horizontal = 28.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.Bottom),
    ) {
        if (typingName != null) item(key = "typing") { TypingIndicator(typingName) }
        itemsIndexed(newestFirst, key = { _, m -> m.id }) { reversedIndex, m ->
            val i = messages.lastIndex - reversedIndex
            val prev = messages.getOrNull(i - 1)
            val firstOfGroup = prev == null || prev.authorId != m.authorId || prev.kind == MessageKind.NUDGE || m.time - prev.time > 5 * 60_000
            Column {
                if (firstOfGroup && i > 0) Spacer(Modifier.height(8.dp))
                // Right-click a message for Copy / Open / Show in folder / Delete.
                ContextMenuArea(items = { menuFor(m, allowDeleteForEveryone, onAction) }) {
                    when (m.kind) {
                        MessageKind.NUDGE -> NudgeLine(m)
                        MessageKind.SYSTEM -> SystemLine(m.text)
                        else -> MessageRow(m, showAuthor = showAuthors && firstOfGroup && !m.mine, showAvatar = showAuthors && !m.mine, firstOfGroup, onAcceptFile, onCancelFile)
                    }
                }
            }
        }
        item(key = "day") { DayDivider("Today") }
    }
}

enum class MessageAction { COPY, OPEN, SHOW_IN_FOLDER, DELETE_FOR_ME, DELETE_FOR_EVERYONE }

private fun menuFor(m: MessageUi, allowDeleteForEveryone: Boolean, onAction: (MessageUi, MessageAction) -> Unit): List<ContextMenuItem> =
    buildList {
        if (m.kind == MessageKind.TEXT) add(ContextMenuItem("Copy text") { onAction(m, MessageAction.COPY) })
        if (m.file?.localPath != null) {
            add(ContextMenuItem("Open") { onAction(m, MessageAction.OPEN) })
            add(ContextMenuItem("Show in folder") { onAction(m, MessageAction.SHOW_IN_FOLDER) })
        }
        add(ContextMenuItem("Delete for me") { onAction(m, MessageAction.DELETE_FOR_ME) })
        if (allowDeleteForEveryone && m.mine && (m.kind == MessageKind.TEXT || m.kind == MessageKind.FILE)) {
            add(ContextMenuItem("Delete for everyone") { onAction(m, MessageAction.DELETE_FOR_EVERYONE) })
        }
    }

/**
 * Handles message actions for a conversation (copy, open files, delete with confirmation).
 * [content] receives the action callback to pass to [MessageList].
 */
@Composable
fun MessageActionsHost(
    controller: AppController,
    conversationId: String,
    onToast: (String) -> Unit,
    content: @Composable (onAction: (MessageUi, MessageAction) -> Unit) -> Unit,
) {
    var pending by remember(conversationId) { mutableStateOf<Pair<MessageUi, Boolean>?>(null) }
    content { m, action ->
        when (action) {
            MessageAction.COPY -> { DesktopActions.copy(m.text); onToast("Copied") }
            MessageAction.OPEN -> m.file?.localPath?.let { if (!DesktopActions.open(it)) onToast("Couldn't open the file") }
            MessageAction.SHOW_IN_FOLDER -> m.file?.localPath?.let { if (!DesktopActions.showInFolder(it)) onToast("Couldn't open the folder") }
            MessageAction.DELETE_FOR_ME -> { pending = m to false }
            MessageAction.DELETE_FOR_EVERYONE -> { pending = m to true }
        }
    }
    pending?.let { (m, everyone) ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(if (everyone) "Delete for everyone?" else "Delete for you?") },
            text = {
                Text(
                    if (everyone) {
                        "It will be removed from this device and from the other person's app, now or as soon as they're back online. " +
                            "Like any messenger, Squeaker can't stop someone who already saw it or uses a modified app."
                    } else {
                        "It will be removed from this device only. The other person keeps their copy." +
                            if (m.kind == MessageKind.FILE) " Files you already downloaded stay in your Downloads folder." else ""
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = { controller.deleteMessage(conversationId, m.id, everyone); pending = null }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun DayDivider(label: String) {
    val c = SqueakerTheme.colors
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.Center) {
        Row(
            Modifier.clip(RoundedCornerShape(50)).background(c.surfaceAlt).padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Lock, null, tint = c.textMuted, modifier = Modifier.size(11.dp))
            Spacer(Modifier.width(6.dp))
            Text("$label · end-to-end encrypted, stored only on this device", color = c.textMuted, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun SystemLine(text: String) {
    Text(
        text, Modifier.fillMaxWidth().padding(vertical = 6.dp), color = SqueakerTheme.colors.textMuted,
        style = MaterialTheme.typography.bodySmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
    )
}

/** "Ana just sent you a Nudge!" — the line MSN printed in the conversation. */
@Composable
private fun NudgeLine(m: MessageUi) {
    val c = SqueakerTheme.colors
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.Center) {
        Row(
            Modifier.clip(RoundedCornerShape(14.dp))
                .background(Brush.horizontalGradient(listOf(c.accent.c300.copy(alpha = 0.35f), Color(0xFFF9A8D4).copy(alpha = 0.35f))))
                .border(1.dp, c.accent.c300.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Vibration, null, tint = c.accent.c700, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(m.text, color = if (c.dark) c.text else c.accent.c900, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(8.dp))
            Text(formatClock(m.time), color = c.textMuted, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun MessageRow(
    m: MessageUi,
    showAuthor: Boolean,
    showAvatar: Boolean,
    firstOfGroup: Boolean,
    onAcceptFile: (String) -> Unit,
    onCancelFile: (String) -> Unit,
) {
    val c = SqueakerTheme.colors
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = if (m.mine) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Top,
    ) {
        if (showAvatar) {
            if (firstOfGroup) Avatar(m.authorName, 32.dp, seed = m.authorId) else Spacer(Modifier.width(32.dp))
            Spacer(Modifier.width(10.dp))
        }
        Column(horizontalAlignment = if (m.mine) Alignment.End else Alignment.Start) {
            if (showAuthor) {
                Text(m.authorName, color = c.accent.c600, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 4.dp, bottom = 3.dp))
            }
            if (m.kind == MessageKind.FILE && m.file != null) {
                FileCard(m.file, m.mine, onAcceptFile, onCancelFile)
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(formatClock(m.time), color = c.textMuted, style = MaterialTheme.typography.labelSmall)
                }
            } else {
                Bubble(m, firstOfGroup)
            }
        }
    }
}

@Composable
private fun Bubble(m: MessageUi, firstOfGroup: Boolean) {
    val c = SqueakerTheme.colors
    val shape = if (m.mine) {
        RoundedCornerShape(18.dp, if (firstOfGroup) 18.dp else 6.dp, 6.dp, 18.dp)
    } else {
        RoundedCornerShape(if (firstOfGroup) 18.dp else 6.dp, 18.dp, 18.dp, 6.dp)
    }
    val base = Modifier.widthIn(max = 520.dp).clip(shape)
    val styled = if (m.mine) base.background(c.bubbleMine) else base.background(c.bubbleTheirs).border(1.dp, c.border, shape)
    Box(styled.padding(start = 14.dp, end = 12.dp, top = 9.dp, bottom = 7.dp)) {
        Column {
            Text(m.text, color = if (m.mine) Color.White else c.text, style = MaterialTheme.typography.bodyLarge)
            Row(Modifier.align(Alignment.End).padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    formatClock(m.time), color = if (m.mine) Color.White.copy(alpha = 0.72f) else c.textMuted,
                    style = MaterialTheme.typography.labelSmall,
                )
                if (m.mine) {
                    Spacer(Modifier.width(4.dp))
                    DeliveryTicks(m.state)
                }
            }
        }
    }
}

@Composable
private fun DeliveryTicks(state: DeliveryState) {
    val (icon, tint) = when (state) {
        DeliveryState.QUEUED -> Icons.Rounded.Schedule to Color.White.copy(alpha = 0.7f)
        DeliveryState.SENT -> Icons.Rounded.Done to Color.White.copy(alpha = 0.8f)
        DeliveryState.DELIVERED -> Icons.Rounded.DoneAll to Color.White.copy(alpha = 0.8f)
        DeliveryState.READ -> Icons.Rounded.DoneAll to Color(0xFF9EF0FF)
        DeliveryState.FAILED -> Icons.Rounded.Schedule to Color(0xFFFFB4B4)
    }
    Icon(icon, state.name, tint = tint, modifier = Modifier.size(14.dp))
}

fun fileIcon(name: String): ImageVector = when (name.substringAfterLast('.', "").lowercase()) {
    "png", "jpg", "jpeg", "gif", "webp", "svg", "heic" -> Icons.Rounded.Image
    "mp3", "flac", "wav", "ogg", "m4a", "syx" -> Icons.Rounded.MusicNote
    "mp4", "mkv", "mov", "avi", "webm" -> Icons.Rounded.Movie
    "zip", "rar", "7z", "tar", "gz", "iso" -> Icons.Rounded.Archive
    "pdf", "doc", "docx", "txt", "md", "odt" -> Icons.Rounded.Description
    else -> Icons.AutoMirrored.Rounded.InsertDriveFile
}

fun statusLabel(f: FileUi): String = when (f.status) {
    TransferStatus.OFFERED -> "${formatBytes(f.size)} · ${if (f.sources > 1) "${f.sources} peers have it" else "waiting for you"}"
    TransferStatus.WAITING_FOR_PEERS -> "${(f.progress * 100).toInt()}% · waiting for a peer to come online"
    TransferStatus.ACTIVE -> "${(f.progress * 100).toInt()}% · ${formatSpeed(f.bytesPerSecond)} from ${f.sources} peer${if (f.sources == 1) "" else "s"}"
    TransferStatus.PAUSED -> "Paused at ${(f.progress * 100).toInt()}%"
    TransferStatus.COMPLETED -> "${formatBytes(f.size)} · saved, hash verified"
    TransferStatus.SEEDING -> "${formatBytes(f.size)} · sharing${if (f.bytesPerSecond > 0) " · ↑ ${formatSpeed(f.bytesPerSecond)}" else ""}"
    TransferStatus.FAILED -> "Failed integrity check"
    TransferStatus.CANCELLED -> "Cancelled"
}

@Composable
fun ProgressBar(fraction: Float, modifier: Modifier = Modifier, height: Int = 6) {
    val c = SqueakerTheme.colors
    Box(modifier.height(height.dp).clip(RoundedCornerShape(50)).background(c.surfaceAlt)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0f, 1f)).clip(RoundedCornerShape(50)).background(c.heroBrush))
    }
}

@Composable
fun FileCard(f: FileUi, mine: Boolean, onAccept: (String) -> Unit, onCancel: (String) -> Unit) {
    val c = SqueakerTheme.colors
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.width(340.dp).clip(shape).background(c.surface).border(1.dp, if (mine) c.accent.c300 else c.border, shape).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(c.tint), contentAlignment = Alignment.Center) {
                Icon(fileIcon(f.name), null, tint = c.accent.c600, modifier = Modifier.size(22.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(f.name, color = c.text, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(statusLabel(f), color = c.textMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1)
            }
        }
        if (f.status == TransferStatus.ACTIVE || f.status == TransferStatus.WAITING_FOR_PEERS || f.status == TransferStatus.PAUSED) {
            Spacer(Modifier.height(10.dp))
            ProgressBar(f.progress, Modifier.fillMaxWidth())
        }
        if (f.localPath != null && f.status == TransferStatus.COMPLETED) {
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton("Open", Modifier.weight(1f)) { DesktopActions.open(f.localPath) }
                GhostButton("Show in folder", Modifier.weight(1f)) { DesktopActions.showInFolder(f.localPath) }
            }
        }
        if (f.status == TransferStatus.OFFERED && !mine) {
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton("Download", Modifier.weight(1f)) { onAccept(f.fileId) }
                GhostButton("Decline", Modifier.weight(1f)) { onCancel(f.fileId) }
            }
        }
    }
}

@Composable
fun PrimaryButton(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, onClick: () -> Unit) {
    val c = SqueakerTheme.colors
    Row(
        modifier.clip(RoundedCornerShape(12.dp)).background(c.heroBrush).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { Icon(icon, null, tint = Color.White, modifier = Modifier.size(17.dp)); Spacer(Modifier.width(8.dp)) }
        Text(text, color = Color.White, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun GhostButton(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, onClick: () -> Unit) {
    val c = SqueakerTheme.colors
    Row(
        modifier.clip(RoundedCornerShape(12.dp)).background(c.surfaceAlt).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { Icon(icon, null, tint = c.accent.c700, modifier = Modifier.size(17.dp)); Spacer(Modifier.width(8.dp)) }
        Text(text, color = if (c.dark) c.text else c.accent.c700, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun TypingIndicator(name: String) {
    val c = SqueakerTheme.colors
    val t = rememberInfiniteTransition()
    val phase by t.animateFloat(0f, 3f, infiniteRepeatable(tween(900), RepeatMode.Restart))
    Row(Modifier.padding(top = 8.dp, start = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.clip(RoundedCornerShape(14.dp)).background(c.bubbleTheirs).border(1.dp, c.border, RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            repeat(3) { i ->
                val active = phase.toInt() == i
                Box(Modifier.size(7.dp).offset(y = if (active) (-2).dp else 0.dp).clip(CircleShape).background(if (active) c.accent.c500 else c.accent.c300))
            }
        }
        Spacer(Modifier.width(10.dp))
        Text("$name is typing…", color = c.textMuted, style = MaterialTheme.typography.bodySmall, fontStyle = FontStyle.Italic)
    }
}

/**
 * The message box. Like MSN, the toolbar sits *above* the text field: emoticons,
 * the Nudge button (vibrating phone icon) and file sending.
 */
@Composable
fun Composer(
    allowNudge: Boolean,
    nudgeCooldown: Boolean,
    placeholder: String,
    onSend: (String) -> Unit,
    onNudge: () -> Unit,
    onAttach: (File) -> Unit,
    onTyping: () -> Unit,
    initialText: String = "",
) {
    val c = SqueakerTheme.colors
    var text by remember { mutableStateOf(initialText) }
    var emojiOpen by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth().background(c.surface).padding(horizontal = 20.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Box {
                ToolbarButton(Icons.Rounded.EmojiEmotions, "Emoticons") { emojiOpen = !emojiOpen }
                if (emojiOpen) {
                    Popup(alignment = Alignment.BottomStart, offset = androidx.compose.ui.unit.IntOffset(0, -46), onDismissRequest = { emojiOpen = false }) {
                        EmojiPicker { e -> text = if (text.isEmpty()) e else "$text $e"; emojiOpen = false }
                    }
                }
            }
            if (allowNudge) NudgeButton(nudgeCooldown, onNudge)
            ToolbarButton(Icons.Rounded.AttachFile, "Send a file") { pickFile()?.let(onAttach) }
            Spacer(Modifier.weight(1f))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Lock, null, tint = c.textMuted, modifier = Modifier.size(12.dp))
                Spacer(Modifier.width(4.dp))
                Text("Peer-to-peer · no servers", color = c.textMuted, style = MaterialTheme.typography.labelSmall)
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Box(
                Modifier.weight(1f).heightIn(min = 46.dp).clip(RoundedCornerShape(16.dp)).background(c.surfaceAlt)
                    .border(1.dp, c.border, RoundedCornerShape(16.dp)).padding(horizontal = 16.dp, vertical = 13.dp),
            ) {
                if (text.isEmpty()) Text(placeholder, color = c.textMuted, style = MaterialTheme.typography.bodyLarge)
                BasicTextField(
                    value = text,
                    onValueChange = { text = it; if (it.isNotEmpty()) onTyping() },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.text),
                    cursorBrush = SolidColor(c.primary),
                    maxLines = 6,
                    keyboardActions = KeyboardActions.Default,
                    modifier = Modifier.fillMaxWidth().onPreviewKeyEvent { e ->
                        if (e.type == KeyEventType.KeyDown && e.key == Key.Enter && !e.isShiftPressed) {
                            if (text.isNotBlank()) { onSend(text); text = "" }
                            true
                        } else {
                            false
                        }
                    },
                )
            }
            Spacer(Modifier.width(10.dp))
            Box(
                Modifier.size(46.dp).clip(CircleShape).background(c.heroBrush).clickable {
                    if (text.isNotBlank()) { onSend(text); text = "" }
                },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.AutoMirrored.Rounded.Send, "Send", tint = Color.White, modifier = Modifier.size(20.dp))
            }
        }
    }
}

@Composable
private fun ToolbarButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    val c = SqueakerTheme.colors
    Box(Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(8.dp)) {
        Icon(icon, label, tint = c.textMuted, modifier = Modifier.size(21.dp))
    }
}

/** The famous button. Wiggles a little when hovered-free, greyed out during the cooldown. */
@Composable
private fun NudgeButton(cooldown: Boolean, onClick: () -> Unit) {
    val c = SqueakerTheme.colors
    val t = rememberInfiniteTransition()
    val wiggle by t.animateFloat(-1f, 1f, infiniteRepeatable(tween(90), RepeatMode.Reverse))
    Row(
        Modifier.clip(RoundedCornerShape(10.dp))
            .background(if (cooldown) c.surfaceAlt else c.tint)
            .clickable(enabled = !cooldown, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Rounded.Vibration, "Send a Nudge", tint = if (cooldown) c.textMuted else c.accent.c600,
            modifier = Modifier.size(20.dp).offset(x = if (cooldown) 0.dp else (wiggle * 0.8f).dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(if (cooldown) "Wait…" else "Nudge", color = if (cooldown) c.textMuted else c.accent.c700, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun EmojiPicker(onPick: (String) -> Unit) {
    val c = SqueakerTheme.colors
    Column(
        Modifier.width(320.dp).clip(RoundedCornerShape(16.dp)).background(c.surface).border(1.dp, c.border, RoundedCornerShape(16.dp)).padding(12.dp),
    ) {
        Text("Emoticons", color = c.text, style = MaterialTheme.typography.titleMedium)
        Text("Classic codes like :) (L) (Y) work too", color = c.textMuted, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(8.dp))
        LazyVerticalGrid(GridCells.Fixed(8), Modifier.height(190.dp)) {
            items(Emoticons.picker) { e ->
                Box(Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)).clickable { onPick(e) }, contentAlignment = Alignment.Center) {
                    Text(e, fontSize = 20.sp)
                }
            }
        }
    }
}

fun pickFile(): File? {
    val dialog = FileDialog(null as java.awt.Frame?, "Send a file", FileDialog.LOAD)
    dialog.isVisible = true
    val name = dialog.file ?: return null
    return File(dialog.directory, name)
}
