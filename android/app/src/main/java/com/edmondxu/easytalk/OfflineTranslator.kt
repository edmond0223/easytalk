package com.edmondxu.easytalk

import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { if (cont.isActive) cont.resume(it) }
    addOnFailureListener { if (cont.isActive) cont.resumeWithException(it) }
    addOnCanceledListener { cont.cancel() }
}

/**
 * Typed-text translation without ChatGPT: Google ML Kit, on the phone. The
 * language pack (about 30 MB each) downloads once, then it works offline.
 * Plainer than ChatGPT, but always available.
 */
object OfflineTranslator {
    private val idClient by lazy { LanguageIdentification.getClient() }

    /** ML Kit's code for a language, or null when it has no offline model (Cantonese uses Chinese). */
    fun code(lang: Lang): String? = TranslateLanguage.fromLanguageTag(lang.sonioxCode)

    /** Which of the two languages the text is written in. */
    suspend fun detect(text: String, mine: Lang, theirs: Lang): Lang {
        val tag = try { idClient.identifyLanguage(text).await() } catch (e: Exception) { "und" }
        val base = tag.substringBefore("-")
        if (base == mine.sonioxCode) return mine
        if (base == theirs.sonioxCode) return theirs
        // Not sure: Chinese/Japanese/Korean characters point to whichever side uses them.
        val cjkScripts = setOf(
            Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA,
            Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL,
        )
        val cjk = text.any { Character.UnicodeScript.of(it.code) in cjkScripts }
        val mineCjk = mine.sonioxCode in setOf("zh", "ja", "ko")
        val theirsCjk = theirs.sonioxCode in setOf("zh", "ja", "ko")
        return when {
            cjk && mineCjk && !theirsCjk -> mine
            cjk && theirsCjk && !mineCjk -> theirs
            !cjk && !mineCjk && theirsCjk -> mine
            else -> theirs
        }
    }

    /** Both language packs are on the phone (works offline). */
    suspend fun ready(a: Lang, b: Lang): Boolean {
        val x = code(a) ?: return false
        val y = code(b) ?: return false
        val manager = RemoteModelManager.getInstance()
        return try {
            manager.isModelDownloaded(TranslateRemoteModel.Builder(x).build()).await() &&
                manager.isModelDownloaded(TranslateRemoteModel.Builder(y).build()).await()
        } catch (e: Exception) {
            false
        }
    }

    /** Download the packs for a language pair ahead of time (e.g. before travelling to mainland China). */
    suspend fun download(a: Lang, b: Lang) {
        val x = code(a) ?: throw IllegalStateException("离线翻译不支持${a.title}")
        val y = code(b) ?: throw IllegalStateException("离线翻译不支持${b.title}")
        val client = Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(x).setTargetLanguage(y).build())
        try {
            client.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
        } finally {
            client.close()
        }
    }

    /**
     * Translate, downloading the language packs first if needed ([onDownloading] is told).
     * The download is given [downloadTimeoutMs]: where Google is blocked it fails instead of hanging.
     */
    suspend fun translate(text: String, from: Lang, to: Lang, downloadTimeoutMs: Long = 25_000, onDownloading: () -> Unit): String {
        val src = code(from) ?: throw IllegalStateException("离线翻译不支持${from.title}")
        val dst = code(to) ?: throw IllegalStateException("离线翻译不支持${to.title}")
        if (src == dst) return text
        val have = ready(from, to)
        val client = Translation.getClient(
            TranslatorOptions.Builder().setSourceLanguage(src).setTargetLanguage(dst).build()
        )
        try {
            if (!have) {
                onDownloading()
                try {
                    withTimeout(downloadTimeoutMs) {
                        client.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
                    }
                } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                    throw IllegalStateException("离线翻译包下载超时（可能连不上 Google）")
                }
            }
            // Line by line, so paragraph breaks survive.
            val out = ArrayList<String>()
            for (line in text.lines()) {
                if (line.isBlank()) continue
                out.add(client.translate(line.trim()).await())
            }
            return out.joinToString("\n")
        } finally {
            client.close()
        }
    }
}
