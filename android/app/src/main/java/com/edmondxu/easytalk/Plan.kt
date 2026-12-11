package com.edmondxu.easytalk

import android.content.Context
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/*
 * 学习计划 module: the learning plans on the Plan server (plan.edmondxu.com),
 * ported from the iPhone app. The phone pairs once with a code from the Plan
 * website and then uses a device token. Today's and tomorrow's activities are
 * cached so they work offline; answers made offline are queued and synced
 * (each with its own id, so a retry is never counted twice).
 */

const val PLAN_DEFAULT_BASE = "https://plan.edmondxu.com"

// ---------------------------------------------------------------- JSON helpers

private fun JSONObject.str(key: String): String? =
    if (!has(key) || isNull(key)) null else optString(key).ifEmpty { null }

private fun JSONObject.int(key: String): Int? = if (!has(key) || isNull(key)) null else optInt(key)

private fun JSONObject.bool(key: String): Boolean? = if (!has(key) || isNull(key)) null else optBoolean(key)

private fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

private fun JSONArray?.strings(): List<String> =
    if (this == null) emptyList() else (0 until length()).map { optString(it) }.filter { it.isNotEmpty() }

// ---------------------------------------------------------------- models

data class PlanLearner(val id: Int, val name: String)

data class PlanActivityBrief(
    val id: String, val type: String, val typeLabel: String, val title: String,
    val minutes: Int?, val required: Boolean, val done: Boolean, val score: Int?, val total: Int?,
) {
    companion object {
        fun from(o: JSONObject) = PlanActivityBrief(
            o.optString("id"), o.optString("type"), o.optString("type_label"), o.optString("title"),
            o.int("minutes"), o.optBoolean("required", true), o.optBoolean("done"), o.int("score"), o.int("total"),
        )
    }
}

data class PlanToday(val index: Int, val title: String, val date: String?, val activities: List<PlanActivityBrief>) {
    companion object {
        fun from(o: JSONObject) = PlanToday(
            o.optInt("index"), o.optString("title"), o.str("date"),
            o.optJSONArray("activities").objects().map { PlanActivityBrief.from(it) },
        )
    }
}

data class PlanPill(val index: Int, val date: String?, val status: String, val score: Int?, val total: Int?, val current: Boolean)

data class PlanSummary(
    val id: Int, val title: String, val subtitle: String?, val learnerName: String?,
    val doneDays: Int, val totalDays: Int, val finished: Boolean, val openMistakes: Int?,
    val today: PlanToday, val strip: List<PlanPill>, val days: JSONObject?,
) {
    companion object {
        fun from(o: JSONObject) = PlanSummary(
            id = o.optInt("id"), title = o.optString("title"), subtitle = o.str("subtitle"),
            learnerName = o.str("learner_name"), doneDays = o.optInt("done_days"), totalDays = o.optInt("total_days"),
            finished = o.optBoolean("finished"), openMistakes = o.int("open_mistakes"),
            today = PlanToday.from(o.optJSONObject("today") ?: JSONObject()),
            strip = o.optJSONArray("strip").objects().map {
                PlanPill(it.optInt("index"), it.str("date"), it.optString("status"), it.int("score"), it.int("total"),
                    it.optBoolean("is_current"))
            },
            days = o.optJSONObject("days"),
        )
    }
}

data class PlanOverview(val learnerId: Int, val today: String, val plans: List<PlanSummary>) {
    companion object {
        fun from(o: JSONObject) = PlanOverview(
            o.optInt("learner_id"), o.optString("today"),
            o.optJSONArray("plans").objects().map { PlanSummary.from(it) },
        )
    }
}

data class PlanCard(val title: String?, val body: String?, val url: String?, val provider: String?) {
    companion object {
        fun from(o: JSONObject) = PlanCard(o.str("title"), o.str("body"), o.str("url"), o.str("provider"))
    }
}

