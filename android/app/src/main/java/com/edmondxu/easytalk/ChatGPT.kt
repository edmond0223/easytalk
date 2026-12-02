package com.edmondxu.easytalk

import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

/**
 * "Sign in with ChatGPT" for EasyTalk on Android (personal use), ported from
 * the iPhone version. This app has its own registration (client_id, host id)
 * and keeps its tokens only in this phone's app storage. Requests go only to
 * auth.openai.com and api.openai.com.
 */
object ChatGPT {
    const val AUTHORIZE_URL = "https://auth.openai.com/api/accounts/authorize"
    const val TOKEN_URL = "https://auth.openai.com/api/accounts/oauth/token"
    const val DISCOVERY_URL = "https://auth.openai.com/.well-known/openid-configuration"
    const val API_BASE = "https://api.openai.com/v1"
    const val RESOURCE = "https://api.openai.com/v1"
    const val REGISTRATION_CLIENT_ID = "dynamic_agent_client"
    const val AGENT_NAME_HINT = "EasyTalk Android"
    const val SCOPE = "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct"
    const val PLAN_SCOPE = "chatgpt.tokens.use.direct"
    const val CALLBACK_PATH = "/auth/callback"
    /** Loopback redirect: nothing listens there, the sign-in WebView intercepts it. */
    const val REDIRECT_URI = "http://127.0.0.1:1455/auth/callback"
    val TERMINAL_REFRESH_ERRORS = setOf(
        "invalid_grant", "invalid_refresh_token", "refresh_token_expired",
        "refresh_token_invalidated", "refresh_token_reused",
    )
}

class ChatGPTException(
    message: String,
    val status: Int = 0,
    val code: String? = null,
    val signInRequired: Boolean = false,
) : Exception(message)

/** Short Chinese message for the UI. */
fun friendlyChatGPTError(e: Throwable, what: String = "建议回答"): String = when {
    e is ChatGPTException && e.signInRequired -> "ChatGPT 登录已失效，请在设置里重新连接"
    e is ChatGPTException && (e.status == 429 || (e.code ?: "").startsWith("subscription_sharing")) ->
        "ChatGPT 套餐额度暂时用完了"
    e is IOException -> "网络连接失败，请稍后再试"
    else -> "${what}失败：${e.message ?: e.javaClass.simpleName}"
}

// ---------------------------------------------------------------- stored credentials

data class ChatGPTRecord(
    val clientId: String,
    val hostId: String,
    val email: String? = null,
    val subject: String? = null,
    val issuer: String? = null,
    val accessToken: String? = null,
    val refreshToken: String? = null,
    val expiresAt: Double? = null,
    val scopes: List<String> = emptyList(),
) {
    val hasTokens get() = !accessToken.isNullOrEmpty() && !refreshToken.isNullOrEmpty()
    val planGranted get() = scopes.contains(ChatGPT.PLAN_SCOPE)

    fun clearingTokens() = copy(accessToken = null, refreshToken = null, expiresAt = null)

    fun toJson(): String = JSONObject().apply {
        put("clientId", clientId)
        put("hostId", hostId)
        email?.let { put("email", it) }
        subject?.let { put("subject", it) }
        issuer?.let { put("issuer", it) }
        accessToken?.let { put("accessToken", it) }
        refreshToken?.let { put("refreshToken", it) }
        expiresAt?.let { put("expiresAt", it) }
        put("scopes", JSONArray(scopes))
    }.toString()

    companion object {
        fun fromJson(s: String): ChatGPTRecord? = try {
            val o = JSONObject(s)
            val sc = o.optJSONArray("scopes")
            ChatGPTRecord(
                clientId = o.getString("clientId"),
                hostId = o.getString("hostId"),
                email = o.optString("email").ifEmpty { null },
                subject = o.optString("subject").ifEmpty { null },
                issuer = o.optString("issuer").ifEmpty { null },
                accessToken = o.optString("accessToken").ifEmpty { null },
                refreshToken = o.optString("refreshToken").ifEmpty { null },
                expiresAt = if (o.has("expiresAt")) o.getDouble("expiresAt") else null,
                scopes = if (sc == null) emptyList() else (0 until sc.length()).map { sc.getString(it) },
            )
        } catch (e: Exception) {
            null
        }
    }
}

object ChatGPTStore {
    fun load(): ChatGPTRecord? = Prefs.chatgptRecord.takeIf { it.isNotEmpty() }?.let { ChatGPTRecord.fromJson(it) }

    fun save(r: ChatGPTRecord) {
        Prefs.chatgptRecord = r.toJson()
    }

    /** Signs out but keeps the registration so the next sign-in reuses it. */
    fun signOut() {
        load()?.let { save(it.clearingTokens()) }
    }

