package com.edmondxu.easytalk

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(onDone: () -> Unit, onSignIn: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var key by remember { mutableStateOf(Prefs.sonioxKey) }
    var mine by remember { mutableStateOf(Prefs.mineCode) }
    var theirs by remember { mutableStateOf(Prefs.theirsCode) }
    var scene by remember { mutableStateOf(Prefs.scene) }
    var topic by remember { mutableStateOf(Prefs.topic) }
    var terms by remember { mutableStateOf(Prefs.terms) }
    var suggestOn by remember { mutableStateOf(Prefs.suggestOn) }
    var polishOn by remember { mutableStateOf(Prefs.polishOn) }
    var autoSpeak by remember { mutableStateOf(Prefs.autoSpeak) }
    var autoMinutes by remember { mutableStateOf(Prefs.autoMinutes) }
    var model by remember { mutableStateOf(Prefs.model) }
    var models by remember { mutableStateOf(Prefs.models) }
    var record by remember { mutableStateOf(ChatGPTStore.load()) }
    var connecting by remember { mutableStateOf(false) }
    var chatgptMessage by remember { mutableStateOf<String?>(null) }
    val connected = record?.let { it.hasTokens && it.planGranted } ?: false

    // The plan's model list changes as OpenAI adds models: refresh it each time.
    LaunchedEffect(Unit) {
        if (ChatGPTStore.connected) {
            try {
                val list = ChatGPTClient.listModels()
                if (list.isNotEmpty()) {
                    Prefs.models = list
                    models = list
                }
            } catch (_: Exception) { }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("设置", Modifier.padding(start = 8.dp).weight(1f), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            TextButton(onClick = onDone) { Text("完成", fontWeight = FontWeight.Bold) }
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            Section("Soniox")
            OutlinedTextField(
                value = key,
                onValueChange = { key = it; Prefs.sonioxKey = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Soniox API Key") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            )
            Note(if (key.isBlank()) "还没有填写。到 console.soniox.com 创建 API Key 后粘贴到这里。"
                 else "已填写（${key.trim().length} 个字符）。只保存在这台手机上。")

            Section("语言")
            val langs = Langs.all.map { it.code to it.title }
            Picker("我的语言", Langs.get(mine)?.title ?: mine, langs) { mine = it; Prefs.mineCode = it }
            Picker("对方的语言", Langs.get(theirs)?.title ?: theirs, langs) { theirs = it; Prefs.theirsCode = it }
            val a = Langs.get(mine)
            val b = Langs.get(theirs)
            if (a != null && b != null && !a.canPair(b)) {
                Note("这两种语言 Soniox 分不开（例如普通话和粤语），请换一种。", error = true)
            } else {
                Note("对方说的话翻译成我的语言；我说的话翻译成对方的语言，并可以自动朗读。")
            }

            Section("ChatGPT")
            if (connected) {
                SwitchRow("建议回答", suggestOn) { suggestOn = it; Prefs.suggestOn = it }
                SwitchRow("精修翻译", polishOn) { polishOn = it; Prefs.polishOn = it }
                SwitchRow("自动朗读我说的话", autoSpeak) { autoSpeak = it; Prefs.autoSpeak = it }
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    Text("已连接", Modifier.weight(1f))
                    Text(record?.email ?: "ChatGPT", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val options = (if (model in models || model.isEmpty()) models else listOf(model) + models).map { it to it }
                Picker("模型", model, options) { model = it; Prefs.model = it }
                TextButton(onClick = {
                    ChatGPTStore.signOut()
                    record = ChatGPTStore.load()
                    chatgptMessage = "已断开。"
                }) { Text("断开连接", color = MaterialTheme.colorScheme.error) }
                Note("精修翻译：每句话说完后，用 ChatGPT 重新翻译成通顺的话。建议回答、打字翻译、会议纪要也用这个模型。gpt-6-luna 最快。")
            } else {
                Button(
                    onClick = {
                        connecting = true
                        chatgptMessage = null
                        scope.launch {
                            try {
                                ChatGPTAuth.signIn(onSignIn)
                                record = ChatGPTStore.load()
                                val list = try { ChatGPTClient.listModels() } catch (e: Exception) { emptyList() }
                                if (list.isNotEmpty()) {
                                    Prefs.models = list
                                    models = list
                                }
                                if (Prefs.model !in list && list.isNotEmpty()) {
                                    val pick = list.firstOrNull { it == "gpt-6-luna" } ?: list.firstOrNull { it.contains("luna") } ?: list.first()
                                    Prefs.model = pick
                                    model = pick
                                }
                                chatgptMessage = "已连接 ChatGPT。对方说完一轮后，会自动给出建议回答。"
                            } catch (e: Exception) {
                                record = ChatGPTStore.load()
                                chatgptMessage = e.message ?: "登录失败"
                            } finally {
                                connecting = false
                            }
                        }
                    },
                    enabled = !connecting,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (connecting) CircularProgressIndicator(Modifier.padding(end = 8.dp).heightIn(max = 18.dp), strokeWidth = 2.dp)
                    Text("用 ChatGPT 账号登录")
                }
                Note("用你自己的 ChatGPT 订阅额度：建议回答、精修翻译、打字翻译、会议纪要。登录时请允许 Use your ChatGPT plan。用邮箱或 Apple 登录（Google 登录在应用内网页里可能被拦）。")
            }
            chatgptMessage?.let { Note(it) }

            Section("对话场景")
            Picker("场景", TalkScene.from(scene).title, TalkScene.entries.map { it.key to it.title }) {
                scene = it; Prefs.scene = it
            }
            Note("场景会告诉语音识别和 ChatGPT 你在什么地方，工作和购物场景还会加入常用的商品词。")

            Section("会议演讲")
            OutlinedTextField(
                value = topic,
                onValueChange = { topic = it; Prefs.topic = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("主题（可选），例如：Q3 sales review") },
                singleLine = true,
            )
            SwitchRow("停止后自动生成会议纪要", autoMinutes) { autoMinutes = it; Prefs.autoMinutes = it }
            Note("纪要由 ChatGPT 根据录音整理：要点、决定、待办。长按一段发言可以给发言人改名。")

            Section("词表")
            OutlinedTextField(
                value = terms,
                onValueChange = { terms = it; Prefs.terms = it },
                modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp),
                placeholder = { Text("每行一个词，例如：\nOHIP = 安省医保\ndue on Monday") },
            )
            Note("常听错的词放这里，识别会更准；「英文 = 中文」还会固定译法。下次点「开始」时生效。")
            Spacer(Modifier.padding(24.dp))
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(
        title,
        Modifier.padding(top = 18.dp, bottom = 6.dp),
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
    )
    HorizontalDivider()
}

@Composable
private fun Note(text: String, error: Boolean = false) {
    Text(
        text,
        Modifier.padding(vertical = 4.dp),
        fontSize = 12.sp,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun SwitchRow(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = value, onCheckedChange = onChange)
    }
}

/** A row that opens a menu of (value, label) options. */
@Composable
fun Picker(label: String, current: String, options: List<Pair<String, String>>, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.fillMaxWidth().clickable { open = true }.padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, Modifier.weight(1f))
            Text("$current ▾", color = MaterialTheme.colorScheme.primary)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (value, text) ->
                DropdownMenuItem(text = { Text(text) }, onClick = { onPick(value); open = false })
            }
        }
    }
}