data class PlanItem(
    val id: String, val topic: String?, val stem: String, val code: String?, val options: Map<String, String>,
    val hint: String?, val answer: String?, val chosen: String?, val correct: Boolean?,
    val translation: String?, val explanation: String?, val keywords: List<Pair<String, String>>,
) {
    companion object {
        fun from(o: JSONObject): PlanItem {
            val opts = LinkedHashMap<String, String>()
            o.optJSONObject("options")?.let { op -> for (k in listOf("A", "B", "C", "D")) op.str(k)?.let { opts[k] = it } }
            return PlanItem(
                o.optString("id"), o.str("topic"), o.optString("stem"), o.str("code"), opts,
                o.str("hint"), o.str("answer"), o.str("chosen"), o.bool("correct"),
                o.str("translation"), o.str("explanation"),
                o.optJSONArray("keywords").objects().map { it.optString("en") to it.optString("zh") },
            )
        }
    }
}

/** One shape for every activity type; each type fills the fields it uses. */
data class PlanContent(
    val items: List<PlanItem>,
    val timeLimitMinutes: Int?,
    val topics: Map<String, List<Int>>,
    val intro: String?,
    val cards: List<PlanCard>,
    val instructions: String?,
    val instructionsZh: String?,
    val materials: List<PlanCard>,
    val resources: List<PlanCard>,
    val steps: List<String>,
    val examples: List<String>,
    val mistakes: List<String>,
    val checklist: List<String>,
    val responseTemplate: String?,
    val response: String?,
    val modelAnswer: String?,
) {
    companion object {
        fun from(o: JSONObject?): PlanContent? {
            if (o == null) return null
            val topics = LinkedHashMap<String, List<Int>>()
            o.optJSONObject("topics")?.let { t ->
                t.keys().forEach { k ->
                    val arr = t.optJSONArray(k)
                    if (arr != null) topics[k] = (0 until arr.length()).map { arr.optInt(it) }
                }
            }
            return PlanContent(
                items = o.optJSONArray("items").objects().map { PlanItem.from(it) },
                timeLimitMinutes = o.int("time_limit_minutes"),
                topics = topics,
                intro = o.str("intro"),
                cards = o.optJSONArray("cards").objects().map { PlanCard.from(it) },
                instructions = o.str("instructions"),
                instructionsZh = o.str("instructions_zh"),
                materials = o.optJSONArray("materials").objects().map { PlanCard.from(it) },
                resources = o.optJSONArray("resources").objects().map { PlanCard.from(it) },
                steps = o.optJSONArray("steps").strings(),
                examples = o.optJSONArray("examples").strings(),
                mistakes = o.optJSONArray("mistakes").strings(),
                checklist = o.optJSONArray("checklist").strings(),
                responseTemplate = o.str("response_template"),
                response = o.str("response"),
                modelAnswer = o.str("model_answer"),
            )
        }
    }
}

data class PlanNext(val dayIndex: Int, val activityId: String, val title: String)

data class PlanActivity(
    val enrollmentId: Int, val dayIndex: Int,
    val id: String, val type: String, val title: String,
    val typeLabel: String, val state: String,
    val view: PlanContent?, val review: PlanContent?,
    val score: Int?, val total: Int?, val elapsedSeconds: Int?,
    val next: PlanNext?,
) {
    companion object {
        fun from(o: JSONObject): PlanActivity {
            val meta = o.optJSONObject("activity") ?: JSONObject()
            val attempt = o.optJSONObject("attempt")
            val next = o.optJSONObject("next")
            return PlanActivity(
                o.optInt("enrollment_id"), o.optInt("day_index"),
                meta.optString("id"), meta.optString("type"), meta.optString("title"),
                o.optString("type_label"), o.optString("state"),
                PlanContent.from(o.optJSONObject("view")), PlanContent.from(o.optJSONObject("review")),
                attempt?.int("score"), attempt?.int("total"), attempt?.int("elapsed_seconds"),
                next?.let { PlanNext(it.optInt("day_index"), it.optString("activity_id"), it.optString("title")) },
            )
        }
    }
}

/** Where an activity lives: plan enrollment, day, activity id. */
data class PlanRoute(val enrollment: Int, val day: Int, val activity: String)

class PlanException(message: String, val unauthorized: Boolean = false) : Exception(message)

// ---------------------------------------------------------------- API client

object PlanClient {
    val base: String get() = Prefs.planBase.trim().trimEnd('/').ifEmpty { PLAN_DEFAULT_BASE }
    private val host: String get() = base.substringAfter("://").substringBefore("/")