    val connected: Boolean get() = load()?.let { it.hasTokens && it.planGranted } ?: false
}

// ---------------------------------------------------------------- helpers

private object B64 {
    fun encode(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    fun decode(s: String): ByteArray = Base64.decode(s, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    fun random(n: Int = 32): String {
        val b = ByteArray(n)
        SecureRandom().nextBytes(b)
        return encode(b)
    }
}

private fun nowSeconds() = System.currentTimeMillis() / 1000.0

private fun postForm(url: String, fields: List<Pair<String, String>>): Pair<Int, JSONObject> {
    val form = FormBody.Builder()
    fields.forEach { (k, v) -> form.add(k, v) }
    val req = Request.Builder().url(url).header("Accept", "application/json").post(form.build()).build()
    Net.http.newCall(req).execute().use { resp ->
        val text = resp.body?.string() ?: ""
        val json = try { JSONObject(text) } catch (e: Exception) { JSONObject() }
        return resp.code to json
    }
}

private fun getText(url: String, token: String? = null): Pair<Int, String> {
    val b = Request.Builder().url(url).header("Accept", "application/json")
    if (token != null) b.header("Authorization", "Bearer $token")
    Net.http.newCall(b.build()).execute().use { resp ->
        return resp.code to (resp.body?.string() ?: "")
    }
}

private fun errorFrom(status: Int, body: String): ChatGPTException {
    if (status == 401) return ChatGPTException("需要重新登录 ChatGPT", status, signInRequired = true)
    var code: String? = null
    var message = body.take(400)
    try {
        val json = JSONObject(body)
        val err = json.opt("error")
        if (err is JSONObject) {
            code = err.optString("code").ifEmpty { err.optString("type").ifEmpty { null } }
            message = err.optString("message").ifEmpty { message }
        } else if (err is String) {
            code = err
            message = json.optString("error_description").ifEmpty { message }
        }
    } catch (_: Exception) { }
    return ChatGPTException("HTTP $status ${code ?: ""} $message".trim(), status, code)
}

// ---------------------------------------------------------------- tokens, models, streaming

object ChatGPTClient {
    private val mutex = Mutex()

    /** A usable access token; refreshes when near expiry or when [rejected] was refused. */
    suspend fun accessToken(rejected: String? = null): String = mutex.withLock {
        val rec = ChatGPTStore.load()
        if (rec == null || !rec.hasTokens) throw ChatGPTException("需要登录 ChatGPT", signInRequired = true)
        val fresh = (rec.expiresAt ?: 0.0) - nowSeconds() > 120
        if (fresh && rec.accessToken != rejected) return@withLock rec.accessToken!!
        withContext(Dispatchers.IO) { refresh(rec) }
    }

    private fun refresh(rec: ChatGPTRecord): String {
        val (status, json) = postForm(
            ChatGPT.TOKEN_URL, listOf(
                "grant_type" to "refresh_token",
                "client_id" to rec.clientId,
                "refresh_token" to (rec.refreshToken ?: ""),
                "resource" to ChatGPT.RESOURCE,
            )
        )
        if (status !in 200..299) {
            if (json.optString("error") in ChatGPT.TERMINAL_REFRESH_ERRORS) {
                ChatGPTStore.save(rec.clearingTokens())
                throw ChatGPTException("需要重新登录 ChatGPT", status, signInRequired = true)
            }
            throw ChatGPTException("ChatGPT 令牌刷新失败（HTTP $status）", status)
        }
        val r = rec.copy(
            accessToken = json.optString("access_token").ifEmpty { null },
            refreshToken = json.optString("refresh_token").ifEmpty { rec.refreshToken },
            scopes = json.optString("scope").takeIf { it.isNotEmpty() }?.split(" ") ?: rec.scopes,
            expiresAt = nowSeconds() + json.optDouble("expires_in", 3600.0),
        )
        ChatGPTStore.save(r)
        return r.accessToken ?: throw ChatGPTException("需要重新登录 ChatGPT", signInRequired = true)
    }

    /** Model slugs available on the plan. */
    suspend fun listModels(): List<String> {
        var token = accessToken()
        var (status, body) = withContext(Dispatchers.IO) { getText("${ChatGPT.API_BASE}/models", token) }
        if (status == 401) {
            token = accessToken(rejected = token)
            val again = withContext(Dispatchers.IO) { getText("${ChatGPT.API_BASE}/models", token) }
            status = again.first
            body = again.second
        }
        if (status != 200) throw errorFrom(status, body)
        val json = JSONObject(body)
        val entries = json.optJSONArray("models") ?: json.optJSONArray("data") ?: JSONArray()
        val out = ArrayList<String>()
        for (i in 0 until entries.length()) {
            val e = entries.optJSONObject(i) ?: continue
            val slug = e.optString("slug").ifEmpty { e.optString("id") }
            if (slug.isEmpty() || out.contains(slug)) continue
            val v = e.optString("visibility")
            if (v.isNotEmpty() && v != "list") continue
            out.add(slug)
        }
        return out
    }

    /** Streams the text of one Responses API call. Collect on any dispatcher. */
    fun streamText(model: String, instructions: String, userText: String): Flow<String> = flow {
        val body = JSONObject()
            .put("model", model)
            .put("instructions", instructions)
            .put("input", JSONArray().put(JSONObject().put("role", "user").put("content", userText)))
            .put("store", false)
            .put("stream", true)
            .toString()
        var token = accessToken()
        for (attempt in 1..2) {
            val req = Request.Builder()
                .url("${ChatGPT.API_BASE}/responses")
                .header("Authorization", "Bearer $token")
                .header("Accept", "text/event-stream")
                .post(body.toRequestBody("application/json".toMediaType()))
                .build()
            val call = Net.http.newCall(req)
            val handle = currentCoroutineContext()[Job]?.invokeOnCompletion { call.cancel() }
            try {
                call.execute().use { resp ->
                    if (resp.code == 401 && attempt == 1) {
                        token = accessToken(rejected = token)
                        return@use
                    }
                    if (resp.code != 200) throw errorFrom(resp.code, resp.body?.string()?.take(2000) ?: "")
                    val source = resp.body?.source() ?: throw ChatGPTException("ChatGPT 没有返回内容")
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val line = source.readUtf8Line() ?: break
                        if (!line.startsWith("data:")) continue
                        val payload = line.substring(5).trim()
                        if (payload == "[DONE]") return@flow
                        val event = try { JSONObject(payload) } catch (e: Exception) { continue }
                        when (event.optString("type")) {
                            "response.output_text.delta" -> {
                                val d = event.optString("delta")
                                if (d.isNotEmpty()) emit(d)
                            }
                            "response.completed" -> return@flow
                            "response.failed", "error" -> {
                                val err = event.optJSONObject("response")?.optJSONObject("error")
                                    ?: event.optJSONObject("error") ?: JSONObject()
                                throw ChatGPTException(err.optString("message").ifEmpty { "response failed" },
                                    200, err.optString("code").ifEmpty { null })
                            }
                            "response.incomplete" -> throw ChatGPTException("回答被截断了")
                        }
                    }
                    return@flow
                }
            } finally {
                handle?.dispose()
            }
        }
    }.flowOn(Dispatchers.IO)

    /** The whole answer as one string. */
    suspend fun complete(model: String, instructions: String, userText: String): String {
        val sb = StringBuilder()
        streamText(model, instructions, userText).collect { sb.append(it) }
        return sb.toString()
    }
}

// ---------------------------------------------------------------- sign-in

/**
 * The sign-in flow. [begin] returns the page to open in [SignInActivity];
 * the activity hands the callback's query parameters to [deliver]; [finish]
 * exchanges the code for tokens.
 */
object ChatGPTAuth {
    private class Pending(
        val state: String, val nonce: String, val verifier: String,
        val hostId: String, val issuer: String, val existing: ChatGPTRecord?,
    )

