package com.edmondxu.easytalk

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
private fun TopBar(title: String, onDone: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.padding(start = 8.dp).weight(1f), fontSize = 20.sp, fontWeight = FontWeight.Bold)
        TextButton(onClick = onDone) { Text("完成", fontWeight = FontWeight.Bold) }
    }
}

// ---------------------------------------------------------------- ask ChatGPT

private class AskTurn(val question: String, answer: String = "", failed: Boolean = false) {
    var answer by mutableStateOf(answer)
    var failed by mutableStateOf(failed)
}

/** ChatGPT answers or explains one caption, in my language, with follow-ups. */
@Composable
fun AskScreen(item: AskItem, onDone: () -> Unit) {
    val turns = remember { mutableStateListOf<AskTurn>() }
    var followUp by remember { mutableStateOf("") }
    var job by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val focus = LocalFocusManager.current

    fun ask(question: String?) {
        if (!ChatGPTStore.connected) {
            turns.add(AskTurn(question ?: item.original, "还没有连接 ChatGPT。请在设置里连接后再试。", failed = true))
            return
        }
        val history = turns.filter { !it.failed }.map { QA(it.question, it.answer) }
        val prompt = buildAskPrompt(item, history, question)
        val turn = AskTurn(question ?: item.original)
        turns.add(turn)
        job = scope.launch {
            try {
                ChatGPTClient.streamText(Prefs.model, askInstructions(item.mine), prompt).collect { turn.answer += it }
                if (turn.answer.isEmpty()) {
                    turn.answer = "ChatGPT 没有返回内容，请再试一次。"
                    turn.failed = true
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                turn.answer = friendlyChatGPTError(e, "回答")
                turn.failed = true
            } finally {
                job = null
            }
        }
    }

    LaunchedEffect(Unit) { if (turns.isEmpty()) ask(null) }

    Column(Modifier.fillMaxSize()) {
        TopBar("询问 ChatGPT") { job?.cancel(); onDone() }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant).padding(12.dp)
                ) {
                    Text(item.original, fontWeight = FontWeight.SemiBold, color = EnglishBlue)
                    if (item.translation.isNotEmpty() && item.translation != item.original) {
                        Text(item.translation, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            items(turns.toList()) { t ->
                Column {
                    if (t !== turns.firstOrNull()) {
                        Text(
                            t.question,
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.primaryContainer).padding(10.dp),
                        )
                        Spacer(Modifier.size(8.dp))
                    }
                    if (t.answer.isEmpty() && !t.failed) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("ChatGPT 正在回答…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else if (t.failed) {
                        Text(t.answer, color = MaterialTheme.colorScheme.error)
                    } else {
                        MarkdownText(t.answer)
                        if (job == null || t !== turns.lastOrNull()) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { clipboard.setText(AnnotatedString(t.answer)) }) { Text("复制") }
                                OutlinedButton(onClick = {
                                    Speaker.speak(t.answer.replace(Regex("[*#`_>]"), ""), item.mine)
                                }) { Text("朗读") }
                            }
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = followUp,
                onValueChange = { followUp = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("继续问…") },
                maxLines = 4,
            )
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = {
                    val q = followUp.trim()
                    if (q.isNotEmpty() && job == null) {
                        followUp = ""
                        focus.clearFocus()
                        ask(q)
                    }
                },
                enabled = job == null && followUp.isNotBlank(),
            ) { Text("发送") }
        }
    }
}

// ---------------------------------------------------------------- meeting minutes

