@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.edmondxu.easytalk

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

@Composable
fun MainScreen(onStart: () -> Unit, onSettings: () -> Unit, onAsk: (AskItem) -> Unit, onMeetings: () -> Unit) {
    val s = Session
    var renaming by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        // Header
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusBadge(s.status, s.running)
            Spacer(Modifier.weight(1f))
            Text("EasyTalk", fontWeight = FontWeight.Bold, fontSize = 20.sp)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onSettings, enabled = !s.running) {
                Icon(Icons.Filled.Settings, contentDescription = "设置")
            }
        }
        TabRow(selectedTabIndex = s.mode.ordinal) {
            Mode.entries.forEach { m ->
                Tab(
                    selected = s.mode == m,
                    onClick = { s.switchMode(m) },
                    enabled = !s.running,
                    text = { Text(m.title) },
                )
            }
        }
        Text(
            "${s.theirs.title} ⇄ ${s.mine.title}",
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )

        Box(Modifier.weight(1f).fillMaxWidth()) {
            Transcript(onAsk = onAsk, onRename = { renaming = it })
            val note = s.notice
            if (note != null) {
                Surface(
                    Modifier.align(Alignment.TopCenter).padding(top = 6.dp),
                    shape = RoundedCornerShape(50),
                    tonalElevation = 6.dp,
                    shadowElevation = 4.dp,
                ) {
                    Text(note, Modifier.padding(horizontal = 14.dp, vertical = 8.dp), fontSize = 13.sp)
                }
                LaunchedEffect(note) {
                    delay(4000)
                    if (s.notice == note) s.notice = null
                }
            }
        }

        TypeBar()
        if (s.mode == Mode.CHAT) {
            ChatBars()
        } else {
            LectureBar(onMeetings = onMeetings)
        }
        Controls(onStart = onStart, onClear = { confirmClear = true })
    }

    s.errorMessage?.let { msg ->
        AlertDialog(
            onDismissRequest = { s.errorMessage = null },
            confirmButton = { TextButton(onClick = { s.errorMessage = null }) { Text("好") } },
            title = { Text("提示") },
            text = { Text(msg) },
        )
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            confirmButton = { TextButton(onClick = { s.clear(); confirmClear = false }) { Text("清空") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } },
            title = { Text("清空当前记录？") },
        )
    }
    renaming?.let { key ->
        var name by remember(key) { mutableStateOf(s.customNames[key] ?: "") }
        AlertDialog(
            onDismissRequest = { renaming = null },
            confirmButton = { TextButton(onClick = { s.renameSpeaker(key, name); renaming = null }) { Text("好") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("取消") } },
            title = { Text("给发言人改名") },
            text = {
                Column {
                    Text("会议纪要里会用这个名字", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true,
                        placeholder = { Text("名字，例如 Linda") })
                }
            },
        )
    }
}

