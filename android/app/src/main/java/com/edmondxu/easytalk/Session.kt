package com.edmondxu.easytalk

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class Mode(val key: String, val title: String) {
    CHAT("chat", "对话"),
    LECTURE("lecture", "会议演讲");

    companion object {
        fun from(key: String) = entries.firstOrNull { it.key == key } ?: CHAT
    }
}

/** A message the user typed instead of speaking. */
data class TypedEntry(
    val id: String = UUID.randomUUID().toString(),
    /** Number of utterances that existed when it was sent. */
    val after: Int,
    val original: String,
    val translation: String = "",
    val target: Lang,
    val pending: Boolean = true,
    val error: String? = null,
    /** Who translated it: "ChatGPT" or "离线翻译". */
    val engine: String = "",
    /** Progress note while pending (e.g. downloading the offline language pack). */
    val note: String? = null,
)

sealed class TimelineItem {
    abstract val key: String

    class Spoken(val u: Utterance) : TimelineItem() {
        override val key get() = "u${u.id}"
    }

    class Typed(val t: TypedEntry) : TimelineItem() {
        override val key get() = "t${t.id}"
    }
}

sealed class SuggestStatus {
    object Idle : SuggestStatus()
    object NotConnected : SuggestStatus()
    object Thinking : SuggestStatus()
    class Done(val seconds: Double) : SuggestStatus()
    class Failed(val message: String) : SuggestStatus()
}

/**
 * The live conversation: microphone → Soniox → captions, plus everything
 * ChatGPT adds (polished translation, suggestions, typed text, minutes).
 * Lives as long as the app process, so listening continues with the screen off.
 */
object Session {
    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var mode by mutableStateOf(Mode.from(Prefs.mode))
        private set
    var running by mutableStateOf(false)
        private set
    var status by mutableStateOf("未开始")
        private set
    var level by mutableFloatStateOf(0f)
        private set
    var utterances by mutableStateOf<List<Utterance>>(emptyList())
        private set
    var me by mutableStateOf<Set<String>>(emptySet())
        private set
    var customNames by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    var errorMessage by mutableStateOf<String?>(null)
    var notice by mutableStateOf<String?>(null)
    var suggestions by mutableStateOf<List<Suggestion>>(emptyList())
        private set
    var suggestStatus by mutableStateOf<SuggestStatus>(SuggestStatus.Idle)
        private set
    val typed = mutableStateListOf<TypedEntry>()
    val polished = mutableStateMapOf<String, String>()
    /** ChatGPT's corrected English, keyed by the English sentence ("" = it was already fine). */
    val corrected = mutableStateMapOf<String, String>()
    /** Language pair, fixed for the length of a listening session. */
    var mine by mutableStateOf(Prefs.mine)
        private set
    var theirs by mutableStateOf(Prefs.theirs)
        private set
    /** Set when minutes should be shown (the main screen opens them). */
    var minutesToOpen by mutableStateOf<String?>(null)
    /** This meeting's saved record. */
    var meetingId: String? = null

    private val polishedLang = HashMap<String, Lang>()
    private val polishing = HashSet<String>()
    private val correcting = HashSet<String>()
    private val spokenKeys = HashSet<String>()
    private val speakerNumbers = HashMap<String, Int>()
    private val finals = ArrayList<Token>()
    private var nonFinals: List<Token> = emptyList()
    private var sessionNo = 0
    private var audio: AudioCapture? = null
    private var client: SonioxClient? = null
    private var stopping = false
    private var suggestJob: Job? = null
    private var lastSuggestKey = ""

    fun init(context: Context) {
        app = context.applicationContext
    }

    fun switchMode(m: Mode) {
        if (running) return
        mode = m
        Prefs.mode = m.key
    }

    /** Pick up language changes made in Settings (only while not listening). */
    fun reloadLanguages() {
        if (running) return
        mine = Prefs.mine
        theirs = Prefs.theirs
    }

