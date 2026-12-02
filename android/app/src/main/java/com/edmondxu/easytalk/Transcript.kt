package com.edmondxu.easytalk

import org.json.JSONObject

/** One token from the Soniox real-time API. */
data class Token(
    val text: String,
    val isFinal: Boolean,
    val speaker: String?,
    val translationStatus: String?,
    val language: String?,
) {
    companion object {
        fun from(o: JSONObject, speakerPrefix: String): Token {
            val s = if (o.has("speaker") && !o.isNull("speaker")) "$speakerPrefix:${o.optString("speaker")}" else null
            return Token(
                text = o.optString("text", ""),
                isFinal = o.optBoolean("is_final", false),
                speaker = s,
                translationStatus = if (o.isNull("translation_status")) null else o.optString("translation_status", "").ifEmpty { null },
                language = if (o.isNull("language")) null else o.optString("language", "").ifEmpty { null },
            )
        }
    }
}

data class Part(val text: String, val isFinal: Boolean)

/**
 * One stretch of speech. `en` holds the spoken (original) tokens and `zh` the
 * translation tokens; the names date from the English → Chinese version.
 */
class Utterance(val id: Int, var speaker: String) {
    val en = ArrayList<Part>()
    val zh = ArrayList<Part>()
    var ended = false
    val langVotes = HashMap<String, Int>()
    val transVotes = HashMap<String, Int>()

    val enText: String get() = tidyChinese(join(en))
    val zhText: String get() = tidyChinese(join(zh))
    /** Language Soniox detected for the spoken words. */
    val lang: Lang? get() = Langs.get(langVotes.maxByOrNull { it.value }?.key)
    /** Language Soniox translated it into. */
    val transLang: Lang? get() = Langs.get(transVotes.maxByOrNull { it.value }?.key)
    val hasPending: Boolean get() = en.any { !it.isFinal } || zh.any { !it.isFinal }

    companion object {
        fun join(parts: List<Part>): String =
            parts.joinToString("") { it.text }.replace(Regex("\\s+"), " ").trim()
    }
}

private val CJK_SPACE = Regex(
    "([\\u3000-\\u30ff\\uff00-\\uffef\\u4e00-\\u9fff])[^\\S\\n]+(?=[\\u3000-\\u30ff\\uff00-\\uffef\\u4e00-\\u9fff“‘（《「])"
)

/** Soniox puts spaces between Chinese clauses ("出来， 而且"); remove them (never line breaks). */
fun tidyChinese(s: String): String = s.replace(CJK_SPACE, "$1")

private val SENTENCE_END = Regex("[。？！]+|[.?!…؟]+(?=\\s|$|[\"')\\]»])")

/** Sentence ends, used to line translations up with their originals. */
fun countSentences(text: String): Int = SENTENCE_END.findAll(text).count()

/**
 * Group tokens into utterances: consecutive original tokens of one speaker,
 * split at <end>. Translation tokens fill the oldest utterance whose originals
 * are not translated yet; once its translation has as many sentences as its
 * original, the rest of the run moves on to the next waiting utterance.
 * Same logic as the web (static/app.js) and iPhone versions.
 */
fun buildUtterances(tokens: List<Token>): List<Utterance> {
    val utts = ArrayList<Utterance>()
    var cur: Int? = null
    val pending = ArrayList<Int>()
    var transTarget: Int? = null
    var inTrans = false

    fun translated(i: Int): Boolean {
        val u = utts[i]
        if (!u.ended || u.zh.isEmpty()) return false
        val zh = countSentences(u.zh.joinToString("") { it.text })
        val en = countSentences(u.en.joinToString("") { it.text })
        return zh >= maxOf(1, en)
    }

    for (tok in tokens) {
        if (tok.translationStatus == "translation") {
            if (!inTrans) {
                inTrans = true
                transTarget = pending.firstOrNull() ?: cur ?: (if (utts.isEmpty()) null else utts.size - 1)
                if (transTarget == null) {
                    utts.add(Utterance(utts.size, tok.speaker ?: "?"))
                    transTarget = utts.size - 1
                }
            } else {
                val t = transTarget
                if (t != null && translated(t) && tok.text.any { !it.isWhitespace() }) {
                    val i = pending.indexOf(t)
                    if (i >= 0 && i + 1 < pending.size) {
                        val next = pending[i + 1]
                        pending.removeAt(i)
                        transTarget = next
                    }
                }
            }
            val target = utts[transTarget!!]
            target.zh.add(Part(tok.text, tok.isFinal))
            val l = tok.language
            if (l != null && tok.text.isNotBlank()) target.transVotes[l] = (target.transVotes[l] ?: 0) + 1
            continue
        }
        if (inTrans) {
            inTrans = false
            val t = transTarget
            if (t != null) pending.remove(t)
        }
        if (tok.text == "<end>") {
            cur?.let { utts[it].ended = true }
            cur = null
            continue
        }
        if (tok.text == "<fin>") continue
        val prev = cur
        val speaker = tok.speaker ?: prev?.let { utts[it].speaker } ?: "?"
        val c: Int = if (prev != null && utts[prev].speaker == speaker) {
            prev
        } else {
            utts.add(Utterance(utts.size, speaker))
            utts.size - 1
        }
        cur = c
        val u = utts[c]
        u.en.add(Part(tok.text, tok.isFinal))
        val l = tok.language
        if (l != null && tok.text.isNotBlank()) u.langVotes[l] = (u.langVotes[l] ?: 0) + 1
        if (tok.translationStatus == "original" && !pending.contains(c)) pending.add(c)
    }
    return utts
}

/** Word list: one per line; "English = 中文" also fixes the translation. */
data class Terms(val terms: List<String>, val translations: List<Pair<String, String>>)

fun parseTerms(text: String): Terms {
    val terms = ArrayList<String>()
    val translations = ArrayList<Pair<String, String>>()
    val seen = HashSet<String>()
    val sep = Regex("\\s*[=＝]\\s*")
    for (raw in text.lines()) {
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("#")) continue
        val m = sep.find(line)
        var source = if (m != null) line.substring(0, m.range.first) else line
        val target = if (m != null) line.substring(m.range.last + 1).trim() else null
        source = source.take(80)
        if (source.isEmpty() || !seen.add(source.lowercase())) continue
        terms.add(source)
        if (!target.isNullOrEmpty()) translations.add(source to target.take(80))
        if (terms.size >= 150) break
    }
    return Terms(terms, translations)
}

/** User terms first, then extra ones, without duplicates. */
fun mergeTerms(user: List<String>, extra: List<String>, max: Int = 400): List<String> {
    val out = ArrayList<String>()
    val seen = HashSet<String>()
    for (t in user + extra) {
        if (!seen.add(t.lowercase())) continue
        out.add(t)
        if (out.size >= max) break
    }
    return out
}

private val SPELLED = Regex("(?<![A-Za-z])[A-Za-z](?:[-.][A-Za-z]){2,}(?![A-Za-z])")

/** Words spelled out letter by letter ("G-A-R-L-I-C") → ["garlic"]. */
fun spelledWords(text: String): List<String> =
    SPELLED.findAll(text).map { m -> m.value.filter { it != '-' && it != '.' }.lowercase() }.distinct().toList()