    private var pending: Pending? = null
    private var result: CompletableDeferred<Map<String, String>?>? = null

    /** Called by SignInActivity with the callback parameters, or null when cancelled. */
    fun deliver(params: Map<String, String>?) {
        result?.complete(params)
    }

    /** Opens the sign-in page through [open] and waits for the result. */
    suspend fun signIn(open: (String) -> Unit): ChatGPTRecord {
        val existing = ChatGPTStore.load()
        val hostId = existing?.hostId?.takeIf { it.startsWith("urn:uuid:") }
            ?: "urn:uuid:${UUID.randomUUID().toString().lowercase()}"
        val (dStatus, dBody) = withContext(Dispatchers.IO) { getText(ChatGPT.DISCOVERY_URL) }
        val issuer = try { JSONObject(dBody).getString("issuer") } catch (e: Exception) { null }
        if (dStatus != 200 || issuer == null) throw ChatGPTException("连不上 ChatGPT 登录服务（HTTP $dStatus）")

        val state = B64.random()
        val nonce = B64.random()
        val verifier = B64.random()
        val challenge = B64.encode(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val clientId = existing?.clientId ?: ChatGPT.REGISTRATION_CLIENT_ID

        val b = Uri.parse(ChatGPT.AUTHORIZE_URL).buildUpon().appendQueryParameter("client_id", clientId)
        if (existing == null) b.appendQueryParameter("agent_name_hint", ChatGPT.AGENT_NAME_HINT)
        b.appendQueryParameter("ext_agent_host_id", hostId)
        existing?.email?.let { b.appendQueryParameter("login_hint", it) }
        b.appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", ChatGPT.REDIRECT_URI)
            .appendQueryParameter("scope", ChatGPT.SCOPE)
            .appendQueryParameter("resource", ChatGPT.RESOURCE)
            .appendQueryParameter("state", state)
            .appendQueryParameter("nonce", nonce)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("code_challenge", challenge)

        val waiter = CompletableDeferred<Map<String, String>?>()
        result = waiter
        pending = Pending(state, nonce, verifier, hostId, issuer, existing)
        open(b.build().toString())
        val cb = waiter.await() ?: throw ChatGPTException("登录已取消")
        return withContext(Dispatchers.IO) { finish(cb) }
    }

    private fun finish(cb: Map<String, String>): ChatGPTRecord {
        val p = pending ?: throw ChatGPTException("登录状态丢失，请再试一次")
        pending = null
        if (cb["state"] != p.state) throw ChatGPTException("登录校验失败（state）")
        cb["error"]?.let { throw ChatGPTException("授权失败：$it ${cb["error_description"] ?: ""}") }
        val code = cb["code"]?.takeIf { it.isNotEmpty() } ?: throw ChatGPTException("没有收到授权码")

        val clientId: String
        if (p.existing != null) {
            val returned = cb["client_id"]
            if (!returned.isNullOrEmpty() && returned != p.existing.clientId) throw ChatGPTException("client_id 不一致")
            clientId = p.existing.clientId
        } else {
            val issued = cb["client_id"]
            if (issued.isNullOrEmpty() || issued == ChatGPT.REGISTRATION_CLIENT_ID) {
                throw ChatGPTException("ChatGPT 没有返回应用注册信息（client_id）")
            }
            clientId = issued
            ChatGPTStore.save(ChatGPTRecord(clientId = issued, hostId = p.hostId))
        }

        val (status, token) = postForm(
            ChatGPT.TOKEN_URL, listOf(
                "grant_type" to "authorization_code",
                "client_id" to clientId,
                "code" to code,
                "code_verifier" to p.verifier,
                "redirect_uri" to ChatGPT.REDIRECT_URI,
                "resource" to ChatGPT.RESOURCE,
            )
        )
        if (status !in 200..299) throw ChatGPTException("换取令牌失败（HTTP $status ${token.optString("error")}）")
        val idToken = token.optString("id_token").ifEmpty { throw ChatGPTException("没有收到 id_token") }
        val claims = checkIdToken(idToken, p.issuer, clientId, p.nonce)
        val subject = claims.optString("sub")
        val prev = p.existing?.subject
        if (prev != null && prev != subject) throw ChatGPTException("登录的是另一个 ChatGPT 账号")

        val scopeText = token.optString("scope").ifEmpty { cb["scope"] ?: "" }
        val record = ChatGPTRecord(
            clientId = clientId,
            hostId = p.hostId,
            email = claims.optString("email").ifEmpty { p.existing?.email },
            subject = subject,
            issuer = p.issuer,
            accessToken = token.optString("access_token").ifEmpty { null },
            refreshToken = token.optString("refresh_token").ifEmpty { null },
            expiresAt = nowSeconds() + token.optDouble("expires_in", 3600.0),
            scopes = scopeText.split(" ").filter { it.isNotEmpty() },
        )
        if (record.refreshToken.isNullOrEmpty()) {
            ChatGPTStore.save(record.clearingTokens())
            throw ChatGPTException("没有收到 refresh token")
        }
        if (!record.planGranted) {
            ChatGPTStore.save(record.clearingTokens())
            throw ChatGPTException("没有授权使用 ChatGPT 套餐额度（登录时请允许 Use your ChatGPT plan）")
        }
        ChatGPTStore.save(record)
        return record
    }

    /** Claim checks for an id_token received directly from the token endpoint over TLS. */
    private fun checkIdToken(token: String, issuer: String, clientId: String, nonce: String): JSONObject {
        val parts = token.split(".")
        val claims = try { JSONObject(String(B64.decode(parts[1]))) } catch (e: Exception) {
            throw ChatGPTException("id_token 格式不对")
        }
        if (claims.optString("iss") != issuer) throw ChatGPTException("id_token issuer 不一致")
        val audArr = claims.optJSONArray("aud")
        val aud = if (audArr != null) (0 until audArr.length()).map { audArr.getString(it) } else listOf(claims.optString("aud"))
        if (!aud.contains(clientId)) throw ChatGPTException("id_token audience 不一致")
        if (claims.optString("nonce") != nonce) throw ChatGPTException("id_token nonce 不一致")
        if (claims.optDouble("exp", 0.0) + 5 < nowSeconds()) throw ChatGPTException("id_token 已过期")
        if (claims.optString("sub").isEmpty()) throw ChatGPTException("id_token 没有账号标识")
        return claims
    }
}
