package com.edmondxu.easytalk

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.UUID

/** One line of a meeting, as sent for the minutes. */
data class MeetingLine(val speaker: String, val text: String, val translation: String)

/** A saved meeting: what was said and the minutes ChatGPT wrote from it. */
data class MeetingRecord(
    val id: String = UUID.randomUUID().toString(),
    val date: Long = System.currentTimeMillis(),
    val topic: String = "",
    val mine: String = "zh",
    val lines: List<MeetingLine> = emptyList(),
    val minutes: String = "",
) {
    val dateText: String get() = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(date))

    /** The minutes' own title (first "# " line), else the topic, else the date. */
    val title: String
        get() = minutes.lines().firstOrNull { it.startsWith("# ") }?.removePrefix("# ")?.trim()
            ?: topic.ifEmpty { "会议 $dateText" }

    /** Minutes plus the transcript, for sharing. */
    val shareText: String
        get() {
            val transcript = lines.joinToString("\n\n") { l ->
                "【${l.speaker}】\n${l.text}" + if (l.translation.isNotEmpty() && l.translation != l.text) "\n${l.translation}" else ""
            }
            return (if (minutes.isNotEmpty()) "$minutes\n\n" else "") + "———— 原文记录 ————\n\n$transcript"
        }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("date", date); put("topic", topic); put("mine", mine); put("minutes", minutes)
        put("lines", JSONArray().apply {
            lines.forEach { put(JSONObject().put("speaker", it.speaker).put("text", it.text).put("translation", it.translation)) }
        })
    }

    companion object {
        fun fromJson(o: JSONObject): MeetingRecord {
            val arr = o.optJSONArray("lines") ?: JSONArray()
            val lines = (0 until arr.length()).map {
                val l = arr.getJSONObject(it)
                MeetingLine(l.optString("speaker"), l.optString("text"), l.optString("translation"))
            }
            return MeetingRecord(
                id = o.getString("id"), date = o.optLong("date"), topic = o.optString("topic"),
                mine = o.optString("mine", "zh"), lines = lines, minutes = o.optString("minutes"),
            )
        }
    }
}

/**
 * Meetings kept on this phone (files/meetings.json). Minutes are written here,
 * so they keep generating and get saved even if the screen is closed.
 */
object MeetingStore {
    private lateinit var file: File
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val jobs = HashMap<String, Job>()

    val records = mutableStateListOf<MeetingRecord>()
    val generating = mutableStateMapOf<String, Boolean>()
    val errors = mutableStateMapOf<String, String>()

    fun init(context: Context) {
        file = File(context.filesDir, "meetings.json")
        try {
            val arr = JSONArray(file.readText())
            for (i in 0 until arr.length()) records.add(MeetingRecord.fromJson(arr.getJSONObject(i)))
        } catch (_: Exception) { }
    }

    fun record(id: String): MeetingRecord? = records.firstOrNull { it.id == id }

    fun save(r: MeetingRecord, persist: Boolean = true) {
        val i = records.indexOfFirst { it.id == r.id }
        if (i >= 0) records[i] = r else records.add(0, r)
        if (persist) write()
    }

    fun delete(id: String) {
        jobs.remove(id)?.cancel()
        records.removeAll { it.id == id }
        write()
    }

    private fun write() {
        val arr = JSONArray()
        records.forEach { arr.put(it.toJson()) }
        try { file.writeText(arr.toString()) } catch (_: Exception) { }
    }

    /** Ask ChatGPT for the minutes of a saved meeting, streaming them into the record. */
    fun generate(id: String) {
        val r = record(id) ?: return
        jobs.remove(id)?.cancel()
        errors.remove(id)
        if (!ChatGPTStore.connected) {
            errors[id] = "还没有连接 ChatGPT。请在设置里连接后再试。"
            return
        }
        save(r.copy(minutes = ""))
        generating[id] = true
        val mine = Langs.get(r.mine) ?: Langs.zh
        val instructions = minutesInstructions(mine)
        val prompt = buildMinutesPrompt(r, r.dateText)
        jobs[id] = scope.launch {
            val sb = StringBuilder()
            var last = 0L
            try {
                ChatGPTClient.streamText(Prefs.model, instructions, prompt).collect { d ->
                    sb.append(d)
                    val now = System.currentTimeMillis()
                    if (now - last > 250) {
                        last = now
                        record(id)?.let { save(it.copy(minutes = sb.toString()), persist = false) }
                    }
                }
                if (sb.isBlank()) errors[id] = "ChatGPT 没有返回内容，请再试一次。"
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                errors[id] = friendlyChatGPTError(e, "会议纪要")
            } finally {
                record(id)?.let { save(it.copy(minutes = sb.toString())) }
                generating.remove(id)
                jobs.remove(id)
            }
        }
    }
}
