package com.edmondxu.easytalk

import android.content.Context
import org.json.JSONObject

/**
 * A language EasyTalk can listen to, translate and speak. The catalog is
 * assets/languages.json, written by tools/gen_languages.py (same data as the
 * web and iPhone versions).
 */
data class Lang(
    val code: String,
    /** Name shown in the (Chinese) interface. */
    val title: String,
    val english: String,
    /** Name used in ChatGPT prompts. */
    val promptName: String,
    /** Voice for Android's built-in speech (BCP-47). */
    val speechCode: String,
    /** Code Soniox uses (Cantonese is heard by its Chinese model). */
    val sonioxCode: String,
    /** Soniox has a natural voice for it. */
    val sonioxVoice: Boolean,
    /** Written without spaces between words. */
    val noSpaces: Boolean,
    /** Quick phrases: label in this language, sentence in this language. */
    val phrases: List<Pair<String, String>>,
) {
    /** Two languages can be paired only if Soniox can tell them apart. */
    fun canPair(other: Lang) = sonioxCode != other.sonioxCode
}

object Langs {
    var all: List<Lang> = emptyList()
        private set
    var defaultEnabled: List<String> = emptyList()
        private set
    private var byCode: Map<String, Lang> = emptyMap()

    fun load(context: Context) {
        if (all.isNotEmpty()) return
        val text = context.assets.open("languages.json").bufferedReader().use { it.readText() }
        val root = JSONObject(text)
        val list = root.getJSONArray("languages")
        val out = ArrayList<Lang>()
        for (i in 0 until list.length()) {
            val o = list.getJSONObject(i)
            val ph = o.optJSONArray("phrases")
            val phrases = ArrayList<Pair<String, String>>()
            if (ph != null) {
                for (j in 0 until ph.length()) {
                    val p = ph.getJSONArray(j)
                    if (p.length() == 2) phrases.add(p.getString(0) to p.getString(1))
                }
            }
            out.add(
                Lang(
                    code = o.getString("code"),
                    title = o.getString("zh"),
                    english = o.getString("en"),
                    promptName = o.getString("prompt"),
                    speechCode = o.getString("speech"),
                    sonioxCode = o.getString("soniox"),
                    sonioxVoice = o.optBoolean("voice", true),
                    noSpaces = o.optBoolean("nospace", false),
                    phrases = phrases,
                )
            )
        }
        all = out
        byCode = out.associateBy { it.code }
        val en = root.optJSONArray("default_enabled")
        defaultEnabled = if (en == null) listOf("zh", "en") else (0 until en.length()).map { en.getString(it) }
    }

    fun get(code: String?): Lang? = code?.let { byCode[it] }
    val zh: Lang get() = byCode.getValue("zh")
    val en: Lang get() = byCode.getValue("en")

    /** Built-in phrases, or English ones for languages without their own. */
    fun phrases(lang: Lang): List<Pair<String, String>> = lang.phrases.ifEmpty { en.phrases }
}
