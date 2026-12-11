package com.edmondxu.easytalk

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.Locale

/** Speaks with Soniox TTS (natural voice); Android's own voice is the fallback. */
object Speaker {
    private lateinit var appContext: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var player: MediaPlayer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var generation = 0
    private val cache = LinkedHashMap<String, File>()

    /** Text being read aloud now (for the UI). */
    var speakingText by mutableStateOf<String?>(null)
        private set

    /** Set by the session while listening: the mic is muted while we speak. */
    @Volatile var recording = false

    fun init(context: Context) {
        appContext = context.applicationContext
        tts = TextToSpeech(appContext) { status -> ttsReady = status == TextToSpeech.SUCCESS }
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { scope.launch { finished() } }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { scope.launch { finished() } }
        })
    }

    fun speak(text: String, lang: Lang) {
        val t = text.trim()
        if (t.isEmpty()) return
        stop()
        generation += 1
        val gen = generation
        speakingText = t
        scope.launch {
            if (!lang.sonioxVoice) {
                systemVoice(t, lang)
                return@launch
            }
            val file = try { fetch(t, lang) } catch (e: Exception) { null }
            if (gen != generation) return@launch
            if (file == null) {
                systemVoice(t, lang)
                return@launch
            }
            try {
                val p = MediaPlayer()
                p.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                p.setDataSource(file.absolutePath)
                p.setOnCompletionListener { finished() }
                p.prepare()
                player = p
                micMuted.set(recording)
                p.start()
            } catch (e: Exception) {
                systemVoice(t, lang)
            }
        }
    }

    fun stop() {
        player?.let {
            try { it.stop() } catch (_: Exception) { }
            it.release()
        }
        player = null
        tts?.stop()
        speakingText = null
        micMuted.set(false)
    }

    private fun finished() {
        player?.release()
        player = null
        speakingText = null
        micMuted.set(false)
    }

    private fun systemVoice(text: String, lang: Lang) {
        val engine = tts
        if (engine == null || !ttsReady) {
            finished()
            return
        }
        engine.language = Locale.forLanguageTag(lang.speechCode)
        micMuted.set(recording)
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "easytalk")
    }

    private suspend fun fetch(text: String, lang: Lang): File = withContext(Dispatchers.IO) {
        val key = "${lang.code}|$text"
        cache[key]?.takeIf { it.exists() }?.let { return@withContext it }
        val apiKey = Prefs.sonioxKey
        if (apiKey.isEmpty()) {
            if (!PlanStore.paired) throw IllegalStateException("no key")
            val bytes = PlanClient.tts(text.take(300), lang.sonioxCode)
            val file = File(appContext.cacheDir, "tts-${key.hashCode()}.mp3")
            file.writeBytes(bytes)
            cache[key] = file
            return@withContext file
        }
        val body = JSONObject()
            .put("model", "tts-rt-v2")
            .put("language", lang.sonioxCode)
            .put("voice", "Adrian")
            .put("audio_format", "mp3")
            .put("text", text.take(300))
            .toString()
            .toRequestBody("application/json".toMediaType())
        val req = Request.Builder()
            .url("https://tts-rt.soniox.com/tts")
            .header("Authorization", "Bearer $apiKey")
            .post(body)
            .build()
        Net.http.newCall(req).execute().use { resp ->
            val bytes = resp.body?.bytes()
            if (!resp.isSuccessful || bytes == null || bytes.isEmpty()) throw IllegalStateException("tts ${resp.code}")
            val file = File(appContext.cacheDir, "tts-${key.hashCode()}.mp3")
            file.writeBytes(bytes)
            if (cache.size > 64) {
                cache.values.forEach { it.delete() }
                cache.clear()
            }
            cache[key] = file
            file
        }
    }
}