    // ------------------------------------------------------------ speakers

    fun speakerName(key: String): String {
        if (me.contains(key)) return "我"
        customNames[key]?.let { return it }
        val n = speakerNumbers[key] ?: 1
        if (mode == Mode.LECTURE) return "发言人 $n"
        val others = speakerNumbers.keys.count { !me.contains(it) }
        return if (others <= 1) "对方" else "对方 $n"
    }

    fun renameSpeaker(key: String, name: String) {
        val n = name.trim().take(30)
        customNames = if (n.isEmpty()) customNames - key else customNames + (key to n)
    }

    fun toggleMe(key: String) {
        me = if (me.contains(key)) me - key else me + key
    }

    /** Spoken by me: tagged as me, or spoken in my language. */
    fun isMine(u: Utterance) = me.contains(u.speaker) || u.lang == mine

    val distinctSpeakers: Int get() = utterances.map { it.speaker }.toSet().size

    // ------------------------------------------------------------ text

    /** The best translation we have for this utterance. */
    fun translation(u: Utterance): String = polished[u.enText] ?: u.zhText

    /** Text of this utterance in a given language: the original or the translation. */
    fun text(u: Utterance, lang: Lang): String {
        val orig = u.lang ?: theirs
        val trans = polishedLang[u.enText] ?: u.transLang ?: (if (orig == mine) theirs else mine)
        if (orig == lang) return u.enText
        if (trans == lang) return translation(u)
        val other = if (lang == mine) theirs else mine
        if (orig == other) return translation(u)
        if (trans == other) return u.enText
        return if (lang == mine) translation(u) else u.enText
    }

    val timeline: List<TimelineItem>
        get() {
            val out = ArrayList<TimelineItem>()
            var ti = 0
            utterances.forEachIndexed { i, u ->
                while (ti < typed.size && typed[ti].after <= i) out.add(TimelineItem.Typed(typed[ti++]))
                out.add(TimelineItem.Spoken(u))
            }
            while (ti < typed.size) out.add(TimelineItem.Typed(typed[ti++]))
            return out
        }

    /** The setting, as described to ChatGPT. */
    val settingDescription: String
        get() = if (mode == Mode.LECTURE) {
            val topic = Prefs.topic.trim()
            if (topic.isEmpty()) "A meeting, lecture or presentation." else "A meeting or lecture about: $topic"
        } else Prefs.talkScene.promptSetting

    // ------------------------------------------------------------ start / stop

    fun start() {
        if (running) return
        val own = Prefs.sonioxKey
        if (own.isEmpty() && !PlanStore.paired) {
            errorMessage = "请先连接 EasyTalk 账号：在 plan.edmondxu.com 登录后生成连接码，到右上角设置里点「粘贴」。"
            return
        }
        errorMessage = null
        mine = Prefs.mine
        theirs = Prefs.theirs
        running = true
        stopping = false
        status = "连接中…"
        sessionNo += 1
        val sn = sessionNo
        scope.launch {
            // Your own key if you set one; otherwise a 60-second key through your account.
            val key = if (own.isNotEmpty()) own else try {
                PlanClient.sonioxKey()
            } catch (e: Exception) {
                if (sn == sessionNo) {
                    if (e is PlanException && e.unauthorized) PlanStore.disconnect()
                    errorMessage = "语音识别没有授权：${e.message}"
                    finishStop()
                }
                return@launch
            }
            if (sn != sessionNo || !running) return@launch
            if (stopping) {
                finishStop()
                return@launch
            }
            begin(key, sn)
        }
    }

