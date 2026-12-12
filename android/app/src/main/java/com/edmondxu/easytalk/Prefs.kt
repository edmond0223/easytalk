package com.edmondxu.easytalk

import android.content.Context
import android.content.SharedPreferences

/** Settings kept on this phone (app-private storage). */
object Prefs {
    private lateinit var sp: SharedPreferences

    fun init(context: Context) {
        sp = context.getSharedPreferences("easytalk", Context.MODE_PRIVATE)
    }

    private fun str(key: String, def: String = "") = sp.getString(key, def) ?: def
    private fun put(key: String, value: String) = sp.edit().putString(key, value).apply()
    private fun bool(key: String, def: Boolean) = sp.getBoolean(key, def)
    private fun putBool(key: String, value: Boolean) = sp.edit().putBoolean(key, value).apply()

    var sonioxKey: String
        get() = str("sonioxKey")
        set(v) = put("sonioxKey", v.trim())

    var mineCode: String
        get() = str("mine", "zh")
        set(v) = put("mine", v)
    var theirsCode: String
        get() = str("theirs", "en")
        set(v) = put("theirs", v)

    val mine: Lang get() = Langs.get(mineCode) ?: Langs.zh
    val theirs: Lang
        get() {
            val t = Langs.get(theirsCode) ?: Langs.en
            return if (t.canPair(mine)) t else if (mine.code == "en") Langs.zh else Langs.en
        }

    var scene: String
        get() = str("scene", TalkScene.WORK.key)
        set(v) = put("scene", v)
    val talkScene: TalkScene get() = TalkScene.from(scene)

    var topic: String
        get() = str("topic")
        set(v) = put("topic", v)

    var terms: String
        get() = str("terms")
        set(v) = put("terms", v)

    var mode: String
        get() = str("mode", "chat")
        set(v) = put("mode", v)

    var suggestOn: Boolean
        get() = bool("suggestOn", true)
        set(v) = putBool("suggestOn", v)
    var polishOn: Boolean
        get() = bool("polishOn", true)
        set(v) = putBool("polishOn", v)
    var correctOn: Boolean
        get() = bool("correctOn", true)
        set(v) = putBool("correctOn", v)
    var autoSpeak: Boolean
        get() = bool("autoSpeak", true)
        set(v) = putBool("autoSpeak", v)
    var autoMinutes: Boolean
        get() = bool("autoMinutes", true)
        set(v) = putBool("autoMinutes", v)

    var model: String
        get() = str("model").ifEmpty { "gpt-6-luna" }
        set(v) = put("model", v)
    var models: List<String>
        get() = str("models").split(",").filter { it.isNotBlank() }
        set(v) = put("models", v.joinToString(","))

    var fontSize: Float
        get() = sp.getFloat("fontSize", 24f)
        set(v) = sp.edit().putFloat("fontSize", v).apply()

    var mineOnly: Boolean
        get() = bool("mineOnly", false)
        set(v) = putBool("mineOnly", v)

    /** Which module tab was open last. */
    var tab: String
        get() = str("tab", "talk")
        set(v) = put("tab", v)

    var planBase: String
        get() = str("planBase")
        set(v) = put("planBase", v.trim())
    var planEmail: String
        get() = str("planEmail")
        set(v) = put("planEmail", v)
    var planToken: String
        get() = str("planToken")
        set(v) = put("planToken", v)
    var planLearner: Int
        get() = sp.getInt("planLearner", 0)
        set(v) = sp.edit().putInt("planLearner", v).apply()

    var chatgptRecord: String
        get() = str("chatgptRecord")
        set(v) = put("chatgptRecord", v)
}
