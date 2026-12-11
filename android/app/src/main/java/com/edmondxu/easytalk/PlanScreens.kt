package com.edmondxu.easytalk

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private val PlanGreen = Color(0xFF1F705C)
private val DoneGreen = Color(0xFF16A34A)

/** The 8-character code in pasted text ("M8EM-A9FN", "m8em a9fn", or inside a sentence). */
fun findPairCode(text: String): String? {
    val m = Regex("[A-Z0-9]{4}[-\\s]?[A-Z0-9]{4}").find(text.uppercase()) ?: return null
    val raw = m.value.filter { it.isLetterOrDigit() }
    return raw.take(4) + "-" + raw.takeLast(4)
}

/** 学习计划 tab: today's plan at a glance, one tap into an activity. */
@Composable
fun PlanScreen() {
    val store = PlanStore
    val scope = rememberCoroutineScope()
    var stack by remember { mutableStateOf<List<PlanRoute>>(emptyList()) }
    var showSettings by remember { mutableStateOf(false) }
    BackHandler(enabled = stack.isNotEmpty()) { stack = stack.dropLast(1) }
    LaunchedEffect(Unit) { store.refresh() }

    val route = stack.lastOrNull()
    if (route != null) {
        PlanActivityScreen(
            route = route,
            onBack = { stack = stack.dropLast(1); scope.launch { store.refresh() } },
            onOpen = { stack = stack.dropLast(1) + it },
        )
        return
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("学习计划", Modifier.padding(start = 8.dp).weight(1f), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            if (store.paired) {
                TextButton(onClick = { scope.launch { store.refresh() } }, enabled = !store.loading) {
                    Text(if (store.loading) "同步中…" else "刷新")
                }
            }
            TextButton(onClick = { showSettings = true }) { Text("设置") }
        }
        if (store.paired) PlanTodayList(onOpen = { stack = stack + it }) else PlanPair()
    }
    if (showSettings) PlanSettingsDialog { showSettings = false }
}