    suspend fun pair(code: String): String {
        val body = JSONObject().put("code", code).put("device_name", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
        val json = send("pair", "POST", body, auth = false)
        (json as? JSONObject)?.str("email")?.let { Prefs.planEmail = it }
        return (json as? JSONObject)?.str("token") ?: throw PlanException("连接失败：服务器没有返回设备凭证")
    }

    /** A Soniox key for one listening session (expires in 60 s); the real key stays on the Mac. */
    suspend fun sonioxKey(): String {
        val json = send("soniox-key", "POST", JSONObject()) as? JSONObject
        return json?.str("api_key") ?: throw PlanException("没有拿到语音识别授权")
    }

    /** Typed-text translation through the Mac with Youdao (fallback when ChatGPT and offline packs fail). */
    suspend fun translate(text: String, from: Lang, to: Lang): String {
        val body = JSONObject().put("text", text).put("source", from.code).put("target", to.code)
        val json = send("translate", "POST", body) as? JSONObject
        return json?.str("text") ?: throw PlanException("有道翻译没有返回结果")
    }

    /** Natural read-aloud (mp3), fetched through the Mac. */
    suspend fun tts(text: String, lang: String): ByteArray = withContext(Dispatchers.IO) {
        val body = JSONObject().put("text", text).put("lang", lang).toString()
            .toRequestBody("application/json".toMediaType())
        val req = Request.Builder().url("$base/api/app/v1/tts")
            .header("Authorization", "Bearer ${Prefs.planToken}").post(body).build()
        Net.http.newCall(req).execute().use { r ->
            val bytes = r.body?.bytes()
            if (r.code == 401) throw PlanException("账号连接已失效，请重新连接。", unauthorized = true)
            if (r.code !in 200..299 || bytes == null || bytes.isEmpty() ||
                (r.header("Content-Type") ?: "").contains("html")) throw PlanException("朗读失败（${r.code}）")
            bytes
        }
    }

    suspend fun me(): JSONObject = send("me", "GET") as? JSONObject ?: JSONObject()

    suspend fun bundle(learner: Int): JSONObject = send("bundle?learner_id=$learner", "GET") as? JSONObject ?: JSONObject()

    /** Any day of a plan, with what has been done on it (needs the network). */
    suspend fun day(enrollment: Int, index: Int): JSONObject =
        (send("enrollments/$enrollment/days/$index", "GET") as? JSONObject)?.optJSONObject("day") ?: JSONObject()

    suspend fun activity(r: PlanRoute, retake: Boolean = false): PlanActivity {
        val path = "enrollments/${r.enrollment}/days/${r.day}/activities/${android.net.Uri.encode(r.activity)}" +
            if (retake) "?retake=true" else ""
        return PlanActivity.from(send(path, "GET") as? JSONObject ?: JSONObject())
    }

    /** (client id, accepted, error message) for each queued answer sent. */
    suspend fun sync(pending: List<JSONObject>): List<Triple<String, Boolean, String?>> {
        val body = JSONObject().put("submissions", JSONArray(pending))
        val json = send("sync", "POST", body) as? JSONObject ?: JSONObject()
        return json.optJSONArray("results").objects().map {
            Triple(it.optString("client_id"), it.optBoolean("ok"), it.str("error"))
        }
    }

    private suspend fun send(path: String, method: String, body: JSONObject? = null, auth: Boolean = true): Any =
        withContext(Dispatchers.IO) {
            val b = Request.Builder().url("$base/api/app/v1/$path").header("Accept", "application/json")
            if (auth) b.header("Authorization", "Bearer ${Prefs.planToken}")
            if (method == "POST") b.post((body ?: JSONObject()).toString().toRequestBody("application/json".toMediaType()))
            val resp = try {
                Net.http.newCall(b.build()).execute()
            } catch (e: IOException) {
                throw PlanException("连不上 Plan（$host）：${e.message ?: "网络错误"}")
            }
            resp.use { r ->
                val text = r.body?.string() ?: ""
                // Cloudflare Access answers with its login page when /api/app/v1 is not exempted.
                if ((r.header("Content-Type") ?: "").contains("text/html") || r.request.url.host.endsWith("cloudflareaccess.com")) {
                    throw PlanException("被 Cloudflare 登录门禁拦住了：需要在 Cloudflare 给 $host 的 /api/app/v1 设置 Bypass。")
                }
                if (r.code == 401) throw PlanException("这台手机和 Plan 的连接已失效，请重新连接。", unauthorized = true)
                if (r.code !in 200..299) {
                    val detail = try { JSONObject(text).str("detail") } catch (e: Exception) { null }
                    throw PlanException(detail ?: "Plan 返回错误 ${r.code}")
                }
                val t = text.trim()
                when {
                    t.startsWith("{") -> JSONObject(t)
                    t.startsWith("[") -> JSONArray(t)
                    else -> JSONObject()
                }
            }
        }
}

// ---------------------------------------------------------------- store (state, offline cache, pending queue)

object PlanStore {
    private lateinit var dir: File