    private fun begin(key: String, sn: Int) {
        ListenService.start(app)

        val c = SonioxClient(
            onMessage = { msg -> scope.launch { handle(msg, sn) } },
            onClose = { err -> scope.launch { closed(err, sn) } },
        )
        client = c
        c.connect(key, makeConfig())   // key goes in the Authorization header only (Soniox, from Jan 15 2027)

        val a = AudioCapture { data, n, peak ->
            c.sendAudio(data, n)
            scope.launch { if (sn == sessionNo) level = peak }
        }
        try {
            a.start()
            audio = a
            status = "正在听"
            Speaker.recording = true
        } catch (e: Exception) {
            errorMessage = "麦克风启动失败：${e.message}"
            stopping = true
            c.cancel()
            finishStop()
        }
    }

    fun stop() {
        if (!running || stopping) return
        stopping = true
        status = "正在收尾…"
        if (client == null) {   // still fetching the key
            finishStop()
            return
        }
        audio?.stop()
        audio = null
        client?.end()
        val sn = sessionNo
        scope.launch {
            delay(4000)
            if (sessionNo == sn && running) client?.cancel()
        }
    }

    private fun makeConfig(): JSONObject {
        val scene = Prefs.talkScene
        val topic = Prefs.topic.trim()
        val general = JSONArray()
        fun kv(k: String, v: String) = JSONObject().put("key", k).put("value", v)
        if (mode == Mode.LECTURE) {
            general.put(kv("domain", "Meeting, lecture or presentation"))
            if (topic.isNotEmpty()) general.put(kv("topic", topic))
        } else {
            general.put(kv("domain", scene.domain))
        }
        general.put(kv("location", "Toronto, Ontario, Canada"))
        if (mine.code == "yue" || theirs.code == "yue") {
            general.put(kv("chinese_variety", "The Chinese speech is Cantonese (Hong Kong)"))
        }
        val context = JSONObject().put("general", general)
        val parsed = parseTerms(Prefs.terms)
        val allTerms = mergeTerms(parsed.terms, scene.terms)
        if (allTerms.isNotEmpty()) context.put("terms", JSONArray(allTerms))
        if (parsed.translations.isNotEmpty()) {
            val arr = JSONArray()
            parsed.translations.forEach { (s, t) -> arr.put(JSONObject().put("source", s).put("target", t)) }
            context.put("translation_terms", arr)
        }
        val config = JSONObject()
            .put("model", "stt-rt-v5")
            .put("audio_format", "pcm_s16le")
            .put("sample_rate", 16000)
            .put("num_channels", 1)
            .put("language_hints", JSONArray(listOf(theirs.sonioxCode, mine.sonioxCode)))
            .put("enable_language_identification", true)
            .put("enable_speaker_diarization", true)
            .put("enable_endpoint_detection", true)
            .put("max_endpoint_delay_ms", 1500)
            .put("translation", JSONObject().put("type", "two_way")
                .put("language_a", theirs.sonioxCode).put("language_b", mine.sonioxCode))
            .put("context", context)
        if (mode == Mode.LECTURE) {
            config.put("endpoint_latency_adjustment_level", 1)
            config.put("endpoint_sensitivity", 0.5)
        }
        return config
    }

    private fun handle(msg: JSONObject, sn: Int) {
        if (sn != sessionNo) return
        if (msg.has("error_code")) {
            val code = msg.optInt("error_code")
            val hint = if (code == 402) "（Soniox 余额不足，请到控制台充值）" else ""
            errorMessage = "Soniox 错误 $code$hint：${msg.optString("error_message").ifEmpty { msg.optString("error_type") }}"
            stopping = true
            client?.cancel()
            finishStop()
            return
        }
        val tokens = msg.optJSONArray("tokens")
        val nf = ArrayList<Token>()
        var sawEnd = false
        if (tokens != null) {
            for (i in 0 until tokens.length()) {
                val t = Token.from(tokens.getJSONObject(i), "$sn")
                if (t.text.isEmpty()) continue
                if (t.isFinal) {
                    finals.add(t)
                    if (t.text == "<end>") sawEnd = true
                } else {
                    nf.add(t)
                }
            }
        }
        nonFinals = nf
        rebuild()
        if (sawEnd) {
            polishFinished()
            correctFinished()
            learnSpelled()
            if (mode == Mode.CHAT) {
                maybeSuggest()
                maybeAutoSpeak()
            }
        }
        if (msg.optBoolean("finished", false)) client?.cancel()
    }