@Composable
private fun PlanPair() {
    val store = PlanStore
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var code by remember { mutableStateOf("") }
    val host = PlanClient.base.substringAfter("://")
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "1. 在电脑或手机浏览器打开 $host，登录后点「在 EasyTalk App 里使用」。\n2. 点「生成连接码」（会自动复制），回到这里点「粘贴」，或手动输入 8 位连接码。",
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant).padding(14.dp),
            lineHeight = 22.sp,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = code,
                onValueChange = { code = it.uppercase() },
                modifier = Modifier.weight(1f),
                label = { Text("连接码") },
                placeholder = { Text("例如 ABCD-2345") },
                singleLine = true,
                textStyle = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
            )
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = {
                val found = clipboard.getText()?.text?.let { findPairCode(it) }
                if (found == null) {
                    store.error = "剪贴板里没有连接码。先在网页上点「生成连接码」。"
                } else {
                    code = found
                    scope.launch { store.pair(found) }   // a pasted code connects right away
                }
            }) { Text("粘贴") }
        }
        Button(
            onClick = { scope.launch { store.pair(code) } },
            enabled = code.count { it.isLetterOrDigit() } == 8 && !store.loading,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = PlanGreen),
        ) {
            if (store.loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
            else Text("连接")
        }
        store.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun PlanTodayList(onOpen: (PlanRoute) -> Unit) {
    val store = PlanStore
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (store.learners.size > 1) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                store.learners.forEach { l ->
                    val on = l.id == store.learnerId
                    Text(
                        l.name,
                        Modifier.clip(RoundedCornerShape(50))
                            .background(if (on) PlanGreen else MaterialTheme.colorScheme.surfaceVariant)
                            .clickable { scope.launch { store.select(l.id) } }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        color = if (on) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (store.offline) {
            Text(
                if (store.pending.isEmpty()) "离线：显示的是上次同步的内容" else "离线：${store.pending.size} 项作答等联网后同步",
                color = Color(0xFFEA580C), fontSize = 13.sp,
            )
        }
        store.error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
        val ov = store.overview
        if (ov != null) {
            if (ov.plans.isEmpty()) Text("还没有学习计划。请在 Plan 网页的「管理」里分配。", color = MaterialTheme.colorScheme.onSurfaceVariant)
            ov.plans.forEachIndexed { i, plan -> PlanCardView(plan, ov.today, primary = i == 0, onOpen = onOpen) }
        } else if (store.loading) {
            Box(Modifier.fillMaxWidth().padding(top = 40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        }
    }
}

@Composable
private fun PlanCardView(plan: PlanSummary, today: String, primary: Boolean, onOpen: (PlanRoute) -> Unit) {
    val store = PlanStore
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .border(if (primary) 1.5.dp else 0.5.dp, if (primary) PlanGreen else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surface)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val sub = listOfNotNull(plan.learnerName, plan.subtitle).filter { it.isNotEmpty() }.joinToString(" · ")
        if (sub.isNotEmpty()) Text(sub, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(plan.title, fontWeight = FontWeight.Bold, fontSize = 17.sp)
        LinearProgressIndicator(
            progress = { plan.doneDays.toFloat() / maxOf(plan.totalDays, 1) },
            modifier = Modifier.fillMaxWidth(),
            color = PlanGreen,
        )
        Text(
            "已完成 ${plan.doneDays}/${plan.totalDays} 天" + (plan.openMistakes?.takeIf { it > 0 }?.let { " · 待复习错题 $it" } ?: ""),
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // The day picked in the strip; null = the plan's current day.
        var selected by remember(plan.id) { mutableStateOf<Int?>(null) }
        val shownIndex = selected ?: plan.today.index
        val isCurrent = shownIndex == plan.today.index
        LaunchedEffect(plan.id, shownIndex, store.generation) { if (!isCurrent) store.loadDay(plan.id, shownIndex) }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            plan.strip.forEach { d ->
                val bg = when (d.status) {
                    "done" -> DoneGreen.copy(alpha = 0.15f)
                    "missed" -> Color.Red.copy(alpha = 0.12f)
                    "partial" -> Color(0xFFEA580C).copy(alpha = 0.15f)
                    else -> MaterialTheme.colorScheme.surfaceVariant
                }
                val on = d.index == shownIndex
                Column(
                    Modifier.widthIn(min = if (d.date == null) 32.dp else 46.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(bg)
                        .border(
                            if (on) 2.dp else if (d.current) 1.dp else 0.dp,
                            if (on) Color(0xFF2563EB) else if (d.current) Color(0xFF2563EB).copy(alpha = 0.45f) else Color.Transparent,
                            RoundedCornerShape(8.dp),
                        )
                        .clickable { selected = if (d.index == plan.today.index) null else d.index }
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(d.date?.let { PlanFormat.short(it) } ?: "${d.index}", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text(PlanFormat.pill(d), fontSize = 11.sp)
                }
            }
        }
        val t: PlanToday? = if (isCurrent) plan.today else store.day(plan.id, shownIndex)
        val date = t?.date ?: plan.strip.firstOrNull { it.index == shownIndex }?.date
        val heading = when {
            plan.finished && isCurrent -> "全部 ${plan.totalDays} 天已完成"
            date != null -> "第 $shownIndex/${plan.totalDays} 天 · ${PlanFormat.date(date)}" + if (date == today) " · 今天" else ""
            else -> "第 $shownIndex/${plan.totalDays} 天"
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(heading, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            if (!isCurrent) TextButton(onClick = { selected = null }) { Text("回到今天", color = PlanGreen, fontWeight = FontWeight.Bold) }
        }
        if (t == null) {
            val err = store.dayErrors["${plan.id}-$shownIndex"]
            if (err != null) Text(err, color = Color(0xFFEA580C), fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp))
            else Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else {
        if (t.title.isNotEmpty()) Text(t.title, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        t.activities.forEach { a ->
            Row(
                Modifier.fillMaxWidth().clickable { onOpen(PlanRoute(plan.id, shownIndex, a.id)) }.padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    PlanFormat.badge(a.type),
                    Modifier.clip(RoundedCornerShape(50)).background(PlanGreen.copy(alpha = if (a.required) 0.15f else 0.06f))
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                    fontSize = 11.sp, fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.width(10.dp))
                Text(a.title + if (a.required) "" else "（选做）", Modifier.weight(1f), fontSize = 15.sp)
                when {
                    store.isPending(plan.id, shownIndex, a.id) -> Text("待同步", color = Color(0xFFEA580C), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    a.done -> Text(a.total?.let { "${a.score ?: 0}/$it" } ?: "✓", color = DoneGreen, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    a.minutes != null -> Text("${a.minutes} 分钟", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            HorizontalDivider()
        }
        val next = t.activities.firstOrNull { !it.done && it.required && !store.isPending(plan.id, shownIndex, it.id) }
            ?: t.activities.firstOrNull { !it.done && !store.isPending(plan.id, shownIndex, it.id) }
        if (next != null) {
            Button(
                onClick = { onOpen(PlanRoute(plan.id, shownIndex, next.id)) },
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                colors = ButtonDefaults.buttonColors(containerColor = PlanGreen),
            ) { Text("${if (isCurrent) "开始" else "去做"}：${next.title}", fontWeight = FontWeight.Bold) }
        } else {
            Text("这一天完成了 ✓", Modifier.fillMaxWidth().padding(8.dp), color = DoneGreen, fontWeight = FontWeight.Bold,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        }
    }
}

@Composable
private fun PlanSettingsDialog(onClose: () -> Unit) {
    var base by remember { mutableStateOf(Prefs.planBase) }
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = { Prefs.planBase = base; onClose() }) { Text("完成") } },
        title = { Text("学习计划 设置") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = base, onValueChange = { base = it }, singleLine = true,
                    label = { Text("Plan 服务器") }, placeholder = { Text(PLAN_DEFAULT_BASE) },
                )
                Text("留空使用 $PLAN_DEFAULT_BASE。学习计划和进度都在 Mac 上的 Plan 里，和网页同步。", fontSize = 12.sp)
                if (PlanStore.paired) {
                    TextButton(onClick = { PlanStore.disconnect(); onClose() }) {
                        Text("断开这台手机", color = MaterialTheme.colorScheme.error)
                    }
                    Text("断开后需要在网页上重新生成连接码。也可以在网页「在 EasyTalk App 里使用」里撤销。", fontSize = 12.sp)
                }
            }
        },
    )
}

// ---------------------------------------------------------------- one activity

/** One activity: quiz (one question per page), lesson cards, or a written task. */
@Composable
private fun PlanActivityScreen(route: PlanRoute, onBack: () -> Unit, onOpen: (PlanRoute) -> Unit) {
    val store = PlanStore
    val scope = rememberCoroutineScope()
    var act by remember(route) { mutableStateOf<PlanActivity?>(null) }
    var retake by remember(route) { mutableStateOf(false) }
    var savedOffline by remember(route) { mutableStateOf(false) }
    var error by remember(route) { mutableStateOf<String?>(null) }

    suspend fun load(again: Boolean = false) {
        if (!again) store.cachedActivity(route)?.let { act = it }
        try {
            act = PlanClient.activity(route, again)
            retake = again
        } catch (e: Exception) {
            if (act == null) error = e.message
        }
    }

    suspend fun submit(a: PlanActivity, sub: JSONObject) {
        val graded = store.submit(a, sub)
        when {
            graded != null -> { act = graded; retake = false }
            store.error == null -> savedOffline = true
            else -> error = store.error
        }
    }

    LaunchedEffect(route) { load() }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ 返回") }
            Text(act?.typeLabel ?: "", Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 17.sp)
        }
        val a = act
        val next = a?.next?.let { PlanRoute(a.enrollmentId, it.dayIndex, it.activityId) }
        when {
            savedOffline -> Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("已保存在手机上", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Spacer(Modifier.size(8.dp))
                Text("现在连不上 Plan。联网后会自动提交，然后就能看到分数和解析。", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            a == null && error != null -> Text(error ?: "", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
            a == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            a.type == "quiz" || a.type == "mistakes" -> {
                val review = a.review
                val view = a.view
                if (a.state == "done" && review != null) {
                    QuizResult(a, review, next, onOpen) { scope.launch { load(again = true) } }
                } else if (view != null) {
                    QuizRun(view) { answers, elapsed ->
                        val sub = JSONObject()
                            .put("item_ids", JSONArray(view.items.map { it.id }))
                            .put("answers", JSONObject(answers))
                        if (elapsed != null) sub.put("elapsed_seconds", elapsed)
                        submit(a, sub)
                    }
                }
            }
            a.type == "lesson" -> LessonView(a, next, onOpen) { submit(a, JSONObject()) }
            else -> TaskView(a, next, onOpen, editing = retake || a.state != "done",
                onSave = { text, checked -> submit(a, JSONObject().put("text", text).put("checked", JSONArray(checked))) },
                onEdit = { scope.launch { load(again = true) } })
        }
    }
}

@Composable
private fun QuizRun(view: PlanContent, onSubmit: suspend (Map<String, String>, Int?) -> Unit) {
    val items = view.items
    val answers = remember { mutableStateMapOf<String, String>() }
    var here by remember { mutableIntStateOf(0) }
    var start by remember { mutableLongStateOf(0L) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var warned by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { while (true) { delay(1000); now = System.currentTimeMillis() } }

    if (items.isEmpty()) {
        Text("这里没有题目。", Modifier.padding(16.dp))
        return
    }
    val limit = (view.timeLimitMinutes ?: 0) * 60
    val used = if (start == 0L) 0 else ((now - start) / 1000).toInt()
    val timer = when {
        start == 0L -> if (limit > 0) "限时 ${PlanFormat.time(limit)} · 答题时开始计时" else "答题时开始计时"
        limit > 0 -> if (used <= limit) "剩余 ${PlanFormat.time(limit - used)}" else "时间到 · 超时 ${PlanFormat.time(used - limit)}"
        else -> "用时 ${PlanFormat.time(used)}"
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().background(DoneGreen.copy(alpha = 0.08f)).padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(timer, Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 13.sp,
                color = if (limit > 0 && used > limit) Color.Red else MaterialTheme.colorScheme.onSurface)
            Text("已答 ${answers.size}/${items.size}", fontWeight = FontWeight.Bold, fontSize = 13.sp)
        }
        val it = items[here.coerceIn(0, items.size - 1)]
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val topic = it.topic?.let { t -> PlanFormat.topics[t] }?.let { n -> " · $n" } ?: ""
            Text("第 ${here + 1} 题 / 共 ${items.size} 题$topic", fontSize = 12.sp, fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(it.stem, fontSize = 19.sp, lineHeight = 26.sp)
            if (!it.code.isNullOrEmpty()) CodeBlock(it.code)
            it.options.forEach { (l, text) ->
                val chosen = answers[it.id] == l
                Row(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (chosen) DoneGreen.copy(alpha = 0.15f) else MaterialTheme.colorScheme.surfaceVariant)
                        .border(if (chosen) 1.5.dp else 0.dp, if (chosen) DoneGreen else Color.Transparent, RoundedCornerShape(12.dp))
                        .clickable {
                            if (start == 0L) start = System.currentTimeMillis()
                            answers[it.id] = l
                            if (here < items.size - 1) scope.launch { delay(250); here += 1 }
                        }
                        .padding(12.dp),
                ) {
                    Text(l, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(10.dp))
                    Text(text)
                }
            }
            it.hint?.let { h -> Expandable("看不懂？显示中文题意") { Text(h) } }
            if (warned) {
                Text("还有 ${items.size - answers.size} 题没答：先排除再猜一个，或者再点一次交卷。",
                    color = Color(0xFFEA580C), fontWeight = FontWeight.Bold)
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items.forEachIndexed { i, q ->
                Box(
                    Modifier.size(30.dp).clip(RoundedCornerShape(7.dp))
                        .background(if (answers.containsKey(q.id)) DoneGreen.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceVariant)
                        .border(if (i == here) 2.dp else 0.dp, if (i == here) Color(0xFF2563EB) else Color.Transparent, RoundedCornerShape(7.dp))
                        .clickable { here = i },
                    contentAlignment = Alignment.Center,
                ) { Text("${i + 1}", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
            }
        }
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { here -= 1 }, enabled = here > 0) { Text("上一题") }
            Spacer(Modifier.weight(1f))
            if (here < items.size - 1) {
                OutlinedButton(onClick = { here += 1 }) { Text("下一题") }
                Spacer(Modifier.width(8.dp))
            }
            Button(
                onClick = {
                    if (answers.size < items.size && !warned) {
                        warned = true
                        here = items.indexOfFirst { q -> !answers.containsKey(q.id) }.takeIf { i -> i >= 0 } ?: here
                    } else {
                        sending = true
                        scope.launch {
                            onSubmit(answers.toMap(), if (start == 0L) null else ((System.currentTimeMillis() - start) / 1000).toInt())
                            sending = false
                        }
                    }
                },
                enabled = !sending,
                colors = ButtonDefaults.buttonColors(containerColor = PlanGreen),
            ) { Text(if (sending) "提交中…" else "交卷") }
        }
    }
}

@Composable
private fun QuizResult(act: PlanActivity, review: PlanContent, next: PlanRoute?, onOpen: (PlanRoute) -> Unit, onRetake: () -> Unit) {
    val items = review.items
    val wrong = items.withIndex().filter { it.value.correct != true }
    val right = items.withIndex().filter { it.value.correct == true }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text("${act.score ?: 0} / ${act.total ?: items.size}", fontSize = 40.sp, fontWeight = FontWeight.Black, color = DoneGreen)
            Spacer(Modifier.weight(1f))
            act.elapsedSeconds?.let { Text("用时 ${PlanFormat.time(it)}", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        if (review.topics.isNotEmpty()) {
            Text(review.topics.entries.sortedBy { it.key }.joinToString(" · ") { (k, v) ->
                "${PlanFormat.topics[k] ?: k} ${v.firstOrNull() ?: 0}/${v.lastOrNull() ?: 0}"
            })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onRetake) { Text("重做") }
            if (next != null) {
                Button(onClick = { onOpen(next) }, colors = ButtonDefaults.buttonColors(containerColor = PlanGreen)) { Text("下一项") }
            }
        }
        if (wrong.isNotEmpty()) {
            Text("错题解析", fontWeight = FontWeight.Bold, fontSize = 17.sp, modifier = Modifier.padding(top = 8.dp))
            wrong.forEach { ReviewItem(it.value, it.index + 1) }
        }
        if (right.isNotEmpty()) {
            Expandable("答对的题（${right.size} 道）· 展开看解析") {
                right.forEach { ReviewItem(it.value, it.index + 1) }
            }
        }
    }
}

@Composable
private fun ReviewItem(item: PlanItem, number: Int) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val label = when {
            item.correct == true -> "✓ 正确"
            item.chosen.isNullOrEmpty() -> "未作答"
            else -> "✗ 错误"
        }
        Text("第 $number 题 · $label", fontSize = 12.sp, fontWeight = FontWeight.Bold,
            color = if (item.correct == true) DoneGreen else Color.Red)
        Text(item.stem)
        if (!item.code.isNullOrEmpty()) CodeBlock(item.code)
        item.options.forEach { (l, text) ->
            val bg = when (l) {
                item.answer -> DoneGreen.copy(alpha = 0.15f)
                item.chosen -> Color.Red.copy(alpha = 0.12f)
                else -> Color.Transparent
            }
            val tag = (if (l == item.answer) "（正确答案）" else "") + (if (l == item.chosen && item.correct != true) "（你的选择）" else "")
            Text("$l  $text$tag", Modifier.fillMaxWidth().background(bg).padding(4.dp), fontSize = 14.sp)
        }
        item.translation?.let { Text("中文题意：$it", fontSize = 14.sp) }
        item.explanation?.let { Text("解析：$it", fontSize = 14.sp) }
        if (item.keywords.isNotEmpty()) {
            Text("关键词：" + item.keywords.joinToString(" · ") { "${it.first} = ${it.second}" }, fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        HorizontalDivider(Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun CodeBlock(code: String) {
    Text(
        code,
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color(0xFF0F172A)).padding(10.dp),
        color = Color.White, fontFamily = FontFamily.Monospace, fontSize = 13.sp,
    )
}

@Composable
private fun Expandable(title: String, content: @Composable () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column {
        Text((if (open) "▾ " else "▸ ") + title, Modifier.clickable { open = !open }.padding(vertical = 6.dp),
            color = MaterialTheme.colorScheme.primary)
        if (open) content()
    }
}

@Composable
private fun Cards(cards: List<PlanCard>) {
    val uri = LocalUriHandler.current
    cards.forEach { c ->
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            c.title?.let { Text(it, fontWeight = FontWeight.Bold) }
            c.body?.let { Text(it, fontSize = 14.sp) }
            c.url?.let { u ->
                Text("打开${c.provider?.let { " $it" } ?: ""} ↗", Modifier.clickable { try { uri.openUri(u) } catch (_: Exception) { } },
                    color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            }
        }
    }
}

@Composable
private fun LessonView(act: PlanActivity, next: PlanRoute?, onOpen: (PlanRoute) -> Unit, onRead: suspend () -> Unit) {
    val v = act.view ?: act.review
    val scope = rememberCoroutineScope()
    var sending by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(act.title, fontWeight = FontWeight.Bold, fontSize = 19.sp)
        v?.intro?.let { Text(it) }
        Cards(v?.cards ?: emptyList())
        if (act.state == "done") {
            Text("已读 ✓", fontWeight = FontWeight.Bold, color = DoneGreen)
            if (next != null) Button(onClick = { onOpen(next) }, colors = ButtonDefaults.buttonColors(containerColor = PlanGreen)) { Text("下一项") }
        } else {
            Button(
                onClick = { sending = true; scope.launch { onRead(); sending = false } },
                enabled = !sending,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = PlanGreen),
            ) { Text(if (sending) "保存中…" else "读完了") }
        }
    }
}

@Composable
private fun TaskView(
    act: PlanActivity, next: PlanRoute?, onOpen: (PlanRoute) -> Unit, editing: Boolean,
    onSave: suspend (String, List<Int>) -> Unit, onEdit: () -> Unit,
) {
    val v = act.view ?: act.review
    val scope = rememberCoroutineScope()
    var text by remember(act) { mutableStateOf(v?.response?.takeIf { it.isNotEmpty() } ?: v?.responseTemplate ?: "") }
    val checked = remember(act) { mutableStateMapOf<Int, Boolean>() }
    var sending by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(act.title, fontWeight = FontWeight.Bold, fontSize = 19.sp)
        v?.instructions?.let { Text(it) }
        v?.instructionsZh?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Cards((v?.resources ?: emptyList()) + (v?.materials ?: emptyList()))
        val steps = v?.steps ?: emptyList()
        if (steps.isNotEmpty()) {
            Text("步骤", fontWeight = FontWeight.Bold)
            steps.forEachIndexed { i, s -> Text("${i + 1}. $s", fontSize = 14.sp) }
        }
        Text("我的输出", fontWeight = FontWeight.Bold)
        if (editing) {
            OutlinedTextField(
                value = text, onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth().heightIn(min = 200.dp),
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            )
            val list = v?.checklist ?: emptyList()
            if (list.isNotEmpty()) {
                Text("完成检查", fontWeight = FontWeight.Bold)
                list.forEachIndexed { i, item ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { checked[i] = checked[i] != true }) {
                        Checkbox(checked = checked[i] == true, onCheckedChange = { c -> checked[i] = c })
                        Text(item, fontSize = 14.sp)
                    }
                }
            }
            Button(
                onClick = {
                    sending = true
                    scope.launch {
                        onSave(text, checked.filterValues { it }.keys.sorted())
                        sending = false
                    }
                },
                enabled = !sending,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = PlanGreen),
            ) { Text(if (sending) "保存中…" else "保存并完成") }
        } else {
            Text(
                (v?.response ?: "").ifEmpty { "（导入的完成记录，没有文字）" },
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(10.dp),
                fontSize = 14.sp,
            )
            v?.modelAnswer?.let { m -> Expandable("参考答案与对照") { Text(m, fontSize = 14.sp) } }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onEdit) { Text("修改") }
                if (next != null) Button(onClick = { onOpen(next) }, colors = ButtonDefaults.buttonColors(containerColor = PlanGreen)) { Text("下一项") }
            }
        }
        val ex = v?.examples ?: emptyList()
        if (ex.isNotEmpty()) Expandable("示例") { Column { ex.forEach { Text("• $it", fontSize = 14.sp) } } }
        val ms = v?.mistakes ?: emptyList()
        if (ms.isNotEmpty()) Expandable("常见错误") { Column { ms.forEach { Text("• $it", fontSize = 14.sp) } } }
    }
}
