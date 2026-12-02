package com.edmondxu.easytalk

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Shared HTTP client. */
object Net {
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()
}

/**
 * Soniox real-time WebSocket (transcription + translation). Callbacks arrive
 * on OkHttp's thread; the session moves them to the main thread.
 */
class SonioxClient(
    private val onMessage: (JSONObject) -> Unit,
    private val onClose: (String?) -> Unit,
) : WebSocketListener() {
    private var ws: WebSocket? = null
    @Volatile private var closed = false

    fun connect(apiKey: String, config: JSONObject) {
        val req = Request.Builder()
            .url("wss://stt-rt.soniox.com/transcribe-websocket")
            .header("Authorization", "Bearer $apiKey")
            .build()
        val socket = Net.http.newWebSocket(req, this)
        ws = socket
        socket.send(config.toString())   // queued until the socket opens
    }

    fun sendAudio(data: ByteArray, length: Int) {
        ws?.send(data.toByteString(0, length))
    }

    /** Keeps the stream open while no audio is being sent (e.g. during a call). */
    fun keepalive() {
        ws?.send("{\"type\":\"keepalive\"}")
    }

    /** Ask Soniox to finish: it returns the remaining tokens, then closes. */
    fun end() {
        ws?.send("")
    }

    fun cancel() {
        ws?.cancel()
        finish(null)
    }

    override fun onMessage(webSocket: WebSocket, text: String) {
        val msg = try { JSONObject(text) } catch (e: Exception) { return }
        onMessage(msg)
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        webSocket.close(1000, null)
        finish(null)
    }

    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
        finish(null)
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
        val detail = response?.let { "HTTP ${it.code}" } ?: (t.message ?: t.javaClass.simpleName)
        finish(detail)
    }

    private fun finish(error: String?) {
        if (closed) return
        closed = true
        ws = null
        onClose(error)
    }
}