    private fun closed(error: String?, sn: Int) {
        if (sn != sessionNo || !running) return
        if (!stopping) errorMessage = "连接断开了" + (error?.let { "：$it" } ?: "")
        finishStop()
    }

    private fun finishStop() {
        running = false
        stopping = false
        audio?.stop()
        audio = null
        client = null
        nonFinals = emptyList()
        level = 0f
        Speaker.recording = false
        micMuted.set(false)
        rebuild()
        status = if (errorMessage == null) "已停止" else "出错"
        ListenService.stop(app)
        // Meeting mode: write the minutes when listening stops.
        if (mode == Mode.LECTURE && Prefs.autoMinutes && ChatGPTStore.connected && meetingLines().size >= 3) {
            makeMinutes()
        }
    }

    private fun rebuild() {
        val utts = buildUtterances(finals + nonFinals)
        for (u in utts) if (!speakerNumbers.containsKey(u.speaker)) speakerNumbers[u.speaker] = speakerNumbers.size + 1
        utterances = utts
    }

    fun clear() {
        if (running) return
        finals.clear()
        nonFinals = emptyList()
        me = emptySet()
        customNames = emptyMap()
        speakerNumbers.clear()
        suggestJob?.cancel()
        suggestions = emptyList()
        suggestStatus = SuggestStatus.Idle
        lastSuggestKey = ""
        polished.clear()
        polishedLang.clear()
        polishing.clear()
        corrected.clear()
        correcting.clear()
        spokenKeys.clear()
        typed.clear()
        meetingId = null
        utterances = emptyList()
        status = "未开始"
    }

    // ------------------------------------------------------------ English correction

    /** The correct, complete version of an English sentence, when ChatGPT changed something. */
    fun correction(u: Utterance): String? {
        if (!Prefs.correctOn || u.lang?.code != "en") return null
        return corrected[u.enText]?.takeIf { it.isNotEmpty() }
    }

    /** Ask ChatGPT to fix grammar and usage in each newly finished English sentence. */
    private fun correctFinished() {
        if (!Prefs.correctOn || !ChatGPTStore.connected) return
        val setting = settingDescription
        val spoken = utterances.filter { it.enText.isNotEmpty() }
        for (i in maxOf(0, spoken.size - 6) until spoken.size) {
            val u = spoken[i]
            val key = u.enText
            if (u.lang?.code != "en" || !u.ended || u.en.any { !it.isFinal }) continue
            if (corrected.containsKey(key) || correcting.contains(key) || key.split(' ').size < 2) continue
            correcting.add(key)
            val context = spoken.subList(maxOf(0, i - 2), i).map { it.enText }
            val prompt = buildCorrectPrompt(setting, context, key)
            scope.launch {
                try {
                    val out = ChatGPTClient.complete(Prefs.model, CORRECT_INSTRUCTIONS, prompt)
                    if (correcting.contains(key)) corrected[key] = parseCorrection(key, out) ?: ""
                } catch (e: Exception) {
                    // No correction for this one.
                }
                correcting.remove(key)
            }
        }
    }

    // ------------------------------------------------------------ polished translation