/** Minutes of one meeting, with its transcript, copy, share and regenerate. */
@Composable
fun MinutesScreen(id: String, onDone: () -> Unit) {
    val r = MeetingStore.record(id)
    val busy = MeetingStore.generating[id] == true
    val error = MeetingStore.errors[id]
    var showTranscript by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current

    Column(Modifier.fillMaxSize()) {
        TopBar("会议纪要", onDone)
        if (r == null) {
            Text("这条会议记录已删除", Modifier.padding(20.dp))
            return@Column
        }
        TabRow(selectedTabIndex = if (showTranscript) 1 else 0) {
            Tab(selected = !showTranscript, onClick = { showTranscript = false }, text = { Text("纪要") })
            Tab(selected = showTranscript, onClick = { showTranscript = true }, text = { Text("原文记录（${r.lines.size} 段）") })
        }
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (showTranscript) {
                r.lines.forEach { l ->
                    Column(Modifier.padding(bottom = 8.dp)) {
                        Text(l.speaker, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                        Text(l.text, color = EnglishBlue)
                        if (l.translation.isNotEmpty() && l.translation != l.text) {
                            Text(l.translation, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            } else {
                if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
                if (r.minutes.isEmpty() && busy) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("ChatGPT 正在整理会议纪要…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    MarkdownText(r.minutes)
                }
            }
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { MeetingStore.generate(id) }, enabled = !busy && r.lines.isNotEmpty()) {
                Text(if (r.minutes.isEmpty()) "生成纪要" else "重新生成")
            }
            Spacer(Modifier.weight(1f))
            OutlinedButton(onClick = { clipboard.setText(AnnotatedString(r.minutes)) }, enabled = !busy && r.minutes.isNotEmpty()) {
                Text("复制")
            }
            Button(onClick = { shareText(context, r.shareText) }, enabled = !busy) { Text("分享") }
        }
    }
}

/** All saved meetings, newest first. */
@Composable
fun MeetingsScreen(onOpen: (String) -> Unit, onDone: () -> Unit) {
    var deleting by remember { mutableStateOf<MeetingRecord?>(null) }
    Column(Modifier.fillMaxSize()) {
        TopBar("会议记录", onDone)
        if (MeetingStore.records.isEmpty()) {
            Text(
                "还没有会议记录。在「会议演讲」里录音后，点「纪要」生成。",
                Modifier.padding(20.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(MeetingStore.records.toList(), key = { it.id }) { r ->
                Row(
                    Modifier.fillMaxWidth().clickable { onOpen(r.id) }.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(r.title, maxLines = 1)
                        Text("${r.dateText} · ${r.lines.size} 段", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { deleting = r }) { Text("删除", color = MaterialTheme.colorScheme.error) }
                }
                HorizontalDivider()
            }
        }
    }
    deleting?.let { r ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            confirmButton = { TextButton(onClick = { MeetingStore.delete(r.id); deleting = null }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
            title = { Text("删除这条会议记录？") },
            text = { Text(r.title) },
        )
    }
}

// ---------------------------------------------------------------- markdown

private val BOLD = Regex("\\*\\*(.+?)\\*\\*")

private fun inline(s: String): AnnotatedString = buildAnnotatedString {
    var last = 0
    for (m in BOLD.findAll(s)) {
        append(s.substring(last, m.range.first))
        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(m.groupValues[1]) }
        last = m.range.last + 1
    }
    append(s.substring(last))
}

/** Just enough Markdown for answers and minutes: headings, bullets, checkboxes, bold. */
@Composable
fun MarkdownText(text: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (raw in text.lines()) {
            val s = raw.trim()
            when {
                s.isEmpty() -> {}
                s.startsWith("### ") -> Text(inline(s.drop(4)), fontWeight = FontWeight.Bold, fontSize = 16.sp,
                    modifier = Modifier.padding(top = 4.dp))
                s.startsWith("## ") -> Text(inline(s.drop(3)), fontWeight = FontWeight.Bold, fontSize = 18.sp,
                    modifier = Modifier.padding(top = 10.dp))
                s.startsWith("# ") -> Text(inline(s.drop(2)), fontWeight = FontWeight.Bold, fontSize = 22.sp)
                s.startsWith("- [ ] ") || s.startsWith("* [ ] ") -> Text(inline("☐ " + s.drop(6)))
                s.lowercase().startsWith("- [x] ") -> Text(inline("☑ " + s.drop(6)))
                s.startsWith("- ") || s.startsWith("* ") || s.startsWith("• ") ->
                    Text(inline("•  " + s.drop(2)), modifier = Modifier.padding(start = if (raw.startsWith("  ")) 16.dp else 0.dp))
                else -> Text(inline(s), lineHeight = 22.sp)
            }
        }
    }
}
