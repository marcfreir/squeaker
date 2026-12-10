package app.squeaker.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squeaker.ui.components.DesktopActions
import app.squeaker.ui.state.AppController

private val ConsoleBg = Color(0xFF14101F)
private val ConsoleText = Color(0xFFE4DDF5)
private val ConsoleDim = Color(0xFF8E84A8)
private val ConsoleCmd = Color(0xFFC4B5FD)
private val ConsoleOut = Color(0xFF93C5FD)   // → sent
private val ConsoleIn = Color(0xFF86EFAC)    // ← received
private val ConsoleBad = Color(0xFFFCA5A5)

private enum class Filter(val label: String) { ALL("All"), NETWORK("Connections"), CHAT("Messages"), FILES("Files"), FRAMES("Frames") }

/**
 * A terminal-like view of what Squeaker is doing: connections, messages and files going in and out
 * (who, type and size, never contents), plus commands like `peers`, `ping`, `probe` and `trace on`.
 */
@Composable
fun ConsoleScreen(controller: AppController) {
    val lines by controller.consoleLines.collectAsState()
    var input by remember { mutableStateOf(TextFieldValue("")) }
    val history = remember { mutableStateListOf<String>() }
    var historyPos by remember { mutableIntStateOf(-1) }
    var filter by remember { mutableStateOf(Filter.ALL) }
    var follow by remember { mutableStateOf(true) }
    val focus = remember { FocusRequester() }
    val list = rememberLazyListState()

    val shown = remember(lines, filter) { lines.filter { matches(it, filter) } }
    LaunchedEffect(shown.size, follow) {
        if (follow && shown.isNotEmpty()) list.scrollToItem(shown.size - 1)
    }
    LaunchedEffect(Unit) { focus.requestFocus() }

    fun submit() {
        val cmd = input.text.trim()
        if (cmd.isEmpty()) return
        history.remove(cmd)
        history.add(cmd)
        historyPos = -1
        controller.runCommand(cmd)
        input = TextFieldValue("")
        follow = true
    }

    Column(Modifier.fillMaxSize().background(ConsoleBg)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Console", color = ConsoleText, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.width(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                Filter.entries.forEach { f -> Chip(f.label, f == filter) { filter = f } }
            }
            Chip(if (follow) "Following" else "Paused", follow) { follow = !follow }
            Spacer(Modifier.width(6.dp))
            Chip("Copy", false) { DesktopActions.copy(shown.joinToString("\n")) }
            Spacer(Modifier.width(6.dp))
            Chip("Clear", false) { controller.runCommand("clear") }
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp)) {
            SelectionContainer {
                LazyColumn(state = list, modifier = Modifier.fillMaxSize()) {
                    itemsIndexed(shown) { _, line ->
                        Text(line, color = colorFor(line), fontFamily = FontFamily.Monospace, fontSize = 12.5.sp, lineHeight = 17.sp)
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(12.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF221A33)).padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("squeak>", color = ConsoleCmd, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f)) {
                if (input.text.isEmpty()) Text("help, status, peers, ping jimmy, probe 192.168.0.12, trace on…",
                    color = ConsoleDim, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                BasicTextField(
                    value = input,
                    onValueChange = { input = it },
                    singleLine = true,
                    textStyle = TextStyle(color = ConsoleText, fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                    cursorBrush = SolidColor(ConsoleCmd),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).onPreviewKeyEvent { e ->
                        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (e.key) {
                            Key.Enter, Key.NumPadEnter -> { submit(); true }
                            Key.DirectionUp -> {
                                if (history.isNotEmpty()) {
                                    historyPos = if (historyPos == -1) history.lastIndex else (historyPos - 1).coerceAtLeast(0)
                                    input = TextFieldValue(history[historyPos], TextRange(history[historyPos].length))
                                }
                                true
                            }
                            Key.DirectionDown -> {
                                if (historyPos != -1) {
                                    historyPos++
                                    val text = if (historyPos > history.lastIndex) { historyPos = -1; "" } else history[historyPos]
                                    input = TextFieldValue(text, TextRange(text.length))
                                }
                                true
                            }
                            Key.Tab -> {
                                val word = input.text.trim()
                                if (' ' !in word) {
                                    val options = controller.completeCommand(word)
                                    if (options.size == 1) input = TextFieldValue(options[0] + " ", TextRange(options[0].length + 1))
                                    else if (options.size > 1) controller.runCommand("help")
                                }
                                true
                            }
                            else -> false
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        label,
        color = if (selected) Color.White else ConsoleDim,
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(if (selected) Color(0xFF6D28D9) else Color(0xFF221A33))
            .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 5.dp),
    )
}

private fun colorFor(line: String): Color {
    val body = line.substringAfter("  ", line)
    val sent = body.startsWith("→") || body.startsWith("message →") || body.startsWith("file →") || body.startsWith("nudge →")
    val received = body.startsWith("←") || body.startsWith("message ←") || body.startsWith("file offer ←") || body.startsWith("nudge ←")
    val bad = listOf("failed", "error", "timed out", "refused", "closed", "no reply", "rejected", "NO ").any { it in line }
    return when {
        line.startsWith("> ") -> ConsoleCmd
        sent -> ConsoleOut
        received -> ConsoleIn
        bad -> ConsoleBad
        body.startsWith("----") -> ConsoleDim
        else -> ConsoleText
    }
}

private fun matches(line: String, f: Filter): Boolean {
    if (f == Filter.ALL || line.isEmpty() || line.startsWith("> ") || !line.first().isDigit()) return true
    val body = line.substringAfter("  ", line)
    return when (f) {
        Filter.ALL -> true
        Filter.FRAMES -> body.startsWith("→") || body.startsWith("←")
        Filter.CHAT -> body.startsWith("message") || body.startsWith("nudge") || "confirmed delivery" in body || "contact request" in body
        Filter.FILES -> body.startsWith("file") || body.startsWith("transfer")
        Filter.NETWORK -> !(body.startsWith("→") || body.startsWith("←") || body.startsWith("message") || body.startsWith("nudge") ||
            body.startsWith("file") || body.startsWith("transfer"))
    }
}