    /** Send each newly finished sentence to ChatGPT for a fluent translation. */
    private fun polishFinished() {
        if (!Prefs.polishOn || !ChatGPTStore.connected) return
        val glossary = parseTerms(Prefs.terms).translations
        val setting = settingDescription
        val spoken = utterances.filter { it.enText.isNotEmpty() }
        val startAt = maxOf(0, spoken.size - 6)
        for (i in startAt until spoken.size) {
            val u = spoken[i]
            val key = u.enText
            if (!u.ended || u.en.any { !it.isFinal } || polished.containsKey(key) || polishing.contains(key)) continue
            val source = u.lang ?: theirs
            if (source != mine && source != theirs) continue
            val target = if (source == mine) theirs else mine
            polishing.add(key)
            val context = spoken.subList(maxOf(0, i - 2), i).map { it.enText }
            val prompt = buildPolishPrompt(setting, glossary, context, key)
            val instructions = polishInstructions(source, target)
            scope.launch {
                try {
                    var text = ChatGPTClient.complete(Prefs.model, instructions, prompt).trim()
                    if (target.noSpaces) text = tidyChinese(text)
                    if (text.isNotEmpty() && polishing.contains(key)) {
                        polishedLang[key] = target
                        polished[key] = text
                    }
                } catch (e: Exception) {
                    // Keep Soniox's translation.
                }
                polishing.remove(key)
            }
        }
    }

    // ------------------------------------------------------------ suggestions

    private fun conversationTurns(): List<Turn> = timeline.mapNotNull { item ->
        when (item) {
            is TimelineItem.Spoken -> if (item.u.enText.isEmpty()) null else Turn(isMine(item.u), item.u.enText)
            is TimelineItem.Typed -> {
                val t = item.t
                if (t.translation.isEmpty() || t.target != theirs) null
                else Turn(true, "${t.original} (said as: ${t.translation})")
            }
        }
    }.takeLast(12)

    /** After the other person finishes a turn, ask ChatGPT for replies. */
    private fun maybeSuggest() {
        if (!Prefs.suggestOn) return
        val turns = conversationTurns()
        val last = turns.lastOrNull() ?: return
        if (last.isMe) return
        val words = last.text.split(Regex("\\s+")).count { it.isNotEmpty() }
        if (words < 2 && last.text.count { it.isLetter() } < 3) return
        val key = "${turns.size}|${last.text}"
        if (key == lastSuggestKey) return
        lastSuggestKey = key
        if (!ChatGPTStore.connected) {
            suggestStatus = SuggestStatus.NotConnected
            return
        }
        requestSuggestions(turns)
    }

    fun refreshSuggestions() {
        val turns = conversationTurns()
        if (turns.isEmpty()) return
        if (!ChatGPTStore.connected) {
            suggestStatus = SuggestStatus.NotConnected
            return
        }
        requestSuggestions(turns)
    }

    fun clearSuggestions() {
        suggestJob?.cancel()
        suggestions = emptyList()
        suggestStatus = SuggestStatus.Idle
    }

    private fun requestSuggestions(turns: List<Turn>) {
        suggestJob?.cancel()
        suggestions = emptyList()
        suggestStatus = SuggestStatus.Thinking
        val prompt = buildSuggestionPrompt(Prefs.talkScene, turns)
        val instructions = suggestInstructions(mine, theirs)
        suggestJob = scope.launch {
            val started = System.currentTimeMillis()
            val buf = StringBuilder()
            try {
                ChatGPTClient.streamText(Prefs.model, instructions, prompt).collect { d ->
                    buf.append(d)
                    var nl = buf.indexOf("\n")
                    while (nl >= 0) {
                        addSuggestion(buf.substring(0, nl))
                        buf.delete(0, nl + 1)
                        nl = buf.indexOf("\n")
                    }
                }
                addSuggestion(buf.toString())
                suggestStatus = SuggestStatus.Done((System.currentTimeMillis() - started) / 1000.0)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                suggestStatus = SuggestStatus.Failed(friendlyChatGPTError(e))
            }
        }
    }

    private fun addSuggestion(line: String) {
        if (suggestions.size >= 3) return
        val item = parseSuggestionLine(line) ?: return
        suggestions = suggestions + Suggestion(suggestions.size, item.first, item.second)
    }

    // ------------------------------------------------------------ speak my words in their language