    var paired by mutableStateOf(false)
        private set
    var learners by mutableStateOf<List<PlanLearner>>(emptyList())
        private set
    var learnerId by mutableIntStateOf(0)
        private set
    var overview by mutableStateOf<PlanOverview?>(null)
        private set
    var offline by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
    val pending = mutableStateListOf<JSONObject>()
    /** Days other than today, fetched when the learner taps them in the strip. */
    val dayCache = mutableStateMapOf<String, PlanToday>()
    val dayErrors = mutableStateMapOf<String, String>()
    /** Bumped after every successful refresh so open cards fetch their selected day again. */
    var generation by mutableIntStateOf(0)
        private set

    fun init(context: Context) {
        dir = File(context.filesDir, "plan").also { it.mkdirs() }
        paired = Prefs.planToken.isNotEmpty()
        learnerId = Prefs.planLearner
        try {
            JSONArray(File(dir, "pending.json").readText()).objects().forEach { pending.add(it) }
        } catch (_: Exception) { }
        if (learnerId != 0) overview = readBundle(learnerId)
    }

    private fun bundleFile(learner: Int) = File(dir, "bundle-$learner.json")

    private fun readBundle(learner: Int): PlanOverview? = try {
        PlanOverview.from(JSONObject(bundleFile(learner).readText()))
    } catch (e: Exception) {
        null
    }

    suspend fun pair(code: String) {
        error = null
        loading = true
        try {
            val token = PlanClient.pair(code)
            Prefs.planToken = token
            paired = true
            loading = false
            refresh()
        } catch (e: Exception) {
            error = e.message
        } finally {
            loading = false
        }
    }

    fun disconnect() {
        Prefs.planToken = ""
        Prefs.planEmail = ""
        paired = false
        overview = null
        learners = emptyList()
    }

    suspend fun select(learner: Int) {
        learnerId = learner
        Prefs.planLearner = learner
        overview = readBundle(learner)
        refresh()
    }

    /** Send queued answers, then download a fresh bundle. Falls back to the cache offline. */
    suspend fun refresh() {
        if (!paired) return
        loading = true
        try {
            flush()
            if (learners.isEmpty() || learnerId == 0) {
                val me = PlanClient.me()
                learners = me.optJSONArray("learners").objects().map { PlanLearner(it.optInt("id"), it.optString("name")) }
                if (learnerId == 0 || learners.none { it.id == learnerId }) {
                    learnerId = me.int("default_learner_id") ?: learners.firstOrNull()?.id ?: 0
                    Prefs.planLearner = learnerId
                }
            }
            if (learnerId == 0) return
            val fresh = PlanClient.bundle(learnerId)
            overview = PlanOverview.from(fresh)
            offline = false
            error = null
            withContext(Dispatchers.IO) { bundleFile(learnerId).writeText(fresh.toString()) }
            dayCache.clear()
            dayErrors.clear()
            generation++
        } catch (e: PlanException) {
            if (e.unauthorized) {
                disconnect()
                error = e.message
            } else {
                offline = true
                error = if (overview == null) e.message else null
            }
        } catch (e: Exception) {
            offline = true
            error = if (overview == null) (e.message ?: "出错了") else null
        } finally {
            loading = false
        }
    }