@Composable
private fun StatusBadge(text: String, running: Boolean) {
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(8.dp).clip(CircleShape)
                .background(if (running) Color(0xFF22C55E) else Color.Gray)
        )
        Spacer(Modifier.width(6.dp))
        Text(text, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// ---------------------------------------------------------------- transcript

@Composable
private fun Transcript(onAsk: (AskItem) -> Unit, onRename: (String) -> Unit) {
    val s = Session
    val entries = s.timeline
    val state = rememberLazyListState()
    val lastLen = entries.lastOrNull()?.let {
        when (it) {
            is TimelineItem.Spoken -> it.u.enText.length + it.u.zhText.length
            is TimelineItem.Typed -> it.t.translation.length
        }
    } ?: 0
    LaunchedEffect(entries.size, lastLen) {
        if (entries.isNotEmpty()) state.animateScrollToItem(entries.size - 1)
    }
    if (entries.isEmpty()) {
        Hint()
        return
    }
    val fontSize = Ui.fontSize
    LazyColumn(
        state = state,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(entries, key = { it.key }) { item ->
            when (item) {
                is TimelineItem.Typed -> TypedBubble(item.t, onAsk)
                is TimelineItem.Spoken -> if (s.mode == Mode.LECTURE) {
                    Paragraph(item.u, fontSize, onAsk, onRename)
                } else {
                    Bubble(item.u, onAsk, onRename)
                }
            }
        }
    }
}

@Composable
private fun Hint() {
    val s = Session
    val text = if (s.mode == Mode.CHAT) {
        "点下方「开始」，把手机放在你和对方之间。\n\n" +
            "对方说的话显示原文和大字翻译；你说${s.mine.title}，会翻译成${s.theirs.title}显示在右边，并自动朗读给对方听。\n\n" +
            "如果你也说${s.theirs.title}，点一下那条字幕上的标签，标成「我」。\n\n" +
            "不方便开口时，在下面的输入框打字，ChatGPT 帮你翻译。"
    } else {
        "「会议演讲」模式：适合开会、听讲座、工作谈话。\n\n" +
            "点「开始」后实时显示双语字幕，分开每位发言人。点「停止」后自动生成会议纪要（要点、决定、待办）。\n\n" +
            "可以在设置里填会议主题，识别专业词会更准。"
    }
    Text(
        text,
        Modifier.padding(20.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        lineHeight = 22.sp,
    )
}

@Composable
private fun Bubble(u: Utterance, onAsk: (AskItem) -> Unit, onRename: (String) -> Unit) {
    val s = Session
    val mineSide = s.isMine(u)
    val big = s.text(u, s.mine)
    val small = s.text(u, s.theirs)
    if (big.isEmpty() && small.isEmpty()) return
    var menu by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth(), contentAlignment = if (mineSide) Alignment.CenterEnd else Alignment.CenterStart) {
        Column(
            Modifier
                .padding(start = if (mineSide) 40.dp else 0.dp, end = if (mineSide) 0.dp else 40.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(
                    if (mineSide) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceVariant
                )
                .combinedClickable(onClick = {}, onLongClick = { menu = true })
                .padding(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val tagged = s.me.contains(u.speaker)
                Text(
                    s.speakerName(u.speaker) + if (tagged) " · 不是我" else if (!mineSide) " · 这是我?" else "",
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable { s.toggleMe(u.speaker) }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.weight(1f, fill = false))
                if (big.isNotEmpty()) {
                    Text("🔊", Modifier.clickable { Speaker.speak(big, s.mine) }.padding(start = 8.dp), fontSize = 16.sp)
                }
            }
            if (big.isNotEmpty()) {
                Text(big, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, lineHeight = 27.sp)
            }
            if (small.isNotEmpty() && small != big) {
                Text(small, fontSize = 15.sp, color = EnglishBlue, lineHeight = 21.sp)
            }
            s.correction(u)?.let { FixBox(it, 15f) }
            if (u.hasPending) {
                Text("…", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        CaptionMenu(menu, { menu = false }, u, onAsk, onRename)
    }
}

@Composable
private fun Paragraph(u: Utterance, fontSize: Float, onAsk: (AskItem) -> Unit, onRename: (String) -> Unit) {
    val s = Session
    val big = s.text(u, s.mine)
    val small = s.text(u, s.theirs)
    if (big.isEmpty() && small.isEmpty()) return
    var menu by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().combinedClickable(onClick = {}, onLongClick = { menu = true })) {
            if (s.distinctSpeakers > 1) {
                Text(
                    s.speakerName(u.speaker),
                    Modifier.clickable { onRename(u.speaker) },
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (big.isNotEmpty()) {
                Text(big, fontSize = fontSize.sp, fontWeight = FontWeight.SemiBold, lineHeight = (fontSize * 1.35f).sp)
            }
            if (!Ui.mineOnly && small.isNotEmpty() && small != big) {
                Text(small, fontSize = (fontSize * 0.62f).sp, color = EnglishBlue, lineHeight = (fontSize * 0.85f).sp)
            }
            if (!Ui.mineOnly) s.correction(u)?.let { FixBox(it, fontSize * 0.62f) }
            HorizontalDivider(Modifier.padding(top = 8.dp))
        }
        CaptionMenu(menu, { menu = false }, u, onAsk, onRename)
    }
}

/** ChatGPT's correct, complete version of an English sentence. */
@Composable
private fun FixBox(text: String, size: Float) {
    val green = androidx.compose.ui.graphics.Color(0xFF16A34A)
    Column(
        Modifier
            .padding(top = 4.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(green.copy(alpha = 0.10f))
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Text("✏️ 正确说法", fontSize = 11.sp, color = green)
        Text(text, fontSize = size.sp, lineHeight = (size * 1.4f).sp)
    }
}

@Composable
private fun CaptionMenu(open: Boolean, onClose: () -> Unit, u: Utterance, onAsk: (AskItem) -> Unit, onRename: (String) -> Unit) {
    val s = Session
    val clipboard = LocalClipboardManager.current
    val original = u.enText
    val translated = s.translation(u)
    DropdownMenu(expanded = open, onDismissRequest = onClose) {
        if (original.isNotEmpty()) {
            DropdownMenuItem(text = { Text("复制原文") }, onClick = { clipboard.setText(AnnotatedString(original)); onClose() })
        }
        if (translated.isNotEmpty() && translated != original) {
            DropdownMenuItem(text = { Text("复制翻译") }, onClick = { clipboard.setText(AnnotatedString(translated)); onClose() })
            DropdownMenuItem(text = { Text("复制原文和翻译") }, onClick = {
                clipboard.setText(AnnotatedString("$original\n$translated")); onClose()
            })
        }
        s.correction(u)?.let { fix ->
            DropdownMenuItem(text = { Text("复制正确说法") }, onClick = { clipboard.setText(AnnotatedString(fix)); onClose() })
        }
        DropdownMenuItem(text = { Text("询问 ChatGPT") }, onClick = { onClose(); onAsk(s.askItem(u)) })
        if (!s.me.contains(u.speaker)) {
            DropdownMenuItem(text = { Text("给「${s.speakerName(u.speaker)}」改名") }, onClick = { onClose(); onRename(u.speaker) })
        }
    }
}

@Composable
private fun TypedBubble(t: TypedEntry, onAsk: (AskItem) -> Unit) {
    val s = Session
    val toThem = t.target == s.theirs
    var menu by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Column(
            Modifier
                .padding(start = 40.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.primaryContainer)
                .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
                .combinedClickable(onClick = {}, onLongClick = { menu = true })
                .padding(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    (if (toThem || t.pending) "⌨️ 我" else "⌨️ 查意思") + if (t.engine.isNotEmpty() && t.engine != "ChatGPT") " · ${t.engine}" else "",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.weight(1f, fill = false))
                if (!t.pending && t.error == null && t.translation.isNotEmpty()) {
                    Text("🔊", Modifier.clickable { Speaker.speak(t.translation, t.target) }.padding(start = 8.dp), fontSize = 16.sp)
                }
            }
            when {
                t.pending -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(t.note ?: "翻译中…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                t.error != null -> Text(t.error, color = MaterialTheme.colorScheme.error)
                else -> Text(t.translation, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, lineHeight = 27.sp)
            }
            Text(t.original, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("复制原文") }, onClick = { clipboard.setText(AnnotatedString(t.original)); menu = false })
            if (t.translation.isNotEmpty()) {
                DropdownMenuItem(text = { Text("复制翻译") }, onClick = { clipboard.setText(AnnotatedString(t.translation)); menu = false })
            }
            DropdownMenuItem(text = { Text("询问 ChatGPT") }, onClick = { menu = false; onAsk(s.askItem(t)) })
        }
    }
}

// ---------------------------------------------------------------- bottom bars

@Composable
private fun TypeBar() {
    var text by remember { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val send = {
        if (text.isNotBlank()) {
            Session.sendTyped(text)
            text = ""
            focus.clearFocus()  // hide the keyboard to make room for the translation
        }
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier.weight(1f),
            placeholder = { Text("输入文字，ChatGPT 翻译…") },
            maxLines = 4,
        )
        Spacer(Modifier.width(8.dp))
        Button(onClick = send, enabled = text.isNotBlank()) { Text("翻译") }
    }
}

@Composable
private fun ChatBars() {
    val s = Session
    var suggestOn by remember { mutableStateOf(Prefs.suggestOn) }
    var autoSpeak by remember { mutableStateOf(Prefs.autoSpeak) }
    if (suggestOn) SuggestionPanel()
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Chip(if (suggestOn) "💡 建议" else "💡 关", on = suggestOn) {
            suggestOn = !suggestOn
            Prefs.suggestOn = suggestOn
            if (!suggestOn) s.clearSuggestions()
        }
        Chip(if (autoSpeak) "🔊 自动朗读" else "🔇 不朗读", on = autoSpeak) {
            autoSpeak = !autoSpeak
            Prefs.autoSpeak = autoSpeak
        }
        // Quick phrases: label in my language, sentence in theirs.
        val says = s.theirs.phrases
        if (says.size == 6) {
            val labels = Langs.phrases(s.mine)
            says.forEachIndexed { i, p ->
                Chip(labels.getOrNull(i)?.first ?: p.first, on = false) { s.speakPhrase(p.second) }
            }
        }
    }
}

@Composable
private fun SuggestionPanel() {
    val s = Session
    val st = s.suggestStatus
    if (st is SuggestStatus.Idle && s.suggestions.isEmpty()) return
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val label = when (st) {
                is SuggestStatus.Thinking -> "ChatGPT 正在想…"
                is SuggestStatus.NotConnected -> "连接 ChatGPT 后会给出建议回答（设置里连接）"
                is SuggestStatus.Done -> "建议回答 · %.1fs".format(st.seconds)
                is SuggestStatus.Failed -> st.message
                else -> "建议回答"
            }
            Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            if (st !is SuggestStatus.Thinking) {
                Text("↻", Modifier.clickable { s.refreshSuggestions() }.padding(horizontal = 6.dp), fontSize = 16.sp)
            }
        }
        s.suggestions.forEach { sug ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .clickable { Speaker.speak(sug.say, s.theirs) }
                    .padding(8.dp)
            ) {
                Text(sug.say, fontWeight = FontWeight.SemiBold, color = EnglishBlue)
                if (sug.meaning.isNotEmpty()) Text(sug.meaning, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun LectureBar(onMeetings: () -> Unit) {
    val s = Session
    val context = LocalContext.current
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Chip("仅看${s.mine.title}", on = Ui.mineOnly) { Ui.mineOnly = !Ui.mineOnly }
        Chip("A−", on = false) { Ui.fontSize = maxOf(18f, Ui.fontSize - 2f) }
        Chip("A+", on = false) { Ui.fontSize = minOf(40f, Ui.fontSize + 2f) }
        Chip("纪要", on = true) {
            if (s.meetingLines().isEmpty()) s.notice = "还没有会议内容" else s.makeMinutes()
        }
        Chip("记录", on = false, onClick = onMeetings)
        Chip("导出", on = false) { shareText(context, s.exportText()) }
    }
}

@Composable
private fun Chip(label: String, on: Boolean, onClick: () -> Unit) {
    Text(
        label,
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 14.sp,
    )
}

@Composable
private fun Controls(onStart: () -> Unit, onClear: () -> Unit) {
    val s = Session
    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp)) {
        if (s.running) {
            Box(
                Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Box(
                    Modifier.fillMaxWidth(minOf(1f, s.level * 3f)).height(3.dp)
                        .background(Color(0xFF22C55E))
                )
            }
            Spacer(Modifier.height(6.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = onClear, enabled = !s.running) { Text("清空") }
            Spacer(Modifier.width(10.dp))
            Button(
                onClick = { if (s.running) s.stop() else onStart() },
                modifier = Modifier.weight(1f).height(52.dp),
                colors = if (s.running) ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626))
                else ButtonDefaults.buttonColors(),
            ) {
                Text(if (s.running) "停止" else "开始", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** Display settings that several composables read. */
object Ui {
    private var _mineOnly by mutableStateOf(Prefs.mineOnly)
    var mineOnly: Boolean
        get() = _mineOnly
        set(v) { _mineOnly = v; Prefs.mineOnly = v }

    private var _fontSize by mutableStateOf(Prefs.fontSize)
    var fontSize: Float
        get() = _fontSize
        set(v) { _fontSize = v; Prefs.fontSize = v }
}