    /** When I finish a sentence in my own language, read its translation aloud. */
    private fun maybeAutoSpeak() {
        if (!Prefs.autoSpeak) return
        val u = utterances.lastOrNull { it.ended && it.enText.isNotEmpty() } ?: return
        if (u.lang != mine || spokenKeys.contains(u.enText)) return
        val key = u.enText
        spokenKeys.add(key)
        val wait = if (Prefs.polishOn && ChatGPTStore.connected) 3000L else 1000L
        scope.launch {
            val deadline = System.currentTimeMillis() + wait
            while (System.currentTimeMillis() < deadline && !polished.containsKey(key)) delay(150)
            if (!running) return@launch
            val latest = utterances.firstOrNull { it.enText == key } ?: return@launch
            val say = text(latest, theirs)
            if (say.isNotEmpty() && say != key) Speaker.speak(say, theirs)
        }
    }

    fun speakPhrase(text: String) = Speaker.speak(text, theirs)

    // ------------------------------------------------------------ typed text

    fun sendTyped(raw: String) {
        val text = raw.trim().take(4000)
        if (text.isEmpty()) return
        val chatgpt = ChatGPTStore.connected
        val entry = TypedEntry(after = utterances.size, original = text, target = theirs,
            note = if (chatgpt) "ChatGPT 翻译中…" else "离线翻译中…")
        typed.add(entry)
        val glossary = parseTerms(Prefs.terms).translations
        val context = utterances.map { it.enText }.filter { it.isNotEmpty() }.takeLast(4)
        val prompt = buildPolishPrompt(settingDescription, glossary, context, text)
        val instructions = typedInstructions(mine, theirs)
        val m = mine
        val t = theirs

        fun done(target: Lang, translation: String, engine: String) {
            val shown = if (target.noSpaces) tidyChinese(translation) else translation
            update(entry.id) { it.copy(pending = false, target = target, translation = shown, engine = engine, note = null) }
            if (target == t && Prefs.autoSpeak) Speaker.speak(shown, t)
        }

        scope.launch {
            // 1. ChatGPT when connected: best quality, knows the conversation and the word list.
            var failure: String? = null
            if (chatgpt) {
                try {
                    val parsed = parseTyped(ChatGPTClient.complete(Prefs.model, instructions, prompt), m, t)
                    if (parsed != null) {
                        done(parsed.first, parsed.second, "ChatGPT")
                        return@launch
                    }
                    failure = "ChatGPT 返回的格式不对"
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failure = friendlyChatGPTError(e, "ChatGPT 翻译")
                }
                update(entry.id) { it.copy(note = "ChatGPT 不可用，改用离线翻译…") }
            }
            // 2. Otherwise (or if ChatGPT failed): on-device translation (Google ML Kit).
            val from = OfflineTranslator.detect(text, m, t)
            val to = if (from == m) t else m
            var offlineFailure: String? = null
            try {
                val out = OfflineTranslator.translate(text, from, to) {
                    update(entry.id) { it.copy(note = "第一次用，正在下载${from.title}和${to.title}的离线翻译包（各约 30MB）…") }
                }
                done(to, out, "离线翻译")
                return@launch
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                offlineFailure = "离线翻译：${e.message ?: "未知错误"}"
            }
            // 3. Last: Youdao through your account (works in mainland China; the key stays on the Mac).
            if (PlanStore.paired) {
                update(entry.id) { it.copy(note = "改用有道翻译…") }
                try {
                    done(to, PlanClient.translate(text, from, to), "有道翻译")
                    return@launch
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    offlineFailure += "；有道翻译：${e.message ?: "未知错误"}"
                }
            }
            update(entry.id) {
                it.copy(pending = false, note = null, error = listOfNotNull(failure, offlineFailure).joinToString("；"))
            }
        }
    }

    private fun update(id: String, change: (TypedEntry) -> TypedEntry) {
        val i = typed.indexOfFirst { it.id == id }
        if (i >= 0) typed[i] = change(typed[i])
    }