    /**
     * Queue a submission and try to send it right away. Returns the graded
     * activity when the server could be reached, null when it was kept for later.
     */
    suspend fun submit(act: PlanActivity, submission: JSONObject): PlanActivity? {
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val item = JSONObject()
            .put("client_id", UUID.randomUUID().toString())
            .put("enrollment_id", act.enrollmentId)
            .put("day_index", act.dayIndex)
            .put("activity_id", act.id)
            .put("submitted_at", iso.format(Date()))
            .put("submission", submission)
        val cid = item.getString("client_id")
        pending.add(item)
        savePending()
        flush()
        if (pending.any { it.optString("client_id") == cid }) return null
        val graded = try { PlanClient.activity(PlanRoute(act.enrollmentId, act.dayIndex, act.id)) } catch (e: Exception) { null }
        refresh()
        return graded
    }

    fun isPending(enrollment: Int, day: Int, activity: String) = pending.any {
        it.optInt("enrollment_id") == enrollment && it.optInt("day_index") == day && it.optString("activity_id") == activity
    }

    private suspend fun flush() {
        if (pending.isEmpty()) return
        try {
            val results = PlanClient.sync(pending.toList())
            val drop = HashSet<String>()
            for ((cid, ok, message) in results) {
                // A rejected answer (e.g. the plan changed) will never succeed: drop it and say why.
                drop.add(cid)
                if (!ok && message != null) error = "有一项离线作答没有保存：$message"
            }
            pending.removeAll { drop.contains(it.optString("client_id")) }
            savePending()
            offline = false
        } catch (e: PlanException) {
            if (e.unauthorized) disconnect() else offline = true
        } catch (e: Exception) {
            offline = true
        }
    }

    private fun savePending() {
        try { File(dir, "pending.json").writeText(JSONArray(pending.toList()).toString()) } catch (_: Exception) { }
    }

    /** A day of a plan: freshly fetched if we have it, otherwise what the offline bundle holds (today and tomorrow). */
    fun day(enrollment: Int, index: Int): PlanToday? =
        dayCache["$enrollment-$index"]
            ?: overview?.plans?.firstOrNull { it.id == enrollment }?.days?.optJSONObject(index.toString())?.let { PlanToday.from(it) }

    suspend fun loadDay(enrollment: Int, index: Int) {
        val key = "$enrollment-$index"
        try {
            dayCache[key] = PlanToday.from(PlanClient.day(enrollment, index))
            dayErrors.remove(key)
        } catch (e: PlanException) {
            if (e.unauthorized) disconnect()
            else if (day(enrollment, index) == null) dayErrors[key] = "离线时只能打开今天和明天，联网后再看这一天"
        } catch (e: Exception) {
            if (day(enrollment, index) == null) dayErrors[key] = "离线时只能打开今天和明天，联网后再看这一天"
        }
    }

    /** The cached copy of an activity (works offline). */
    fun cachedActivity(r: PlanRoute): PlanActivity? {
        val plan = overview?.plans?.firstOrNull { it.id == r.enrollment } ?: return null
        val details = plan.days?.optJSONObject(r.day.toString())?.optJSONObject("activity_details") ?: return null
        return details.optJSONObject(r.activity)?.let { PlanActivity.from(it) }
    }
}

// ---------------------------------------------------------------- formatting

object PlanFormat {
    private val week = listOf("周日", "周一", "周二", "周三", "周四", "周五", "周六")
    val topics = mapOf("math" to "数学", "science" to "科学", "coding" to "编程")

    private fun parts(iso: String): Triple<Int, Int, Int>? {
        val p = iso.take(10).split("-").mapNotNull { it.toIntOrNull() }
        return if (p.size == 3) Triple(p[0], p[1], p[2]) else null
    }

    fun short(iso: String) = parts(iso)?.let { "${it.second}/${it.third}" } ?: iso

    fun date(iso: String): String {
        val (y, m, d) = parts(iso) ?: return iso
        val c = java.util.Calendar.getInstance()
        c.set(y, m - 1, d)
        return "${m}月${d}日 ${week[c.get(java.util.Calendar.DAY_OF_WEEK) - 1]}"
    }

    fun pill(p: PlanPill): String = when (p.status) {
        "done" -> p.total?.let { "${p.score ?: 0}/$it" } ?: "✓"
        "missed" -> "未做"
        "partial" -> "未做完"
        else -> if (p.date == null) "·" else "D${p.index}"
    }

    fun badge(type: String) = mapOf("quiz" to "测验", "mistakes" to "错题", "lesson" to "要点", "task" to "任务")[type] ?: type

    fun time(s: Int) = "%d:%02d".format(s / 60, s % 60)
}