    // ------------------------------------------------------------ word list

    /** A spelled-out word means recognition missed it: add it to the word list. */
    private fun learnSpelled() {
        val current = Prefs.terms
        val known = parseTerms(current).terms.map { it.lowercase() }.toMutableSet()
        val added = ArrayList<String>()
        for (u in utterances.takeLast(3)) {
            if (!u.ended) continue
            for (w in spelledWords(u.enText)) if (w.length >= 3 && known.add(w)) added.add(w)
        }
        if (added.isEmpty()) return
        val trimmed = current.trim()
        Prefs.terms = (if (trimmed.isEmpty()) "" else "$trimmed\n") + added.joinToString("\n")
        notice = "已把 ${added.joinToString("、")} 加入词表，下次点「开始」时生效"
    }

    // ------------------------------------------------------------ ask ChatGPT

    fun askItem(u: Utterance): AskItem {
        val spoken = utterances.filter { it.enText.isNotEmpty() }
        val idx = spoken.indexOfFirst { it.id == u.id }
        val before = if (idx > 0) spoken.subList(maxOf(0, idx - 6), idx) else emptyList()
        val context = before.map { "${if (isMine(it)) "ME" else "THEM"}: ${it.enText}" }
        val orig = u.enText.ifEmpty { translation(u) }
        return AskItem(orig, text(u, mine), context, settingDescription, mine)
    }

    fun askItem(t: TypedEntry): AskItem = AskItem(
        t.original, t.translation,
        utterances.map { it.enText }.filter { it.isNotEmpty() }.takeLast(6).map { "THEM: $it" },
        settingDescription, mine,
    )

    // ------------------------------------------------------------ meeting minutes

    /** Everything said so far, for the meeting minutes. */
    fun meetingLines(): List<MeetingLine> = timeline.mapNotNull { item ->
        when (item) {
            is TimelineItem.Spoken -> if (item.u.enText.isEmpty()) null
                else MeetingLine(speakerName(item.u.speaker), item.u.enText, translation(item.u))
            is TimelineItem.Typed -> if (item.t.translation.isEmpty()) null
                else MeetingLine("我（打字）", item.t.original, item.t.translation)
        }
    }

    /** Save this meeting's transcript and have ChatGPT write the minutes. */
    fun makeMinutes() {
        val lines = meetingLines()
        if (lines.isEmpty()) return
        val existing = meetingId?.let { MeetingStore.record(it) }
        val r = (existing ?: MeetingRecord()).copy(topic = Prefs.topic.trim(), mine = mine.code, lines = lines)
        MeetingStore.save(r)
        meetingId = r.id
        MeetingStore.generate(r.id)
        minutesToOpen = r.id
    }

    /** Plain text of the whole conversation, for "导出". */
    fun exportText(): String {
        val sb = StringBuilder("EasyTalk ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date())}\n")
        if (mode == Mode.LECTURE && Prefs.topic.isNotBlank()) sb.append("主题：${Prefs.topic}\n")
        sb.append("\n")
        val multi = distinctSpeakers > 1
        for (item in timeline) {
            when (item) {
                is TimelineItem.Typed -> {
                    if (item.t.translation.isEmpty()) continue
                    sb.append("【我（打字）】\n${item.t.original}\n${item.t.translation}\n\n")
                }
                is TimelineItem.Spoken -> {
                    val a = text(item.u, theirs)
                    val b = text(item.u, mine)
                    if (a.isEmpty() && b.isEmpty()) continue
                    if (multi) sb.append("【${speakerName(item.u.speaker)}】\n")
                    if (a.isNotEmpty()) sb.append(a).append("\n")
                    if (b.isNotEmpty() && b != a) sb.append(b).append("\n")
                    sb.append("\n")
                }
            }
        }
        return sb.toString()
    }
}
